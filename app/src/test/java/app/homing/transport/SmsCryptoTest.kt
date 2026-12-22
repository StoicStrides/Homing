package app.homing.transport

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class SmsCryptoTest {
    private fun keyPair(): Pair<ByteArray, ByteArray> {
        val key = X25519PrivateKeyParameters(SecureRandom())
        return key.encoded to key.generatePublicKey().encoded
    }

    private val alice = keyPair()
    private val bob = keyPair()
    private val aliceChains = SmsCrypto.initialChains(alice.first, alice.second, bob.second)
    private val bobChains = SmsCrypto.initialChains(bob.first, bob.second, alice.second)

    private val sample = SmsPayload(
        SmsPayload.Kind.SOS, time = 1_797_800_000_000, latitude = 51.5072178, longitude = -0.1275862,
        accuracyM = 12, batteryPercent = 41, ref = 1_797_799_000_000,
    )

    @Test
    fun bothPhonesDeriveMatchingChains() {
        assertArrayEquals(aliceChains.first.key, bobChains.second.key)
        assertArrayEquals(bobChains.first.key, aliceChains.second.key)
        assertTrue(!aliceChains.first.key.contentEquals(aliceChains.second.key))
    }

    @Test
    fun roundTripsAMessage() {
        val (packet, _) = SmsCrypto.seal(aliceChains.first, sample)
        assertEquals(SmsCrypto.PACKET_SIZE, packet.size)
        val (message, next) = SmsCrypto.open(bobChains.second, packet)!!
        assertEquals(sample.kind, message.kind)
        assertEquals(sample.time, message.time)
        assertEquals(sample.latitude!!, message.latitude!!, 1e-7)
        assertEquals(sample.longitude!!, message.longitude!!, 1e-7)
        assertEquals(12, message.accuracyM)
        assertEquals(41, message.batteryPercent)
        assertEquals(sample.ref, message.ref)
        assertEquals(1L, next.counter)
    }

    @Test
    fun fitsInOneTextMessage() {
        val text = SmsCrypto.toText(SmsCrypto.seal(aliceChains.first, sample).first)
        assertTrue(text.length <= 160)
        assertArrayEquals(SmsCrypto.seal(aliceChains.first, sample).first, SmsCrypto.fromText(text))
        assertNull(SmsCrypto.fromText("Hello there"))
    }

    @Test
    fun messageWithoutPositionKeepsNoPosition() {
        val ack = SmsPayload(SmsPayload.Kind.ACK, time = 1_797_800_000_000, ref = 1_797_799_000_000)
        val (message, _) = SmsCrypto.open(bobChains.second, SmsCrypto.seal(aliceChains.first, ack).first)!!
        assertNull(message.latitude)
        assertEquals(-1, message.batteryPercent)
        assertEquals(SmsPayload.Kind.ACK, message.kind)
    }

    @Test
    fun replayedAndOldMessagesAreRejected() {
        val (first, afterFirst) = SmsCrypto.seal(aliceChains.first, sample)
        val (second, _) = SmsCrypto.seal(afterFirst, sample)
        val (_, bobAfterFirst) = SmsCrypto.open(bobChains.second, first)!!
        assertNull("replay", SmsCrypto.open(bobAfterFirst, first))
        val (_, bobAfterSecond) = SmsCrypto.open(bobAfterFirst, second)!!
        assertNull("older than the newest", SmsCrypto.open(bobAfterSecond, first))
    }

    @Test
    fun skipsLostMessages() {
        var chain = aliceChains.first
        var last = ByteArray(0)
        repeat(5) { val (p, c) = SmsCrypto.seal(chain, sample); last = p; chain = c }
        val (_, bobNext) = SmsCrypto.open(bobChains.second, last)!!
        assertEquals(5L, bobNext.counter)
    }

    @Test
    fun tamperedOrWrongKeyIsRejected() {
        val (packet, _) = SmsCrypto.seal(aliceChains.first, sample)
        val tampered = packet.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull(SmsCrypto.open(bobChains.second, tampered))
        // A stranger who knows Bob's public key can't send to him.
        val eve = keyPair()
        val eveChains = SmsCrypto.initialChains(eve.first, eve.second, bob.second)
        assertNull(SmsCrypto.open(bobChains.second, SmsCrypto.seal(eveChains.first, sample).first))
        // Bob's own sending chain can't open his own message as if it came from Alice (no reflection).
        assertNull(SmsCrypto.open(bobChains.second, SmsCrypto.seal(bobChains.first, sample).first))
        assertNotNull(SmsCrypto.open(bobChains.second, packet))
    }
}
