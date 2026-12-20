package app.homing.transport

import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The key for this phone's Tor onion service. It's separate from the pairing keys, so the
 * onion service can never be used to sign or decrypt anything else. The partner learns the
 * resulting .onion address from the pairing QR code.
 */
class OnionKeys(val seed: ByteArray) {
    init {
        require(seed.size == 32)
    }

    val publicKey: ByteArray = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    /** e.g. "abcd…xyz.onion" (56 characters plus ".onion"). */
    val address: String = addressFor(publicKey)

    /** The key in the form Tor's ADD_ONION command expects: the expanded Ed25519 secret key. */
    fun torKeyBlob(): String {
        val h = MessageDigest.getInstance("SHA-512").digest(seed)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = (h[31].toInt() and 127 or 64).toByte()
        return "ED25519-V3:" + Base64.getEncoder().encodeToString(h)
    }

    companion object {
        private const val VERSION: Byte = 3
        private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"

        fun generate(random: SecureRandom = SecureRandom()) = OnionKeys(ByteArray(32).also(random::nextBytes))

        fun addressFor(publicKey: ByteArray): String {
            val bytes = publicKey + checksum(publicKey) + byteArrayOf(VERSION)
            return base32(bytes) + ".onion"
        }

        /** Checks an address's length, version and checksum. Returns its public key, or null if invalid. */
        fun parse(address: String): ByteArray? {
            val name = address.lowercase().removeSuffix(".onion")
            if (name.length != 56) return null
            val bytes = unbase32(name) ?: return null
            if (bytes.size != 35 || bytes[34] != VERSION) return null
            val key = bytes.copyOfRange(0, 32)
            return if (checksum(key).contentEquals(bytes.copyOfRange(32, 34))) key else null
        }

        private fun checksum(publicKey: ByteArray): ByteArray {
            val d = SHA3Digest(256)
            val input = ".onion checksum".toByteArray(Charsets.US_ASCII) + publicKey + byteArrayOf(VERSION)
            d.update(input, 0, input.size)
            val out = ByteArray(32)
            d.doFinal(out, 0)
            return out.copyOf(2)
        }

        private fun base32(data: ByteArray): String = buildString {
            var buffer = 0
            var bits = 0
            for (b in data) {
                buffer = (buffer shl 8) or (b.toInt() and 0xff)
                bits += 8
                while (bits >= 5) {
                    append(BASE32[(buffer shr (bits - 5)) and 31])
                    bits -= 5
                }
            }
            if (bits > 0) append(BASE32[(buffer shl (5 - bits)) and 31])
        }

        private fun unbase32(text: String): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            var buffer = 0
            var bits = 0
            for (c in text) {
                val v = BASE32.indexOf(c)
                if (v < 0) return null
                buffer = (buffer shl 5) or v
                bits += 5
                if (bits >= 8) {
                    out.write((buffer shr (bits - 8)) and 0xff)
                    bits -= 8
                }
            }
            return out.toByteArray()
        }
    }
}
