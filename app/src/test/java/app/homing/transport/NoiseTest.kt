package app.homing.transport

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NoiseTest {
    private fun key(b: Int) = ByteArray(32) { b.toByte() }
    private fun pub(priv: ByteArray) = X25519PrivateKeyParameters(priv, 0).generatePublicKey().encoded
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /**
     * Reference vector produced by the independent `noiseprotocol` Python library (0.3.1) with
     * fixed keys: initiator static 0x01.., responder static 0x02.., ephemerals 0x03.. and 0x04..,
     * prologue "homing-test".
     */
    @Test
    fun matchesTheReferenceImplementation() {
        val prologue = "homing-test".toByteArray()
        val ini = NoiseKK.initiator(key(1), pub(key(2)), prologue, ephemeralPrivate = key(3))
        val res = NoiseKK.responder(key(2), pub(key(1)), prologue, ephemeralPrivate = key(4))

        val m1 = ini.writeMessage("hello from initiator".toByteArray())
        assertArrayEquals(
            hex("5dfedd3b6bd47f6fa28ee15d969d5bb0ea53774d488bdaf9df1c6e0124b3ef22c240cc8a2dfdb7e877c5165a76293f108597ad14c69d5ff086efc6aa9ee388dddd7c9187"),
            m1,
        )
        assertEquals("hello from initiator", String(res.readMessage(m1)))

        val m2 = res.writeMessage("hello from responder".toByteArray())
        assertArrayEquals(
            hex("ac01b2209e86354fb853237b5de0f4fab13c7fcbf433a61c019369617fecf10bc2ac4a145d50ba90adcf7c725f0060e856d360eacaa09583b79f34c8822ce6589db66c55"),
            m2,
        )
        assertEquals("hello from responder", String(ini.readMessage(m2)))

        val a = ini.split()
        val b = res.split()
        assertArrayEquals(hex("83842896fca4eec39fc16d0b9a6539ae4faef1442df0ef285f4c2a66a3dce61e"), a.handshakeHash)
        assertArrayEquals(a.handshakeHash, b.handshakeHash)

        val t1 = a.send.encrypt(ByteArray(0), "location 1".toByteArray())
        assertArrayEquals(hex("88570818f753d8802b4b6e5cc4c3f5e5eb060160500e5c8b6da0"), t1)
        assertEquals("location 1", String(b.receive.decrypt(ByteArray(0), t1)))
        val t2 = b.send.encrypt(ByteArray(0), "ack 1".toByteArray())
        assertArrayEquals(hex("7f4235a57d55e3bd794ab8e6a2d01fe7ad2f67cd60"), t2)
        assertEquals("ack 1", String(a.receive.decrypt(ByteArray(0), t2)))
    }

    @Test
    fun aStrangerCannotConnect() {
        val alice = key(1)
        val bob = key(2)
        val mallory = key(9)
        // Mallory pretends to be Alice, but doesn't have Alice's private key.
        val fake = NoiseKK.initiator(mallory, pub(bob))
        val bobSide = NoiseKK.responder(bob, pub(alice))
        val m1 = fake.writeMessage("hi".toByteArray())
        try {
            bobSide.readMessage(m1)
            fail("Bob accepted a handshake from a stranger")
        } catch (e: NoiseException) {
            // expected
        }
    }

    @Test
    fun tamperedMessagesAreRejected() {
        val ini = NoiseKK.initiator(key(1), pub(key(2)))
        val res = NoiseKK.responder(key(2), pub(key(1)))
        res.readMessage(ini.writeMessage(ByteArray(0)))
        ini.readMessage(res.writeMessage(ByteArray(0)))
        val a = ini.split()
        val b = res.split()
        val ct = a.send.encrypt(ByteArray(0), "51.5,-0.12".toByteArray())
        ct[3] = (ct[3].toInt() xor 1).toByte()
        try {
            b.receive.decrypt(ByteArray(0), ct)
            fail("A tampered message decrypted")
        } catch (e: NoiseException) {
            // expected
        }
    }

    @Test
    fun replayedMessagesAreRejected() {
        val ini = NoiseKK.initiator(key(1), pub(key(2)))
        val res = NoiseKK.responder(key(2), pub(key(1)))
        res.readMessage(ini.writeMessage(ByteArray(0)))
        ini.readMessage(res.writeMessage(ByteArray(0)))
        val a = ini.split()
        val b = res.split()
        val first = a.send.encrypt(ByteArray(0), "one".toByteArray())
        assertEquals("one", String(b.receive.decrypt(ByteArray(0), first)))
        try {
            b.receive.decrypt(ByteArray(0), first)
            fail("A replayed message decrypted")
        } catch (e: NoiseException) {
            // expected: the receiver's nonce has moved on
        }
    }

    @Test
    fun everySessionHasFreshKeys() {
        fun session(): ByteArray {
            val ini = NoiseKK.initiator(key(1), pub(key(2)))
            val res = NoiseKK.responder(key(2), pub(key(1)))
            res.readMessage(ini.writeMessage(ByteArray(0)))
            ini.readMessage(res.writeMessage(ByteArray(0)))
            return ini.split().handshakeHash
        }
        assertTrue(!session().contentEquals(session()))
    }
}
