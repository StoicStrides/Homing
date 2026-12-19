package app.homing.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityAndSafetyNumberTest {
    private val alice = Identity.generate()
    private val bob = Identity.generate()

    @Test
    fun signatureVerifiesAndRejectsTampering() {
        val msg = "hello".toByteArray()
        val sig = alice.sign(msg)
        assertTrue(Identity.verify(alice.ed25519Public, msg, sig))
        assertFalse(Identity.verify(alice.ed25519Public, "hellp".toByteArray(), sig))
        assertFalse(Identity.verify(bob.ed25519Public, msg, sig))
    }

    @Test
    fun identityRoundTripsFromPrivateKeys() {
        val copy = Identity(alice.x25519Private, alice.ed25519Private)
        assertTrue(copy.x25519Public.contentEquals(alice.x25519Public))
        assertTrue(copy.ed25519Public.contentEquals(alice.ed25519Public))
    }

    @Test
    fun safetyNumberIsTheSameOnBothPhones() {
        val onAlice = SafetyNumber.compute(alice.x25519Public, alice.ed25519Public, bob.x25519Public, bob.ed25519Public)
        val onBob = SafetyNumber.compute(bob.x25519Public, bob.ed25519Public, alice.x25519Public, alice.ed25519Public)
        assertEquals(onAlice, onBob)
        assertEquals(30, onAlice.length)
        assertTrue(onAlice.all { it.isDigit() })
    }

    @Test
    fun safetyNumberChangesWhenAKeyIsSwapped() {
        val mallory = Identity.generate()
        val real = SafetyNumber.compute(alice.x25519Public, alice.ed25519Public, bob.x25519Public, bob.ed25519Public)
        val swapped = SafetyNumber.compute(alice.x25519Public, alice.ed25519Public, mallory.x25519Public, mallory.ed25519Public)
        assertNotEquals(real, swapped)
    }

    @Test
    fun formatGroupsIntoFives() {
        assertEquals("12345 67890", SafetyNumber.format("1234567890"))
    }
}
