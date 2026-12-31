package app.homing.stress

import app.homing.data.LocationPointEntity
import app.homing.data.PlaceEntity
import app.homing.data.SafetyStore
import app.homing.location.Fix
import app.homing.location.TrackFilter
import app.homing.places.Arrivals
import app.homing.places.PlaceStore
import app.homing.safety.SosController
import app.homing.safety.WalkController
import app.homing.transport.WireMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Random
import kotlin.math.cos
import kotlin.math.sqrt

/** "Walk me": the check that notices someone has stopped moving must not be fooled. */
@RunWith(RobolectricTestRunner::class)
class WalkStressTest {
    private suspend fun World.events() = dao.pendingOutbox(1000).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.Event>().map { it.kind }

    private class Night(val sos: Boolean, val saidOk: Boolean)

    /** Someone lying still for half an hour, a reading every 20 seconds that wanders within its stated accuracy. */
    private suspend fun lyingStill(accuracyM: Float, seed: Long): Night {
        val w = World()
        WalkController.start(w.context, null)
        val filter = TrackFilter()
        val r = Random(seed)
        val step = accuracyM / 1.515 // The stated accuracy holds two readings in three.
        var x = r.nextGaussian() * step
        var y = r.nextGaussian() * step
        val from = SafetyStore.get(w.context).walkStartedAt
        val keep = 0.9 // Reflections off buildings change slowly, over a few minutes.
        for (t in from + 20_000..from + 30 * 60_000L step 20_000) {
            x = x * keep + r.nextGaussian() * step * sqrt(1 - keep * keep)
            y = y * keep + r.nextGaussian() * step * sqrt(1 - keep * keep)
            val fix = Fix(t, 51.5 + y / 111_320, -0.1 + x / (111_320 * cos(Math.toRadians(51.5))), accuracyM, null)
            (filter.add(fix) as? TrackFilter.Result.Accepted)?.estimate?.let {
                WalkController.onMyFix(w.context, LocationPointEntity(owner = "me", time = t, latitude = it.latitude, longitude = it.longitude, accuracyM = it.accuracyM, speedMps = null, batteryPercent = 50), errorM = accuracyM, now = t)
            }
            WalkController.tick(w.context, t)
            if (SafetyStore.get(w.context).sosActive) break
        }
        val night = Night(SafetyStore.get(w.context).sosActive, WalkController.OK in w.events())
        w.db.close()
        return night
    }

    @Test
    fun w1_wanderingReadingsDontCountAsMoving() = runBlocking {
        val results = listOf(8f, 20f, 40f, 80f).associateWith { a -> (1L..12L).map { lyingStill(a, it) } }
        val report = results.map { (a, n) -> "±${a.toInt()} m: SOS sent ${n.count { it.sos }}/12, partner told \"says they're OK\" ${n.count { it.saidOk }}/12" }
        assertTrue(report.joinToString("; "), results.values.flatten().all { it.sos && !it.saidOk })
    }

    /** Walking at a normal pace, with GPS as poor as it gets, isn't mistaken for lying still. */
    @Test
    fun w1b_walkingIsntMistakenForStandingStill() = runBlocking {
        for (accuracyM in listOf(8f, 20f, 40f)) for (seed in 1L..4L) {
            val w = World()
            WalkController.start(w.context, null)
            val filter = TrackFilter()
            val r = Random(seed)
            val from = SafetyStore.get(w.context).walkStartedAt
            for (t in from + 20_000..from + 15 * 60_000L step 20_000) {
                val north = (t - from) / 1000.0 * 1.2 + r.nextGaussian() * accuracyM / 1.515
                val fix = Fix(t, 51.5 + north / 111_320, -0.1, accuracyM, null)
                (filter.add(fix) as? TrackFilter.Result.Accepted)?.estimate?.let {
                    WalkController.onMyFix(w.context, LocationPointEntity(owner = "me", time = t, latitude = it.latitude, longitude = it.longitude, accuracyM = it.accuracyM, speedMps = null, batteryPercent = 50), errorM = accuracyM, now = t)
                }
                WalkController.tick(w.context, t)
                assertEquals("Asked while walking (±$accuracyM m)", 0L, SafetyStore.get(w.context).walkCheckAskedAt)
            }
            w.db.close()
        }
    }

    /** Once it's asked, being moved (by a car, say) isn't an answer; only the person is. */
    @Test
    fun w1c_onlyAnAnswerCancelsTheCheck() = runBlocking {
        val w = World()
        WalkController.start(w.context, null)
        val from = SafetyStore.get(w.context).walkStartedAt
        fun at(lat: Double, t: Long) = LocationPointEntity(owner = "me", time = t, latitude = lat, longitude = -0.1, accuracyM = 5f, speedMps = null, batteryPercent = 50)
        WalkController.onMyFix(w.context, at(51.5, from), now = from)
        WalkController.tick(w.context, from + 5 * 60_000)
        WalkController.onMyFix(w.context, at(51.6, from + 6 * 60_000), now = from + 6 * 60_000)
        WalkController.tick(w.context, from + 7 * 60_000)
        assertTrue(SafetyStore.get(w.context).sosActive)
        assertTrue(WalkController.OK !in w.events())
    }

    /** Stopped a street away with poor GPS, one reading lands on the destination. That isn't getting there. */
    @Test
    fun w4_aPoorReadingAtTheDestinationIsntArriving() = runBlocking {
        val w = World()
        WalkController.start(w.context, WalkController.spotDestination(51.5, -0.1))
        fun at(lat: Double) = LocationPointEntity(owner = "me", time = 1, latitude = lat, longitude = -0.1, accuracyM = 20f, speedMps = null, batteryPercent = 50)
        WalkController.onMyFix(w.context, at(51.5002), errorM = 80f)
        assertTrue(SafetyStore.get(w.context).walkActive)
        WalkController.onMyFix(w.context, at(51.5002), errorM = 12f)
        assertTrue(!SafetyStore.get(w.context).walkActive)
    }

    /** The gym is next door to a shopping centre she walked past, and closer to it than readings can tell. */
    @Test
    fun w5_arrivingNextDoorToAnotherPlaceEndsTheWalk() = runBlocking {
        for ((accuracyM, source) in listOf(12f to "gps", 40f to "passive:fused")) {
            val w = World()
            w.dao.savePlace(PlaceEntity("centre", "Centre", 51.5, -0.1, 100, 1))
            w.dao.savePlace(PlaceEntity("gym", "Gym", 51.5 - 170 / 111_320.0, -0.1, 60, 1))
            WalkController.start(w.context, "gym")
            val from = SafetyStore.get(w.context).walkStartedAt
            for (i in 0..60) {
                val t = from + i * 20_000L
                // From the centre to 125 m south of its middle, which is 25 m past its edge and inside the gym.
                val south = minOf(i * 25.0, 125.0)
                val p = LocationPointEntity(owner = "me", time = t, latitude = 51.5 - south / 111_320, longitude = -0.1, accuracyM = accuracyM, speedMps = null, batteryPercent = 50, source = source)
                WalkController.onMyFix(w.context, p, errorM = accuracyM, now = t)
                PlaceStore.onMyFix(w.context, p)
                WalkController.tick(w.context, t)
            }
            assertTrue("false SOS ($source)", !SafetyStore.get(w.context).sosActive)
            assertTrue("$source", "walk_end:arrived" in w.events())
            assertEquals("gym", w.dao.presence("me")?.placeId)
            w.db.close()
        }
    }

    /** One stray estimate inside the destination isn't arriving, however sure of itself it is. */
    @Test
    fun w6_oneStrayEstimateAtAPlaceIsntArriving() = runBlocking {
        val w = World()
        w.dao.savePlace(PlaceEntity("gym", "Gym", 51.5, -0.1, 60, 1))
        WalkController.start(w.context, "gym")
        suspend fun fix(t: Long, lat: Double) = LocationPointEntity(owner = "me", time = t, latitude = lat, longitude = -0.1, accuracyM = 20f, speedMps = null, batteryPercent = 50, source = "passive:network").let {
            WalkController.onMyFix(w.context, it, now = t)
            PlaceStore.onMyFix(w.context, it)
        }
        for (i in 0..9) fix(i * 40_000L, if (i % 2 == 0) 51.504 else 51.5)
        assertTrue(SafetyStore.get(w.context).walkActive)
    }

    /** Inside the gym her phone says she's across the road. Told once, it knows the next time. */
    @Test
    fun w8_iveArrivedIsLearned() = runBlocking {
        val w = World()
        w.dao.savePlace(PlaceEntity("gym", "Gym", 51.5, -0.1, 60, 1))
        w.dao.savePlace(PlaceEntity("centre", "Centre", 51.5 + 260 / 111_320.0, -0.1, 80, 1))
        suspend fun fix(t: Long, north: Double) = LocationPointEntity(owner = "me", time = t, latitude = 51.5 + north / 111_320, longitude = -0.1, accuracyM = 30f, speedMps = null, batteryPercent = 50, source = "passive:network").let {
            w.dao.addPoint(it)
            WalkController.onMyFix(w.context, it, now = t)
            PlaceStore.onMyFix(w.context, it)
            WalkController.tick(w.context, t)
        }
        WalkController.start(w.context, "gym")
        val first = SafetyStore.get(w.context).walkStartedAt
        for (i in 0..3) fix(first + i * 1_000L, 140.0)
        WalkController.iveArrived(w.context)
        assertEquals("gym", w.dao.presence("me")?.placeId)
        // Still shown across the road: that's not leaving.
        for (i in 1..20) PlaceStore.onMyFix(w.context, LocationPointEntity(owner = "me", time = first + i * 60_000L, latitude = 51.5 + 145 / 111_320.0, longitude = -0.1, accuracyM = 30f, speedMps = null, batteryPercent = 50, source = "passive:network"))
        assertEquals("gym", w.dao.presence("me")?.placeId)

        // Next time, walking past that spot isn't arriving, but staying there is, without any SOS.
        WalkController.start(w.context, "gym")
        val from = SafetyStore.get(w.context).walkStartedAt
        for (i in 0..8) fix(from + i * 20_000L, 260.0 - i * 25)
        assertTrue("arrived by walking past", SafetyStore.get(w.context).walkActive || w.events().count { it == "walk_end:arrived" } == 2)
        w.db.close()

        val x = World()
        x.dao.savePlace(PlaceEntity("gym", "Gym", 51.5, -0.1, 60, 1))
        x.dao.addPoint(LocationPointEntity(owner = "me", time = System.currentTimeMillis(), latitude = 51.5 + 140 / 111_320.0, longitude = -0.1, accuracyM = 30f, speedMps = null, batteryPercent = 50))
        Arrivals.learn(x.context, "gym", System.currentTimeMillis())
        for (north in listOf(140.0, 400.0)) {
            WalkController.start(x.context, "gym")
            val s = SafetyStore.get(x.context).walkStartedAt
            for (i in 0..24) {
                val t = s + i * 20_000L
                WalkController.onMyFix(x.context, LocationPointEntity(owner = "me", time = t, latitude = 51.5 + north / 111_320, longitude = -0.1, accuracyM = 30f, speedMps = null, batteryPercent = 50, source = "passive:network"), now = t)
                WalkController.tick(x.context, t)
            }
            // Stopped anywhere else, it's still an SOS.
            assertEquals(north > 200, SafetyStore.get(x.context).sosActive)
        }
    }

    /** Lying far away isn't learned, nor is a place it already gets right. */
    @Test
    fun w9_onlyNearMissesAreLearned() = runBlocking {
        val w = World()
        w.dao.savePlace(PlaceEntity("gym", "Gym", 51.5, -0.1, 60, 1))
        for (north in listOf(0.0, 900.0)) {
            w.dao.addPoint(LocationPointEntity(owner = "me", time = System.currentTimeMillis(), latitude = 51.5 + north / 111_320, longitude = -0.1, accuracyM = 30f, speedMps = null, batteryPercent = 50))
            Arrivals.learn(w.context, "gym", System.currentTimeMillis())
        }
        assertTrue(w.dao.arrivalSpots("gym").isEmpty())
    }

    /** The other phone may still show a walk that became an SOS before 0.17.1. It's told once, and hears it quietly. */
    @Test
    fun w10_aLeftoverWalkIsCleared() = runBlocking {
        val w = World()
        w.context.getSharedPreferences("walk", 0).edit().clear().commit()
        SafetyStore.update(w.context) { it.copy(walkActive = false, walkStartedAt = 1_000, partnerWalkActive = false) }
        WalkController.clearLeftover(w.context)
        WalkController.clearLeftover(w.context)
        assertEquals(1, w.events().count { it == "walk_end:ended" })
        val shown = w.notifications().size
        WalkController.onPartnerEvent(w.context, "walk_end:ended", 2_000)
        assertEquals(shown, w.notifications().size)
    }

    /** After a walk that ended in an SOS, the partner's phone is told the walk is over, once. */
    @Test
    fun w7_theWalkIsOverForThePartnerTooOnceTheSosEnds() = runBlocking {
        val w = World()
        WalkController.start(w.context, null)
        val from = SafetyStore.get(w.context).walkStartedAt
        WalkController.tick(w.context, from + 5 * 60_000)
        WalkController.tick(w.context, from + 7 * 60_000)
        assertTrue(SafetyStore.get(w.context).sosActive && "walk_end:ended" !in w.events())
        SosController.end(w.context)
        SosController.start(w.context, silent = false)
        SosController.end(w.context)
        assertEquals(1, w.events().count { it == "walk_end:ended" })
    }

    /** The phone's clock is put back an hour during a walk. */
    @Test
    fun w3_putingTheClockBackDoesntDelayTheCheckByAnHour() = runBlocking {
        val w = World()
        WalkController.start(w.context, null)
        val back = SafetyStore.get(w.context).walkStartedAt - 60 * 60_000
        WalkController.tick(w.context, back)
        WalkController.tick(w.context, back + 5 * 60_000)
        WalkController.tick(w.context, back + 7 * 60_000)
        assertTrue(SafetyStore.get(w.context).sosActive)
    }

    /** Saving fails at the very moment the unanswered check should become an SOS. */
    @Test
    fun w2_theSosIsTriedAgainIfItFailsToStart() = runBlocking {
        val w = World()
        WalkController.start(w.context, null)
        val start = SafetyStore.get(w.context).walkStartedAt
        WalkController.tick(w.context, start + 5 * 60_000)
        // The walk is marked over, then the SOS event can't be saved.
        w.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER full BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        runCatching { WalkController.tick(w.context, start + 7 * 60_000 + 1000) }
        w.db.openHelper.writableDatabase.execSQL("DROP TRIGGER full")
        repeat(5) { i -> runCatching { WalkController.tick(w.context, start + (8 + i) * 60_000L) } }
        assertTrue("The walk ended without an SOS and nothing tries again", SafetyStore.get(w.context).sosActive)
    }

    /** Pressing Start twice. */
    @Test
    fun startingTwiceTellsThePartnerOnce() = runBlocking {
        val w = World()
        WalkController.start(w.context, "home")
        WalkController.start(w.context, "home")
        assertEquals(listOf("walk_start:home"), w.events())
    }

    /** SOS pressed twice, ended twice. */
    @Test
    fun sosTwiceIsOneSos() = runBlocking {
        val w = World()
        SosController.start(w.context, silent = false)
        SosController.start(w.context, silent = false)
        SosController.end(w.context)
        SosController.end(w.context)
        assertEquals(listOf("sos_start", "sos_end"), w.events())
    }
}
