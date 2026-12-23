package app.homing.map

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Reads single tiles from a PMTiles v3 file (the offline map) on the phone, so Homing can use the roads in
 * it. Directories and tiles may be uncompressed or gzip, which is what Protomaps builds use.
 */
class Pmtiles private constructor(private val file: RandomAccessFile, header: ByteArray) : AutoCloseable {
    private val rootOffset: Long
    private val rootLength: Int
    private val leafOffset: Long
    private val dataOffset: Long
    private val internalCompression = header[97].toInt()
    private val tileCompression = header[98].toInt()
    val tileType = header[99].toInt()
    val minZoom = header[100].toInt() and 0xff
    val maxZoom = header[101].toInt() and 0xff

    init {
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        rootOffset = b.getLong(8)
        rootLength = b.getLong(16).toInt()
        leafOffset = b.getLong(40)
        dataOffset = b.getLong(56)
    }

    class Entry(val tileId: Long, val offset: Long, val length: Int, val runLength: Long)

    private val root: List<Entry> by lazy { directory(read(rootOffset, rootLength)) }
    private val leaves = object : LinkedHashMap<Long, List<Entry>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Entry>>?) = size > 24
    }

    /** The tile's bytes, decompressed, or null if the map has no tile there. */
    @Synchronized
    fun tile(z: Int, x: Int, y: Int): ByteArray? {
        val id = tileId(z, x, y)
        var dir = root
        repeat(4) {
            val e = find(dir, id) ?: return null
            if (e.runLength > 0) return decompress(read(dataOffset + e.offset, e.length), tileCompression)
            dir = leaves.getOrPut(e.offset) { directory(read(leafOffset + e.offset, e.length)) }
        }
        return null
    }

    private fun read(offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        file.seek(offset)
        file.readFully(out)
        return out
    }

    private fun directory(raw: ByteArray): List<Entry> {
        val bytes = decompress(raw, internalCompression) ?: return emptyList()
        return decodeDirectory(bytes)
    }

    override fun close() = file.close()

    companion object {
        private const val HEADER_SIZE = 127
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_GZIP = 2
        const val TILE_MVT = 1

        /** Opens [path] if it's a PMTiles v3 file this reader understands; otherwise null. */
        fun open(path: File): Pmtiles? {
            val raf = runCatching { RandomAccessFile(path, "r") }.getOrNull() ?: return null
            return runCatching {
                val header = ByteArray(HEADER_SIZE)
                raf.readFully(header)
                val magic = String(header, 0, 7, Charsets.US_ASCII)
                val supported = setOf(COMPRESSION_NONE, COMPRESSION_GZIP)
                if (magic != "PMTiles" || header[7].toInt() != 3 ||
                    header[97].toInt() !in supported || header[98].toInt() !in supported
                ) {
                    null
                } else {
                    Pmtiles(raf, header)
                }
            }.getOrNull() ?: run {
                raf.close()
                null
            }
        }

        /** The position of a tile on the Hilbert curves of all zoom levels up to [z] (PMTiles v3 TileID). */
        fun tileId(z: Int, x: Int, y: Int): Long {
            var acc = 0L
            for (t in 0 until z) acc += 1L shl (2 * t)
            if (z == 0) return 0
            val n = 1L shl z
            var tx = x.toLong()
            var ty = y.toLong()
            var d = 0L
            var s = n shr 1
            while (s > 0) {
                val rx = if (tx and s > 0) 1L else 0L
                val ry = if (ty and s > 0) 1L else 0L
                d += s * s * ((3 * rx) xor ry)
                if (ry == 0L) {
                    if (rx == 1L) {
                        tx = n - 1 - tx
                        ty = n - 1 - ty
                    }
                    val t = tx
                    tx = ty
                    ty = t
                }
                s = s shr 1
            }
            return acc + d
        }

        /** The entry holding [id]: its tile run, or the leaf directory that covers it. */
        fun find(entries: List<Entry>, id: Long): Entry? {
            var lo = 0
            var hi = entries.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val c = entries[mid].tileId
                when {
                    c < id -> lo = mid + 1
                    c > id -> hi = mid - 1
                    else -> return entries[mid]
                }
            }
            if (hi >= 0) {
                val e = entries[hi]
                if (e.runLength == 0L || id - e.tileId < e.runLength) return e
            }
            return null
        }

        fun decodeDirectory(bytes: ByteArray): List<Entry> {
            val r = Varints(bytes)
            val n = r.next().toInt()
            val ids = LongArray(n)
            var last = 0L
            for (i in 0 until n) {
                last += r.next()
                ids[i] = last
            }
            val runs = LongArray(n) { r.next() }
            val lengths = IntArray(n) { r.next().toInt() }
            val offsets = LongArray(n)
            for (i in 0 until n) {
                val v = r.next()
                offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1
            }
            return List(n) { Entry(ids[it], offsets[it], lengths[it], runs[it]) }
        }

        fun decompress(bytes: ByteArray, compression: Int): ByteArray? = when (compression) {
            COMPRESSION_NONE -> bytes
            COMPRESSION_GZIP -> GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
            else -> null
        }
    }

    private class Varints(private val b: ByteArray) {
        private var pos = 0
        fun next(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val x = b[pos++].toInt() and 0xff
                result = result or ((x and 0x7f).toLong() shl shift)
                if (x < 0x80) return result
                shift += 7
            }
        }
    }
}
