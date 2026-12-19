package app.homing.data

import app.homing.crypto.Identity
import app.homing.crypto.SafetyNumber
import app.homing.pairing.PairingPayload
import app.homing.security.LockoutPolicy
import app.homing.security.PinHasher
import app.homing.security.PinRecord
import app.homing.security.PinResult
import app.homing.security.PinVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class HomingRepository(
    private val dao: HomingDao,
    private val hasher: PinHasher = PinHasher(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val verifier = PinVerifier(hasher)

    val partner: Flow<PartnerEntity?> = dao.partnerFlow()

    suspend fun isSetUp(): Boolean = dao.identity() != null && dao.lockConfig() != null

    suspend fun identity(): Identity? = dao.identity()?.let { Identity(it.x25519Private, it.ed25519Private) }

    suspend fun profile(): IdentityEntity? = dao.identity()

    suspend fun completeSetup(displayName: String, phoneNumber: String, pin: String, duressPin: String) =
        withContext(Dispatchers.Default) {
            val identity = Identity.generate()
            val pinSalt = hasher.newSalt()
            val duressSalt = hasher.newSalt()
            val lock = LockConfigEntity(
                pinSalt = pinSalt, pinHash = hasher.hash(pin, pinSalt),
                duressSalt = duressSalt, duressHash = hasher.hash(duressPin, duressSalt),
            )
            dao.saveIdentity(
                IdentityEntity(
                    displayName = displayName.trim(), phoneNumber = phoneNumber.trim(),
                    x25519Private = identity.x25519Private, ed25519Private = identity.ed25519Private,
                    createdAt = clock(),
                ),
            )
            dao.saveLockConfig(lock)
        }

    sealed class UnlockOutcome {
        data object Unlocked : UnlockOutcome()
        data class Wrong(val lockedForMs: Long) : UnlockOutcome()
        data class LockedOut(val remainingMs: Long) : UnlockOutcome()
    }

    /**
     * Checks a PIN. A duress PIN unlocks exactly like the normal one, and also records
     * a duress event that will be sent silently to the partner.
     */
    suspend fun unlock(pin: String): UnlockOutcome = withContext(Dispatchers.Default) {
        val config = dao.lockConfig() ?: return@withContext UnlockOutcome.Wrong(0)
        val remaining = LockoutPolicy.remainingMs(config.lockedUntil, clock())
        if (remaining > 0) return@withContext UnlockOutcome.LockedOut(remaining)

        val record = PinRecord(config.pinSalt, config.pinHash, config.duressSalt, config.duressHash)
        when (verifier.check(pin, record)) {
            PinResult.NORMAL -> {
                dao.updateAttempts(0, 0)
                UnlockOutcome.Unlocked
            }
            PinResult.DURESS -> {
                dao.updateAttempts(0, 0)
                dao.addEvent(EventEntity(type = EventEntity.TYPE_DURESS, createdAt = clock()))
                UnlockOutcome.Unlocked
            }
            else -> {
                val failed = config.failedAttempts + 1
                val wait = LockoutPolicy.lockoutAfter(failed)
                dao.updateAttempts(failed, if (wait > 0) clock() + wait else 0)
                UnlockOutcome.Wrong(wait)
            }
        }
    }

    suspend fun lockoutRemainingMs(): Long =
        dao.lockConfig()?.let { LockoutPolicy.remainingMs(it.lockedUntil, clock()) } ?: 0

    suspend fun biometricEnabled(): Boolean = dao.lockConfig()?.biometricEnabled == true

    suspend fun setBiometricEnabled(enabled: Boolean) = dao.setBiometric(enabled)

    suspend fun myPairingCode(): String? {
        val profile = dao.identity() ?: return null
        val identity = Identity(profile.x25519Private, profile.ed25519Private)
        return PairingPayload.forIdentity(identity, profile.displayName, profile.phoneNumber).encode(identity)
    }

    sealed class ScanResult {
        data class Ready(val payload: PairingPayload, val safetyNumber: String) : ScanResult()
        data class Rejected(val reason: String) : ScanResult()
    }

    suspend fun inspectScannedCode(text: String): ScanResult = withContext(Dispatchers.Default) {
        val me = identity() ?: return@withContext ScanResult.Rejected("Finish setup first.")
        when (val decoded = PairingPayload.decode(text)) {
            is PairingPayload.DecodeResult.Invalid -> ScanResult.Rejected(decoded.reason)
            is PairingPayload.DecodeResult.Valid -> {
                val p = decoded.payload
                if (p.ed25519Public.contentEquals(me.ed25519Public)) {
                    ScanResult.Rejected("That's this phone's own code. Scan your partner's phone.")
                } else {
                    val number = SafetyNumber.compute(me.x25519Public, me.ed25519Public, p.x25519Public, p.ed25519Public)
                    ScanResult.Ready(p, number)
                }
            }
        }
    }

    suspend fun confirmPairing(payload: PairingPayload, safetyNumber: String) = dao.savePartner(
        PartnerEntity(
            displayName = payload.displayName, phoneNumber = payload.phoneNumber,
            onionAddress = payload.onionAddress, x25519Public = payload.x25519Public,
            ed25519Public = payload.ed25519Public, safetyNumber = safetyNumber, pairedAt = clock(),
        ),
    )

    suspend fun unpair() = dao.deletePartner()
}
