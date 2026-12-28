package app.homing.places

import app.homing.location.LocationPolicy
import app.homing.map.Roads
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sqrt

/** How much of a walk is drawn along streets that weren't walked, at the rate readings are taken. */
class RouteTruthTest {
    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>) = LocationPolicy.distanceM(a.first, a.second, b.first, b.second)
    private fun length(p: List<Pair<Double, Double>>) = p.zipWithNext().sumOf { (a, b) -> metres(a, b) }
    private fun fine(p: List<Pair<Double, Double>>) = p.zipWithNext().flatMap { (a, b) ->
        val n = (metres(a, b) / 5).toInt() + 1
        (0 until n).map { i -> (a.first + (b.first - a.first) * i / n) to (a.second + (b.second - a.second) * i / n) }
    }

    /** Share of [path] more than 18 m from [other]. */
    private fun apart(path: List<Pair<Double, Double>>, other: List<Pair<Double, Double>>): Double {
        val o = fine(other)
        val p = fine(path)
        return p.count { a -> o.none { metres(a, it) < 18 } } / p.size.toDouble()
    }

    /** Walks through a real town's streets, read every [every] seconds with [noise] metres of error. Returns (share drawn wrong, walks with a wrong turn, walks). */
    private fun walks(roads: List<Road>, every: Int, noise: Double, rough: Boolean): Triple<Double, Int, Int> {
        var wrong = 0.0
        var bad = 0
        var n = 0
        for (seed in 1L..24L) {
            val r = Random(seed)
            // People don't always take the shortest way: some streets aren't an option to them.
            val theirs = Streets(roads.filter { r.nextInt(100) >= 22 }, 43.7731, 11.2560)
            val start = theirs.around(r.nextDouble() * 900 - 450, r.nextDouble() * 900 - 450, 200.0).firstOrNull() ?: continue
            val end = theirs.around(-start.x + r.nextDouble() * 300 - 150, -start.y + r.nextDouble() * 300 - 150, 200.0).firstOrNull() ?: continue
            val reach = theirs.Reach(listOf(start), 4_000.0)
            reach.distance(end) ?: continue
            val truth = (listOf(start.x to start.y) + reach.bends(end) + (end.x to end.y)).map { theirs.lat(it.second) to theirs.lon(it.first) }
            val total = length(truth)
            if (total < 350) continue
            val fixes = ArrayList<Fix>()
            fun read(s: Int, east: Double, north: Double, acc: Double, solid: Boolean) {
                val at = RoadMatch.alongPath(truth, s * 1.3)
                fixes += Fix(s * 1000L, at.first + north / 110_574, at.second + east / (111_320 * cos(Math.toRadians(43.77))), acc.toFloat(), solid = solid)
            }
            var ex = r.nextGaussian() * noise
            var ey = r.nextGaussian() * noise
            var s = 0
            while (s * 1.3 < total) {
                // Errors that drift over a minute or so, as between buildings.
                val keep = exp(-1 / 40.0)
                ex = keep * ex + r.nextGaussian() * noise * sqrt(1 - keep * keep)
                ey = keep * ey + r.nextGaussian() * noise * sqrt(1 - keep * keep)
                if (s % every == every / 2) read(s, ex, ey, noise * 1.5, true)
                // Now and then a Wi-Fi estimate, a street or so out.
                if (rough && s % 50 == 40) read(s, r.nextGaussian() * 30, r.nextGaussian() * 30, 35.0, false)
                s++
            }
            if (fixes.size < 2) continue
            val drawn = Trace.draw(Steady.keep(fixes), truth.first(), truth.last(), roads, RoadMatch.Mode.WALK)
            val w = apart(drawn, truth)
            wrong += w
            if (w > 0.05) bad++
            n++
        }
        return Triple(wrong / n, bad, n)
    }

    @Test
    fun walksAreDrawnAlongTheStreetsWalked() {
        val file = System.getenv("HOMING_PMTILES_FIXTURE")
        assumeTrue(file != null && File(file).exists())
        val roads = Roads.of(File(file!!))!!.near(listOf(43.7731 to 11.2560), 1100.0)!!.filter { Trace.allowed(it.kind, RoadMatch.Mode.WALK) }
        val every = (LocationPolicy.MOVING_INTERVAL_MS / 1000).toInt()
        for (rough in listOf(false, true)) for ((noise, most) in listOf(6.0 to 0.005, 12.0 to 0.03)) {
            val (wrong, bad, n) = walks(roads, every, noise, rough)
            println("ROUTES noise=$noise rough=$rough every=$every walks=$n wrong=%.1f%% bad=$bad".format(100 * wrong))
            if (System.getenv("HOMING_COMPARE") != null) walks(roads, 90, noise, rough).let { println("ROUTES   at 90 s: wrong=%.1f%% bad=${it.second}".format(100 * it.first)) }
            assertTrue("noise=$noise rough=$rough wrong=$wrong", n >= 20 && wrong <= most)
        }
    }
}
