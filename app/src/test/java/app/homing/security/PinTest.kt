package app.homing.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PinTest {
    // Small Argon2 parameters keep the tests fast; the app uses stronger defaults.
    private val hasher = PinHasher(memoryKiB = 1024, iterations = 1)
    private val verifier = PinVerifier(hasher)

    private fun record(main: String, duress: String): PinRecord {
        val s1 = hasher.newSalt()
        val s2 = hasher.newSalt()
        return PinRecord(s1, hasher.hash(main, s1), s2, hasher.hash(duress, s2))
    }

    @Test
    fun distinguishesMainDuressAndWrong() {
        val r = record("482915", "730164")
        assertEquals(PinResult.NORMAL, verifier.check("482915", r))
        assertEquals(PinResult.DURESS, verifier.check("730164", r))
        assertEquals(PinResult.WRONG, verifier.check("000001", r))
    }

    @Test
    fun saltsMakeHashesDiffer() {
        val a = hasher.hash("482915", hasher.newSalt())
        val b = hasher.hash("482915", hasher.newSalt())
        assert(!a.contentEquals(b))
    }

    @Test
    fun newPinRules() {
        assertNotNull(PinRules.validateNew("482"))
        assertNotNull(PinRules.validateNew("1234"))
        assertNotNull(PinRules.validateNew("987654"))
        assertNotNull(PinRules.validateNew("1111"))
        assertNotNull(PinRules.validateNew("12a4"))
        assertNull(PinRules.validateNew("4829"))
        assertNull(PinRules.validateNew("482915"))
        assertNotNull(PinRules.validateDuress("482915", "482915"))
        assertNull(PinRules.validateDuress("730164", "482915"))
    }

    @Test
    fun lockoutGrowsAndCaps() {
        assertEquals(0, LockoutPolicy.lockoutAfter(4))
        assertEquals(30_000, LockoutPolicy.lockoutAfter(5))
        assertEquals(60_000, LockoutPolicy.lockoutAfter(6))
        assertEquals(60 * 60_000L, LockoutPolicy.lockoutAfter(50))
    }

    @Test
    fun theWaitCountsRealTimeAndStartsAgainAfterARestart() {
        val uptime = 1_000_000L
        val until = uptime + LockoutPolicy.lockoutAfter(6)
        assertEquals(60_000, LockoutPolicy.remainingMs(6, until, uptime))
        assertEquals(20_000, LockoutPolicy.remainingMs(6, until, uptime + 40_000))
        assertEquals(0, LockoutPolicy.remainingMs(6, until, uptime + 60_000))
        // Restarted: the phone has only been on for 5 seconds.
        assertEquals(55_000, LockoutPolicy.remainingMs(6, until, 5_000))
        assertEquals(0, LockoutPolicy.remainingMs(6, until, 61_000))
        // A wait saved by an older version, as a date, is never longer than it should be.
        assertEquals(0, LockoutPolicy.remainingMs(6, 1_800_000_000_000, 3_600_000))
        assertEquals(0, LockoutPolicy.remainingMs(0, 0, 5))
    }
}
