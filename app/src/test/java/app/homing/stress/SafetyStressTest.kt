package app.homing.stress

import app.homing.data.EventEntity
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.data.LocationPointEntity
import app.homing.data.PartnerEntity
import app.homing.data.PlaceEntity
import app.homing.data.SafetyStore
import app.homing.crypto.Identity
import app.homing.pairing.PairingPayload
import app.homing.places.Circle
import app.homing.places.PlaceStore
import app.homing.safety.LostContact
import app.homing.safety.LostPhone
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosController
import app.homing.transport.DbPeerStore
import app.homing.transport.SmsLink
import app.homing.transport.SmsPayload
import app.homing.transport.WireMessage
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Each test states what must be true. A failure is a confirmed bug; names start with the id used in the report.
 */
@RunWith(RobolectricTestRunner::class)
class SafetyStressTest {
    private fun payload(p: Identity, name: String = "Liv") =
        PairingPayload.forIdentity(p, name, if (name == "Liv") "+447700900002" else "+447700900077", app.homing.transport.OnionKeys.generate().address)

    private suspend fun World.events() = dao.pendingOutbox(1000).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.Event>().map { it.kind }

    // --- SOS ---

    /** Liv's SOS starts and ends with no internet; the start text is lost, the end text arrives, then the internet returns. */
    @Test
    fun a6_sosIsOverOnceTheEndHasArrivedWhateverTheOrder() = runBlocking {
        val w = World()
        PartnerAlerts.onText(w.context, SmsPayload(SmsPayload.Kind.SOS_END, time = 600_000, ref = 100_000))
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 100_000)
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_END, 600_000)
        assertFalse("Partner's SOS still shows as active after it ended", SafetyStore.get(w.context).partnerSosActive)
    }

    /** After a duress SOS ends, a text update from it that the network delayed arrives. */
    @Test
    fun a6b_aDelayedSosTextDoesntRestartAnEndedDuressSos() = runBlocking {
        val w = World()
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_DURESS, 100_000)
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_END, 600_000)
        PartnerAlerts.onText(w.context, SmsPayload(SmsPayload.Kind.SOS, time = 590_000, ref = 100_000))
        assertFalse("A delayed text restarted an SOS that had ended", SafetyStore.get(w.context).partnerSosActive)
    }

    /** Phone storage is full, so nothing can be written, when the SOS is held. */
    @Test
    fun a8_anSosStillGoesByTextWhenStorageIsFull() = runBlocking {
        val w = World()
        val texts = Texts(w)
        // Every write fails, as it does with no space left; reading still works.
        w.db.openHelper.writableDatabase.query("PRAGMA query_only = 1").use { it.moveToFirst() }
        assertTrue("Storage wasn't full", runCatching { w.dao.addEvent(EventEntity(type = "x", createdAt = 1)) }.isFailure)
        val result = runCatching { SosController.start(w.context, silent = false) }
        assertTrue("SOS failed: ${result.exceptionOrNull()?.message}; texts sent: ${texts.sent()}", result.isSuccess && texts.sent() > 0)
    }

    /** The partner turned Homing's notifications off, then an SOS arrives. The sender is told it was received. */
    @Test
    fun a7_theSenderIsntToldAllIsWellWhenTheAlarmCantBeShown() = runBlocking {
        val w = World()
        org.robolectric.Shadows.shadowOf(w.context.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        DbPeerStore(w.context, w.dao).onEvent(WireMessage.Event(1, 100_000, PartnerAlerts.KIND_SOS_START))
        val toldSender = w.events()
        assertTrue("Alarm can't be shown and nothing tells the sender: $toldSender", toldSender.isNotEmpty())
    }

    // --- Lost or replaced phone ---

    /** Liv's phone is stolen: mark lost and erase, then follow the app's advice to unpair and pair her new phone. */
    @Test
    fun a4_theEraseRequestSurvivesPairingANewPhone() = runBlocking {
        val w = World()
        LostPhone.markLost(w.context, erase = true)
        assertEquals(1, w.events().count { LostPhone.isEraseRequest(it) })
        val repo = HomingRepository(w.dao)
        repo.unpair()
        val new = Identity.generate()
        repo.confirmPairing(payload(new), "1")
        val waiting = w.dao.erasesWaiting()
        assertEquals("The erase request was thrown away before it was delivered", 1, waiting.size)
        assertTrue("The new phone would be sent it", w.events().none { LostPhone.isEraseRequest(it) })
        // What the lost phone gets, and what's shown at each step.
        val store = app.homing.transport.EraseStore(w.context, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO), waiting.single()) { w.dao.eraseDelivered(it) }
        val (id, body) = store.pendingAfter(0, 50).single()
        val kind = (WireMessage.decode(body) as WireMessage.Event).kind
        assertTrue(LostPhone.isEraseRequest(kind))
        store.acknowledge(listOf(id))
        SafetyStore.get(w.context).let { assertTrue(it.wipeReachedAt > 0 && it.wipeConfirmedAt == 0L) }
        store.onEvent(WireMessage.Event(1, 1, "erasing:${SafetyStore.get(w.context).wipeRequestedAt}"))
        assertTrue(SafetyStore.get(w.context).wipeConfirmedAt > 0)
    }

    /** The lost phone turns up again before the request reached it, and is paired again. */
    @Test
    fun a4b_aFoundPhoneIsntErased() = runBlocking {
        for (unpairFirst in listOf(false, true)) {
            val w = World()
            LostPhone.markLost(w.context, erase = true)
            HomingRepository(w.dao).apply { if (unpairFirst) unpair(); confirmPairing(payload(w.partner), "0") }
            assertTrue(w.events().none { LostPhone.isEraseRequest(it) })
            assertTrue(w.dao.erasesWaiting().isEmpty())
            assertEquals(0L, SafetyStore.get(w.context).wipeRequestedAt)
            assertEquals(PartnerEntity.STATUS_ACTIVE, w.dao.partner()!!.status)
        }
    }

    /** Whatever ends up in the queue, a lost phone is only ever sent the erase request. */
    @Test
    fun nothingButTheEraseRequestGoesToALostPhone() = runBlocking {
        val w = World()
        LostPhone.markLost(w.context, erase = true)
        w.dao.addOutbox(app.homing.data.OutboxEntity(createdAt = 1, body = WireMessage.Location(0, 1, 51.5, -0.1, 5f, null, 80, "gps").encode()))
        val store = DbPeerStore(w.context, w.dao)
        assertTrue(LostPhone.isEraseRequest((WireMessage.decode(store.pendingAfter(0, 50).single().second) as WireMessage.Event).kind))
        assertTrue(store.urgentAfter(0).isEmpty())
    }

    /** The lost phone's clock is six minutes slow, so it refuses the request, but its "received" still comes back. */
    @Test
    fun a5_erasedIsOnlyShownWhenThePhoneReallyErased() = runBlocking {
        val lostPhone = World()
        // The request as Toby's phone would make it, six minutes ahead of the lost phone's clock.
        val time = System.currentTimeMillis() + 6 * 60_000
        val signature = lostPhone.partner.sign(LostPhone.signedBytes(time, lostPhone.me.ed25519Public))
        val kind = "wipe:$time:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
        val store = DbPeerStore(lostPhone.context, lostPhone.dao)
        val accepted = runCatching { store.onEvent(WireMessage.Event(1, time, kind)) }.isSuccess
        Thread.sleep(12_000)
        val erased = runCatching { lostPhone.dao.identity() }.getOrNull() == null
        assertTrue("Refused the erase but confirmed it: the owner is shown \"erased\"", erased || !accepted)
    }

    /** On the owner's phone: arriving isn't erasing. */
    @Test
    fun a5b_reachingTheLostPhoneIsntShownAsErased() = runBlocking {
        val w = World()
        LostPhone.markLost(w.context, erase = true)
        val store = DbPeerStore(w.context, w.dao)
        store.acknowledge(listOf(SafetyStore.get(w.context).wipeOutboxId))
        assertEquals(0L, SafetyStore.get(w.context).wipeConfirmedAt)
        store.onEvent(WireMessage.Event(9, 1, "erasing:${SafetyStore.get(w.context).wipeRequestedAt}"))
        assertTrue(SafetyStore.get(w.context).wipeConfirmedAt > 0)
    }

    /** Switched off in the seconds between accepting the request and erasing. */
    @Test
    fun a5c_anEraseThatWasCutOffFinishesWhenHomingStarts() {
        val w = World()
        val picture = java.io.File(w.context.filesDir, "something").also { it.writeText("x") }
        val map = java.io.File(w.context.filesDir, "maps/map.pmtiles").also { it.parentFile!!.mkdirs(); it.writeText("x") }
        LostPhone.finishErase(w.context)
        assertTrue(picture.exists())
        LostPhone.markErasing(w.context)
        LostPhone.finishErase(w.context)
        assertFalse(picture.exists())
        assertTrue(map.exists())
    }

    /** Liv paused sharing on her old phone, then got a new one and paired it. */
    @Test
    fun a10_aNewPhoneDoesntInheritTheOldOnesPause() = runBlocking {
        val w = World()
        PartnerAlerts.onEvent(w.context, "paused", 100_000)
        HomingRepository(w.dao).confirmPairing(payload(Identity.generate()), "1")
        PartnerAlerts.heard(w.context, at = 1_000_000)
        LostContact.check(w.context, thisPhoneOffline = false, now = 1_000_000 + 60 * 60_000L)
        assertTrue("No lost-contact alert: the new phone still counts as paused", w.notifications().any { "No contact" in it })
    }

    /** The old phone was lost during an SOS or a walk; the new phone is paired. */
    @Test
    fun a10b_aNewPhoneDoesntInheritAnSosOrWalk() = runBlocking {
        val w = World()
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 100_000)
        PartnerAlerts.onEvent(w.context, "walk_start:", 100_000)
        HomingRepository(w.dao).apply { unpair(); confirmPairing(payload(Identity.generate()), "1") }
        val s = SafetyStore.get(w.context)
        assertFalse("SOS=${s.partnerSosActive} walk=${s.partnerWalkActive} carried over to the new phone", s.partnerSosActive || s.partnerWalkActive)
    }

    /** Pairing someone else must not show the last person's whereabouts as theirs. */
    @Test
    fun a10c_aDifferentPersonDoesntGetTheLastPersonsHistory() = runBlocking {
        val w = World()
        DbPeerStore(w.context, w.dao).onLocation(WireMessage.Location(1, 100_000, 51.5, -0.1, 5f, null, 80, "gps"))
        HomingRepository(w.dao).apply { unpair(); confirmPairing(payload(Identity.generate(), "Someone else"), "1") }
        assertEquals("The new partner is shown at the old partner's last position", null, w.dao.latestPoint(LocationPointEntity.OWNER_PARTNER))
    }

    /** Liv's new phone should end up with the places you share. */
    @Test
    fun a11_aNewPhoneIsSentTheSharedPlaces() = runBlocking {
        val w = World()
        PlaceStore.save(w.context, null, "Home", listOf(Circle(51.5, -0.1, 100)), true, false)
        HomingRepository(w.dao).confirmPairing(payload(Identity.generate()), "1")
        val places = w.dao.pendingOutbox(100).map { WireMessage.decode(it.body) }.filterIsInstance<WireMessage.Place>()
        assertEquals("Shared places are never sent to a newly paired phone", 1, places.size)
    }

    // --- Emergency texts ---

    /** Toby unpairs by mistake and pairs again with the same phone; both scan again. */
    @Test
    fun a9_emergencyTextsStillWorkAfterPairingAgain() = runBlocking {
        val toby = World()
        val texts = Texts(toby)
        val liv = OtherPhone(toby)
        repeat(3) { SosController.sendTestText(toby.context); assertNotNull("Text ${it + 1} before", liv.opens(texts.last())) }
        HomingRepository(toby.dao).apply { unpair(); confirmPairing(payload(toby.partner), "0") }
        toby.dao.savePartner(toby.partnerRow(toby.partner))
        liv.scansAgain(toby)
        SosController.start(toby.context, silent = false)
        assertNotNull("Liv's phone refuses every text from now on, as if it were a repeat", liv.opens(texts.last()))
    }

    /** One phone has lost count of its texts (as after unpairing with an older version). The internet link puts it right. */
    @Test
    fun a9b_lostCountOfTextsIsPutRightOverTheInternet() = runBlocking {
        val toby = World()
        val texts = Texts(toby)
        val liv = OtherPhone(toby)
        repeat(5) { SosController.sendTestText(toby.context); assertNotNull(liv.opens(texts.last())) }
        toby.db.openHelper.writableDatabase.execSQL("DELETE FROM sms_keys")
        SosController.sendTestText(toby.context)
        assertEquals("The count wasn't lost, so this proves nothing", null, liv.opens(texts.last()))
        DbPeerStore(toby.context, toby.dao).onEvent(WireMessage.Event(1, 1, liv.catchUp()))
        SosController.start(toby.context, silent = false)
        assertNotNull(liv.opens(texts.last()))
    }

    // --- After the fixes: the same things from the other side ---

    /** Nothing can be saved for a while, and several texts go out. Each must have its own key, or the partner's phone refuses it. */
    @Test
    fun a8c_severalTextsWithStorageFullAllArrive() = runBlocking {
        val toby = World()
        val texts = Texts(toby)
        val liv = OtherPhone(toby)
        SosController.sendTestText(toby.context)
        assertNotNull(liv.opens(texts.last()))
        val db = toby.db.openHelper.writableDatabase
        db.execSQL("CREATE TRIGGER full BEFORE INSERT ON sms_keys BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        SosController.start(toby.context, silent = false)
        assertNotNull("The first text", liv.opens(texts.last()))
        repeat(2) { SosController.textUpdate(toby.context); assertNotNull("Update ${it + 1}", liv.opens(texts.last())) }
        db.execSQL("DROP TRIGGER full")
        SosController.end(toby.context)
        assertNotNull("The end", liv.opens(texts.last()))
    }

    /** The SOS couldn't be queued for the internet when it began (storage full, or not paired yet). */
    @Test
    fun a8b_theInternetMessageIsQueuedLaterIfItCouldntBeAtFirst() = runBlocking {
        val w = World()
        w.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER full BEFORE INSERT ON outbox BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        SosController.start(w.context, silent = false)
        assertTrue(SafetyStore.get(w.context).sosActive && w.events().isEmpty())
        w.db.openHelper.writableDatabase.execSQL("DROP TRIGGER full")
        SosController.requeue(w.context)
        SosController.requeue(w.context)
        assertEquals(listOf(PartnerAlerts.KIND_SOS_START), w.events())
    }

    /** A new SOS straight after one that ended must never be taken for the old one. */
    @Test
    fun a6c_aNewSosAfterOneThatEndedStillSounds() = runBlocking {
        val w = World()
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 100_000)
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_END, 600_000)
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 600_000)
        assertTrue(SafetyStore.get(w.context).partnerSosActive)
        // The first one's end arrives again, late, by text.
        PartnerAlerts.onText(w.context, SmsPayload(SmsPayload.Kind.SOS_END, time = 599_000, ref = 100_000))
        assertTrue("A late text about the last SOS ended this one", SafetyStore.get(w.context).partnerSosActive)
    }

    /** Whichever order the two replies come in, the sender sees that no alarm showed. */
    @Test
    fun a7b_theSenderSeesTheAlarmCouldntShow() = runBlocking {
        for (mutedFirst in listOf(true, false)) {
            val w = World()
            SosController.start(w.context, silent = false)
            val s = SafetyStore.get(w.context)
            val replies = listOf<suspend () -> Unit>(
                { PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_MUTED, s.sosStartedAt) },
                { PartnerAlerts.onAcknowledged(w.context, listOf(s.sosOutboxId)) },
            )
            (if (mutedFirst) replies else replies.reversed()).forEach { it() }
            assertEquals(PartnerAlerts.VIA_MUTED, SafetyStore.get(w.context).sosDeliveredVia)
        }
    }

    /** Killed between saving the event and sounding the alarm: it must sound when the message is sent again. */
    @Test
    fun a1c_anSosInterruptedHalfWayStillSounds() = runBlocking {
        val w = World()
        w.db.openHelper.writableDatabase.execSQL("CREATE TRIGGER stop BEFORE INSERT ON safety_state BEGIN SELECT RAISE(ABORT, 'stopped'); END")
        assertTrue(runCatching { PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 100_000) }.isFailure)
        w.db.openHelper.writableDatabase.execSQL("DROP TRIGGER stop")
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 100_000)
        assertTrue(SafetyStore.get(w.context).partnerSosActive)
        assertTrue(w.notifications().any { "SOS" in it })
    }

    /** Whoever has the lost phone tries to get at this one. */
    @Test
    fun l2_aLostPhoneIsIgnoredAndCantEraseThisOne() = runBlocking {
        val liv = Identity.generate()
        val w = World(liv)
        val now = System.currentTimeMillis() / 1000 * 1000
        w.dao.addOutbox(app.homing.data.OutboxEntity(createdAt = 1, body = WireMessage.Location(0, 1, 51.5, -0.1, 5f, null, 80, "gps").encode()))
        LostPhone.markLost(w.context, erase = false)
        assertEquals("Old locations still go to the lost phone", 0, w.dao.outboxCount())
        val store = DbPeerStore(w.context, w.dao)
        store.onLocation(WireMessage.Location(1, now, 40.0, 0.0, 5f, null, 80, "gps"))
        store.onEvent(WireMessage.Event(2, now, PartnerAlerts.KIND_SOS_START))
        val signature = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(liv.sign("homing/wipe/1|$now|".toByteArray() + w.me.ed25519Public))
        store.onEvent(WireMessage.Event(3, now, "wipe:$now:$signature"))
        assertEquals("Its location was accepted", null, w.dao.latestPoint("partner"))
        assertFalse("Its SOS was accepted", SafetyStore.get(w.context).partnerSosActive)
        kotlinx.coroutines.delay(12_000)
        assertNotNull("The lost phone erased this one", runCatching { w.dao.identity() }.getOrNull())
    }

    /** SOS pressed in the app and on the tile at the same moment. */
    @Test
    fun twoSosPressesAtOnceAreOneSos() = runBlocking {
        var doubles = 0
        repeat(20) {
            val w = World()
            val jobs = List(2) { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async2 { SosController.start(w.context, silent = false) } }
            jobs.forEach { it.join() }
            if (w.events().size != 1) doubles++
            w.db.close()
        }
        assertEquals("Times the partner was sent two SOSs", 0, doubles)
    }

    @Test
    fun aTextFromALostPhoneIsIgnored() = runBlocking {
        val w = World()
        LostPhone.markLost(w.context, erase = false)
        PartnerAlerts.onText(w.context, SmsPayload(SmsPayload.Kind.SOS_START, time = System.currentTimeMillis() / 1000 * 1000))
        assertFalse(SafetyStore.get(w.context).partnerSosActive)
        assertTrue(w.notifications().toString(), w.notifications().isEmpty())
    }
}

private fun kotlinx.coroutines.CoroutineScope.async2(block: suspend () -> Unit) = launch(block = { block() })
