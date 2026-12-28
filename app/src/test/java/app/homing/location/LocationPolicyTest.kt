package app.homing.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPolicyTest {
    private val home = 51.5007 to -0.1246
    private fun fix(minutes: Double, dLatM: Double = 0.0, speed: Float? = 0f) = Fix(
        time = (minutes * 60_000).toLong(),
        latitude = home.first + dLatM / 111_320.0,
        longitude = home.second,
        accuracyM = 10f,
        speedMps = speed,
    )

    @Test
    fun startsMovingThenSettlesAfterFiveMinutes() {
        val p = LocationPolicy()
        p.onFix(fix(0.0), 80)
        assertEquals(MotionMode.MOVING, p.mode)
        p.onFix(fix(3.0, dLatM = 20.0), 80)
        assertEquals(MotionMode.MOVING, p.mode)
        assertTrue(p.onFix(fix(5.5, dLatM = 10.0), 80))
        assertEquals(MotionMode.STILL, p.mode)
        assertEquals(LocationPolicy.STILL_INTERVAL_MS, p.intervalMs())
    }

    @Test
    fun leavingTheCircleOrSpeedSwitchesToMoving() {
        val p = LocationPolicy()
        p.onFix(fix(0.0), 80)
        p.onFix(fix(6.0), 80)
        assertEquals(MotionMode.STILL, p.mode)
        assertTrue(p.onFix(fix(21.0, dLatM = 200.0), 80))
        assertEquals(MotionMode.MOVING, p.mode)
        assertEquals(LocationPolicy.MOVING_INTERVAL_MS, p.intervalMs())

        val q = LocationPolicy()
        q.onFix(fix(0.0), 80)
        q.onFix(fix(6.0), 80)
        q.onFix(fix(7.0, speed = 4f), 80)
        assertEquals(MotionMode.MOVING, q.mode)
    }

    @Test
    fun settingOffIsFollowedFromTheDoor() {
        val p = LocationPolicy()
        p.onFix(fix(0.0), 80)
        p.onFix(fix(6.0), 80)
        assertTrue(p.onMotionDetected())
        // Still near the door, and too slow to tell from standing: keep reading often.
        p.onFix(fix(60.0, dLatM = 20.0), 80)
        assertEquals(MotionMode.MOVING, p.mode)
        p.onFix(fix(61.0, dLatM = 60.0), 80)
        p.onFix(fix(62.0, dLatM = 120.0), 80)
        p.onFix(fix(64.0, dLatM = 180.0), 80)
        assertEquals(MotionMode.MOVING, p.mode)
        // Only up and about indoors: back to resting a few minutes later.
        val q = LocationPolicy()
        q.onFix(fix(0.0), 80)
        q.onFix(fix(6.0), 80)
        q.onMotionDetected()
        q.onFix(fix(60.0, dLatM = 5.0), 80)
        q.onFix(fix(62.0, dLatM = -5.0), 80)
        assertEquals(MotionMode.MOVING, q.mode)
        q.onFix(fix(62.6, dLatM = 5.0), 80)
        assertEquals(MotionMode.STILL, q.mode)
    }

    @Test
    fun gpsJitterInsideTheCircleDoesNotCountAsMoving() {
        val p = LocationPolicy()
        p.onFix(fix(0.0), 80)
        p.onFix(fix(6.0, dLatM = 40.0), 80)
        assertEquals(MotionMode.STILL, p.mode)
        p.onFix(fix(21.0, dLatM = -30.0), 80)
        assertEquals(MotionMode.STILL, p.mode)
    }

    @Test
    fun lowBatterySlowsDownEvenWhenMoving() {
        val p = LocationPolicy()
        p.onFix(fix(0.0, speed = 3f), 10)
        assertEquals(MotionMode.LOW_BATTERY, p.mode)
        assertEquals(LocationPolicy.STILL_INTERVAL_MS, p.intervalMs())
        assertFalse(p.onMotionDetected())
    }

    @Test
    fun motionSensorWakesAStillPhone() {
        val p = LocationPolicy()
        p.onFix(fix(0.0), 80)
        p.onFix(fix(6.0), 80)
        assertTrue(p.onMotionDetected())
        assertEquals(MotionMode.MOVING, p.mode)
    }

    @Test
    fun distanceIsRoughlyRight() {
        // A hundredth of a degree of latitude is about 1,112 m anywhere on Earth.
        val north = LocationPolicy.distanceM(51.50, -0.12, 51.51, -0.12)
        assertTrue(north in 1_105.0..1_120.0)
        // At London's latitude, a hundredth of a degree of longitude is about 692 m.
        val east = LocationPolicy.distanceM(51.50, -0.12, 51.50, -0.11)
        assertTrue(east in 685.0..700.0)
    }
}

class FixFilterTest {
    private fun fix(time: Long, accuracy: Float) = Fix(time, 51.5, -0.12, accuracy, null)

    @Test
    fun storesNewReasonableFixesOnly() {
        assertTrue(FixFilter.shouldStore(fix(1_000, 15f), null))
        assertTrue(FixFilter.shouldStore(fix(2_000, 900f), 1_000))
        assertFalse(FixFilter.shouldStore(fix(1_000, 15f), 1_000))
        assertFalse(FixFilter.shouldStore(fix(500, 15f), 1_000))
        assertFalse(FixFilter.shouldStore(fix(2_000, 5_000f), 1_000))
    }

    @Test
    fun roughFixesDontChangeMovingOrStill() {
        assertTrue(FixFilter.affectsPolicy(fix(0, 20f)))
        assertFalse(FixFilter.affectsPolicy(fix(0, 400f)))
    }

    @Test
    fun seedsWithTheNewestRecentFix() {
        val now = 10 * 60 * 60_000L
        val old = fix(now - 8 * 60 * 60_000L, 10f)
        val recentGps = fix(now - 30 * 60_000L, 12f)
        val newerRough = fix(now - 5 * 60_000L, 300f)
        assertEquals(newerRough, FixFilter.bestSeed(listOf(old, recentGps, newerRough), now))
        assertEquals(null, FixFilter.bestSeed(listOf(old), now))
        assertEquals(null, FixFilter.bestSeed(emptyList(), now))
    }
}
