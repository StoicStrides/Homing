package app.homing.places

import app.homing.location.LocationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class ClosedRoadsTest {
    private val lat0 = 51.5
    private val lon0 = -0.12
    private fun ll(east: Double, north: Double) = (lat0 + north / 110_574.0) to (lon0 + east / (111_320.0 * cos(Math.toRadians(lat0))))
    private fun road(id: Int, kind: String, vararg en: Pair<Double, Double>) =
        en.map { ll(it.first, it.second) }.let { p -> Road(id, kind, p.map { it.first }.toDoubleArray(), p.map { it.second }.toDoubleArray()) }
    private fun fix(s: Int, east: Double, north: Double, acc: Float = 8f, solid: Boolean = true) =
        ll(east, north).let { Fix(s * 1000L, it.first, it.second, acc, solid = solid) }
    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) = LocationPolicy.distanceM(a.first, a.second, b.first, b.second)
    private fun length(path: List<Pair<Double, Double>>) = path.zipWithNext().sumOf { (a, b) -> metres(a, b) }

    /** A block: the short way along the bottom, the long way over the top, with pavements beside the bottom street. */
    private val block = listOf(
        road(1, "minor_road", 0.0 to 0.0, 200.0 to 0.0),
        road(2, "path", 0.0 to 7.0, 200.0 to 7.0),
        road(3, "path", 0.0 to -7.0, 200.0 to -7.0),
        road(4, "minor_road", 0.0 to -7.0, 0.0 to 120.0),
        road(5, "minor_road", 0.0 to 120.0, 200.0 to 120.0),
        road(6, "minor_road", 200.0 to 120.0, 200.0 to -7.0),
        road(7, "minor_road", 100.0 to 120.0, 100.0 to 260.0),
    )

    private fun way(roads: List<Road>, from: Pair<Double, Double>, to: Pair<Double, Double>): Double? {
        val s = Streets(roads, lat0, lon0)
        val a = s.around(s.x(from.second), s.y(from.first), 10.0).first()
        val b = s.around(s.x(to.second), s.y(to.first), 10.0).first()
        return s.Reach(listOf(a), 2_000.0).distance(b)
    }

    @Test
    fun nothingGoesThroughAClosedRoadOrAlongItsPavements() {
        val a = ll(0.0, 0.0)
        val b = ll(200.0, 0.0)
        assertEquals(200.0, way(block, a, b)!!, 2.0)
        assertEquals(440.0, way(ClosedRoads.cut(block, listOf(ll(100.0, 0.0))), a, b)!!, 4.0)
        // Marked on a pavement rather than the middle of the street, it's the same.
        assertEquals(440.0, way(ClosedRoads.cut(block, listOf(ll(100.0, 7.0))), a, b)!!, 4.0)
    }

    @Test
    fun bothEndsStayUsableAndCrossingStreetsStayOpen() {
        val cut = ClosedRoads.cut(block, listOf(ll(100.0, 0.0)))
        assertEquals(70.0, way(cut, ll(0.0, 0.0), ll(70.0, 0.0))!!, 2.0)
        // Closing the top street right by a junction leaves the street it meets there open.
        val top = ClosedRoads.cut(block, listOf(ll(108.0, 120.0)))
        assertEquals(120.0, way(top, ll(100.0, 130.0), ll(100.0, 250.0))!!, 2.0)
        assertEquals(1, top.count { it.id == 7 })
    }

    @Test
    fun bendsAndSharedPointsAreCutCleanly() {
        val bend = road(1, "path", 0.0 to 0.0, 50.0 to 0.0, 60.0 to 3.0, 70.0 to 8.0, 80.0 to 20.0, 80.0 to 100.0)
        val cut = ClosedRoads.cut(listOf(bend), listOf(ll(60.0, 3.0)))
        assertEquals(2, cut.size)
        assertTrue(cut.all { it.lat.size >= 2 })
        assertNull(way(cut, ll(10.0, 0.0), ll(80.0, 90.0)))
        // One at the very end only shortens it.
        val end = ClosedRoads.cut(listOf(road(1, "path", 0.0 to 0.0, 100.0 to 0.0)), listOf(ll(100.0, 0.0)))
        assertEquals(82.0, length(end.single().let { r -> r.lat.indices.map { r.lat[it] to r.lon[it] } }), 0.5)
        // A road that's all within the closure goes altogether.
        assertEquals(0, ClosedRoads.cut(listOf(road(1, "path", 0.0 to 0.0, 10.0 to 0.0)), listOf(ll(5.0, 0.0))).size)
    }

    @Test
    fun closuresAwayFromAnyStreetAndRailwaysChangeNothing() {
        assertSame(block, ClosedRoads.cut(block, emptyList()))
        assertEquals(block, ClosedRoads.cut(block, listOf(ll(100.0, 50.0), ll(5_000.0, 0.0))))
        val rail = listOf(road(1, "rail", 0.0 to 0.0, 200.0 to 0.0))
        assertEquals(rail, ClosedRoads.cut(rail, listOf(ll(100.0, 0.0))))
        assertNull(ClosedRoads.streetAt(rail, ll(100.0, 2.0).first, ll(100.0, 2.0).second))
    }

    @Test
    fun aTapPicksTheNearestStreet() {
        val tap = ll(40.0, 15.0)
        assertEquals(0.0, metres(ll(40.0, 7.0), ClosedRoads.streetAt(block, tap.first, tap.second)!!), 0.5)
        val nowhere = ll(50.0, 60.0)
        assertNull(ClosedRoads.streetAt(block, nowhere.first, nowhere.second))
    }

    @Test
    fun aWalkRoundAClosedRoadIsDrawnTheWayItWasWalked() {
        // Home at one end, the first reading only once back on the street at the other: 440 m in between.
        val home = ll(-5.0, 0.0)
        val zone = Zone("home", "Home", home.first, home.second, 40)
        val readings = listOf(fix(0, -10.0, 6.0), fix(400, 205.0, 0.0), fix(430, 205.0, 38.0))
        val cut = ClosedRoads.cut(block, listOf(ll(100.0, 0.0)))
        val open = Trace.draw(readings, home, null, block, RoadMatch.Mode.WALK, fromZone = zone)
        val shut = Trace.draw(readings, home, null, cut, RoadMatch.Mode.WALK, fromZone = zone)
        assertTrue("open ${length(open)}", length(open) < 280)
        assertTrue("shut ${length(shut)}", length(shut) in 400.0..520.0)
        val middle = ll(100.0, 0.0)
        assertTrue(shut.zipWithNext().none { (a, b) -> (0..20).any { t -> metres(middle, (a.first + (b.first - a.first) * t / 20) to (a.second + (b.second - a.second) * t / 20)) < 15 } })
    }

    @Test
    fun waitingAtHomeDoesntDrawLinesThroughTheHouses() {
        val home = ll(100.0, 40.0)
        val zone = Zone("home", "Home", home.first, home.second, 60)
        // Drifting about the house for a while, then out to the street and along it.
        val drift = listOf(fix(0, 130.0, 70.0), fix(60, 75.0, 60.0), fix(120, 140.0, 45.0), fix(180, 102.0, 44.0), fix(200, 80.0, 75.0, acc = 40f, solid = false))
        val walk = (0..5).map { fix(230 + it * 30, 100.0 + it * 38.0, 2.0) }
        val roads = listOf(road(1, "minor_road", -200.0 to 0.0, 500.0 to 0.0))
        val path = Trace.draw(drift + walk, home, null, roads, RoadMatch.Mode.WALK, indoors = { _, _ -> true }, fromZone = zone)
        // From the door straight to the street, and along.
        assertEquals(40.0 + 190.0, length(path), 25.0)
        // The same on the way back.
        val back = (walk.reversed() + drift).mapIndexed { i, f -> f.copy(time = i * 30_000L) }
        assertEquals(40.0 + 190.0, length(Trace.draw(back, null, home, roads, RoadMatch.Mode.WALK, indoors = { _, _ -> true }, toZone = zone)), 25.0)
    }

    @Test
    fun roughEstimatesBetweenGoodReadingsDontPullTheLineOffTheStreet() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 600.0 to 0.0), road(2, "path", 0.0 to 45.0, 600.0 to 45.0)) +
            (0..6).map { road(10 + it, "path", it * 100.0 to 0.0, it * 100.0 to 45.0) }
        val good = (0..14).map { fix(it * 30, it * 39.0, 2.0) }
        val rough = (0..13).map { fix(it * 30 + 15, it * 39.0 + 20, 45.0, acc = 25f, solid = false) }
        val path = Trace.draw((good + rough).sortedBy { it.time }, null, null, roads, RoadMatch.Mode.WALK)
        assertEquals(14 * 39.0, length(path), 10.0)
    }
}
