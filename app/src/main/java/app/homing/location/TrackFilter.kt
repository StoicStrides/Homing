package app.homing.location

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Cleans up raw location fixes before they're stored or shown:
 *
 * - **Impossible jumps are discarded.** A fix that would mean travelling faster than [maxSpeedMps]
 *   (allowing for both fixes' accuracy) is treated as a GPS glitch. If the position keeps
 *   disagreeing for [acceptAfterRejections] fixes in a row, or the last good fix is old, it's
 *   accepted: the person really did move (after a gap, a train, a flight).
 * - **Jitter is smoothed** with a simple Kalman filter: each new fix is blended with the
 *   current estimate according to how accurate each one is, and the estimate is allowed to
 *   drift faster when the person is moving.
 */
class TrackFilter(
    private val maxSpeedMps: Double = 90.0,
    private val acceptAfterRejections: Int = 3,
    private val trustNewAfterMs: Long = 10 * 60_000L,
) {
    data class Estimate(val time: Long, val latitude: Double, val longitude: Double, val accuracyM: Float)

    sealed class Result {
        data class Accepted(val estimate: Estimate) : Result()
        data object Rejected : Result()
    }

    private var estimate: Estimate? = null
    private var variance = 0.0 // square metres
    private var rejections = 0

    fun reset() {
        estimate = null
        rejections = 0
    }

    fun add(fix: Fix): Result {
        val current = estimate
        val r = fix.accuracyM.toDouble().coerceAtLeast(3.0).let { it * it }
        if (current == null || fix.time - current.time >= trustNewAfterMs) {
            return start(fix, r)
        }
        val dt = (fix.time - current.time).coerceAtLeast(0) / 1000.0
        val distance = LocationPolicy.distanceM(current.latitude, current.longitude, fix.latitude, fix.longitude)
        val slack = current.accuracyM + fix.accuracyM + 50.0
        if (distance - slack > maxSpeedMps * dt) {
            rejections++
            if (rejections >= acceptAfterRejections) return start(fix, r)
            return Result.Rejected
        }
        rejections = 0

        // Predict: uncertainty grows by roughly how far the person could have moved since the last fix,
        // so a moving person is followed closely and a still one is smoothed heavily.
        val speed = max(fix.speedMps?.toDouble() ?: (distance / max(dt, 1.0)), 0.05)
        val travel = speed * dt
        variance += travel * travel
        // Update: blend in the new fix.
        val gain = variance / (variance + r)
        val lat = current.latitude + gain * (fix.latitude - current.latitude)
        val lon = current.longitude + gain * (fix.longitude - current.longitude)
        variance *= (1 - gain)
        val next = Estimate(fix.time, lat, lon, sqrt(variance).toFloat())
        estimate = next
        return Result.Accepted(next)
    }

    private fun start(fix: Fix, r: Double): Result {
        rejections = 0
        variance = r
        val e = Estimate(fix.time, fix.latitude, fix.longitude, fix.accuracyM)
        estimate = e
        return Result.Accepted(e)
    }

    companion object {
        /** Metres per degree of longitude at a latitude, for tests and diagnostics. */
        fun metresPerDegreeLon(lat: Double) = 111_320.0 * cos(Math.toRadians(lat))
    }
}
