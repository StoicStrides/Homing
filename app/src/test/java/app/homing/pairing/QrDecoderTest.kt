package app.homing.pairing

import app.homing.crypto.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrDecoderTest {
    /** Renders the pairing QR code the way the pairing screen does, as a greyscale frame with a quiet border. */
    private fun frame(text: String, size: Int, border: Int = 60): Triple<ByteArray, Int, Int> {
        val matrix = PairingQr.render(text, size)
        val w = size + border * 2
        val data = ByteArray(w * w) { 0xFF.toByte() }
        for (y in 0 until size) for (x in 0 until size) {
            if (matrix[x, y]) data[(y + border) * w + (x + border)] = 0x07
        }
        return Triple(data, w, w)
    }

    /**
     * A live camera sees the code at a slightly different size in each frame, and the scanner reads
     * every frame until one decodes. This mirrors that with a few frame sizes.
     */
    private fun scanLikeCamera(text: String): String? {
        val decoder = QrDecoder()
        for (size in intArrayOf(720, 640, 560)) {
            val (data, w, h) = frame(text, size)
            decoder.decode(data, w, h)?.let { return it }
        }
        return null
    }

    @Test
    fun readsARealPairingCode() {
        val identity = Identity.generate()
        val code = PairingPayload.forIdentity(identity, "Jess", "+447700900123").encode(identity)
        val text = scanLikeCamera(code)
        assertEquals(code, text)
        assertTrue(PairingPayload.decode(text!!) is PairingPayload.DecodeResult.Valid)
    }

    @Test
    fun readsTheLongestPossibleCode() {
        repeat(10) {
            val identity = Identity.generate()
            val code = PairingPayload.forIdentity(
                identity, "x".repeat(PairingPayload.MAX_NAME_BYTES), "+".padEnd(PairingPayload.MAX_PHONE_BYTES, '9'),
                "a".repeat(PairingPayload.MAX_ONION_BYTES),
            ).encode(identity)
            assertEquals(code, scanLikeCamera(code))
        }
    }

    @Test
    fun readsCodesForManyDifferentPhones() {
        repeat(60) { i ->
            val identity = Identity.generate()
            val code = PairingPayload.forIdentity(identity, "Partner $i", "+4477009${i.toString().padStart(5, '0')}").encode(identity)
            assertEquals("code $i", code, scanLikeCamera(code))
        }
    }

    @Test
    fun returnsNullForABlankFrame() {
        assertNull(QrDecoder().decode(ByteArray(400 * 400) { 0x40 }, 400, 400))
    }
}
