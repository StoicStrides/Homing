package app.homing.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MapFileTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A PMTiles v3 header for the UK, as written by the pmtiles tool. */
    private fun header(version: Int = 3, tileType: Int = 1, maxZoom: Int = 15): ByteArray {
        val b = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
        b.put("PMTiles".toByteArray())
        b.put(version.toByte())
        b.position(99)
        b.put(tileType.toByte())
        b.put(0)
        b.put(maxZoom.toByte())
        b.putInt((-8.7 * 1e7).toInt())
        b.putInt((49.8 * 1e7).toInt())
        b.putInt((1.8 * 1e7).toInt())
        b.putInt((60.9 * 1e7).toInt())
        return b.array()
    }

    @Test
    fun acceptsAUkVectorMap() {
        val result = MapFile.check(header())
        assertTrue(result is MapFile.Check.Valid)
        val info = (result as MapFile.Check.Valid).info
        assertEquals(15, info.maxZoom)
        assertEquals(-8.7, info.minLon, 1e-6)
        assertEquals(60.9, info.maxLat, 1e-6)
    }

    @Test
    fun rejectsOtherFiles() {
        assertTrue(MapFile.check("not a map".toByteArray()) is MapFile.Check.Invalid)
        assertTrue(MapFile.check(ByteArray(127)) is MapFile.Check.Invalid)
        assertTrue(MapFile.check(header(version = 2)) is MapFile.Check.Invalid)
        assertTrue(MapFile.check(header(tileType = 2)) is MapFile.Check.Invalid)
        assertTrue(MapFile.check(header(maxZoom = 8)) is MapFile.Check.Invalid)
    }

    @Test
    fun importCopiesAndReportsProgress() {
        val body = ByteArray(3_000_000) { (it % 251).toByte() }
        val data = header() + body
        val progress = mutableListOf<Float>()
        val result = MapFile.import(data.inputStream(), data.size.toLong(), tmp.root) { progress += it }
        assertTrue(result is MapFile.Check.Valid)
        val file = MapFile.location(tmp.root)
        assertTrue(file.readBytes().contentEquals(data))
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(MapFile.installed(tmp.root) != null)
    }

    @Test
    fun failedImportKeepsTheExistingMap() {
        val good = header() + ByteArray(1000)
        MapFile.import(good.inputStream(), good.size.toLong(), tmp.root) {}
        val bad = "definitely not a map file, but long enough to have a header".repeat(5).toByteArray()
        val result = MapFile.import(bad.inputStream(), bad.size.toLong(), tmp.root) {}
        assertTrue(result is MapFile.Check.Invalid)
        assertTrue(MapFile.location(tmp.root).readBytes().contentEquals(good))
        assertFalse(java.io.File(MapFile.location(tmp.root).parentFile, "map.pmtiles.part").exists())
    }
}
