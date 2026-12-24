package app.homing.map

import app.homing.places.Road
import java.io.File
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Roads, paths and railway lines from the offline map, for following roads on the phone itself: nothing
 * is looked up anywhere. Tiles are read at the map's most detailed zoom and a few dozen are kept.
 */
class Roads private constructor(private val tiles: Pmtiles) {
    private val zoom = tiles.maxZoom.coerceAtMost(15)
    private val size = 1 shl zoom
    private var nextId = 0
    private val cache = object : LinkedHashMap<Long, List<Road>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Road>>?) = size > MAX_CACHED
    }

    /** Roads within [marginM] of any of [points] (latitude, longitude), or null if that needs too many tiles. */
    fun near(points: List<Pair<Double, Double>>, marginM: Double = 150.0, maxTiles: Int = 120): List<Road>? {
        val keys = LinkedHashSet<Long>()
        for ((lat, lon) in points) {
            val dLat = marginM / 111_320.0
            val dLon = marginM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
            for (x in tileX(lon - dLon)..tileX(lon + dLon)) {
                for (y in tileY(lat + dLat)..tileY(lat - dLat)) {
                    keys += x.toLong() * size + y
                    if (keys.size > maxTiles) return null
                }
            }
        }
        return keys.flatMap(::tileRoads)
    }

    private val buildings = object : LinkedHashMap<Long, List<VectorTile.Line>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<VectorTile.Line>>?) = size > MAX_CACHED
    }

    /** Whether a spot is inside a building on the map. */
    @Synchronized
    fun inBuilding(latitude: Double, longitude: Double): Boolean {
        val x = tileX(longitude)
        val y = tileY(latitude)
        val outlines = buildings.getOrPut(x.toLong() * size + y) {
            runCatching { tiles.tile(zoom, x, y)?.let { VectorTile.outlines(it, "buildings") } }.getOrNull().orEmpty()
        }
        val r = Math.toRadians(latitude.coerceIn(-85.0, 85.0))
        val fx = (longitude + 180.0) / 360.0 * size - x
        val fy = (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * size - y
        // How many times the outlines wind round the spot. Counting direction matters: big buildings are
        // drawn again as overlapping parts, and holes (courtyards) run the other way round.
        var winding = 0
        for (o in outlines) {
            val px = fx * o.extent
            val py = fy * o.extent
            val n = o.xy.size / 2
            var j = n - 1
            for (i in 0 until n) {
                val xi = o.xy[2 * i]
                val yi = o.xy[2 * i + 1]
                val xj = o.xy[2 * j]
                val yj = o.xy[2 * j + 1]
                if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) winding += if (yj > yi) 1 else -1
                j = i
            }
        }
        return winding != 0
    }

    @Synchronized
    private fun tileRoads(key: Long): List<Road> = cache.getOrPut(key) {
        val x = (key / size).toInt()
        val y = (key % size).toInt()
        val data = runCatching { tiles.tile(zoom, x, y) }.getOrNull() ?: return@getOrPut emptyList()
        runCatching { VectorTile.lines(data, "roads") }.getOrDefault(emptyList())
            .filter { it.kind in KINDS }
            .map { line ->
                val n = line.xy.size / 2
                val lat = DoubleArray(n)
                val lon = DoubleArray(n)
                for (i in 0 until n) {
                    val fx = (x + line.xy[2 * i].toDouble() / line.extent) / size
                    val fy = (y + line.xy[2 * i + 1].toDouble() / line.extent) / size
                    lon[i] = fx * 360.0 - 180.0
                    lat[i] = Math.toDegrees(atan(sinh(PI * (1 - 2 * fy))))
                }
                Road(nextId++, line.kind, lat, lon)
            }
    }

    private fun tileX(lon: Double) = floor((lon + 180.0) / 360.0 * size).toInt().coerceIn(0, size - 1)

    private fun tileY(lat: Double): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * size).toInt().coerceIn(0, size - 1)
    }

    companion object {
        private const val MAX_CACHED = 40
        val KINDS = setOf("highway", "major_road", "medium_road", "minor_road", "other", "path", "rail")

        @Volatile private var shared: Pair<String, Roads?>? = null

        /** The roads of the map file at [mapFile], or null if there's none or it can't be read. */
        fun of(mapFile: File): Roads? {
            if (!mapFile.exists()) return null
            val key = "${mapFile.absolutePath}:${mapFile.lastModified()}:${mapFile.length()}"
            shared?.let { if (it.first == key) return it.second }
            synchronized(this) {
                shared?.let { if (it.first == key) return it.second }
                shared?.second?.let { old -> runCatching { old.tiles.close() } }
                val roads = Pmtiles.open(mapFile)?.let { if (it.tileType == Pmtiles.TILE_MVT) Roads(it) else { it.close(); null } }
                shared = key to roads
                return roads
            }
        }
    }
}
