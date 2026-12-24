package app.homing.places

import app.homing.location.LocationPolicy
import java.util.PriorityQueue
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Walking distances to one destination along the offline map's streets and paths. The whole neighbourhood
 * is worked out once, outwards from the destination, so asking from anywhere after that is quick.
 */
class WayTo(roads: List<Road>, destinationLat: Double, destinationLon: Double) {
    private val lat0 = destinationLat
    private val lon0 = destinationLon
    private val kx = 111_320.0 * cos(Math.toRadians(lat0))
    private val ky = 110_574.0

    // Every road vertex is a node; segment i joins nodes a[i] and b[i].
    private val x: DoubleArray
    private val y: DoubleArray
    private val a: IntArray
    private val b: IntArray
    private val cells = HashMap<Long, IntArray>()
    private val toGo: DoubleArray

    init {
        val lines = roads.filter { it.lat.size >= 2 && it.kind != "highway" && it.kind != "rail" }
        val nodes = lines.sumOf { it.lat.size }
        val segments = nodes - lines.size
        x = DoubleArray(nodes)
        y = DoubleArray(nodes)
        a = IntArray(segments)
        b = IntArray(segments)
        val lineOf = IntArray(segments)
        var n = 0
        var s = 0
        lines.forEachIndexed { index, road ->
            for (i in road.lat.indices) {
                x[n] = (road.lon[i] - lon0) * kx
                y[n] = (road.lat[i] - lat0) * ky
                if (i > 0) {
                    a[s] = n - 1
                    b[s] = n
                    lineOf[s++] = index
                }
                n++
            }
        }
        val building = HashMap<Long, IntList>()
        for (i in 0 until segments) eachCell(x[a[i]], y[a[i]], x[b[i]], y[b[i]], JOIN_M) { building.getOrPut(it) { IntList() }.add(i) }
        building.forEach { (k, v) -> cells[k] = v.toArray() }

        val edges = Edges(nodes)
        for (i in 0 until segments) edges.add(a[i], b[i], length(i))
        // Roads meet where a vertex of one lies on another, or where two cross.
        val seen = HashSet<Long>()
        for (i in 0 until segments) {
            for (cell in cellsOf(i)) {
                for (j in cells[cell] ?: continue) {
                    if (j <= i || lineOf[i] == lineOf[j] || !seen.add(i.toLong() * segments + j)) continue
                    join(i, j, edges)
                }
            }
        }

        toGo = DoubleArray(nodes) { Double.MAX_VALUE }
        val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        // Start from every street close by: the very nearest can be a courtyard path joined to nothing.
        val close = around(0.0, 0.0, MAX_DESTINATION_M)
        val nearest = close.minOfOrNull { it.third } ?: 0.0
        for ((i, t, d) in close) {
            if (d > nearest + 40) continue
            for ((node, w) in listOf(a[i] to d + t * length(i), b[i] to d + (1 - t) * length(i))) {
                if (w < toGo[node]) {
                    toGo[node] = w
                    queue += w to node
                }
            }
        }
        while (queue.isNotEmpty()) {
            val (d, node) = queue.poll()!!
            if (d > toGo[node]) continue
            edges.each(node) { other, w ->
                if (d + w < toGo[other]) {
                    toGo[other] = d + w
                    queue += toGo[other] to other
                }
            }
        }
    }

    /** Metres to walk from here, or null if no street here leads there on the part of the map that was read. */
    fun distance(lat: Double, lon: Double): Double? {
        val px = (lon - lon0) * kx
        val py = (lat - lat0) * ky
        val straight = hypot(px, py)
        if (straight < 60) return straight
        val (i, t, d) = around(px, py, MAX_FROM_M).filter { toGo[a[it.first]] < Double.MAX_VALUE }.minByOrNull { it.third } ?: return null
        return max(d + min(toGo[a[i]] + t * length(i), toGo[b[i]] + (1 - t) * length(i)), straight)
    }

    private fun length(i: Int) = hypot(x[b[i]] - x[a[i]], y[b[i]] - y[a[i]])

    private fun join(i: Int, j: Int, edges: Edges) {
        for ((node, seg) in listOf(a[i] to j, b[i] to j, a[j] to i, b[j] to i)) {
            val (t, d) = onto(x[node], y[node], seg)
            if (d <= JOIN_M) {
                edges.add(node, a[seg], d + t * length(seg))
                edges.add(node, b[seg], d + (1 - t) * length(seg))
                return
            }
        }
        val rx = x[b[i]] - x[a[i]]
        val ry = y[b[i]] - y[a[i]]
        val sx = x[b[j]] - x[a[j]]
        val sy = y[b[j]] - y[a[j]]
        val den = rx * sy - ry * sx
        if (den == 0.0) return
        val qx = x[a[j]] - x[a[i]]
        val qy = y[a[j]] - y[a[i]]
        val t = (qx * sy - qy * sx) / den
        val u = (qx * ry - qy * rx) / den
        if (t !in 0.0..1.0 || u !in 0.0..1.0) return
        val fromI = listOf(a[i] to t * length(i), b[i] to (1 - t) * length(i))
        val fromJ = listOf(a[j] to u * length(j), b[j] to (1 - u) * length(j))
        for ((p, dp) in fromI) for ((q, dq) in fromJ) edges.add(p, q, dp + dq)
    }

    /** Where on segment [i] is nearest (0..1), and how far away that is. */
    private fun onto(px: Double, py: Double, i: Int): Pair<Double, Double> {
        val dx = x[b[i]] - x[a[i]]
        val dy = y[b[i]] - y[a[i]]
        val l2 = dx * dx + dy * dy
        val t = if (l2 > 0) (((px - x[a[i]]) * dx + (py - y[a[i]]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
        return t to hypot(px - x[a[i]] - dx * t, py - y[a[i]] - dy * t)
    }

    /** Segments within [within] metres, each with where on it is nearest (0..1) and how far away that is. */
    private fun around(px: Double, py: Double, within: Double): List<Triple<Int, Double, Double>> {
        val found = HashMap<Int, Triple<Int, Double, Double>>()
        eachCell(px, py, px, py, within) { cell ->
            cells[cell]?.forEach { i -> if (i !in found) onto(px, py, i).let { (t, d) -> if (d <= within) found[i] = Triple(i, t, d) } }
        }
        return found.values.toList()
    }

    private fun cellsOf(i: Int): List<Long> = buildList { eachCell(x[a[i]], y[a[i]], x[b[i]], y[b[i]], 0.0) { add(it) } }

    private inline fun eachCell(x1: Double, y1: Double, x2: Double, y2: Double, margin: Double, each: (Long) -> Unit) {
        for (cx in cell(min(x1, x2) - margin)..cell(max(x1, x2) + margin)) {
            for (cy in cell(min(y1, y2) - margin)..cell(max(y1, y2) + margin)) each((cx.toLong() shl 32) xor (cy.toLong() and 0xffffffffL))
        }
    }

    private fun cell(v: Double) = floor(v / CELL_M).toInt()

    private class IntList {
        private var items = IntArray(4)
        private var size = 0
        fun add(v: Int) {
            if (size == items.size) items = items.copyOf(size * 2)
            items[size++] = v
        }
        fun toArray() = items.copyOf(size)
    }

    private class Edges(nodes: Int) {
        private val first = IntArray(nodes) { -1 }
        private var next = IntArray(nodes * 3)
        private var to = IntArray(nodes * 3)
        private var cost = FloatArray(nodes * 3)
        private var size = 0
        fun add(p: Int, q: Int, w: Double) {
            one(p, q, w)
            one(q, p, w)
        }
        private fun one(p: Int, q: Int, w: Double) {
            if (size == to.size) {
                next = next.copyOf(size * 2 + 8)
                to = to.copyOf(size * 2 + 8)
                cost = cost.copyOf(size * 2 + 8)
            }
            to[size] = q
            cost[size] = w.toFloat()
            next[size] = first[p]
            first[p] = size++
        }
        inline fun each(node: Int, act: (Int, Double) -> Unit) {
            var e = first[node]
            while (e >= 0) {
                act(to[e], cost[e].toDouble())
                e = next[e]
            }
        }
    }

    private companion object {
        const val CELL_M = 50.0
        const val JOIN_M = 2.5
        const val MAX_DESTINATION_M = 150.0
        const val MAX_FROM_M = 80.0
    }
}

/** Rough arrival times from recent positions: how far is left, over how fast they've been going. */
object Eta {
    /** Streets are longer than a straight line by about this much, for when the map can't say. */
    const val DETOUR = 1.3
    private const val WALK_MPS = 1.3
    private const val WINDOW_MS = 10 * 60_000L

    /** Beyond this there's no point reading the map's streets: a straight line with [DETOUR] is as good. */
    const val MAX_ROUTE_M = 6_000.0

    data class Fix(val latitude: Double, val longitude: Double, val time: Long)

    private fun metres(a: Fix, b: Fix) = LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)

    /** Average speed over the last few minutes including pauses, or null with too little to go on. */
    fun pace(recent: List<Fix>, now: Long, window: Long = WINDOW_MS): Double? {
        val used = recent.filter { now - it.time <= window }
        if (used.size < 3 || used.last().time - used.first().time < 90_000) return null
        val far = used.zipWithNext().sumOf { (a, b) -> metres(a, b) }
        return far / ((used.last().time - used.first().time) / 1000.0)
    }

    /** Minutes left on a walk: their own pace once known, within what's believable on foot. */
    fun walkMinutes(distanceM: Double, recent: List<Fix>, now: Long): Int =
        minutes(distanceM, (pace(recent, now, 5 * 60_000) ?: WALK_MPS).coerceIn(0.8, 2.2))

    private fun minutes(distanceM: Double, mps: Double) = ceil(distanceM / mps / 60 - 0.25).toInt().coerceAtLeast(1)

    /**
     * The marked place someone on the move has been getting steadily nearer to, if there is one. It isn't
     * a guess at where they're going, so say how far away it is rather than that they'll arrive.
     */
    fun <P> approaching(recent: List<Fix>, now: Long, places: List<P>, distance: (P, Fix) -> Double): P? {
        val used = recent.filter { now - it.time <= WINDOW_MS }
        if (used.size < 4 || now - used.last().time > 3 * 60_000) return null
        if ((pace(used, now) ?: return null) < 0.8) return null
        val third = used.size / 3
        val early = used.first()
        val middle = used[used.size - 1 - third]
        val last = used.last()
        return places.mapNotNull { p ->
            val start = distance(p, early)
            val left = distance(p, last)
            val gained = start - left
            if (left > 100 && gained >= max(300.0, start * 0.2) && left < distance(p, middle)) p to left else null
        }.minByOrNull { it.second }?.first
    }

    fun journeyMinutes(distanceM: Double, recent: List<Fix>, now: Long): Int? {
        val pace = pace(recent, now) ?: return null
        return minutes(distanceM, pace.coerceIn(0.8, 45.0)).takeIf { it <= 180 }
    }

    /** "1 min", "12 min", "35 min", "1 h 10 min": coarser the further off it is. */
    fun text(minutes: Int): String {
        val m = if (minutes > 20) (minutes / 5.0).roundToInt() * 5 else minutes
        return when {
            m < 60 -> "$m min"
            m % 60 == 0 -> "${m / 60} h"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}
