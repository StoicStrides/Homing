package app.homing.crypto

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom

/**
 * A phone's long-term identity: an X25519 key pair for encryption and an
 * Ed25519 key pair for signing. Private keys never leave the encrypted database.
 */
class Identity(
    val x25519Private: ByteArray,
    val ed25519Private: ByteArray,
) {
    init {
        require(x25519Private.size == KEY_SIZE) { "X25519 private key must be $KEY_SIZE bytes" }
        require(ed25519Private.size == KEY_SIZE) { "Ed25519 private key must be $KEY_SIZE bytes" }
    }

    val x25519Public: ByteArray =
        X25519PrivateKeyParameters(x25519Private, 0).generatePublicKey().encoded

    val ed25519Public: ByteArray =
        Ed25519PrivateKeyParameters(ed25519Private, 0).generatePublicKey().encoded

    fun sign(message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(ed25519Private, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    companion object {
        const val KEY_SIZE = 32
        const val SIGNATURE_SIZE = 64

        fun generate(random: SecureRandom = SecureRandom()): Identity {
            val x = X25519PrivateKeyParameters(random).encoded
            val ed = Ed25519PrivateKeyParameters(random).encoded
            return Identity(x, ed)
        }

        fun verify(ed25519Public: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
            if (ed25519Public.size != KEY_SIZE || signature.size != SIGNATURE_SIZE) return false
            return try {
                val verifier = Ed25519Signer()
                verifier.init(false, Ed25519PublicKeyParameters(ed25519Public, 0))
                verifier.update(message, 0, message.size)
                verifier.verifySignature(signature)
            } catch (e: IllegalArgumentException) {
                false
            }
        }
    }
}
