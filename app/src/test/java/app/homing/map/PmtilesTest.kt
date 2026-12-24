package app.homing.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

class PmtilesTest {
    @Test
    fun tileIdsMatchTheSpec() {
        // The examples in the PMTiles v3 specification.
        assertEquals(0L, Pmtiles.tileId(0, 0, 0))
        assertEquals(1L, Pmtiles.tileId(1, 0, 0))
        assertEquals(2L, Pmtiles.tileId(1, 0, 1))
        assertEquals(3L, Pmtiles.tileId(1, 1, 1))
        assertEquals(4L, Pmtiles.tileId(1, 1, 0))
        assertEquals(5L, Pmtiles.tileId(2, 0, 0))
        assertEquals(19_078_479L, Pmtiles.tileId(12, 3423, 1763))
    }

    @Test
    fun directoriesDecodeWithRunsAndContiguousOffsets() {
        val dir = Writer().apply {
            varint(3)
            listOf(5L, 37L, 27L).forEach(::varint) // ids 5, 42, 69
            listOf(1L, 3L, 0L).forEach(::varint) // 69 points at a leaf directory
            listOf(100L, 200L, 50L).forEach(::varint)
            listOf(1L, 0L, 11L).forEach(::varint) // offset 0, then contiguous (100), then 10
        }.bytes()
        val entries = Pmtiles.decodeDirectory(dir)
        assertEquals(listOf(5L, 42L, 69L), entries.map { it.tileId })
        assertEquals(listOf(0L, 100L, 10L), entries.map { it.offset })
        assertEquals(42L, Pmtiles.find(entries, 44)?.tileId) // inside the run of 3
        assertNull(Pmtiles.find(entries, 45)) // past the run
        assertEquals(69L, Pmtiles.find(entries, 500)?.tileId) // covered by the leaf directory
        assertNull(Pmtiles.find(entries, 3))
    }

    @Test
    fun readsAndDecodesARoadTile() {
        val mvt = VectorTileTest.roadTile()
        val file = writePmtiles(z = 1, x = 1, y = 0, tile = mvt)
        val tiles = Pmtiles.open(file)
        assertNotNull(tiles)
        assertArrayEquals(mvt, tiles!!.tile(1, 1, 0))
        assertNull(tiles.tile(1, 0, 0))
        tiles.close()
        // Through the road cache: tile (1, 1, 0) covers longitudes 0..180 and latitudes 0..85.
        val roads = Roads.of(file)!!.near(listOf(40.0 to 90.0))!!
        assertEquals(1, roads.size)
        assertEquals("minor_road", roads[0].kind)
        assertEquals((1 + 10 / 4096.0) / 2 * 360 - 180, roads[0].lon[0], 1e-9)
        file.delete()
    }

    @Test
    fun aRealMapHasRoads() {
        // A sample Protomaps file, if one has been put here for checking (not part of the repository).
        val path = System.getenv("HOMING_PMTILES_FIXTURE")
        assumeTrue(path != null && File(path).exists())
        val roads = Roads.of(File(path!!))
        assertNotNull(roads)
        // Florence, by the Duomo.
        val near = roads!!.near(listOf(43.7731 to 11.2560), 300.0)!!
        assertTrue("found ${near.size}", near.size > 20)
        assertTrue(near.any { it.kind == "path" || it.kind == "minor_road" })
        near.forEach { r -> r.lat.forEach { assertTrue(it in 43.7..43.85) } }
        // Inside the cathedral, inside Palazzo Vecchio, out on the river, and in Piazza della Repubblica.
        assertTrue(roads.inBuilding(43.77315, 11.25600))
        assertTrue(roads.inBuilding(43.76930, 11.25630))
        assertTrue(!roads.inBuilding(43.76790, 11.25100))
        assertTrue(!roads.inBuilding(43.77140, 11.25395))
    }

    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    private fun writePmtiles(z: Int, x: Int, y: Int, tile: ByteArray): File {
        val data = gzip(tile)
        val root = gzip(
            Writer().apply {
                varint(1)
                varint(Pmtiles.tileId(z, x, y))
                varint(1)
                varint(data.size.toLong())
                varint(1)
            }.bytes(),
        )
        val header = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
        header.put("PMTiles".toByteArray())
        header.put(3)
        header.putLong(8, 127)
        header.putLong(16, root.size.toLong())
        header.putLong(40, 127L + root.size)
        header.putLong(48, 0)
        header.putLong(56, 127L + root.size)
        header.putLong(64, data.size.toLong())
        header.put(97, 2)
        header.put(98, 2)
        header.put(99, 1)
        header.put(100, 0)
        header.put(101, z.toByte())
        val file = File.createTempFile("roads", ".pmtiles")
        file.writeBytes(header.array() + root + data)
        return file
    }

    class Writer {
        private val out = ByteArrayOutputStream()
        fun varint(v: Long) {
            var x = v
            while (x >= 0x80) {
                out.write(((x and 0x7f) or 0x80).toInt())
                x = x ushr 7
            }
            out.write(x.toInt())
        }
        fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
        fun bytes(field: Int, b: ByteArray) {
            tag(field, 2)
            varint(b.size.toLong())
            out.write(b)
        }
        fun string(field: Int, s: String) = bytes(field, s.toByteArray())
        fun uint(field: Int, v: Long) {
            tag(field, 0)
            varint(v)
        }
        fun packed(field: Int, values: List<Long>) = bytes(field, Writer().apply { values.forEach(::varint) }.bytes())
        fun bytes(): ByteArray = out.toByteArray()
    }
}
