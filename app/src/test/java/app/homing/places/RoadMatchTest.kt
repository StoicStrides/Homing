package app.homing.places

import app.homing.location.LocationPolicy
import app.homing.safety.Watch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class RoadMatchTest {
    private val lat0 = 51.5
    private val lon0 = -0.12

    /** A spot [east] and [north] metres from the reference point. */
    private fun ll(east: Double, north: Double) =
        (lat0 + north / 110_574.0) to (lon0 + east / (111_320.0 * cos(Math.toRadians(lat0))))

    private fun road(id: Int, kind: String, vararg en: Pair<Double, Double>): Road {
        val pts = en.map { ll(it.first, it.second) }
        return Road(id, kind, pts.map { it.first }.toDoubleArray(), pts.map { it.second }.toDoubleArray())
    }

    private fun reading(east: Double, north: Double, acc: Float = 8f, time: Long = 0, speed: Float? = null) =
        ll(east, north).let { RoadMatch.Reading(it.first, it.second, acc, time, speed) }

    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) = LocationPolicy.distanceM(a.first, a.second, b.first, b.second)

    @Test
    fun staysOnOneStreetDespiteNoiseTowardsTheNext() {
        val a = road(1, "minor_road", 0.0 to 0.0, 500.0 to 0.0)
        val b = road(2, "minor_road", 0.0 to 40.0, 500.0 to 40.0)
        val norths = listOf(5.0, 12.0, 25.0, 8.0, 18.0, 6.0)
        val readings = norths.mapIndexed { i, n -> reading(50.0 + 50 * i, n, acc = 15f) }
        val snaps = RoadMatch.match(readings, listOf(a, b), RoadMatch.Mode.WALK)
        assertTrue(snaps.all { it?.road?.id == 1 })
    }

    @Test
    fun aJourneyFollowsTheBendInsteadOfCuttingTheCorner() {
        val bend = road(1, "minor_road", 0.0 to 0.0, 100.0 to 0.0, 100.0 to 100.0)
        val points = listOf(ll(-30.0, 10.0), ll(40.0, 2.0), ll(98.0, 60.0), ll(120.0, 130.0))
        val path = RoadMatch.follow(points, listOf(bend), RoadMatch.Mode.WALK)
        assertEquals(points.first(), path.first())
        assertEquals(points.last(), path.last())
        assertTrue(path.any { metres(it, ll(100.0, 0.0)) < 1.0 })
    }

    @Test
    fun turningOntoAnotherRoadGoesThroughTheJunction() {
        val first = road(1, "minor_road", 0.0 to 0.0, 100.0 to 0.0)
        val second = road(2, "major_road", 100.0 to 0.0, 100.0 to 100.0)
        val points = listOf(ll(-30.0, 10.0), ll(40.0, 3.0), ll(97.0, 60.0), ll(120.0, 130.0))
        val path = RoadMatch.follow(points, listOf(first, second), RoadMatch.Mode.MIXED)
        assertTrue(path.any { metres(it, ll(100.0, 0.0)) < 1.0 })
    }

    @Test
    fun walkingAwayFromAnyPathStaysWhereItWas() {
        val street = road(1, "minor_road", 0.0 to 0.0, 200.0 to 0.0)
        val points = listOf(ll(0.0, 80.0), ll(50.0, 80.0), ll(100.0, 80.0), ll(150.0, 80.0))
        assertEquals(points, RoadMatch.follow(points, listOf(street), RoadMatch.Mode.WALK))
    }

    @Test
    fun eachPaceKeepsToItsOwnKindOfWay() {
        val footpath = road(1, "path", 0.0 to 0.0, 200.0 to 0.0)
        val motorway = road(2, "highway", 0.0 to 0.0, 200.0 to 0.0)
        val railway = road(3, "rail", 0.0 to 0.0, 200.0 to 0.0)
        val r = listOf(reading(100.0, 5.0))
        assertEquals(1, RoadMatch.match(r, listOf(footpath), RoadMatch.Mode.WALK)[0]?.road?.id)
        assertNull(RoadMatch.match(r, listOf(footpath), RoadMatch.Mode.VEHICLE)[0])
        assertNull(RoadMatch.match(r, listOf(motorway, railway), RoadMatch.Mode.WALK)[0])
        assertEquals(3, RoadMatch.match(r, listOf(railway), RoadMatch.Mode.VEHICLE)[0]?.road?.id)
    }

    @Test
    fun aGoodReadingKeepsItsSideOfTheRoadAndGlidesOn() {
        val street = road(1, "major_road", 0.0 to 0.0, 1000.0 to 0.0)
        val recent = listOf(reading(100.0, 3.0, time = 0), reading(140.0, 2.0, time = 4_000, speed = 10f))
        val g = RoadMatch.glide(recent, listOf(street), now = 5_000)
        assertNotNull(g)
        assertTrue(metres(g!!.path.first(), ll(140.0, 2.0)) < 0.5)
        assertTrue(metres(g.at(8_000), ll(180.0, 2.0)) < 1.5)
        // It stops after a few seconds without news rather than racing on.
        assertTrue(metres(g.at(60_000), ll(220.0, 2.0)) < 1.5)
    }

    @Test
    fun aRoughReadingIsPulledOntoTheRoad() {
        val street = road(1, "major_road", 0.0 to 0.0, 1000.0 to 0.0)
        val recent = listOf(reading(100.0, 18.0, acc = 25f, time = 0), reading(140.0, 16.0, acc = 25f, time = 4_000, speed = 10f))
        val g = RoadMatch.glide(recent, listOf(street), now = 4_500)!!
        assertTrue(metres(g.path.first(), ll(140.0, 0.0)) < 0.5)
    }

    @Test
    fun theGlideFollowsTheRoadRoundACorner() {
        val bend = road(1, "minor_road", 0.0 to 0.0, 200.0 to 0.0, 200.0 to 300.0)
        val recent = listOf(reading(150.0, 0.0, time = 0), reading(190.0, 0.0, time = 4_000, speed = 10f))
        val g = RoadMatch.glide(recent, listOf(bend), now = 4_000)!!
        assertTrue(metres(g.at(8_000), ll(200.0, 30.0)) < 2.0)
    }

    @Test
    fun theGlideCarriesOnAcrossATileEdge() {
        // The same street cut at a tile edge, with the pieces overlapping as tiles do.
        val west = road(1, "minor_road", 0.0 to 0.0, 100.0 to 0.0)
        val east = road(2, "minor_road", 95.0 to 0.0, 400.0 to 0.0)
        val recent = listOf(reading(40.0, 0.0, time = 0), reading(80.0, 0.0, time = 4_000, speed = 10f))
        val g = RoadMatch.glide(recent, listOf(west, east), now = 4_000)!!
        assertTrue(metres(g.at(8_000), ll(120.0, 0.0)) < 2.0)
    }

    @Test
    fun noGlideWhenReadingsAreMinutesApartOrStill() {
        val street = road(1, "minor_road", 0.0 to 0.0, 1000.0 to 0.0)
        assertNull(RoadMatch.glide(listOf(reading(0.0, 0.0, time = 0), reading(150.0, 0.0, time = 90_000)), listOf(street), 91_000))
        assertNull(RoadMatch.glide(listOf(reading(0.0, 0.0, time = 0), reading(0.5, 0.0, time = 4_000)), listOf(street), 5_000))
        assertNull(RoadMatch.glide(listOf(reading(0.0, 0.0, time = 0), reading(40.0, 0.0, time = 4_000)), listOf(street), 60_000))
    }

    @Test
    fun withNoRoadItGlidesStraightOn() {
        val recent = listOf(reading(0.0, 0.0, time = 0), reading(0.0, 10.0, time = 8_000, speed = 1.25f))
        val g = RoadMatch.glide(recent, null, now = 8_000)!!
        assertTrue(metres(g.at(16_000), ll(0.0, 20.0)) < 1.0)
    }

    @Test
    fun watchLeasesAreCappedAndEnd() {
        val now = 1_000_000L
        assertEquals(0L, Watch.untilFrom("watch:0", now))
        assertEquals(now + 60_000, Watch.untilFrom("watch:${now + 60_000}", now))
        assertEquals(now + 2 * Watch.LEASE_MS, Watch.untilFrom("watch:${now + 36_000_000}", now))
        assertEquals(0L, Watch.untilFrom("watch:${now - 5}", now))
        assertNull(Watch.untilFrom("watch:soon", now))
        assertEquals(Watch.FAST_MS, Watch.gapMs(5f))
        assertEquals(Watch.WALK_MS, Watch.gapMs(null))
    }
}
