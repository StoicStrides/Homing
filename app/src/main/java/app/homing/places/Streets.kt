package app.homing.places

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The offline map's streets and paths as a connected network, in flat metres around a reference point.
 * The map stores lines, not junctions, so lines are split and joined wherever they meet or cross.
 */
class Streets(roads: List<Road>, private val lat0: Double, private val lon0: Double) {
    private val kx = 111_320.0 * cos(Math.toRadians(lat0))
    private val ky = 110_574.0

    // Segment i joins nodes from[i] and to[i], and belongs to line[i].
    private var nx = DoubleArray(1024)
    private var ny = DoubleArray(1024)
    private var nodes = 0
    private val from: IntArray
    private val to: IntArray
    private val line: IntArray
    private val rail: BooleanArray
    private val cells: Map<Long, IntArray>
    private val firstEdge: IntArray
    private val nextEdge: IntArray

    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * ky
    fun lat(y: Double) = lat0 + y / ky
    fun lon(x: Double) = lon0 + x / kx

    /** A place on a street: [t] of the way along [segment], [distance] metres from where it was looked up. */
    class Spot(val segment: Int, val t: Double, val x: Double, val y: Double, val distance: Double, val line: Int, val rail: Boolean)

    init {
        val lines = roads.filter { it.lat.size >= 2 }
        val rawFrom = Ints()
        val rawTo = Ints()
        val rawLine = Ints()
        lines.forEachIndexed { index, road ->
            for (i in road.lat.indices) {
                val n = node(x(road.lon[i]), y(road.lat[i]))
                if (i > 0) {
                    rawFrom.add(n - 1)
                    rawTo.add(n)
                    rawLine.add(index)
                }
            }
        }
        rail = BooleanArray(lines.size) { lines[it].kind == "rail" }
        val rf = rawFrom.array()
        val rt = rawTo.array()
        val rl = rawLine.array()
        val grid = index(rf, rt, JOIN_M)

        // Where another line touches or crosses a segment, that spot becomes a node on it.
        val splits = HashMap<Int, ArrayList<Pair<Double, Int>>>()
        fun split(segment: Int, t: Double, node: Int) { splits.getOrPut(segment) { ArrayList(2) } += t to node }
        val seen = HashSet<Long>()
        for (ids in grid.values) {
            for (p in ids.indices) for (q in p + 1 until ids.size) {
                val i = ids[p]
                val j = ids[q]
                if (rl[i] == rl[j] || !seen.add(min(i, j).toLong() * rf.size + max(i, j))) continue
                var touching = false
                fun touch(node: Int, seg: Int) {
                    val (t, d) = onto(nx[node], ny[node], rf[seg], rt[seg])
                    if (d <= JOIN_M) {
                        split(seg, t, node)
                        touching = true
                    }
                }
                touch(rf[i], j)
                touch(rt[i], j)
                touch(rf[j], i)
                touch(rt[j], i)
                if (touching) continue
                val ax = nx[rf[i]]
                val ay = ny[rf[i]]
                val rx = nx[rt[i]] - ax
                val ry = ny[rt[i]] - ay
                val sx = nx[rt[j]] - nx[rf[j]]
                val sy = ny[rt[j]] - ny[rf[j]]
                val den = rx * sy - ry * sx
                if (abs(den) < 1e-9) continue
                val t = ((nx[rf[j]] - ax) * sy - (ny[rf[j]] - ay) * sx) / den
                val u = ((nx[rf[j]] - ax) * ry - (ny[rf[j]] - ay) * rx) / den
                if (t in 0.0..1.0 && u in 0.0..1.0) {
                    val c = node(ax + rx * t, ay + ry * t)
                    split(i, t, c)
                    split(j, u, c)
                }
            }
        }
        val f = Ints()
        val g = Ints()
        val l = Ints()
        for (i in rf.indices) {
            var last = rf[i]
            fun reach(node: Int) {
                f.add(last)
                g.add(node)
                l.add(rl[i])
                last = node
            }
            splits[i]?.sortedBy { it.first }?.forEach { reach(it.second) }
            reach(rt[i])
        }
        from = f.array()
        to = g.array()
        line = l.array()
        cells = index(from, to, 0.0)
        firstEdge = IntArray(nodes) { -1 }
        nextEdge = IntArray(from.size * 2)
        for (i in from.indices) {
            nextEdge[2 * i] = firstEdge[from[i]]
            firstEdge[from[i]] = 2 * i
            nextEdge[2 * i + 1] = firstEdge[to[i]]
            firstEdge[to[i]] = 2 * i + 1
        }
    }

    private fun node(x: Double, y: Double): Int {
        if (nodes == nx.size) {
            nx = nx.copyOf(nodes * 2)
            ny = ny.copyOf(nodes * 2)
        }
        nx[nodes] = x
        ny[nodes] = y
        return nodes++
    }

    private fun length(i: Int) = hypot(nx[to[i]] - nx[from[i]], ny[to[i]] - ny[from[i]])

    /** Where between two nodes is nearest (0..1), and how far away that is. */
    private fun onto(px: Double, py: Double, a: Int, b: Int): Pair<Double, Double> {
        val dx = nx[b] - nx[a]
        val dy = ny[b] - ny[a]
        val l2 = dx * dx + dy * dy
        val t = if (l2 > 0) (((px - nx[a]) * dx + (py - ny[a]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
        return t to hypot(px - nx[a] - dx * t, py - ny[a] - dy * t)
    }

    /** The nearest spot on each street within [within] metres, nearest first. */
    fun around(px: Double, py: Double, within: Double): List<Spot> {
        val best = HashMap<Int, Spot>()
        eachCell(px, py, px, py, within) { cell ->
            cells[cell]?.forEach { i ->
                val (t, d) = onto(px, py, from[i], to[i])
                if (d <= within && d < (best[line[i]]?.distance ?: Double.MAX_VALUE)) {
                    val (a, b) = from[i] to to[i]
                    best[line[i]] = Spot(i, t, nx[a] + (nx[b] - nx[a]) * t, ny[a] + (ny[b] - ny[a]) * t, d, line[i], rail[line[i]])
                }
            }
        }
        return best.values.sortedBy { it.distance }
    }

    /** Distances outwards from some spots, as far as [limit] metres. */
    inner class Reach(private val starts: List<Spot>, private val limit: Double, offset: (Spot) -> Double = { 0.0 }) {
        private val far = HashMap<Int, Double>()
        private val back = HashMap<Int, Int>()

        init {
            val queue = PriorityQueue<Step>()
            fun visit(node: Int, d: Double, via: Int) {
                if (d > limit || d >= (far[node] ?: Double.MAX_VALUE)) return
                far[node] = d
                back[node] = via
                queue += Step(d, node)
            }
            for (s in starts) {
                visit(from[s.segment], offset(s) + s.t * length(s.segment), -1)
                visit(to[s.segment], offset(s) + (1 - s.t) * length(s.segment), -1)
            }
            while (queue.isNotEmpty()) {
                val (d, node) = queue.poll()!!
                if (d > far.getValue(node)) continue
                var e = firstEdge[node]
                while (e >= 0) {
                    val i = e shr 1
                    visit(if (e and 1 == 0) to[i] else from[i], d + length(i), node)
                    e = nextEdge[e]
                }
            }
        }

        /** Metres along the streets to [spot], or null if it's out of reach. */
        fun distance(spot: Spot): Double? = way(spot)?.first

        /** The bends on the way to [spot], in order. */
        fun bends(spot: Spot): List<Pair<Double, Double>> {
            var node = way(spot)?.second ?: return emptyList()
            val out = ArrayList<Pair<Double, Double>>()
            while (node >= 0) {
                out += nx[node] to ny[node]
                node = back.getValue(node)
            }
            return out.asReversed()
        }

        /** Distance, and the last node on the way (-1 when it's straight along the same segment). */
        private fun way(spot: Spot): Pair<Double, Int>? {
            val i = spot.segment
            var best: Pair<Double, Int>? = null
            fun offer(d: Double, node: Int) { if (d < (best?.first ?: Double.MAX_VALUE)) best = d to node }
            if (starts.size == 1 && starts[0].segment == i) offer(abs(starts[0].t - spot.t) * length(i), -1)
            far[from[i]]?.let { offer(it + spot.t * length(i), from[i]) }
            far[to[i]]?.let { offer(it + (1 - spot.t) * length(i), to[i]) }
            return best?.takeIf { it.first <= limit }
        }
    }

    private data class Step(val d: Double, val node: Int) : Comparable<Step> {
        override fun compareTo(other: Step) = d.compareTo(other.d)
    }

    private fun index(a: IntArray, b: IntArray, margin: Double): Map<Long, IntArray> {
        val building = HashMap<Long, Ints>()
        for (i in a.indices) eachCell(nx[a[i]], ny[a[i]], nx[b[i]], ny[b[i]], margin) { building.getOrPut(it) { Ints() }.add(i) }
        return building.mapValues { it.value.array() }
    }

    private inline fun eachCell(x1: Double, y1: Double, x2: Double, y2: Double, margin: Double, each: (Long) -> Unit) {
        for (cx in cell(min(x1, x2) - margin)..cell(max(x1, x2) + margin)) {
            for (cy in cell(min(y1, y2) - margin)..cell(max(y1, y2) + margin)) each((cx.toLong() shl 32) xor (cy.toLong() and 0xffffffffL))
        }
    }

    private fun cell(v: Double) = floor(v / CELL_M).toInt()

    private class Ints {
        private var items = IntArray(8)
        private var size = 0
        fun add(v: Int) {
            if (size == items.size) items = items.copyOf(size * 2)
            items[size++] = v
        }
        fun array() = items.copyOf(size)
    }

    private companion object {
        const val CELL_M = 50.0
        const val JOIN_M = 2.5
    }
}
