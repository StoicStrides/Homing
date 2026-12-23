package app.homing.map

import app.homing.map.PmtilesTest.Writer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VectorTileTest {
    companion object {
        private fun zz(n: Int) = ((n shl 1) xor (n shr 31)).toLong()
        private fun command(id: Int, count: Int) = ((count shl 3) or id).toLong()

        /** A tile with a "roads" layer holding one street and one area (ignored), plus a "water" layer. */
        fun roadTile(): ByteArray {
            val street = Writer().apply {
                packed(2, listOf(0, 0)) // kind = minor_road
                uint(3, 2) // line
                packed(4, listOf(command(1, 1), zz(10), zz(20), command(2, 2), zz(30), zz(0), zz(0), zz(40)))
            }.bytes()
            val area = Writer().apply {
                packed(2, listOf(0, 1))
                uint(3, 3) // polygon
                packed(4, listOf(command(1, 1), zz(0), zz(0), command(2, 2), zz(5), zz(0), zz(0), zz(5), command(7, 1)))
            }.bytes()
            val roads = Writer().apply {
                uint(15, 2)
                string(1, "roads")
                bytes(2, street)
                bytes(2, area)
                string(3, "kind")
                bytes(4, Writer().apply { string(1, "minor_road") }.bytes())
                bytes(4, Writer().apply { string(1, "pedestrian") }.bytes())
                uint(5, 4096)
            }.bytes()
            val water = Writer().apply {
                uint(15, 2)
                string(1, "water")
                bytes(2, street)
                string(3, "kind")
                bytes(4, Writer().apply { string(1, "river") }.bytes())
            }.bytes()
            return Writer().apply {
                bytes(3, water)
                bytes(3, roads)
            }.bytes()
        }
    }

    @Test
    fun readsLinesOfOneLayerOnly() {
        val lines = VectorTile.lines(roadTile(), "roads")
        assertEquals(1, lines.size)
        assertEquals("minor_road", lines[0].kind)
        assertEquals(4096, lines[0].extent)
        assertArrayEquals(intArrayOf(10, 20, 40, 20, 40, 60), lines[0].xy)
    }

    @Test
    fun aMoveToStartsANewLine() {
        val geometry = longArrayOf(
            command(1, 1), zz(1), zz(1), command(2, 1), zz(2), zz(0),
            command(1, 1), zz(5), zz(5), command(2, 1), zz(0), zz(-3),
        )
        val parts = VectorTile.parts(geometry)
        assertEquals(2, parts.size)
        assertArrayEquals(intArrayOf(1, 1, 3, 1), parts[0])
        assertArrayEquals(intArrayOf(8, 6, 8, 3), parts[1])
    }
}
