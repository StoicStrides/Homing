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

    /** Readings through the guard, as the service does it: the ones used. */
    private fun used(readings: List<Pair<app.homing.location.Fix, Boolean>>): List<Double> {
        val guard = DriftGuard()
        return readings.filter { (f, rough) -> !guard.leaps(f, rough, DriftGuard.HOLD_MS).also { if (!it) guard.taken(f, rough) } }
            .map { (it.first.latitude - 51.5) * 111_320 }
    }

    private fun at(m: Double, s: Int, acc: Float = 20f, speed: Float? = null) = app.homing.location.Fix(s * 1000L, 51.5 + m / 111_320.0, -0.12, acc, speed)

    @Test
    fun estimatesLeapingToAWrongSpotAndBackAreLeftOut() {
        val far = used((0..60).map { at(if (it % 3 == 0) 0.0 else 600.0, it * 30) to true })
        assertTrue(far.all { it < 1 })
        assertEquals(21, far.size)
        // One that satellites contradict is put right straight away, and one odd satellite reading isn't believed.
        assertEquals(listOf(0.0, 600.0), used(listOf(at(0.0, 0) to true, at(600.0, 20, 8f, 0f) to false)).map { Math.round(it).toDouble() })
        assertEquals(1, used(listOf(at(0.0, 0, 8f, 0f) to false, at(600.0, 20, 8f, 0.2f) to false, at(-600.0, 40, 8f, 0f) to false)).size)
    }

    @Test
    fun reallyGoingSomewhereIsFollowed() {
        // On foot, by car, and out of a tunnel.
        assertEquals(41, used((0..40).map { at(it * 28.0, it * 20, 10f, 1.4f) to false }).size)
        assertEquals(41, used((0..40).map { at(it * 300.0, it * 20, 10f, 15f) to false }).size)
        assertEquals(5_000.0, used(listOf(at(0.0, 0, 10f, 0f) to false, at(5_000.0, 600, 10f, 0f) to false, at(5_000.0, 620, 10f, 0f) to false)).last(), 1.0)
        // On a train with only estimates to go by, a few minutes late at most.
        val train = used((0..40).map { at(it * 900.0, it * 30, 50f) to true })
        assertEquals(36_000.0, train.last(), 1_000.0 * 6)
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

    @Test
    fun journeysCarryTheirRouteBetweenStops() {
        // At home, a walk 1 km north with GPS, then at a spot there.
        val walk = (1..9).map { north(it * 100.0, 60 * min + it * min, solid = true) }
        val fixes = (0..12).map { north(0.0, it * 5 * min) } + walk + (0..6).map { north(1_000.0, 70 * min + it * 5 * min, solid = true) }
        val entries = Timeline.build(fixes, listOf(home))
        val journey = entries.filterIsInstance<TimelineEntry.Journey>().single()
        val stops = entries.filterIsInstance<TimelineEntry.Visit>()
        // The line starts and ends at the stops either side, with the walk in between.
        assertEquals(stops[0].latitude to stops[0].longitude, journey.path.first())
        assertEquals(stops[1].latitude to stops[1].longitude, journey.path.last())
        assertTrue(journey.path.size >= walk.size)
        assertTrue(journey.path.zipWithNext().all { (a, b) -> b.first >= a.first })
    }

    @Test
    fun aFoldedFalseTripDrawsNoLine() {
        // Rough readings 2 km away for 20 minutes in the middle of a day at home: no journey, so nothing drawn.
        val fixes = (0..12).map { north(0.0, it * 5 * min) } +
            (0..4).map { north(2_000.0, 61 * min + it * 5 * min) } +
            (0..6).map { north(0.0, 90 * min + it * 5 * min) }
        assertTrue(Timeline.build(fixes, listOf(home)).none { it is TimelineEntry.Journey })
    }
}
