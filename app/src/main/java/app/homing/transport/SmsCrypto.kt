package app.homing.transport

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.roundToInt

/**
 * What one emergency text message says, before encryption. Kept to 20 bytes so the sealed message
 * fits easily in a single SMS.
 */
data class SmsPayload(
    val kind: Kind,
    /** When it was sent, in milliseconds (carried to the second). */
    val time: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyM: Int = 0,
    /** 0–100, or -1 when unknown. */
    val batteryPercent: Int = -1,
    /** For SOS messages, when the SOS started; for an acknowledgement, the time of the message it confirms. Milliseconds (to the second). */
    val ref: Long = 0,
) {
    enum class Kind(val code: Int) {
        /** A location update during an SOS. */
        SOS(1),
        SOS_START(2),
        SOS_END(3),

        /** The partner unlocked or ended SOS with their duress PIN. */
        DURESS(4),

        /** Battery nearly flat, or the phone is shutting down. */
        LAST_GASP(5),

        /** Confirms a message arrived. */
        ACK(6),

        /** A test from Settings, to check texts get through. */
        TEST(7),

        /** Erase Homing on the receiving phone: the partner marked it lost or stolen. */
        WIPE(8),

        /** Confirms an SOS arrived on a phone whose notifications are off, so no alarm showed. */
        ACK_MUTED(9),
        ;

        companion object {
            fun of(code: Int) = entries.firstOrNull { it.code == code }
        }
    }

    val hasLocation get() = latitude != null && longitude != null

    fun encode(): ByteArray = ByteBuffer.allocate(PLAINTEXT_SIZE).apply {
        put(kind.code.toByte())
        putInt((time / 1000).toInt())
        putInt(latitude?.let { (it * 1e7).roundToInt() } ?: NO_POSITION)
        putInt(longitude?.let { (it * 1e7).roundToInt() } ?: NO_POSITION)
        putShort(accuracyM.coerceIn(0, 65_535).toShort())
        put((if (batteryPercent in 0..100) batteryPercent else 255).toByte())
        putInt((ref / 1000).toInt())
    }.array()

    companion object {
        const val PLAINTEXT_SIZE = 20
        private const val NO_POSITION = Int.MIN_VALUE

        fun decode(bytes: ByteArray): SmsPayload? {
            if (bytes.size != PLAINTEXT_SIZE) return null
            val b = ByteBuffer.wrap(bytes)
            val kind = Kind.of(b.get().toInt() and 0xff) ?: return null
            val time = (b.getInt().toLong() and 0xffffffffL) * 1000
            val lat = b.getInt()
            val lon = b.getInt()
            val accuracy = b.getShort().toInt() and 0xffff
            val battery = (b.get().toInt() and 0xff).let { if (it > 100) -1 else it }
            val ref = (b.getInt().toLong() and 0xffffffffL) * 1000
            val hasPosition = lat != NO_POSITION && lon != NO_POSITION
            return SmsPayload(
                kind, time,
                latitude = if (hasPosition) lat / 1e7 else null,
                longitude = if (hasPosition) lon / 1e7 else null,
                accuracyM = accuracy, batteryPercent = battery, ref = ref,
            )
        }
    }
}

/** One direction's position in the SMS key ratchet: the next message number and its chain key. */
class SmsChain(val counter: Long, val key: ByteArray)

/**
 * Encryption for emergency text messages, used when the phones can't reach each other over the internet.
 *
 * Both phones derive the same starting keys from the keys swapped in person when pairing (no network
 * involved). Each direction then has a hash ratchet: every message gets its own key, and the chain moves
 * forward one way only, so a key taken from a phone later can't decrypt earlier texts. Each text is
 * sealed with ChaCha20-Poly1305; because every key is used exactly once, a fixed nonce is safe.
 * Old or repeated message numbers are rejected, so a captured text can't be replayed.
 *
 * Wire format: version (1 byte) · message number (4 bytes) · ciphertext and tag (36 bytes) = 41 bytes.
 */
object SmsCrypto {
    const val VERSION = 1
    const val PACKET_SIZE = 1 + 4 + SmsPayload.PLAINTEXT_SIZE + 16
    const val TEXT_PREFIX = "Homing:"

    /** Texts more than this many messages ahead of the last one received are refused, to bound the work. */
    const val MAX_SKIP = 2_000L

    /** The starting chains: (this phone's sending chain, its receiving chain). */
    fun initialChains(myPrivate: ByteArray, myPublic: ByteArray, partnerPublic: ByteArray): Pair<SmsChain, SmsChain> {
        val shared = ByteArray(32)
        X25519Agreement().apply { init(X25519PrivateKeyParameters(myPrivate, 0)) }
            .calculateAgreement(X25519PublicKeyParameters(partnerPublic, 0), shared, 0)
        // Both phones put the two public keys in the same order, so they derive the same root.
        val (low, high) = if (compare(myPublic, partnerPublic) < 0) myPublic to partnerPublic else partnerPublic to myPublic
        val root = hmac("homing/sms/1".toByteArray(), shared + low + high)
        val mine = SmsChain(0, hmac(root, "chain".toByteArray() + myPublic))
        val theirs = SmsChain(0, hmac(root, "chain".toByteArray() + partnerPublic))
        return mine to theirs
    }

    /** Encrypts [message] with the next key in [chain]. Returns the packet and the chain to store for next time. */
    fun seal(chain: SmsChain, message: SmsPayload): Pair<ByteArray, SmsChain> {
        require(chain.counter < 0xffffffffL) { "SMS counter exhausted" }
        val header = header(chain.counter)
        val body = aead(true, messageKey(chain.key), header, message.encode())
        return (header + body) to SmsChain(chain.counter + 1, nextChainKey(chain.key))
    }

    /**
     * Decrypts [packet] using the receiving [chain]. Returns the message and the chain to store, or null
     * if the packet is damaged, forged, old or repeated. Nothing changes unless it decrypts correctly.
     */
    fun open(chain: SmsChain, packet: ByteArray): Pair<SmsPayload, SmsChain>? {
        if (packet.size != PACKET_SIZE || packet[0].toInt() != VERSION) return null
        val counter = ByteBuffer.wrap(packet, 1, 4).getInt().toLong() and 0xffffffffL
        if (counter < chain.counter || counter - chain.counter > MAX_SKIP) return null
        var key = chain.key
        repeat((counter - chain.counter).toInt()) { key = nextChainKey(key) }
        val plain = runCatching {
            aead(false, messageKey(key), packet.copyOfRange(0, 5), packet.copyOfRange(5, packet.size))
        }.getOrNull() ?: return null
        val message = SmsPayload.decode(plain) ?: return null
        return message to SmsChain(counter + 1, nextChainKey(key))
    }

    /** Moves [chain] on to message number [counter], leaving the keys in between unused. */
    fun skipTo(chain: SmsChain, counter: Long): SmsChain {
        var key = chain.key
        repeat((counter - chain.counter).toInt()) { key = nextChainKey(key) }
        return SmsChain(counter, key)
    }

    /** As normal text: "Homing:" then the packet in URL-safe base64 (62 characters in all). */
    fun toText(packet: ByteArray): String = TEXT_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(packet)

    fun fromText(text: String): ByteArray? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(TEXT_PREFIX)) return null
        return runCatching { Base64.getUrlDecoder().decode(trimmed.removePrefix(TEXT_PREFIX)) }.getOrNull()
    }

    private fun header(counter: Long) = ByteBuffer.allocate(5).put(VERSION.toByte()).putInt(counter.toInt()).array()

    private fun messageKey(chainKey: ByteArray) = hmac(chainKey, byteArrayOf(1))

    private fun nextChainKey(chainKey: ByteArray) = hmac(chainKey, byteArrayOf(2))

    private fun aead(encrypt: Boolean, key: ByteArray, ad: ByteArray, input: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, ByteArray(12), ad))
        val out = ByteArray(cipher.getOutputSize(input.size))
        val len = cipher.processBytes(input, 0, input.size, out, 0)
        return out.copyOf(len + cipher.doFinal(out, len))
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        return ByteArray(32).also { mac.doFinal(it, 0) }
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (c != 0) return c
        }
        return 0
    }
}
