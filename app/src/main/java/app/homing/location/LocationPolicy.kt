package app.homing.location

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One GPS reading. */
data class Fix(
    val time: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float,
    val speedMps: Float?,
)

enum class MotionMode { STILL, MOVING, LOW_BATTERY }

/**
 * Decides how often to take a GPS fix, so battery is spent only when it's useful:
 * every 90 seconds while moving, every 15 minutes while still or when the battery is low.
 *
 * "Moving" means the reported speed is above walking-pace noise, or the phone has left a 75 m
 * circle around where it settled. "Still" means it has stayed inside that circle for 5 minutes.
 */
class LocationPolicy(
    private val radiusM: Double = 75.0,
    private val settleMs: Long = 5 * 60_000L,
    private val movingSpeedMps: Float = 1.0f,
    private val lowBatteryPercent: Int = 15,
) {
    var mode: MotionMode = MotionMode.MOVING
        private set

    private var anchor: Fix? = null
    private var batteryLow = false

    /** Updates the mode from a new fix and battery level. Returns true if the mode changed. */
    fun onFix(fix: Fix, batteryPercent: Int): Boolean {
        val before = mode
        batteryLow = batteryPercent in 0 until lowBatteryPercent
        val a = anchor
        val movedAway = a != null && distanceM(a.latitude, a.longitude, fix.latitude, fix.longitude) > radiusM
        val fast = (fix.speedMps ?: 0f) > movingSpeedMps
        var moving = mode == MotionMode.MOVING
        when {
            a == null || movedAway || fast -> {
                anchor = fix
                if (a != null) moving = true
            }
            fix.time - a.time >= settleMs -> moving = false
        }
        mode = when {
            batteryLow -> MotionMode.LOW_BATTERY
            moving -> MotionMode.MOVING
            else -> MotionMode.STILL
        }
        return mode != before
    }

    /** The phone's motion sensor felt it start moving: switch straight to frequent fixes. */
    fun onMotionDetected(): Boolean {
        if (batteryLow || mode == MotionMode.MOVING) return false
        mode = MotionMode.MOVING
        return true
    }

    fun intervalMs(): Long = when (mode) {
        MotionMode.MOVING -> MOVING_INTERVAL_MS
        MotionMode.STILL, MotionMode.LOW_BATTERY -> STILL_INTERVAL_MS
    }

    companion object {
        const val MOVING_INTERVAL_MS = 90_000L
        const val STILL_INTERVAL_MS = 15 * 60_000L

        /** Great-circle distance in metres. */
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * r * atan2(sqrt(h), sqrt(1 - h))
        }
    }
}
