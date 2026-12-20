package app.homing.transport

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Noise_KK_25519_ChaChaPoly_SHA256, as specified at noiseprotocol.org (revision 34).
 *
 * KK means both phones already know each other's static X25519 key (exchanged in person when
 * pairing), so a connection only completes between the two paired phones. Each session uses fresh
 * ephemeral keys, giving forward secrecy: a key stolen later can't decrypt earlier traffic.
 *
 *     -> s
 *     <- s
 *     ...
 *     -> e, es, ss
 *     <- e, ee, se
 */
class NoiseKK private constructor(
    private val initiator: Boolean,
    private val localStatic: X25519PrivateKeyParameters,
    private val remoteStatic: ByteArray,
    private val ephemeral: X25519PrivateKeyParameters,
    prologue: ByteArray,
) {
    private val symmetric = SymmetricState(PROTOCOL_NAME)
    private var remoteEphemeral: ByteArray? = null
    private var step = 0

    init {
        require(remoteStatic.size == DH_LEN)
        symmetric.mixHash(prologue)
        val localPub = localStatic.generatePublicKey().encoded
        // Pre-messages: the initiator's static key, then the responder's.
        if (initiator) {
            symmetric.mixHash(localPub)
            symmetric.mixHash(remoteStatic)
        } else {
            symmetric.mixHash(remoteStatic)
            symmetric.mixHash(localPub)
        }
    }

    /** Initiator: the first message. Responder: the reply. */
    fun writeMessage(payload: ByteArray): ByteArray {
        val e = ephemeral.generatePublicKey().encoded
        return when {
            initiator && step == 0 -> {
                symmetric.mixHash(e)
                symmetric.mixKey(dh(ephemeral, remoteStatic)) // es
                symmetric.mixKey(dh(localStatic, remoteStatic)) // ss
                step = 1
                e + symmetric.encryptAndHash(payload)
            }
            !initiator && step == 1 -> {
                val re = checkNotNull(remoteEphemeral)
                symmetric.mixHash(e)
                symmetric.mixKey(dh(ephemeral, re)) // ee
                symmetric.mixKey(dh(ephemeral, remoteStatic)) // se (responder side)
                step = 2
                e + symmetric.encryptAndHash(payload)
            }
            else -> throw IllegalStateException("Not this side's turn to write")
        }
    }

    /** Responder: reads the first message. Initiator: reads the reply. Throws [NoiseException] if it doesn't verify. */
    fun readMessage(message: ByteArray): ByteArray {
        if (message.size < DH_LEN + TAG_LEN) throw NoiseException("Handshake message too short")
        val re = message.copyOfRange(0, DH_LEN)
        val rest = message.copyOfRange(DH_LEN, message.size)
        return when {
            !initiator && step == 0 -> {
                remoteEphemeral = re
                symmetric.mixHash(re)
                symmetric.mixKey(dh(localStatic, re)) // es (responder side)
                symmetric.mixKey(dh(localStatic, remoteStatic)) // ss
                step = 1
                symmetric.decryptAndHash(rest)
            }
            initiator && step == 1 -> {
                remoteEphemeral = re
                symmetric.mixHash(re)
                symmetric.mixKey(dh(ephemeral, re)) // ee
                symmetric.mixKey(dh(localStatic, re)) // se (initiator side)
                step = 2
                symmetric.decryptAndHash(rest)
            }
            else -> throw IllegalStateException("Not this side's turn to read")
        }
    }

    val isComplete get() = step == 2

    /** After the handshake: separate keys for each direction, plus a hash that identifies this session. */
    fun split(): Session {
        check(isComplete) { "Handshake not finished" }
        val (k1, k2) = symmetric.split()
        return if (initiator) Session(CipherState(k1), CipherState(k2), symmetric.handshakeHash())
        else Session(CipherState(k2), CipherState(k1), symmetric.handshakeHash())
    }

    class Session(val send: CipherState, val receive: CipherState, val handshakeHash: ByteArray)

    companion object {
        const val PROTOCOL_NAME = "Noise_KK_25519_ChaChaPoly_SHA256"
        const val DH_LEN = 32
        const val TAG_LEN = 16

        fun initiator(localPrivate: ByteArray, remotePublic: ByteArray, prologue: ByteArray = ByteArray(0), ephemeralPrivate: ByteArray? = null) =
            NoiseKK(true, X25519PrivateKeyParameters(localPrivate, 0), remotePublic, ephemeralKey(ephemeralPrivate), prologue)

        fun responder(localPrivate: ByteArray, remotePublic: ByteArray, prologue: ByteArray = ByteArray(0), ephemeralPrivate: ByteArray? = null) =
            NoiseKK(false, X25519PrivateKeyParameters(localPrivate, 0), remotePublic, ephemeralKey(ephemeralPrivate), prologue)

        private fun ephemeralKey(fixed: ByteArray?) =
            if (fixed != null) X25519PrivateKeyParameters(fixed, 0) else X25519PrivateKeyParameters(SecureRandom())

        private fun dh(private: X25519PrivateKeyParameters, public: ByteArray): ByteArray {
            val out = ByteArray(DH_LEN)
            val agreement = X25519Agreement()
            agreement.init(private)
            try {
                agreement.calculateAgreement(X25519PublicKeyParameters(public, 0), out, 0)
            } catch (e: IllegalStateException) {
                throw NoiseException("Invalid public key")
            }
            if (out.all { it == 0.toByte() }) throw NoiseException("Invalid public key")
            return out
        }
    }
}

class NoiseException(message: String) : Exception(message)

/** Encrypts or decrypts with one key and a counting nonce, as Noise's CipherState. */
class CipherState(private val key: ByteArray?) {
    var nonce = 0L
        private set

    fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val k = key ?: return plaintext
        val out = aead(true, k, nonce, ad, plaintext)
        nonce++
        return out
    }

    fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val k = key ?: return ciphertext
        val out = try {
            aead(false, k, nonce, ad, ciphertext)
        } catch (e: Exception) {
            throw NoiseException("Message failed to decrypt")
        }
        nonce++
        return out
    }

    val hasKey get() = key != null

    companion object {
        internal fun aead(encrypt: Boolean, key: ByteArray, n: Long, ad: ByteArray, input: ByteArray): ByteArray {
            val nonce = ByteArray(12)
            for (i in 0 until 8) nonce[4 + i] = (n ushr (8 * i)).toByte() // 32 zero bits, then 64-bit little-endian counter
            val cipher = ChaCha20Poly1305()
            cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, ad))
            val out = ByteArray(cipher.getOutputSize(input.size))
            val len = cipher.processBytes(input, 0, input.size, out, 0)
            val total = len + cipher.doFinal(out, len)
            return out.copyOf(total)
        }
    }
}

/** Noise's SymmetricState: the chaining key, handshake hash and current cipher. */
internal class SymmetricState(protocolName: String) {
    private var h: ByteArray
    private var ck: ByteArray
    private var cipher = CipherState(null)

    init {
        val name = protocolName.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= 32) name.copyOf(32) else sha256(name)
        ck = h.copyOf()
    }

    fun mixHash(data: ByteArray) {
        h = sha256(h + data)
    }

    fun mixKey(ikm: ByteArray) {
        val (newCk, tempK) = hkdf2(ck, ikm)
        ck = newCk
        cipher = CipherState(tempK)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ct = cipher.encrypt(h, plaintext)
        mixHash(ct)
        return ct
    }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val pt = cipher.decrypt(h, ciphertext)
        mixHash(ciphertext)
        return pt
    }

    fun split(): Pair<ByteArray, ByteArray> = hkdf2(ck, ByteArray(0))

    fun handshakeHash(): ByteArray = h.copyOf()

    companion object {
        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
            val mac = HMac(SHA256Digest())
            mac.init(KeyParameter(key))
            mac.update(data, 0, data.size)
            return ByteArray(32).also { mac.doFinal(it, 0) }
        }

        /** Noise's HKDF with two outputs. */
        fun hkdf2(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
            val temp = hmac(chainingKey, ikm)
            val out1 = hmac(temp, byteArrayOf(1))
            val out2 = hmac(temp, out1 + byteArrayOf(2))
            return out1 to out2
        }
    }
}
