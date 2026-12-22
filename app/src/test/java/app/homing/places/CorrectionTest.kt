package app.homing.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorrectionTest {
    private val home = Zone("home", "Home", 51.5, -0.12, 100)
    private val min = 60_000L

    private fun north(m: Double, t: Long) = Fix(t, 51.5 + m / 111_320.0, -0.12, 10f)

    /** Home 08:00–08:30, a 10-minute GPS drift 400 m away, home again until 09:30. */
    private val fixes = (0..6).map { north(0.0, it * 5 * min) } +
        listOf(north(400.0, 33 * min), north(400.0, 38 * min), north(402.0, 43 * min)) +
        (0..9).map { north(0.0, 46 * min + it * 5 * min) }

    @Test
    fun driftShowsAsAnUnknownStopUntilCorrected() {
        val entries = Timeline.build(fixes, listOf(home))
        val visits = entries.filterIsInstance<TimelineEntry.Visit>()
        assertEquals(listOf("Home", null, "Home"), visits.map { it.zone?.name })

        val index = entries.indexOf(visits[1])
        val (start, end) = Timeline.correctionSpan(entries, index, home)
        assertEquals(visits[0].end, start)
        assertEquals(visits[2].start, end)

        val fixed = Timeline.build(fixes, listOf(home), listOf(Correction(start, end, home)))
        val one = fixed.single() as TimelineEntry.Visit
        assertEquals("Home", one.zone?.name)
        assertEquals(0L, one.start)
        assertTrue(one.corrected)
    }

    @Test
    fun didntHappenBetweenTwoVisitsHomeMeansHome() {
        val entries = Timeline.build(fixes, listOf(home))
        val index = entries.indexOfFirst { it is TimelineEntry.Visit && it.zone == null }
        assertEquals("home", Timeline.placeForRemoval(entries, index)?.id)
    }

    @Test
    fun aStrayFixDoesNotCountAsLeaving() {
        val zones = listOf(home)
        // One drifted fix 200 m out: still home, but noted.
        val first = GeoFence.decide("home", north(300.0, 0), zones, null)
        assertEquals("home", first.placeId)
        assertEquals(0L, first.outsideSince)
        // Back inside: forgotten.
        assertNull(GeoFence.decide("home", north(10.0, min), zones, first.outsideSince).outsideSince)
        // Outside for 90 seconds: left.
        val still = GeoFence.decide("home", north(300.0, 90_000), zones, first.outsideSince)
        assertNull(still.placeId)
        // Clearly gone: left at once.
        assertNull(GeoFence.decide("home", north(1_000.0, 0), zones, null).placeId)
    }
}
