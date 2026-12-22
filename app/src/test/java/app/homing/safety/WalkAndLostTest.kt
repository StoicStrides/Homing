package app.homing.safety

import app.homing.crypto.Identity
import app.homing.safety.WalkController.Step
import app.homing.transport.SmsCrypto
import app.homing.transport.SmsPayload
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class WalkAndLostTest {
    private val min = 60_000L

    @Test
    fun walkAsksAfterFiveStillMinutesThenSendsSos() {
        val moved = 1_000_000L
        assertEquals(Step.WAIT, WalkController.decide(moved + 4 * min, moved, 0))
        assertEquals(Step.ASK, WalkController.decide(moved + 5 * min, moved, 0))
        val asked = moved + 5 * min
        assertEquals(Step.WAIT, WalkController.decide(asked + 1 * min, moved, asked))
        assertEquals(Step.SOS, WalkController.decide(asked + 2 * min, moved, asked))
    }

    @Test
    fun eraseRequestOnlyVerifiesForThePhoneItNames() {
        val me = Identity.generate()
        val lostPhone = Identity.generate()
        val otherPhone = Identity.generate()
        val time = 1_797_800_000_000
        val signature = me.sign(LostPhone.signedBytes(time, lostPhone.ed25519Public))
        assertTrue(Identity.verify(me.ed25519Public, LostPhone.signedBytes(time, lostPhone.ed25519Public), signature))
        // Can't be replayed against a different phone, at a different time, or claimed by someone else.
        assertFalse(Identity.verify(me.ed25519Public, LostPhone.signedBytes(time, otherPhone.ed25519Public), signature))
        assertFalse(Identity.verify(me.ed25519Public, LostPhone.signedBytes(time + 1000, lostPhone.ed25519Public), signature))
        assertFalse(Identity.verify(otherPhone.ed25519Public, LostPhone.signedBytes(time, lostPhone.ed25519Public), signature))
    }

    @Test
    fun eraseTextRoundTrips() {
        val a = X25519PrivateKeyParameters(SecureRandom())
        val b = X25519PrivateKeyParameters(SecureRandom())
        val (send, _) = SmsCrypto.initialChains(a.encoded, a.generatePublicKey().encoded, b.generatePublicKey().encoded)
        val (_, receive) = SmsCrypto.initialChains(b.encoded, b.generatePublicKey().encoded, a.generatePublicKey().encoded)
        val packet = SmsCrypto.seal(send, SmsPayload(SmsPayload.Kind.WIPE, time = 1_797_800_000_000)).first
        assertEquals(SmsPayload.Kind.WIPE, SmsCrypto.open(receive, packet)!!.first.kind)
    }
}
