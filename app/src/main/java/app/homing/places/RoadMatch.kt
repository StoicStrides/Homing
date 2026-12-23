package app.homing.places

import app.homing.location.LocationPolicy
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign

/** A road, path or railway line from the offline map, with its kind ("major_road", "path", "rail"…). */
class Road(val id: Int, val kind: String, val lat: DoubleArray, val lon: DoubleArray)

/**
 * Where a marker is shown at [fixTime] (the first point of [path]) and the way it's heading. Between
 * readings it moves along [path] at [speedMps], stopping after [maxMs] or at the end of the path.
 */
data class Glide(val path: List<Pair<Double, Double>>, val speedMps: Float, val fixTime: Long, val maxMs: Long) {
    fun at(now: Long): Pair<Double, Double> = RoadMatch.alongPath(path, speedMps * (now - fixTime).coerceIn(0, maxMs) / 1000.0)
}

/**
 * Fits position readings to the roads and paths they were taken along, on the phone, using the offline
 * map's lines. Each reading gets a few nearby spots on roads, and the best sequence is chosen together
 * (a Viterbi search, as in Newson and Krumm's map matching): spots close to their readings and joined by
 * a believable distance along the roads win. Readings with no road near enough stay as they are.
 */
object RoadMatch {
    enum class Mode { WALK, MIXED, VEHICLE }

    data class Reading(
        val latitude: Double,
        val longitude: Double,
        val accuracyM: Float = 15f,
        val time: Long = 0,
        val speedMps: Float? = null,
    )

    /** A reading's place on a road; [along] is metres from the road's first point. */
    class Snap(val road: Road, val along: Double, val latitude: Double, val longitude: Double, val distanceM: Double)

    /** Walking pace keeps to paths and streets; faster keeps to roads, and trains to railways. */
    fun modeFor(speedMps: Double?): Mode = when {
        speedMps == null || speedMps < 3 -> Mode.WALK
        speedMps < 8 -> Mode.MIXED
        else -> Mode.VEHICLE
    }

    /** Readings further apart than this aren't linked: the road between them can't be known. */
    private const val MAX_LINK_M = 400.0

    /** Two lines this close are joined (a junction, or the same road split at a tile edge). */
    private const val JOIN_M = 8.0
    private const val CANDIDATES = 4

    /** Cost of moving between two roads with no known join between them (in log-probability). */
    private const val UNLINKED = 3.0

    /** A glide only runs when readings come at least this often, and the latest is this fresh. */
    const val MAX_GAP_MS = 15_000L
    const val MAX_AGE_MS = 20_000L
    private const val MAX_AHEAD_M = 150.0

    fun match(readings: List<Reading>, roads: List<Road>, mode: Mode): List<Snap?> {
        if (readings.isEmpty()) return emptyList()
        val ctx = Ctx(Plane(readings[0].latitude, readings[0].longitude), roads, mode)
        return matchIn(ctx, readings).map { c ->
            c?.let { Snap(it.line.road, it.along, ctx.plane.lat(it.y), ctx.plane.lon(it.x), it.d) }
        }
    }

    /**
     * A line through [points] that follows the roads: the points in between are fitted to roads, with the
     * roads' own bends between them. The first and last points stay put, as they're the stops either end.
     */
    fun follow(points: List<Pair<Double, Double>>, roads: List<Road>, mode: Mode, accuracyM: Float = 15f): List<Pair<Double, Double>> {
        if (points.size < 3 || roads.isEmpty()) return points
        val ctx = Ctx(Plane(points[0].first, points[0].second), roads, mode)
        val inner = points.subList(1, points.size - 1).map { Reading(it.first, it.second, accuracyM) }
        val snaps = matchIn(ctx, inner)
        val p = ctx.plane
        val out = ArrayList<Pair<Double, Double>>()
        out += points.first()
        for (k in inner.indices) {
            val c = snaps[k]
            if (c == null) {
                out += inner[k].latitude to inner[k].longitude
                continue
            }
            val before = if (k > 0) snaps[k - 1] else null
            if (before != null) {
                val gc = hypot(p.x(inner[k].longitude) - p.x(inner[k - 1].longitude), p.y(inner[k].latitude) - p.y(inner[k - 1].latitude))
                if (gc <= MAX_LINK_M) for ((x, y) in via(ctx, before, c, gc)) out += p.lat(y) to p.lon(x)
            }
            out += p.lat(c.y) to p.lon(c.x)
        }
        out += points.last()
        return out
    }

    /**
     * How a marker should move until the next reading: from the latest reading (fitted to its road when the
     * reading is rough; kept as it is when it's good and close, so it stays on the right side of the road),
     * along the road in the direction of travel, or straight on with no road. Null when readings aren't
     * coming every few seconds, or nobody's moving.
     */
    fun glide(recent: List<Reading>, roads: List<Road>?, now: Long): Glide? {
        if (recent.size < 2) return null
        val last = recent.last()
        val prev = recent[recent.size - 2]
        val dt = last.time - prev.time
        if (dt <= 0 || dt > MAX_GAP_MS || now - last.time > MAX_AGE_MS) return null
        val plane = Plane(last.latitude, last.longitude)
        val hx = -plane.x(prev.longitude)
        val hy = -plane.y(prev.latitude)
        val moved = hypot(hx, hy)
        if (moved < 2.0) return null
        val speed = last.speedMps?.takeIf { it > 0.3f } ?: (moved / (dt / 1000.0)).toFloat()
        if (speed < 0.6f) return null
        val ux = hx / moved
        val uy = hy / moved
        val maxMs = if (speed >= 3f) 8_000L else 12_000L
        val ahead = min(speed * maxMs / 1000.0, MAX_AHEAD_M)
        if (roads != null) {
            val ctx = Ctx(plane, roads, modeFor(speed.toDouble()))
            val s = matchIn(ctx, recent.takeLast(6)).last()
            if (s != null) {
                val (tx, ty) = s.line.tangent(s.along)
                val dot = tx * ux + ty * uy
                if (abs(dot) >= cos(Math.toRadians(50.0))) {
                    val keep = last.accuracyM <= 10f && s.d <= 10.0
                    val ox = if (keep) -s.x else 0.0
                    val oy = if (keep) -s.y else 0.0
                    val pts = ArrayList<Pair<Double, Double>>()
                    pts += (s.x + ox) to (s.y + oy)
                    for ((x, y) in onward(ctx, s, sign(dot), ahead)) pts += (x + ox) to (y + oy)
                    if (pts.size >= 2) return Glide(pts.map { plane.lat(it.second) to plane.lon(it.first) }, speed, last.time, maxMs)
                }
            }
        }
        return Glide(
            listOf(last.latitude to last.longitude, plane.lat(uy * ahead) to plane.lon(ux * ahead)),
            speed, last.time, maxMs,
        )
    }

    /** The point [metres] along [path] (latitude, longitude), or its end. */
    fun alongPath(path: List<Pair<Double, Double>>, metres: Double): Pair<Double, Double> {
        var left = metres
        for (i in 0 until path.size - 1) {
            val a = path[i]
            val b = path[i + 1]
            val seg = LocationPolicy.distanceM(a.first, a.second, b.first, b.second)
            if (seg > 0 && seg >= left) {
                val t = left / seg
                return (a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t)
            }
            left -= seg
        }
        return path.last()
    }

    // --- Internals: everything in flat metres around a reference point. ---

    private class Plane(val lat0: Double, val lon0: Double) {
        val kx = 111_320.0 * cos(Math.toRadians(lat0))
        val ky = 110_574.0
        fun x(lon: Double) = (lon - lon0) * kx
        fun y(lat: Double) = (lat - lat0) * ky
        fun lat(y: Double) = lat0 + y / ky
        fun lon(x: Double) = lon0 + x / kx
    }

    private class Line(val road: Road, plane: Plane) {
        val n = road.lat.size
        val x = DoubleArray(n) { plane.x(road.lon[it]) }
        val y = DoubleArray(n) { plane.y(road.lat[it]) }
        val cum = DoubleArray(n).also { c -> for (i in 1 until n) c[i] = c[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
        val minX = x.min()
        val maxX = x.max()
        val minY = y.min()
        val maxY = y.max()
        val length get() = cum[n - 1]

        fun near(px: Double, py: Double, r: Double) = px >= minX - r && px <= maxX + r && py >= minY - r && py <= maxY + r

        private fun seg(along: Double): Int {
            var lo = 0
            var hi = n - 2
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (cum[mid] <= along) lo = mid else hi = mid - 1
            }
            return lo
        }

        fun point(along: Double): Pair<Double, Double> {
            val i = seg(along)
            val l = cum[i + 1] - cum[i]
            val t = if (l > 0) ((along - cum[i]) / l).coerceIn(0.0, 1.0) else 0.0
            return (x[i] + (x[i + 1] - x[i]) * t) to (y[i] + (y[i + 1] - y[i]) * t)
        }

        fun tangent(along: Double): Pair<Double, Double> {
            val i = seg(along)
            val dx = x[i + 1] - x[i]
            val dy = y[i + 1] - y[i]
            val l = hypot(dx, dy)
            return if (l > 0) (dx / l) to (dy / l) else 1.0 to 0.0
        }

        /** The line's own vertices strictly between two distances along it, in travel order. */
        fun between(from: Double, to: Double): List<Pair<Double, Double>> {
            val out = ArrayList<Pair<Double, Double>>()
            if (to > from) {
                for (i in 0 until n) if (cum[i] > from && cum[i] < to) out += x[i] to y[i]
            } else {
                for (i in n - 1 downTo 0) if (cum[i] < from && cum[i] > to) out += x[i] to y[i]
            }
            return out
        }
    }

    private class Cand(val line: Line, val along: Double, val x: Double, val y: Double, val d: Double)

    private class Join(val alongA: Double, val alongB: Double, val gap: Double)

    private class Ctx(val plane: Plane, roads: List<Road>, val mode: Mode) {
        val lines = roads.filter { it.lat.size >= 2 && allowed(it.kind, mode) }.map { Line(it, plane) }
        private val joins = HashMap<Long, Join?>()

        fun join(a: Line, b: Line): Join? {
            val key = (a.road.id.toLong() shl 32) or (b.road.id.toLong() and 0xffffffffL)
            if (joins.containsKey(key)) return joins[key]
            return closest(a, b).also { joins[key] = it }
        }
    }

    private fun allowed(kind: String, mode: Mode) = when (mode) {
        Mode.WALK -> kind != "highway" && kind != "rail"
        Mode.MIXED -> kind != "rail"
        Mode.VEHICLE -> kind != "path"
    }

    private fun radius(accuracyM: Float, mode: Mode): Double = when (mode) {
        Mode.WALK -> (12f + accuracyM).coerceAtMost(40f)
        Mode.MIXED -> (15f + accuracyM).coerceAtMost(50f)
        Mode.VEHICLE -> (15f + 1.5f * accuracyM).coerceAtMost(60f)
    }.toDouble()

    private fun emission(c: Cand, accuracyM: Float): Double {
        val sigma = accuracyM.coerceIn(5f, 20f)
        val z = c.d / sigma
        // Roads are likelier than railway lines when both are near.
        return -0.5 * z * z - if (c.line.road.kind == "rail") 0.7 else 0.0
    }

    private fun candidates(ctx: Ctx, px: Double, py: Double, r: Double): List<Cand> {
        val found = ArrayList<Cand>()
        for (line in ctx.lines) {
            if (!line.near(px, py, r)) continue
            var bd = Double.MAX_VALUE
            var ba = 0.0
            var bx = 0.0
            var by = 0.0
            for (i in 0 until line.n - 1) {
                val ax = line.x[i]
                val ay = line.y[i]
                val dx = line.x[i + 1] - ax
                val dy = line.y[i + 1] - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 > 0) (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                val qx = ax + dx * t
                val qy = ay + dy * t
                val d = hypot(px - qx, py - qy)
                if (d < bd) {
                    bd = d
                    ba = line.cum[i] + t * (line.cum[i + 1] - line.cum[i])
                    bx = qx
                    by = qy
                }
            }
            if (bd <= r) found += Cand(line, ba, bx, by, bd)
        }
        return found.sortedBy { it.d }.take(CANDIDATES)
    }

    private fun matchIn(ctx: Ctx, readings: List<Reading>): List<Cand?> {
        val n = readings.size
        val px = DoubleArray(n) { ctx.plane.x(readings[it].longitude) }
        val py = DoubleArray(n) { ctx.plane.y(readings[it].latitude) }
        val cands = List(n) { candidates(ctx, px[it], py[it], radius(readings[it].accuracyM, ctx.mode)) }
        val out = arrayOfNulls<Cand>(n)
        var i = 0
        while (i < n) {
            if (cands[i].isEmpty()) {
                i++
                continue
            }
            var j = i
            while (j + 1 < n && cands[j + 1].isNotEmpty() && hypot(px[j + 1] - px[j], py[j + 1] - py[j]) <= MAX_LINK_M) j++
            // Viterbi over readings i..j.
            var score = DoubleArray(cands[i].size) { emission(cands[i][it], readings[i].accuracyM) }
            val back = ArrayList<IntArray>()
            for (k in i + 1..j) {
                val prev = cands[k - 1]
                val cur = cands[k]
                val gc = hypot(px[k] - px[k - 1], py[k] - py[k - 1])
                val beta = 6.0 + 0.2 * gc
                val next = DoubleArray(cur.size)
                val bp = IntArray(cur.size)
                for (c in cur.indices) {
                    var best = Double.NEGATIVE_INFINITY
                    var arg = 0
                    for (p in prev.indices) {
                        val route = route(ctx, prev[p], cur[c])
                        val t = if (route != null) -abs(route - gc) / beta else -(UNLINKED + gc / (4 * beta))
                        val s = score[p] + t
                        if (s > best) {
                            best = s
                            arg = p
                        }
                    }
                    next[c] = best + emission(cur[c], readings[k].accuracyM)
                    bp[c] = arg
                }
                score = next
                back += bp
            }
            var c = score.indices.maxBy { score[it] }
            out[j] = cands[j][c]
            for (k in j downTo i + 1) {
                c = back[k - i - 1][c]
                out[k - 1] = cands[k - 1][c]
            }
            i = j + 1
        }
        return out.toList()
    }

    /** Distance along the roads from one spot to another, if they're on the same or joined lines. */
    private fun route(ctx: Ctx, a: Cand, b: Cand): Double? {
        if (a.line === b.line) return abs(b.along - a.along)
        val j = ctx.join(a.line, b.line) ?: return null
        return abs(a.along - j.alongA) + j.gap + abs(b.along - j.alongB)
    }

    /** The road's own shape between two matched spots, or nothing if the way round is implausible. */
    private fun via(ctx: Ctx, a: Cand, b: Cand, gc: Double): List<Pair<Double, Double>> {
        val route = route(ctx, a, b) ?: return emptyList()
        if (route > 2.5 * gc + 50) return emptyList()
        if (a.line === b.line) return a.line.between(a.along, b.along)
        val j = ctx.join(a.line, b.line) ?: return emptyList()
        return a.line.between(a.along, j.alongA) + a.line.point(j.alongA) + b.line.point(j.alongB) + b.line.between(j.alongB, b.along)
    }

    /** Points [metres] onward from [s] along its road in direction [dir], carrying on across a tile edge. */
    private fun onward(ctx: Ctx, s: Cand, dir: Double, metres: Double): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var line = s.line
        var along = s.along
        var sign = dir
        var left = metres
        repeat(4) {
            val end = (along + sign * left).coerceIn(0.0, line.length)
            out += line.between(along, end)
            out += line.point(end)
            left -= abs(end - along)
            if (left < 5) return out
            // Ran off the end of this piece: carry on along a line that continues the same way.
            val (ex, ey) = line.point(end)
            val (tx, ty) = line.tangent(end).let { (a, b) -> (a * sign) to (b * sign) }
            val next = candidates(ctx, ex, ey, 3.0).filter { it.line !== line }.firstNotNullOfOrNull { c ->
                val (nx, ny) = c.line.tangent(c.along)
                val dot = nx * tx + ny * ty
                if (abs(dot) >= cos(Math.toRadians(30.0))) c to sign(dot) else null
            } ?: return out
            line = next.first.line
            along = next.first.along
            sign = next.second
        }
        return out
    }

    /** The closest approach of two lines, if within [JOIN_M]. */
    private fun closest(a: Line, b: Line): Join? {
        if (a.maxX < b.minX - JOIN_M || b.maxX < a.minX - JOIN_M || a.maxY < b.minY - JOIN_M || b.maxY < a.minY - JOIN_M) return null
        var best: Join? = null
        val r = DoubleArray(3)
        for (i in 0 until a.n - 1) {
            for (k in 0 until b.n - 1) {
                segmentDistance(a.x[i], a.y[i], a.x[i + 1], a.y[i + 1], b.x[k], b.y[k], b.x[k + 1], b.y[k + 1], r)
                if (r[0] <= JOIN_M && (best == null || r[0] < best.gap)) {
                    best = Join(
                        a.cum[i] + r[1] * (a.cum[i + 1] - a.cum[i]),
                        b.cum[k] + r[2] * (b.cum[k + 1] - b.cum[k]),
                        r[0],
                    )
                    if (r[0] == 0.0) return best
                }
            }
        }
        return best
    }

    /** Distance between segments AB and CD into [out] as (distance, position on AB 0..1, position on CD 0..1). */
    private fun segmentDistance(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double,
        out: DoubleArray,
    ) {
        val rx = bx - ax
        val ry = by - ay
        val sx = dx - cx
        val sy = dy - cy
        val den = rx * sy - ry * sx
        if (abs(den) > 1e-12) {
            val t = ((cx - ax) * sy - (cy - ay) * sx) / den
            val u = ((cx - ax) * ry - (cy - ay) * rx) / den
            if (t in 0.0..1.0 && u in 0.0..1.0) {
                out[0] = 0.0
                out[1] = t
                out[2] = u
                return
            }
        }
        out[0] = Double.MAX_VALUE
        fun onto(px: Double, py: Double, qx: Double, qy: Double, vx: Double, vy: Double): Pair<Double, Double> {
            val l2 = vx * vx + vy * vy
            val t = if (l2 > 0) (((px - qx) * vx + (py - qy) * vy) / l2).coerceIn(0.0, 1.0) else 0.0
            return hypot(px - (qx + vx * t), py - (qy + vy * t)) to t
        }
        onto(ax, ay, cx, cy, sx, sy).let { (d, u) -> if (d < out[0]) { out[0] = d; out[1] = 0.0; out[2] = u } }
        onto(bx, by, cx, cy, sx, sy).let { (d, u) -> if (d < out[0]) { out[0] = d; out[1] = 1.0; out[2] = u } }
        onto(cx, cy, ax, ay, rx, ry).let { (d, t) -> if (d < out[0]) { out[0] = d; out[1] = t; out[2] = 0.0 } }
        onto(dx, dy, ax, ay, rx, ry).let { (d, t) -> if (d < out[0]) { out[0] = d; out[1] = t; out[2] = 1.0 } }
    }
}
