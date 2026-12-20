package app.homing.pairing

import app.homing.crypto.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PairingPayloadTest {
    private val identity = Identity.generate()
    private val payload = PairingPayload.forIdentity(identity, "Jess", "+447700900123")

    @Test
    fun roundTrips() {
        val result = PairingPayload.decode(payload.encode(identity))
        assertEquals(PairingPayload.DecodeResult.Valid(payload), result)
    }

    @Test
    fun handlesUnicodeNames() {
        val p = PairingPayload.forIdentity(identity, "Zoë 💗", "+447700900123")
        assertEquals(PairingPayload.DecodeResult.Valid(p), PairingPayload.decode(p.encode(identity)))
    }

    @Test
    fun rejectsOtherQrCodes() {
        assertTrue(PairingPayload.decode("https://example.com") is PairingPayload.DecodeResult.Invalid)
        assertTrue(PairingPayload.decode("HOMING1:!!!") is PairingPayload.DecodeResult.Invalid)
        assertTrue(PairingPayload.decode("HOMING1:AAAA") is PairingPayload.DecodeResult.Invalid)
    }

    @Test
    fun rejectsTamperedPhoneNumber() {
        val encoded = payload.encode(identity)
        val bytes = Base64.getUrlDecoder().decode(encoded.removePrefix(PairingPayload.PREFIX))
        val phoneStart = 1 + 64 + 1 + "Jess".length + 1
        bytes[phoneStart + 5] = '9'.code.toByte()
        val tampered = PairingPayload.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val result = PairingPayload.decode(tampered)
        assertTrue(result is PairingPayload.DecodeResult.Invalid)
    }

    @Test
    fun rejectsKeySwap() {
        val attacker = Identity.generate()
        val encoded = payload.encode(identity)
        val bytes = Base64.getUrlDecoder().decode(encoded.removePrefix(PairingPayload.PREFIX))
        attacker.x25519Public.copyInto(bytes, 1)
        val swapped = PairingPayload.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertTrue(PairingPayload.decode(swapped) is PairingPayload.DecodeResult.Invalid)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOverlongName() {
        PairingPayload.forIdentity(identity, "x".repeat(PairingPayload.MAX_NAME_BYTES + 1), "").encode(identity)
    }
}
