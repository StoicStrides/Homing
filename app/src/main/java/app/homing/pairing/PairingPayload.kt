package app.homing.pairing

import app.homing.crypto.Identity
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * What one phone shows in its pairing QR code. The whole payload is signed with
 * the phone's Ed25519 key, so a scanned code cannot be altered without detection.
 */
data class PairingPayload(
    val x25519Public: ByteArray,
    val ed25519Public: ByteArray,
    val displayName: String,
    val phoneNumber: String,
    val onionAddress: String,
) {
    fun encode(identity: Identity): String {
        require(identity.x25519Public.contentEquals(x25519Public)) { "Payload keys must match the signing identity" }
        require(identity.ed25519Public.contentEquals(ed25519Public)) { "Payload keys must match the signing identity" }
        val body = body()
        val signature = identity.sign(body)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(body + signature)
    }

    private fun body(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(VERSION.toInt())
        out.write(x25519Public)
        out.write(ed25519Public)
        writeField(out, displayName, MAX_NAME_BYTES)
        writeField(out, phoneNumber, MAX_PHONE_BYTES)
        writeField(out, onionAddress, MAX_ONION_BYTES)
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean = other is PairingPayload &&
        x25519Public.contentEquals(other.x25519Public) &&
        ed25519Public.contentEquals(other.ed25519Public) &&
        displayName == other.displayName &&
        phoneNumber == other.phoneNumber &&
        onionAddress == other.onionAddress

    override fun hashCode(): Int = ed25519Public.contentHashCode()

    sealed class DecodeResult {
        data class Valid(val payload: PairingPayload) : DecodeResult()
        data class Invalid(val reason: String) : DecodeResult()
    }

    companion object {
        const val PREFIX = "HOMING1:"
        private const val VERSION: Byte = 1
        const val MAX_NAME_BYTES = 32
        const val MAX_PHONE_BYTES = 20
        const val MAX_ONION_BYTES = 62

        fun forIdentity(identity: Identity, displayName: String, phoneNumber: String, onionAddress: String = "") =
            PairingPayload(identity.x25519Public, identity.ed25519Public, displayName, phoneNumber, onionAddress)

        fun decode(text: String): DecodeResult {
            if (!text.startsWith(PREFIX)) return DecodeResult.Invalid("This isn't a Homing pairing code.")
            val bytes = try {
                Base64.getUrlDecoder().decode(text.removePrefix(PREFIX))
            } catch (e: IllegalArgumentException) {
                return DecodeResult.Invalid("The code couldn't be read.")
            }
            if (bytes.size < 1 + 64 + 3 + Identity.SIGNATURE_SIZE) return DecodeResult.Invalid("The code is incomplete.")
            val body = bytes.copyOfRange(0, bytes.size - Identity.SIGNATURE_SIZE)
            val signature = bytes.copyOfRange(bytes.size - Identity.SIGNATURE_SIZE, bytes.size)
            if (body[0] != VERSION) return DecodeResult.Invalid("This code is from a different version of Homing.")

            var pos = 1
            val x = body.copyOfRange(pos, pos + 32); pos += 32
            val ed = body.copyOfRange(pos, pos + 32); pos += 32
            val fields = mutableListOf<String>()
            for (max in intArrayOf(MAX_NAME_BYTES, MAX_PHONE_BYTES, MAX_ONION_BYTES)) {
                if (pos >= body.size) return DecodeResult.Invalid("The code is incomplete.")
                val len = body[pos].toInt() and 0xff
                pos += 1
                if (len > max || pos + len > body.size) return DecodeResult.Invalid("The code is malformed.")
                fields += String(body, pos, len, StandardCharsets.UTF_8)
                pos += len
            }
            if (pos != body.size) return DecodeResult.Invalid("The code is malformed.")
            if (!Identity.verify(ed, body, signature)) return DecodeResult.Invalid("The code's signature is invalid.")
            return DecodeResult.Valid(PairingPayload(x, ed, fields[0], fields[1], fields[2]))
        }

        private fun writeField(out: ByteArrayOutputStream, value: String, max: Int) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= max) { "Field is longer than $max bytes" }
            out.write(bytes.size)
            out.write(bytes)
        }
    }
}
