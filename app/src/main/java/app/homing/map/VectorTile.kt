package app.homing.map

/**
 * Reads the lines or areas of one layer from a Mapbox Vector Tile: just what Homing needs to follow roads
 * and tell when someone's inside a building.
 * Coordinates stay in tile units (0..extent).
 */
object VectorTile {
    class Line(val kind: String, val extent: Int, val xy: IntArray)

    private const val LINESTRING = 2
    private const val POLYGON = 3

    /** Lines in layer [layer], with their kind ("major_road", "path", "rail"…; "" if untagged). */
    fun lines(data: ByteArray, layer: String): List<Line> = read(data, layer, LINESTRING)

    /** The outlines of areas in layer [layer]: outer edges and holes alike, each left open at the end. */
    fun outlines(data: ByteArray, layer: String): List<Line> = read(data, layer, POLYGON)

    private fun read(data: ByteArray, layer: String, shape: Int): List<Line> {
        val tile = Pb(data, 0, data.size)
        val out = mutableListOf<Line>()
        while (tile.more()) {
            val (field, wire) = tile.tag()
            if (field == 3 && wire == 2) readLayer(tile.sub(), layer, shape, out) else tile.skip(wire)
        }
        return out
    }

    private fun readLayer(pb: Pb, wanted: String, shape: Int, out: MutableList<Line>) {
        var name = ""
        var extent = 4096
        val keys = mutableListOf<String>()
        val values = mutableListOf<String?>()
        val features = mutableListOf<Pb>()
        while (pb.more()) {
            val (field, wire) = pb.tag()
            when {
                field == 1 && wire == 2 -> name = pb.string()
                field == 2 && wire == 2 -> features += pb.sub()
                field == 3 && wire == 2 -> keys += pb.string()
                field == 4 && wire == 2 -> values += readValue(pb.sub())
                field == 5 && wire == 0 -> extent = pb.varint().toInt()
                else -> pb.skip(wire)
            }
        }
        if (name != wanted) return
        val kindKeys = keys.indices.filter { keys[it] == "kind" || keys[it] == "pmap:kind" }.toSet()
        for (f in features) {
            var type = 0
            var tags: LongArray? = null
            var geometry: LongArray? = null
            while (f.more()) {
                val (field, wire) = f.tag()
                when {
                    field == 2 && wire == 2 -> tags = f.packed()
                    field == 3 && wire == 0 -> type = f.varint().toInt()
                    field == 4 && wire == 2 -> geometry = f.packed()
                    else -> f.skip(wire)
                }
            }
            if (type != shape || geometry == null) continue
            var kind = ""
            tags?.let { t ->
                var i = 0
                while (i + 1 < t.size) {
                    if (t[i].toInt() in kindKeys) kind = values.getOrNull(t[i + 1].toInt()) ?: ""
                    i += 2
                }
            }
            for (part in parts(geometry)) out += Line(kind, extent, part)
        }
    }

    /** Splits a line geometry's commands into its separate lines (MoveTo starts each one). */
    fun parts(geometry: LongArray): List<IntArray> {
        val result = mutableListOf<IntArray>()
        var current = ArrayList<Int>()
        var x = 0
        var y = 0
        var i = 0
        while (i < geometry.size) {
            val command = (geometry[i] and 0x7).toInt()
            val count = (geometry[i] ushr 3).toInt()
            i++
            when (command) {
                1, 2 -> repeat(count) {
                    if (i + 1 >= geometry.size) return@repeat
                    x += zigzag(geometry[i])
                    y += zigzag(geometry[i + 1])
                    i += 2
                    if (command == 1) {
                        if (current.size >= 4) result += current.toIntArray()
                        current = ArrayList()
                    }
                    current += x
                    current += y
                }
                else -> Unit
            }
        }
        if (current.size >= 4) result += current.toIntArray()
        return result
    }

    private fun zigzag(n: Long): Int = ((n ushr 1) xor -(n and 1)).toInt()

    private fun readValue(pb: Pb): String? {
        var s: String? = null
        while (pb.more()) {
            val (field, wire) = pb.tag()
            if (field == 1 && wire == 2) s = pb.string() else pb.skip(wire)
        }
        return s
    }

    private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val x = b[pos++].toInt() and 0xff
                result = result or ((x and 0x7f).toLong() shl shift)
                if (x < 0x80) return result
                shift += 7
            }
        }
        fun tag(): Pair<Int, Int> {
            val t = varint()
            return (t ushr 3).toInt() to (t and 0x7).toInt()
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> pos += varint().toInt()
                5 -> pos += 4
                else -> pos = end
            }
        }
        fun sub(): Pb {
            val len = varint().toInt()
            val s = Pb(b, pos, pos + len)
            pos += len
            return s
        }
        fun string(): String {
            val len = varint().toInt()
            val s = String(b, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }
        fun packed(): LongArray {
            val s = sub()
            val list = ArrayList<Long>()
            while (s.more()) list += s.varint()
            return list.toLongArray()
        }
    }
}
