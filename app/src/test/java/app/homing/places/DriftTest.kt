package app.homing.places

import app.homing.location.DriftGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriftTest {
    private val home = Zone("home", "Home", 51.5, -0.12, 100)
    private val min = 60_000L

    private fun north(m: Double, t: Long, solid: Boolean = false, acc: Float = if (solid) 10f else 40f) =
        Fix(t, 51.5 + m / 111_320.0, -0.12, acc, solid = solid)

    private fun visits(entries: List<TimelineEntry>) = entries.filterIsInstance<TimelineEntry.Visit>().map { it.zone?.name }

    @Test
    fun aSingleRoughJumpIsDropped() {
        val fixes = (0..10).map { north(0.0, it * 5 * min) }.toMutableList()
        fixes[5] = north(900.0, 25 * min)
        assertEquals(10, Timeline.removeSpikes(fixes).size)
        assertEquals(listOf("Home"), visits(Timeline.build(fixes, listOf(home))))
    }

    @Test
    fun aSolidJumpIsKept() {
        val fixes = (0..10).map { north(0.0, it * 5 * min) }.toMutableList()
        fixes[5] = north(900.0, 25 * min, solid = true)
        assertEquals(11, Timeline.removeSpikes(fixes).size)
    }

    @Test
    fun homeAgainWithinMinutesIsOneStay() {
        // Home, a rough wander 400 m away for 3 minutes, Home again.
        val fixes = (0..6).map { north(0.0, it * 5 * min) } + listOf(north(400.0, 31 * min), north(420.0, 32 * min)) +
            (0..6).map { north(0.0, 34 * min + it * 5 * min) }
        assertEquals(listOf("Home"), visits(Timeline.build(fixes, listOf(home))))
    }

    @Test
    fun aRoughFalseStopBetweenHomesIsFoldedIn() {
        // Home, 22 minutes "somewhere" 300 m away from rough readings only, Home again: drift, not a trip.
        val away = (0..4).map { north(300.0, 61 * min + it * 5 * min) }
        val fixes = (0..12).map { north(0.0, it * 5 * min) } + away + (0..6).map { north(0.0, 90 * min + it * 5 * min) }
        assertEquals(listOf("Home"), visits(Timeline.build(fixes, listOf(home))))
    }

    @Test
    fun aRealTripWithGpsIsKept() {
        val away = (0..4).map { north(300.0, 61 * min + it * 5 * min, solid = true) }
        val fixes = (0..12).map { north(0.0, it * 5 * min) } + away + (0..6).map { north(0.0, 90 * min + it * 5 * min) }
        assertEquals(listOf("Home", null, "Home"), visits(Timeline.build(fixes, listOf(home))))
    }

    @Test
    fun learnedSpotsMeanHome() {
        val spots = Timeline.learnSpots(listOf(Triple(51.5 + 300 / 111_320.0, -0.12, home), Triple(51.5 + 320 / 111_320.0, -0.12, home)))
        assertEquals(1, spots.size)
        assertEquals(2, spots[0].times)
        val wrong = north(310.0, 0)
        assertTrue(spots[0].contains(wrong))
        val moved = Timeline.applyFalseSpots(listOf(wrong, north(310.0, min, solid = true)), spots)
        assertEquals(home.circles[0].latitude, moved[0].latitude, 1e-9)
        // A solid GPS reading there is believed: maybe they really went.
        assertEquals(wrong.latitude, moved[1].latitude, 1e-6)
    }

    @Test
    fun driftGuardIgnoresRoughJumpsWhileStill() {
        val guard = DriftGuard()
        fun fix(m: Double, t: Long, acc: Float = 40f) = app.homing.location.Fix(t, 51.5 + m / 111_320.0, -0.12, acc, null)
        assertEquals(DriftGuard.Verdict.ACCEPT, guard.check(fix(0.0, 0), rough = true, stillSince = 0, atFalseSpot = false))
        assertEquals(DriftGuard.Verdict.IGNORE, guard.check(fix(400.0, 15 * min), rough = true, stillSince = 0, atFalseSpot = false))
        // Solid GPS always counts.
        assertEquals(DriftGuard.Verdict.ACCEPT, guard.check(fix(400.0, 16 * min, 8f), rough = false, stillSince = 0, atFalseSpot = false))
        // Moving (no still time): rough readings count.
        assertEquals(DriftGuard.Verdict.ACCEPT, guard.check(fix(2_000.0, 17 * min), rough = true, stillSince = null, atFalseSpot = false))
        // Learned false spots are ignored whatever.
        assertEquals(DriftGuard.Verdict.IGNORE, guard.check(fix(2_000.0, 18 * min), rough = true, stillSince = null, atFalseSpot = true))
    }

    @Test
    fun driftGuardGivesWayWhenIgnoredReadingsAgreeForHalfAnHour() {
        val guard = DriftGuard()
        fun fix(m: Double, t: Long) = app.homing.location.Fix(t, 51.5 + m / 111_320.0, -0.12, 40f, null)
        guard.check(fix(0.0, 0), true, 0, false)
        assertEquals(DriftGuard.Verdict.IGNORE, guard.check(fix(500.0, 10 * min), true, 0, false))
        assertEquals(DriftGuard.Verdict.IGNORE, guard.check(fix(510.0, 25 * min), true, 0, false))
        assertEquals(DriftGuard.Verdict.ACCEPT, guard.check(fix(505.0, 41 * min), true, 0, false))
    }
}
