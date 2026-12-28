package app.homing.places

import app.homing.location.DriftGuard
import app.homing.location.LocationPolicy
import app.homing.map.Roads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.cos

class TraceTest {
    private val lat0 = 51.5
    private val lon0 = -0.12
    private fun ll(east: Double, north: Double) = (lat0 + north / 110_574.0) to (lon0 + east / (111_320.0 * cos(Math.toRadians(lat0))))
    private fun road(id: Int, kind: String, vararg en: Pair<Double, Double>) =
        en.map { ll(it.first, it.second) }.let { p -> Road(id, kind, p.map { it.first }.toDoubleArray(), p.map { it.second }.toDoubleArray()) }
    private fun fix(s: Int, east: Double, north: Double, acc: Float = 12f, solid: Boolean = true, speed: Float? = null) =
        ll(east, north).let { Fix(s * 1000L, it.first, it.second, acc, solid = solid, speedMps = speed) }
    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) = LocationPolicy.distanceM(a.first, a.second, b.first, b.second)
    private fun length(path: List<Pair<Double, Double>>) = path.zipWithNext().sumOf { (a, b) -> metres(a, b) }

    /** Furthest any part of [path] gets from [other]. */
    private fun strays(path: List<Pair<Double, Double>>, other: List<Pair<Double, Double>>): Double {
        fun fine(p: List<Pair<Double, Double>>) = p.zipWithNext().flatMap { (a, b) ->
            val n = (metres(a, b) / 3).toInt() + 1
            (0..n).map { i -> (a.first + (b.first - a.first) * i / n) to (a.second + (b.second - a.second) * i / n) }
        }
        val targets = fine(other)
        return fine(path).maxOf { p -> targets.minOf { metres(p, it) } }
    }

    @Test
    fun flippingBetweenTwoSpotsKeepsTheOneThatFits() {
        // Walking east, with the phone claiming to be 250 m north every other reading.
        val walk = (0..60).map { fix(it * 20, it * 25.0, 0.0) }
        for (solid in listOf(false, true)) {
            val flips = (0..58).map { fix(it * 20 + 10, 700.0, 250.0 + it % 2 * 20, solid = solid) }
            val kept = Steady.keep((walk + flips).sortedBy { it.time })
            assertTrue("solid=$solid", kept.none { it in flips })
            assertEquals(61, kept.size)
        }
    }

    @Test
    fun flipsBetweenWidelySpacedGpsGoToo() {
        val walk = (0..20).map { fix(it * 90, it * 110.0, 0.0) }
        val flips = (0..19).map { fix(it * 90 + 40, 1000.0, 400.0, acc = 25f, solid = false) }
        assertEquals(walk, Steady.keep((walk + flips).sortedBy { it.time }))
    }

    @Test
    fun realTripsAreKept() {
        // To a shop 250 m away and back on foot; out and back by car; a train after a long gap.
        val shop = (0..10).map { i -> fix(i * 60, 0.0, minOf(i, 10 - i) * 60.0, solid = false, acc = 30f) }
        assertEquals(shop, Steady.keep(shop))
        val car = (0..10).map { i -> fix(i * 60, minOf(i, 10 - i) * 700.0, 0.0, speed = if (i == 5) 0f else 12f) }
        assertEquals(car, Steady.keep(car))
        val bus = (0..12).map { i -> fix(i * 90, i * 600.0, 0.0, solid = false, acc = 60f) }
        assertEquals(bus, Steady.keep(bus))
        val train = (0..5).map { fix(it * 60, 0.0, 0.0) } + (0..5).map { fix(1500 + it * 60, 20_000.0, 0.0) }
        assertEquals(train, Steady.keep(train))
    }

    @Test
    fun gapsFollowTheStreetsNotAStraightLine() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 300.0 to 0.0), road(2, "path", 300.0 to 0.0, 300.0 to 300.0), road(3, "minor_road", -50.0 to 300.0, 600.0 to 300.0))
        val path = Trace.draw(listOf(fix(0, 20.0, 5.0), fix(200, 200.0, -8.0), fix(500, 310.0, 280.0), fix(700, 500.0, 306.0)), null, null, roads, RoadMatch.Mode.WALK)
        assertTrue(strays(path, listOf(ll(0.0, 0.0), ll(300.0, 0.0), ll(300.0, 300.0), ll(600.0, 300.0))) < 1.5)
        assertEquals(280.0 + 300 + 200, length(path), 6.0)
    }

    @Test
    fun severalSideStreetsOnOneLongStreetDontCauseDetours() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 1000.0 to 0.0)) + (1..9).map { road(it + 1, "path", it * 100.0 to 0.0, it * 100.0 to 200.0) }
        val path = Trace.draw(listOf(fix(0, 300.0, 100.0), fix(200, 500.0, 100.0)), null, null, roads, RoadMatch.Mode.WALK)
        assertEquals(400.0, length(path), 2.0)
    }

    @Test
    fun aFewMetresUpASideStreetAndBackIsLeftOut() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 400.0 to 0.0), road(2, "path", 200.0 to 0.0, 200.0 to 150.0))
        val path = Trace.draw(listOf(fix(0, 50.0, 0.0), fix(60, 120.0, 2.0), fix(115, 199.0, 30.0), fix(180, 270.0, -3.0), fix(240, 350.0, 0.0)), null, null, roads, RoadMatch.Mode.WALK)
        assertTrue(strays(path, listOf(ll(0.0, 0.0), ll(400.0, 0.0))) < 1.5)
    }

    @Test
    fun lingeringInABuildingLeavesTheStreetAndLingeringOutsideDoesnt() {
        val street = listOf(road(1, "minor_road", 0.0 to 0.0, 400.0 to 0.0))
        val shop = (0..10).map { fix(150 + it * 20, 200.0 + it % 3, 32.0) }
        val readings = listOf(fix(0, 50.0, 0.0), fix(60, 120.0, 2.0)) + shop + listOf(fix(420, 270.0, 0.0), fix(480, 350.0, 0.0))
        val inside = Trace.draw(readings, null, null, street, RoadMatch.Mode.WALK) { lat, _ -> lat > ll(0.0, 20.0).first }
        assertTrue(inside.any { metres(it, ll(201.0, 32.0)) < 3 })
        val outside = Trace.draw(readings, null, null, street, RoadMatch.Mode.WALK) { _, _ -> false }
        assertTrue(strays(outside, listOf(ll(0.0, 0.0), ll(400.0, 0.0))) < 1.5)
    }

    @Test
    fun openGroundWithNoPathStaysAsWalked() {
        val street = listOf(road(1, "minor_road", 0.0 to 0.0, 200.0 to 0.0))
        val readings = (0..8).map { fix(it * 40, it * 50.0, 200.0) }
        val path = Trace.draw(readings, null, null, street, RoadMatch.Mode.WALK)
        assertTrue(strays(path, readings.map { it.latitude to it.longitude }) < 1.0)
    }

    @Test
    fun aRoughGuessCantContradictRecentGps() {
        val guard = DriftGuard()
        fun at(m: Double, s: Int, acc: Float, speed: Float? = null) = app.homing.location.Fix(s * 1000L, 51.5 + m / 111_320.0, -0.12, acc, speed)
        assertFalse(guard.contradicts(at(0.0, 0, 8f), false, DriftGuard.GPS_WINS_MS))
        assertTrue(guard.contradicts(at(250.0, 30, 40f), true, DriftGuard.GPS_WINS_MS))
        assertFalse(guard.contradicts(at(60.0, 30, 40f), true, DriftGuard.GPS_WINS_MS))
        // GPS has had nothing to say for a while: a rough guess is better than none.
        assertFalse(guard.contradicts(at(250.0, 200, 40f), true, DriftGuard.GPS_WINS_MS))
        // On a bus by the last GPS reading, it's quite possible.
        guard.contradicts(at(0.0, 300, 8f, 9f), false, DriftGuard.GPS_WINS_MS)
        assertFalse(guard.contradicts(at(400.0, 330, 40f), true, DriftGuard.GPS_WINS_MS))
    }

    /** A morning round the shops in central Florence, with drifting GPS and a false spot that keeps flicking in. */
    @Test
    fun aDayRoundTheShopsStaysOnTheStreets() {
        val file = System.getenv("HOMING_PMTILES_FIXTURE")
        assumeTrue(file != null && File(file).exists())
        val map = Roads.of(File(file!!))!!
        val turns = listOf(43.7765 to 11.2480, 43.7731 to 11.2550, 43.7700 to 11.2545, 43.7714 to 11.2600, 43.7686 to 11.2626, 43.7731 to 11.2550, 43.7690 to 11.2520)
        val roads = map.near(turns, 600.0)!!
        val streets = Streets(roads.filter { Trace.allowed(it.kind, RoadMatch.Mode.WALK) }, 43.7731, 11.2560)
        // Corners on streets that join up with the rest.
        val middle = streets.Reach(streets.around(0.0, 0.0, 150.0), 5_000.0)
        val corners = turns.map { t -> streets.around(streets.x(t.second), streets.y(t.first), 150.0).first { middle.distance(it) != null } }
        val truth = corners.zipWithNext().flatMap { (p, q) ->
            listOf(p.x to p.y) + streets.Reach(listOf(p), 5_000.0).bends(q) + (q.x to q.y)
        }.map { streets.lat(it.second) to streets.lon(it.first) }
        for (seed in 1L..6L) {
            val r = Random(seed)
            var ex = 0.0
            var ey = 0.0
            val total = length(truth)
            val fixes = ArrayList<Fix>()
            var s = 0
            while (s * 1.3 < total) {
                val at = RoadMatch.alongPath(truth, s * 1.3)
                // Errors that drift slowly, as they do between buildings.
                ex = 0.85 * ex + r.nextGaussian() * 7
                ey = 0.85 * ey + r.nextGaussian() * 7
                if (r.nextInt(3) == 0) {
                    fixes += Fix(s * 1000L, 43.77290 + r.nextInt(2) * 0.0002, 11.25330, 20f, solid = r.nextInt(2) == 0)
                } else {
                    fixes += Fix(s * 1000L, at.first + ey / 110_574, at.second + ex / (111_320 * cos(Math.toRadians(43.77))), 15f)
                }
                s += 12
            }
            val t = System.nanoTime()
            val journey = Timeline.build(fixes, emptyList()).filterIsInstance<TimelineEntry.Journey>()
            val drawn = journey.map { Trace.draw(it.readings, it.path.first().takeIf { _ -> it.fromStop }, it.path.last().takeIf { _ -> it.toStop }, roads, RoadMatch.Mode.WALK, indoors = map::inBuilding) }
            val ms = (System.nanoTime() - t) / 1_000_000
            val before = length(fixes.map { it.latitude to it.longitude })
            val after = drawn.sumOf { length(it) }
            val off = drawn.maxOf { strays(it, truth) }
            println("SHOPS seed=$seed ms=$ms journeys=${journey.size} truth=${total.toInt()} raw=${before.toInt()} drawn=${after.toInt()} furthest=${off.toInt()}")
            System.getenv("HOMING_TRACE_OUT")?.let { out ->
                fun j(p: List<Pair<Double, Double>>) = p.joinToString(",", "[", "]") { "[${it.second},${it.first}]" }
                File(out, "trace$seed.json").writeText(
                    "{\"roads\":[${roads.joinToString(",") { d -> j(d.lat.indices.map { d.lat[it] to d.lon[it] }) }}],\"raw\":${j(fixes.map { it.latitude to it.longitude })},\"truth\":${j(truth)},\"drawn\":[${drawn.joinToString(",") { j(it) }}]}",
                )
            }
            assertTrue("seed $seed: $after for $total", after in total * 0.85..total * 1.25)
            assertTrue("seed $seed strays $off m", off < 70)
        }
    }
}
