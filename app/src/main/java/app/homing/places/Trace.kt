package app.homing.places

import app.homing.location.LocationPolicy
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Picks the readings that make one believable track. Between tall buildings a phone can report two spots
 * a few streets apart, turn and turn about, each looking fine by itself. So the whole track is judged at
 * once: keep as many readings as possible, but every leg nobody could have walked in the time costs, and
 * so does going back and forth. The set with the best balance wins (dynamic programming), which leaves
 * out whichever of the two spots fits the rest of the track worse.
 */
object Steady {
    private const val WALK_MPS = 1.8

    /** How many readings in a row can be left out. */
    private const val LOOK_BACK = 60

    fun keep(points: List<Fix>): List<Fix> {
        if (points.size < 3) return points
        val best = DoubleArray(points.size)
        val back = IntArray(points.size) { -1 }
        for (i in points.indices) {
            val worth = worth(points, i)
            best[i] = worth
            for (j in i - 1 downTo max(0, i - LOOK_BACK)) {
                val s = best[j] + worth - cost(points[j], points[i])
                if (s > best[i]) {
                    best[i] = s
                    back[i] = j
                }
            }
        }
        var i = best.indices.maxBy { best[it] }
        val out = ArrayList<Fix>()
        while (i >= 0) {
            out += points[i]
            i = back[i]
        }
        return out.asReversed()
    }

    private fun worth(points: List<Fix>, i: Int): Double {
        val p = points[i]
        if (p.corrected) return 20.0
        if (p.solid) return 1.0
        // The same rough estimate over and over is one guess repeated, not more evidence.
        val repeated = (max(0, i - 3) until i).any { j ->
            !points[j].solid && LocationPolicy.distanceM(p.latitude, p.longitude, points[j].latitude, points[j].longitude) < 3
        }
        return if (repeated) 0.15 else 0.5
    }

    private fun cost(a: Fix, b: Fix): Double {
        if (a.corrected || b.corrected) return 0.0
        val d = LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)
        val seconds = max(1.0, (b.time - a.time) / 1000.0)
        val doubt = min(a.accuracyM, 50f) + min(b.accuracyM, 50f)
        val back = 0.1 * min(d, 300.0) / 100
        val speed = max(a.speedMps ?: 0f, b.speedMps ?: 0f)
        // On something with wheels, by the phone's own measure of speed.
        if (speed >= 3 && d - doubt <= 1.5 * speed * seconds) return back
        val extra = d - doubt - WALK_MPS * seconds
        if (extra <= 0) return back
        // The longer between readings, the likelier it was a bus or a train.
        val doubtful = seconds / 45
        return back + min(4.0, 0.5 + extra / 100) * exp(-doubtful * doubtful)
    }
}

/**
 * Draws a journey along the streets. Readings are gathered into steps, each step gets a few nearby spots
 * on streets, and the sequence that fits best is chosen together, comparing distances along the streets
 * with distances between readings (hidden Markov map matching). Gaps are filled by the way along the
 * streets, never straight through buildings. The line only leaves the streets for somewhere they
 * lingered inside a building, or across open ground with no path.
 */
object Trace {
    private const val LINGER_MS = 2 * 60_000L
    private const val LINGER_M = 35.0
    private const val GROUP_M = 20.0
    private const val GROUP_MS = 30_000L
    private const val CANDIDATES = 5

    /** Further apart than this the streets in between can't be known. */
    private const val MAX_GAP_M = 1_500.0
    private const val ANCHOR_M = 120.0

    /** One or more readings together. [inside]: a stop, drawn where it is rather than on the street. */
    private class Step(val x: Double, val y: Double, val accuracyM: Double, val start: Long, val end: Long, val inside: Boolean)

    fun allowed(kind: String, mode: RoadMatch.Mode) = when (mode) {
        RoadMatch.Mode.WALK -> kind != "highway" && kind != "rail"
        RoadMatch.Mode.MIXED -> kind != "rail"
        RoadMatch.Mode.VEHICLE -> kind != "path"
    }

    /**
     * [from] and [to] are the stops either end, if there are any. [indoors] says whether a spot is in a
     * building. Returns the line as (latitude, longitude).
     */
    fun draw(
        readings: List<Fix>,
        from: Pair<Double, Double>?,
        to: Pair<Double, Double>?,
        roads: List<Road>,
        mode: RoadMatch.Mode,
        indoors: (Double, Double) -> Boolean = { _, _ -> false },
    ): List<Pair<Double, Double>> {
        val origin = from ?: readings.firstOrNull()?.let { it.latitude to it.longitude } ?: return listOfNotNull(from, to)
        val streets = Streets(roads.filter { allowed(it.kind, mode) }, origin.first, origin.second)
        fun stop(p: Pair<Double, Double>) = Step(streets.x(p.second), streets.y(p.first), 30.0, 0, 0, true)
        val steps = listOfNotNull(from?.let(::stop)) +
            gather(readings, streets) { x, y -> indoors(streets.lat(y), streets.lon(x)) } +
            listOfNotNull(to?.let(::stop))
        val spots = match(steps, streets, mode)
        val line = join(steps, spots, streets)
        return line.map { (x, y) -> streets.lat(y) to streets.lon(x) }
    }

    private fun gather(readings: List<Fix>, streets: Streets, indoors: (Double, Double) -> Boolean): List<Step> {
        val out = ArrayList<Step>()
        val x = DoubleArray(readings.size) { streets.x(readings[it].longitude) }
        val y = DoubleArray(readings.size) { streets.y(readings[it].latitude) }
        fun group(i: Int, radius: Double, longest: Long): Pair<Int, Step> {
            var w = 0.0
            var mx = 0.0
            var my = 0.0
            var acc = 0.0
            var j = i
            while (j < readings.size) {
                if (j > i && (hypot(x[j] - mx, y[j] - my) > radius || readings[j].time - readings[i].time > longest)) break
                val a = readings[j].accuracyM.toDouble().coerceAtLeast(5.0)
                val wj = 1 / (a * a)
                w += wj
                mx += (x[j] - mx) * wj / w
                my += (y[j] - my) * wj / w
                acc += a
                j++
            }
            return j to Step(mx, my, acc / (j - i), readings[i].time, readings[j - 1].time, false)
        }
        var i = 0
        while (i < readings.size) {
            val (after, stay) = group(i, LINGER_M, Long.MAX_VALUE)
            if (stay.end - stay.start >= LINGER_MS) {
                out += Step(stay.x, stay.y, stay.accuracyM, stay.start, stay.end, indoors(stay.x, stay.y))
                i = after
            } else {
                val (next, step) = group(i, GROUP_M, GROUP_MS)
                out += step
                i = next
            }
        }
        return out
    }

    private fun radius(step: Step, mode: RoadMatch.Mode) = when {
        step.inside -> ANCHOR_M
        mode == RoadMatch.Mode.VEHICLE -> (15 + 1.5 * step.accuracyM).coerceAtMost(60.0)
        else -> (25 + step.accuracyM).coerceAtMost(60.0)
    }

    private fun emission(step: Step, spot: Streets.Spot): Double {
        val z = spot.distance / if (step.inside) 40.0 else step.accuracyM.coerceIn(8.0, 25.0)
        return -0.5 * z * z - if (spot.rail) 0.7 else 0.0
    }

    private fun limit(gap: Double) = 2 * gap + 150

    private fun match(steps: List<Step>, streets: Streets, mode: RoadMatch.Mode): List<Streets.Spot?> {
        val options = steps.map { s -> streets.around(s.x, s.y, radius(s, mode)).take(CANDIDATES) }
        val out = arrayOfNulls<Streets.Spot>(steps.size)
        var i = 0
        while (i < steps.size) {
            if (options[i].isEmpty()) {
                i++
                continue
            }
            var score = options[i].map { emission(steps[i], it) }
            val back = ArrayList<IntArray>()
            var j = i
            while (j + 1 < steps.size && options[j + 1].isNotEmpty()) {
                val gap = hypot(steps[j + 1].x - steps[j].x, steps[j + 1].y - steps[j].y)
                if (gap > MAX_GAP_M) break
                val reach = options[j].map { streets.Reach(listOf(it), limit(gap)) }
                val from = IntArray(options[j + 1].size)
                score = options[j + 1].mapIndexed { c, spot ->
                    var best = Double.NEGATIVE_INFINITY
                    for (p in reach.indices) {
                        val way = reach[p].distance(spot)
                        val s = score[p] + if (way != null) -abs(way - gap) / (10 + 0.25 * gap) else -(5 + gap / 50)
                        if (s > best) {
                            best = s
                            from[c] = p
                        }
                    }
                    best + emission(steps[j + 1], spot)
                }
                back += from
                j++
            }
            var c = score.indices.maxBy { score[it] }
            for (k in j downTo i) {
                out[k] = options[k][c]
                if (k > i) c = back[k - i - 1][c]
            }
            i = j + 1
        }
        return out.toList()
    }

    private fun join(steps: List<Step>, matched: List<Streets.Spot?>, streets: Streets): List<Pair<Double, Double>> {
        val use = BooleanArray(steps.size) { true }
        // A moment with no street near, between two that have one, is a stray: go past it along the street.
        var k = 0
        while (k < steps.size) {
            if (matched[k] != null || steps[k].inside) {
                k++
                continue
            }
            var e = k
            while (e + 1 < steps.size && matched[e + 1] == null && !steps[e + 1].inside) e++
            if (k > 0 && e < steps.lastIndex && matched[k - 1] != null && matched[e + 1] != null && steps[e].end - steps[k].start < 60_000) {
                for (m in k..e) use[m] = false
            }
            k = e + 1
        }
        // So is a few metres up a side street and straight back.
        fun way(a: Int, b: Int): Double? {
            val p = matched[a] ?: return null
            val q = matched[b] ?: return null
            return streets.Reach(listOf(p), limit(hypot(steps[b].x - steps[a].x, steps[b].y - steps[a].y)) + 100).distance(q)
        }
        for (m in 1 until steps.lastIndex) {
            if (steps[m].inside || !use[m - 1] || !use[m] || !use[m + 1]) continue
            val direct = way(m - 1, m + 1) ?: continue
            val detour = (way(m - 1, m) ?: continue) + (way(m, m + 1) ?: continue) - direct
            if (detour in 5.0..90.0) use[m] = false
        }

        val out = ArrayList<Pair<Double, Double>>()
        fun add(x: Double, y: Double) {
            val last = out.lastOrNull()
            if (last == null || hypot(last.first - x, last.second - y) > 0.5) out += x to y
        }
        var last = -1
        for (m in steps.indices) {
            if (!use[m]) continue
            val step = steps[m]
            val spot = matched[m]
            val before = if (last >= 0) matched[last] else null
            if (spot != null && before != null) {
                val gap = hypot(step.x - steps[last].x, step.y - steps[last].y)
                if (steps[last].inside) add(before.x, before.y)
                if (gap <= MAX_GAP_M) streets.Reach(listOf(before), limit(gap)).bends(spot).forEach { add(it.first, it.second) }
                add(spot.x, spot.y)
            } else if (spot != null && !step.inside) {
                add(spot.x, spot.y)
            }
            if (step.inside || spot == null) add(step.x, step.y)
            last = m
        }
        return out
    }
}
