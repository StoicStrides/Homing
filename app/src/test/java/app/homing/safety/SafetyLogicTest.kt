package app.homing.safety

import app.homing.safety.LostContact.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyLogicTest {
    private val min = 60_000L
    private val heard = 1_000_000_000L

    @Test
    fun alertsOnceAfterTheThreshold() {
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 29 * min, heard, 0, 30, partnerPaused = false, partnerSos = false))
        assertEquals(Decision.ALERT, LostContact.decide(heard + 30 * min, heard, 0, 30, partnerPaused = false, partnerSos = false))
        // Already alerted for this silence: nothing more.
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 90 * min, heard, heard + 30 * min, 30, partnerPaused = false, partnerSos = false))
    }

    @Test
    fun clearsWhenTheyAreHeardFromAgain() {
        val alerted = heard + 30 * min
        val heardAgain = heard + 40 * min
        assertEquals(Decision.CLEAR, LostContact.decide(heardAgain + min, heardAgain, alerted, 30, partnerPaused = false, partnerSos = false))
        // A new silence after that alerts again.
        assertEquals(Decision.ALERT, LostContact.decide(heardAgain + 31 * min, heardAgain, alerted, 30, partnerPaused = false, partnerSos = false))
    }

    @Test
    fun offPausedOrNeverHeardMeansNoAlert() {
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 600 * min, heard, 0, 0, partnerPaused = false, partnerSos = false))
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 600 * min, heard, 0, 30, partnerPaused = true, partnerSos = false))
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 600 * min, 0, 0, 30, partnerPaused = false, partnerSos = false))
    }

    @Test
    fun anSosShortensTheWaitEvenIfOff() {
        assertEquals(Decision.ALERT, LostContact.decide(heard + 5 * min, heard, 0, 0, partnerPaused = true, partnerSos = true))
        assertEquals(Decision.NOTHING, LostContact.decide(heard + 4 * min, heard, 0, 30, partnerPaused = false, partnerSos = true))
    }

    @Test
    fun lastGaspOnlyWhenNearlyFlatAndNotCharging() {
        val now = 10 * LastGasp.REPEAT_MS
        assertTrue(LastGasp.shouldSendForBattery(5, charging = false, lastSentAt = 0, now = now))
        assertFalse(LastGasp.shouldSendForBattery(6, charging = false, lastSentAt = 0, now = now))
        assertFalse(LastGasp.shouldSendForBattery(4, charging = true, lastSentAt = 0, now = now))
        assertFalse(LastGasp.shouldSendForBattery(3, charging = false, lastSentAt = now - 60_000, now = now))
        assertTrue(LastGasp.shouldSendForBattery(3, charging = false, lastSentAt = now - LastGasp.REPEAT_MS, now = now))
    }
}
