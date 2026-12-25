package app.homing.security

/** Rules for choosing a PIN and for checking one at the lock screen. */
object PinRules {
    const val MIN_LENGTH = 4
    const val MAX_LENGTH = 10

    fun validateNew(pin: String): String? = when {
        pin.length < MIN_LENGTH -> "Use at least $MIN_LENGTH digits."
        pin.length > MAX_LENGTH -> "Use at most $MAX_LENGTH digits."
        !pin.all { it.isDigit() } -> "Use digits only."
        pin.toSet().size == 1 -> "Avoid repeating one digit."
        isSequence(pin) -> "Avoid a simple sequence."
        else -> null
    }

    fun validateDuress(duressPin: String, mainPin: String): String? =
        validateNew(duressPin) ?: if (duressPin == mainPin) "The duress PIN must differ from your main PIN." else null

    private fun isSequence(pin: String): Boolean {
        val steps = pin.zipWithNext { a, b -> b - a }.toSet()
        return steps == setOf(1) || steps == setOf(-1)
    }
}

enum class PinResult { NORMAL, DURESS, WRONG, LOCKED_OUT }

/** Stored PIN material: separate salts and Argon2id hashes for the main and duress PINs. */
data class PinRecord(
    val pinSalt: ByteArray,
    val pinHash: ByteArray,
    val duressSalt: ByteArray,
    val duressHash: ByteArray,
)

class PinVerifier(private val hasher: PinHasher) {
    /**
     * Checks a PIN against both stored hashes. Both are always computed, so the time
     * taken doesn't reveal whether the duress PIN was entered.
     */
    fun check(pin: String, record: PinRecord): PinResult {
        val isMain = hasher.matches(pin, record.pinSalt, record.pinHash)
        val isDuress = hasher.matches(pin, record.duressSalt, record.duressHash)
        return when {
            isMain -> PinResult.NORMAL
            isDuress -> PinResult.DURESS
            else -> PinResult.WRONG
        }
    }
}

/**
 * Slows down guessing. The first [FREE_ATTEMPTS] wrong PINs cost nothing; after that
 * each wrong PIN doubles the wait, starting at 30 seconds and capped at one hour.
 */
object LockoutPolicy {
    const val FREE_ATTEMPTS = 5
    private const val BASE_MS = 30_000L
    private const val MAX_MS = 60 * 60_000L

    fun lockoutAfter(failedAttempts: Int): Long {
        if (failedAttempts < FREE_ATTEMPTS) return 0
        val exponent = (failedAttempts - FREE_ATTEMPTS).coerceAtMost(10)
        return (BASE_MS shl exponent).coerceAtMost(MAX_MS)
    }

    /**
     * How much of the wait is left. [lockedUntil] and [uptime] count from when the phone started. After a
     * restart that count begins again, so the wait does too: it's never cut short, and never longer than it was.
     */
    fun remainingMs(failedAttempts: Int, lockedUntil: Long, uptime: Long): Long {
        val wait = lockoutAfter(failedAttempts)
        if (wait == 0L || lockedUntil == 0L) return 0
        val lockedAt = lockedUntil - wait
        return (if (uptime >= lockedAt) lockedUntil - uptime else wait - uptime).coerceAtLeast(0)
    }
}
