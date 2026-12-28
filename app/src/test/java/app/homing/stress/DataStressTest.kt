package app.homing.stress

import app.homing.data.CorrectionEntity
import app.homing.data.EventEntity
import app.homing.data.HomingRepository
import app.homing.data.ItemEntity
import app.homing.data.LocationPointEntity
import app.homing.data.LockConfigEntity
import app.homing.data.OutboxEntity
import app.homing.items.ItemStore
import app.homing.location.Fix
import app.homing.location.Cleanup
import app.homing.location.FixFilter
import app.homing.map.MapFile
import app.homing.places.Circle
import app.homing.places.ClosedRoadStore
import app.homing.places.PlaceStore
import app.homing.security.PinHasher
import app.homing.transport.DbPeerStore
import app.homing.transport.WireMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class DataStressTest {
    private val day = 24 * 60 * 60_000L

    private suspend fun World.lock(pin: String) {
        val hasher = PinHasher()
        val salt = hasher.newSalt()
        dao.saveLockConfig(LockConfigEntity(pinSalt = salt, pinHash = hasher.hash(pin, salt), duressSalt = hasher.newSalt(), duressHash = ByteArray(32), duressEnabled = false))
    }

    // --- PIN lock ---

    @Test
    fun b1_movingTheClockForwardDoesntSkipThePinWait() = runBlocking {
        val w = World()
        w.lock("4826")
        var now = 1_800_000_000_000L
        val repo = HomingRepository(w.dao, clock = { now })
        repeat(5) { repo.unlock("1111") }
        assertTrue(repo.unlock("2222") is HomingRepository.UnlockOutcome.LockedOut)
        now += 2 * 60 * 60_000L // set the phone's clock two hours on
        val result = repo.unlock("3333")
        assertTrue("Changing the phone's clock gave another guess straight away", result is HomingRepository.UnlockOutcome.LockedOut)
    }

    @Test
    fun b1b_aCorrectedClockDoesntLockTheOwnerOutForMonths() = runBlocking {
        val w = World()
        w.lock("4826")
        var now = 1_800_000_000_000L + 200 * day // the clock was wrong when the PIN was mistyped
        val repo = HomingRepository(w.dao, clock = { now })
        repeat(5) { repo.unlock("1111") }
        now -= 200 * day // and is then put right
        val left = repo.lockoutRemainingMs()
        assertTrue("Locked out for ${left / day} days", left <= 60 * 60_000L)
    }

    // --- Clocks ---

    /** One reading stamped in the future (a wrong clock), then the clock is put right. */
    @Test
    fun b2_aFutureReadingDoesntStopLaterOnes() {
        val good = 1_800_000_000_000L
        val last = good + 3 * day
        assertTrue("Every reading for the next 3 days is thrown away", FixFilter.shouldStore(Fix(good, 51.5, -0.1, 5f, null), last))
    }

    @Test
    fun b2b_thePartnersFuturePositionDoesntStickOnTheMap() = runBlocking {
        val w = World()
        val now = System.currentTimeMillis()
        val store = DbPeerStore(w.context, w.dao)
        store.onLocation(WireMessage.Location(1, now + 3 * day, 51.5, -0.1, 5f, null, 80, "passive:network"))
        Thread.sleep(5)
        store.onLocation(WireMessage.Location(2, System.currentTimeMillis(), 52.5, -1.1, 5f, null, 79, "gps"))
        assertEquals("The map shows the wrong-clock position, not the newest", 52.5, w.dao.latestPoint(LocationPointEntity.OWNER_PARTNER)!!.latitude, 0.01)
    }

    /** The hourly tidy-up runs with the clock a year ahead. This is what LocationService does with the time it's given. */
    @Test
    fun b2c_aWrongClockDoesntWipeTheHistory() = runBlocking {
        val w = World()
        val now = System.currentTimeMillis()
        w.dao.addPoint(LocationPointEntity(owner = "me", time = now, latitude = 51.5, longitude = -0.1, accuracyM = 5f, speedMps = null, batteryPercent = 80))
        w.dao.addOutbox(OutboxEntity(createdAt = now, body = WireMessage.Event(0, now, "sos_start").encode()))
        val wrong = now + 365 * day
        // By satellite time; by the network's; or not at all when there's only a clock someone set.
        listOfNotNull(Cleanup.trueTime(now, wrong, false), Cleanup.trueTime(now, wrong, true), Cleanup.trueTime(null, wrong, false)).forEach { Cleanup.run(w.dao, it) }
        assertTrue("History and unsent messages, including an SOS, are deleted", w.dao.latestPoint("me") != null && w.dao.outboxCount() == 1)
    }

    /** It still tidies up what's really old, but never drops an unsent message other than a location. */
    @Test
    fun b2d_oldHistoryStillGoes() = runBlocking {
        val w = World()
        val now = System.currentTimeMillis()
        w.dao.addPoint(LocationPointEntity(owner = "me", time = now - 40 * day, latitude = 51.5, longitude = -0.1, accuracyM = 5f, speedMps = null, batteryPercent = 80))
        w.dao.addOutbox(OutboxEntity(createdAt = now - 40 * day, body = WireMessage.Location(0, now - 40 * day, 51.5, -0.1, 5f, null, 80, "gps").encode()))
        w.dao.addOutbox(OutboxEntity(createdAt = now - 40 * day, body = WireMessage.Place(0, "p", "Home", 51.5, -0.1, 100, 1, false).encode()))
        Cleanup.run(w.dao, Cleanup.trueTime(null, now, autoClock = true)!!)
        assertEquals(null, w.dao.latestPoint("me"))
        assertTrue(w.dao.pendingOutbox(10).map { WireMessage.decode(it.body) }.single() is WireMessage.Place)
    }

    /** Liv's clock is an hour fast. She renames a place, then Toby moves it. */
    @Test
    fun b3_aLaterEditIsntIgnoredBecauseTheOtherClockIsFast() = runBlocking {
        val toby = World()
        val place = PlaceStore.save(toby.context, null, "Home", listOf(Circle(51.5, -0.1, 100)), true, false)
        PlaceStore.onRemote(toby.context, WireMessage.Place(1, place.id, "Our home", 51.5, -0.1, 100, System.currentTimeMillis() + 60 * 60_000, false))
        val sharedVersion = toby.dao.place(place.id)!!.updatedAt
        PlaceStore.save(toby.context, place.id, "Our home", listOf(Circle(51.6, -0.2, 200)), true, false)
        val sent = toby.dao.pendingOutbox(100).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.Place>().last()
        assertTrue("Toby's edit is stamped older than the version Liv has, so her phone ignores it for good", sent.updatedAt > sharedVersion)
    }

    // --- Unpairing ---

    @Test
    fun a11b_unpairingKeepsYourOwnThings() = runBlocking {
        val w = World()
        PlaceStore.save(w.context, null, "Home", listOf(Circle(51.5, -0.1, 100)), true, false)
        ItemStore.save(w.context, ItemEntity("", "Keys", "🔑", "me", updatedAt = 0))
        w.dao.saveCorrection(CorrectionEntity("c", "me", 1, 2, null, 3))
        ItemStore.setPicture(w.context, ItemStore.AVATAR_ME, ByteArray(10))
        HomingRepository(w.dao).unpair()
        val lost = listOfNotNull(
            "places".takeIf { w.dao.places().isEmpty() }, "items".takeIf { w.dao.items().isEmpty() },
            "timeline corrections".takeIf { w.dao.correction("c") == null }, "your own picture".takeIf { w.dao.picture(ItemStore.AVATAR_ME) == null },
        )
        assertTrue("Unpairing deleted $lost; the message only says you'll need to pair again", lost.isEmpty())
    }

    /** Closed roads reach the other phone, one that pairs later too; the newer edit wins and nonsense is ignored. */
    @Test
    fun closedRoadsAreSharedAndReopened() = runBlocking {
        val w = World(paired = false)
        suspend fun sent() = w.dao.pendingOutbox(100).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.ClosedRoad>()
        ClosedRoadStore.close(w.context, 51.5, -0.1)
        assertTrue(sent().isEmpty())
        val phone = app.homing.crypto.Identity.generate()
        HomingRepository(w.dao).confirmPairing(app.homing.pairing.PairingPayload.forIdentity(phone, "Liv", "07700 900002", app.homing.transport.OnionKeys.generate().address), "1")
        val mine = sent().single()
        ClosedRoadStore.reopen(w.context, mine.roadId)
        val gone = sent().last()
        assertTrue(gone.deleted && gone.updatedAt > mine.updatedAt)
        assertTrue(w.dao.closedRoads().first().isEmpty())

        val liv = DbPeerStore(World().also { other = it }.context, other.dao)
        liv.onClosedRoad(mine)
        assertEquals(mine.roadId, other.dao.closedRoads().first().single().id)
        liv.onClosedRoad(gone)
        liv.onClosedRoad(mine) // an older copy, late
        assertTrue(other.dao.closedRoads().first().isEmpty())
        liv.onClosedRoad(mine.copy(roadId = "x", latitude = 951.0))
        assertEquals(1, other.dao.allClosedRoads().size)
    }

    private lateinit var other: World

    /** Liv's replacement phone: she's the same person, so her history here stays. */
    @Test
    fun a11c_aReplacementPhoneKeepsThePersonsHistory() = runBlocking {
        val w = World()
        DbPeerStore(w.context, w.dao).onLocation(WireMessage.Location(1, 100_000, 51.5, -0.1, 5f, null, 80, "gps"))
        val repo = HomingRepository(w.dao)
        repo.unpair()
        val phone = app.homing.crypto.Identity.generate()
        repo.confirmPairing(app.homing.pairing.PairingPayload.forIdentity(phone, " liv ", "07700 900002", app.homing.transport.OnionKeys.generate().address), "1")
        assertNotNull(w.dao.latestPoint("partner"))
    }

    // --- PIN lock after a restart ---

    @Test
    fun b1c_restartingDoesntSkipThePinWait() = runBlocking {
        val w = World()
        w.lock("4826")
        var uptime = 5 * day
        val repo = HomingRepository(w.dao, uptime = { uptime })
        repeat(8) { uptime += 60 * 60_000; repo.unlock("1111") }
        val before = repo.lockoutRemainingMs()
        uptime = 20_000 // just switched on
        assertTrue(repo.unlock("3333") is HomingRepository.UnlockOutcome.LockedOut)
        assertTrue(repo.lockoutRemainingMs() in 1..before)
        uptime = before + 1
        assertTrue(repo.unlock("4826") is HomingRepository.UnlockOutcome.Unlocked)
    }

    // --- Bad data from the other phone ---

    @Test
    fun b11_impossiblePositionsAreRefused() = runBlocking {
        val w = World()
        val store = DbPeerStore(w.context, w.dao)
        val problems = ArrayList<String>()
        for ((lat, lon) in listOf(Double.NaN to 0.0, 200.0 to 0.0, 0.0 to Double.POSITIVE_INFINITY, 51.5 to 1e9)) {
            runCatching { store.onLocation(WireMessage.Location(1, 1_000, lat, lon, 5f, null, 80, "gps")) }.onFailure { problems += "$lat,$lon: ${it::class.simpleName}" }
            w.dao.latestPoint("partner")?.let { if (it.latitude !in -90.0..90.0 || it.longitude !in -180.0..180.0) problems += "$lat,$lon stored" }
            w.db.openHelper.writableDatabase.execSQL("DELETE FROM location_points")
        }
        assertTrue("$problems", problems.isEmpty())
    }

    @Test
    fun c_oddNamesSurviveTheTripBetweenPhones() = runBlocking {
        val w = World()
        for (name in listOf("👩‍👩‍👧‍👦 family", "عمل ".repeat(20), "a\u0000b", "'; DROP TABLE places;--", "\uD83D", " ".repeat(50))) {
            val place = PlaceStore.save(w.context, null, name, listOf(Circle(51.5, -0.1, 100)), true, false)
            val sent = w.dao.pendingOutbox(100).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.Place>().last()
            assertEquals(place.name, sent.name)
            assertTrue(place.name.isNotBlank())
        }
    }

    // --- Map file ---

    private fun mapBytes(size: Int, minLat: Double = 51.0): ByteArray {
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("PMTiles".toByteArray()); b.put(3)
        b.put(97, 2); b.put(98, 2); b.put(99, 1); b.put(100, 0); b.put(101, 15)
        b.putInt(102, (-1e7).toInt()); b.putInt(106, (minLat * 1e7).toInt()); b.putInt(110, 1e7.toInt()); b.putInt(114, (52.0 * 1e7).toInt())
        return b.array()
    }

    /** The file provider (a cloud app, a loose cable) stops half way without an error. */
    @Test
    fun b7_aHalfCopiedMapDoesntReplaceAGoodOne() {
        val dir = File(System.getProperty("java.io.tmpdir"), "map-${System.nanoTime()}").also { it.mkdirs() }
        val good = mapBytes(3_000_000)
        assertTrue(MapFile.import(ByteArrayInputStream(good), good.size.toLong(), dir) {} is MapFile.Check.Valid)
        val result = MapFile.import(ByteArrayInputStream(good, 0, 1_000_000), good.size.toLong(), dir) {}
        assertEquals("Reported as $result, and the good map is gone", good.size.toLong(), MapFile.location(dir).length())
        dir.deleteRecursively()
    }

    /** The provider doesn't say how big the file is; the map itself does. */
    @Test
    fun b7b_aHalfCopiedMapOfUnknownSizeIsNoticed() {
        val dir = File(System.getProperty("java.io.tmpdir"), "map-${System.nanoTime()}").also { it.mkdirs() }
        val map = mapBytes(3_000_000)
        ByteBuffer.wrap(map).order(ByteOrder.LITTLE_ENDIAN).putLong(56, 1_000).putLong(64, 2_999_000)
        assertTrue(MapFile.import(ByteArrayInputStream(map, 0, 2_000_000), -1, dir) {} is MapFile.Check.Invalid)
        assertTrue(!MapFile.location(dir).exists())
        assertTrue(MapFile.import(ByteArrayInputStream(map), -1, dir) {} is MapFile.Check.Valid)
        dir.deleteRecursively()
    }

    @Test
    fun c_aMapThatFailsPartWayKeepsTheOldOne() {
        val dir = File(System.getProperty("java.io.tmpdir"), "map-${System.nanoTime()}").also { it.mkdirs() }
        val good = mapBytes(2_000_000)
        MapFile.import(ByteArrayInputStream(good), good.size.toLong(), dir) {}
        val broken = object : java.io.InputStream() {
            private val inner = ByteArrayInputStream(good)
            private var n = 0
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (n++ > 1) throw java.io.IOException("gone"); return inner.read(b, off, len) }
        }
        assertTrue(runCatching { MapFile.import(broken, good.size.toLong(), dir) {} }.isFailure)
        assertArrayEquals(good, MapFile.location(dir).readBytes())
        assertEquals(1, MapFile.location(dir).parentFile!!.listFiles()!!.size)
        dir.deleteRecursively()
    }

    // --- Different versions ---

    /** A message kind this version doesn't know must not be confirmed, so a newer phone keeps it for later. */
    @Test
    fun c_messagesFromANewerVersionAreSkippedNotCrashedOn() {
        assertTrue(WireMessage.decode(byteArrayOf(99, 1, 2, 3)) is WireMessage.Unknown)
        assertNotNull(WireMessage.decode(WireMessage.Event(1, 2, "something_new").encode()))
    }

    @Test
    fun c_anUnknownEventFromANewerVersionDoesNothingHarmful() = runBlocking {
        val w = World()
        app.homing.safety.PartnerAlerts.onEvent(w.context, "something_new:42", 100_000)
        assertTrue(w.notifications().isEmpty())
    }
}
