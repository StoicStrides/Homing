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
 * every 30 seconds while moving, every 15 minutes while still or when the battery is low. (Every 90
 * seconds left 100 m or more between readings on foot, too far apart to tell which street was taken.)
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

    /** The motion sensor went off, and when the first reading after that was. */
    private var felt = false
    private var feltFrom: Long? = null

    /** Updates the mode from a new fix and battery level. Returns true if the mode changed. */
    fun onFix(fix: Fix, batteryPercent: Int): Boolean {
        val before = mode
        batteryLow = batteryPercent in 0 until lowBatteryPercent
        val a = anchor
        val movedAway = a != null && distanceM(a.latitude, a.longitude, fix.latitude, fix.longitude) > radiusM
        val fast = (fix.speedMps ?: 0f) > movingSpeedMps
        var moving = mode == MotionMode.MOVING
        if (felt) {
            felt = false
            feltFrom = fix.time
        }
        // Setting off: the first readings are still near the door, which doesn't mean staying put.
        val settingOff = feltFrom?.let { fix.time - it in 0 until MOTION_GRACE_MS } == true
        when {
            a == null || movedAway || fast -> {
                anchor = fix
                if (a != null) moving = true
            }
            fix.time - a.time >= settleMs && !settingOff -> moving = false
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
        felt = true
        return true
    }

    fun intervalMs(): Long = when (mode) {
        MotionMode.MOVING -> MOVING_INTERVAL_MS
        MotionMode.STILL, MotionMode.LOW_BATTERY -> STILL_INTERVAL_MS
    }

    companion object {
        const val MOVING_INTERVAL_MS = 30_000L

        /** While moving but with no GPS signal to be had (in a shop, on a train), it isn't tried so often. */
        const val NO_SIGNAL_INTERVAL_MS = 90_000L

        /** Long enough to walk out of the 75 m circle. */
        const val MOTION_GRACE_MS = 150_000L
        const val STILL_INTERVAL_MS = 15 * 60_000L

        /** Whether a position can exist at all. */
        fun onEarth(latitude: Double, longitude: Double) = latitude in -90.0..90.0 && longitude in -180.0..180.0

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

/**
 * Which location fixes to keep. Fixes come from the phone's GPS, or second-hand from the
 * "passive" provider (positions the phone already worked out for other apps; Homing never asks
 * Google or anyone else for one).
 */
object FixFilter {
    /** Fixes worse than this are too vague to show at all. */
    const val MAX_STORED_ACCURACY_M = 2_000f

    /** Only fixes this good decide whether you're moving, so rough fixes don't cause false "moving". */
    const val MAX_POLICY_ACCURACY_M = 100f

    /** A remembered fix older than this isn't worth showing when sharing starts. */
    const val MAX_SEED_AGE_MS = 6 * 60 * 60_000L

    fun shouldStore(fix: Fix, lastStoredTime: Long?): Boolean =
        fix.accuracyM <= MAX_STORED_ACCURACY_M && (lastStoredTime == null || fix.time > lastStoredTime || lastWasFuture(fix, lastStoredTime))

    /** Far behind the last one kept: that one was stamped while the phone's clock was wrong. */
    fun lastWasFuture(fix: Fix, lastStoredTime: Long?) = lastStoredTime != null && lastStoredTime - fix.time > WRONG_CLOCK_MS

    const val WRONG_CLOCK_MS = 10 * 60_000L

    fun affectsPolicy(fix: Fix): Boolean = fix.accuracyM <= MAX_POLICY_ACCURACY_M

    /** Picks the newest usable remembered fix to show straight away, or null. */
    fun bestSeed(candidates: List<Fix>, now: Long): Fix? =
        candidates.filter { now - it.time in 0..MAX_SEED_AGE_MS && it.accuracyM <= MAX_STORED_ACCURACY_M }.maxByOrNull { it.time }
}
