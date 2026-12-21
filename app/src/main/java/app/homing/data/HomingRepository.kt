package app.homing.data

import app.homing.crypto.Identity
import app.homing.crypto.SafetyNumber
import app.homing.transport.OnionKeys
import app.homing.transport.WireMessage
import kotlinx.coroutines.flow.map
import app.homing.location.DiagnosticsSummary
import app.homing.pairing.PairingPayload
import app.homing.security.LockoutPolicy
import app.homing.security.PinHasher
import app.homing.security.PinRecord
import app.homing.security.PinRules
import app.homing.security.PinResult
import app.homing.security.PinVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.security.SecureRandom

class HomingRepository(
    private val dao: HomingDao,
    private val hasher: PinHasher = PinHasher(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Starts the silent SOS when the duress PIN is used (see SosController). */
    private val onDuress: suspend () -> Unit = {},
) {
    /** Whether the most recent unlock used the duress PIN. Only hides the "silent alert" banner; never shown. */
    @Volatile var lastUnlockWasDuress = false
        private set

    private val verifier = PinVerifier(hasher)

    val partner: Flow<PartnerEntity?> = dao.partnerFlow()
    val sharing: Flow<SharingStateEntity?> = dao.sharingStateFlow()
    val myLatestPoint: Flow<LocationPointEntity?> = dao.latestPointFlow(LocationPointEntity.OWNER_ME)

    /** A positions-free summary of the last [hours] of sharing, for the diagnostics page. */
    suspend fun diagnostics(hours: Int): DiagnosticsSummary = withContext(Dispatchers.IO) {
        val now = clock()
        val since = now - hours * 3_600_000L
        val points = dao.pointsSince(LocationPointEntity.OWNER_ME, since).map { Triple(it.time, it.accuracyM, it.source) }
        val events = dao.diagnosticsSince(since)
        val paused = mutableListOf<Pair<Long, Long>>()
        var pausedAt: Long? = null
        for (e in events) {
            when (e.kind) {
                DiagnosticsSummary.EVENT_PAUSED -> if (pausedAt == null) pausedAt = e.time
                DiagnosticsSummary.EVENT_RESUMED -> pausedAt?.let { paused += it to e.time; pausedAt = null }
            }
        }
        pausedAt?.let { paused += it to now }
        DiagnosticsSummary.from(now, hours, points, events.map { it.time to it.kind }, paused)
    }

    suspend fun sharingEnabled(): Boolean = dao.sharingState()?.enabled == true

    suspend fun enableSharing() {
        val current = dao.sharingState()
        dao.saveSharingState(SharingStateEntity(enabled = true, paused = false, historyDays = current?.historyDays ?: 30))
    }

    suspend fun isSetUp(): Boolean = dao.identity() != null && dao.lockConfig() != null

    suspend fun identity(): Identity? = dao.identity()?.let { Identity(it.x25519Private, it.ed25519Private) }

    suspend fun profile(): IdentityEntity? = dao.identity()

    /** Creates this phone's keys and PINs. [duressPin] is optional; without one, duress can't be triggered. */
    suspend fun completeSetup(
        displayName: String,
        phoneNumber: String,
        pin: String,
        duressPin: String?,
        biometricEnabled: Boolean,
    ) = withContext(Dispatchers.Default) {
        val identity = Identity.generate()
        val pinSalt = hasher.newSalt()
        val (duressSalt, duressHash) = duressMaterial(duressPin)
        val lock = LockConfigEntity(
            pinSalt = pinSalt, pinHash = hasher.hash(pin, pinSalt),
            duressSalt = duressSalt, duressHash = duressHash,
            duressEnabled = duressPin != null, biometricEnabled = biometricEnabled,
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

    /** With no duress PIN, store a random hash that no PIN can match, so every check still takes the same time. */
    private fun duressMaterial(duressPin: String?): Pair<ByteArray, ByteArray> {
        val salt = hasher.newSalt()
        val hash = if (duressPin != null) hasher.hash(duressPin, salt) else ByteArray(32).also(SecureRandom()::nextBytes)
        return salt to hash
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
        val result = verifier.check(pin, record).let { if (it == PinResult.DURESS && !config.duressEnabled) PinResult.WRONG else it }
        when (result) {
            PinResult.NORMAL -> {
                dao.updateAttempts(0, 0)
                lastUnlockWasDuress = false
                UnlockOutcome.Unlocked
            }
            PinResult.DURESS -> {
                dao.updateAttempts(0, 0)
                lastUnlockWasDuress = true
                recordDuress()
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

    sealed class VerifyOutcome {
        data object Ok : VerifyOutcome()
        data class Rejected(val message: String) : VerifyOutcome()
    }

    /**
     * Checks the main PIN before a security setting changes. Wrong guesses count towards the
     * same lockout as the lock screen. The duress PIN is refused here, and also sends a silent SOS.
     */
    private suspend fun verifyMainPin(pin: String): VerifyOutcome {
        val config = dao.lockConfig() ?: return VerifyOutcome.Rejected("Set up Homing first.")
        if (LockoutPolicy.remainingMs(config.lockedUntil, clock()) > 0) return VerifyOutcome.Rejected("Too many attempts. Try again shortly.")
        val record = PinRecord(config.pinSalt, config.pinHash, config.duressSalt, config.duressHash)
        val result = verifier.check(pin, record)
        if (result == PinResult.NORMAL) {
            dao.updateAttempts(0, 0)
            return VerifyOutcome.Ok
        }
        if (result == PinResult.DURESS && config.duressEnabled) recordDuress()
        val failed = config.failedAttempts + 1
        val wait = LockoutPolicy.lockoutAfter(failed)
        dao.updateAttempts(failed, if (wait > 0) clock() + wait else 0)
        return VerifyOutcome.Rejected(if (wait > 0) "Too many attempts. Try again shortly." else "That PIN isn't right.")
    }

    fun biometricUnlocked() {
        lastUnlockWasDuress = false
    }

    /** A duress PIN was used: starts a silent SOS, which tells the partner's phone. */
    private suspend fun recordDuress() = onDuress()

    enum class SosPin { MAIN, DURESS, WRONG, LOCKED_OUT }

    /**
     * Checks the PIN entered to end an SOS. Wrong guesses count towards the lock screen's lockout.
     * The caller makes a duress PIN look like it worked, while the SOS carries on silently.
     */
    suspend fun checkSosPin(pin: String): SosPin = withContext(Dispatchers.Default) {
        val config = dao.lockConfig() ?: return@withContext SosPin.WRONG
        if (LockoutPolicy.remainingMs(config.lockedUntil, clock()) > 0) return@withContext SosPin.LOCKED_OUT
        val record = PinRecord(config.pinSalt, config.pinHash, config.duressSalt, config.duressHash)
        when (verifier.check(pin, record)) {
            PinResult.NORMAL -> {
                dao.updateAttempts(0, 0)
                SosPin.MAIN
            }
            PinResult.DURESS -> if (config.duressEnabled) {
                dao.updateAttempts(0, 0)
                SosPin.DURESS
            } else {
                wrongAttempt(config.failedAttempts)
            }
            else -> wrongAttempt(config.failedAttempts)
        }
    }

    private suspend fun wrongAttempt(failedBefore: Int): SosPin {
        val failed = failedBefore + 1
        val wait = LockoutPolicy.lockoutAfter(failed)
        dao.updateAttempts(failed, if (wait > 0) clock() + wait else 0)
        return if (wait > 0) SosPin.LOCKED_OUT else SosPin.WRONG
    }

    /** This phone's onion service keys, created the first time they're needed. */
    suspend fun onionKeys(): OnionKeys {
        val me = checkNotNull(dao.identity())
        val seed = me.onionSeed ?: OnionKeys.generate().seed.also { dao.setOnionSeed(it) }
        return OnionKeys(seed)
    }

    suspend fun duressEnabled(): Boolean = dao.lockConfig()?.duressEnabled == true

    suspend fun setDuressPin(mainPin: String, duressPin: String): VerifyOutcome = withContext(Dispatchers.Default) {
        when (val check = verifyMainPin(mainPin)) {
            is VerifyOutcome.Rejected -> check
            VerifyOutcome.Ok -> {
                PinRules.validateDuress(duressPin, mainPin)?.let { return@withContext VerifyOutcome.Rejected(it) }
                val (salt, hash) = duressMaterial(duressPin)
                dao.setDuress(salt, hash, enabled = true)
                VerifyOutcome.Ok
            }
        }
    }

    suspend fun turnOffDuress(mainPin: String): VerifyOutcome = withContext(Dispatchers.Default) {
        when (val check = verifyMainPin(mainPin)) {
            is VerifyOutcome.Rejected -> check
            VerifyOutcome.Ok -> {
                val (salt, hash) = duressMaterial(null)
                dao.setDuress(salt, hash, enabled = false)
                VerifyOutcome.Ok
            }
        }
    }

    suspend fun lockoutRemainingMs(): Long =
        dao.lockConfig()?.let { LockoutPolicy.remainingMs(it.lockedUntil, clock()) } ?: 0

    suspend fun screenshotsAllowed(): Boolean = dao.lockConfig()?.allowScreenshots == true

    suspend fun setScreenshotsAllowed(allowed: Boolean) = dao.setAllowScreenshots(allowed)

    suspend fun biometricEnabled(): Boolean = dao.lockConfig()?.biometricEnabled == true

    suspend fun setBiometricEnabled(enabled: Boolean) = dao.setBiometric(enabled)

    suspend fun myPairingCode(): String? {
        val profile = dao.identity() ?: return null
        val identity = Identity(profile.x25519Private, profile.ed25519Private)
        return PairingPayload.forIdentity(identity, profile.displayName, profile.phoneNumber, onionKeys().address).encode(identity)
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

    suspend fun confirmPairing(payload: PairingPayload, safetyNumber: String) {
        val previous = dao.partner()
        if (previous == null || !previous.x25519Public.contentEquals(payload.x25519Public)) {
            // A different phone: start with a clean slate for message tracking.
            dao.clearReceived()
            dao.clearOutbox()
            dao.clearSmsKeys()
        }
        savePartner(payload, safetyNumber)
    }

    /** The partner's onion address is known, so the phones can connect. */
    val partnerReachable: Flow<Boolean> = dao.partnerFlow().map { it != null && OnionKeys.parse(it.onionAddress) != null }

    val partnerLatestPoint: Flow<LocationPointEntity?> = dao.latestPointFlow(LocationPointEntity.OWNER_PARTNER)

    /** Whether the partner has paused sharing, from the most recent paused/resumed message. */
    val partnerPaused: Flow<Boolean> = dao.latestEventOfTypesFlow(listOf("partner_paused", "partner_resumed")).map { it?.type == "partner_paused" }

    private suspend fun savePartner(payload: PairingPayload, safetyNumber: String) = dao.savePartner(
        PartnerEntity(
            displayName = payload.displayName, phoneNumber = payload.phoneNumber,
            onionAddress = payload.onionAddress, x25519Public = payload.x25519Public,
            ed25519Public = payload.ed25519Public, safetyNumber = safetyNumber, pairedAt = clock(),
        ),
    )

    suspend fun unpair() {
        dao.deletePartner()
        dao.clearOutbox()
        dao.clearReceived()
        dao.clearSmsKeys()
        dao.clearPlaces()
        dao.clearPresence()
        dao.clearPictures()
        dao.clearItems()
        dao.clearCorrections()
    }
}
