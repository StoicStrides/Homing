package app.homing.map

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The offline map: one PMTiles file built from OpenStreetMap, copied onto the phone by the person.
 * It holds only public map data, so it isn't encrypted. Reading it never touches the network.
 */
object MapFile {
    const val FILE_NAME = "map.pmtiles"
    private const val HEADER_SIZE = 127

    data class Info(val minZoom: Int, val maxZoom: Int, val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double, val bytes: Long = 0) {
        val centerLon get() = (minLon + maxLon) / 2
        val centerLat get() = (minLat + maxLat) / 2
    }

    sealed class Check {
        data class Valid(val info: Info) : Check()
        data class Invalid(val reason: String) : Check()
    }

    /** Reads the PMTiles v3 header: "PMTiles", version 3, vector tiles, and the area it covers. */
    fun check(header: ByteArray): Check {
        if (header.size < HEADER_SIZE) return Check.Invalid("That file is too small to be a map.")
        if (String(header, 0, 7, Charsets.US_ASCII) != "PMTiles") return Check.Invalid("That isn't a PMTiles map file.")
        if (header[7].toInt() != 3) return Check.Invalid("That map file uses an unsupported version (${header[7]}).")
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val tileType = header[99].toInt()
        if (tileType != 1) return Check.Invalid("That map file has picture tiles, not vector map data.")
        val minZoom = header[100].toInt()
        val maxZoom = header[101].toInt()
        // Where its last part ends: anything shorter is only part of a map.
        val whole = listOf(8, 24, 40, 56).maxOf { buf.getLong(it) + buf.getLong(it + 8) }
        val info = Info(
            minZoom = minZoom,
            maxZoom = maxZoom,
            minLon = buf.getInt(102) / 1e7,
            minLat = buf.getInt(106) / 1e7,
            maxLon = buf.getInt(110) / 1e7,
            maxLat = buf.getInt(114) / 1e7,
            bytes = whole,
        )
        if (maxZoom < 12) return Check.Invalid("That map isn't detailed enough to show streets (it stops at zoom $maxZoom).")
        return Check.Valid(info)
    }

    fun location(filesDir: File): File = File(File(filesDir, "maps"), FILE_NAME)

    fun installed(filesDir: File): Info? {
        val file = location(filesDir)
        if (!file.exists()) return null
        val header = ByteArray(HEADER_SIZE)
        file.inputStream().use { if (it.readNBytesCompat(header) < HEADER_SIZE) return null }
        return (check(header) as? Check.Valid)?.info
    }

    /**
     * Copies a picked file into the app's private storage, reporting progress from 0 to 1.
     * It's written to a temporary file first, so a failed copy never replaces a working map.
     */
    fun import(input: InputStream, totalBytes: Long, filesDir: File, onProgress: (Float) -> Unit): Check {
        val header = ByteArray(HEADER_SIZE)
        if (input.readNBytesCompat(header) < HEADER_SIZE) return Check.Invalid("That file is too small to be a map.")
        val result = check(header)
        if (result is Check.Invalid) return result

        val target = location(filesDir)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "$FILE_NAME.part")
        try {
            temp.outputStream().use { out ->
                out.write(header)
                copy(input, out, totalBytes, HEADER_SIZE.toLong(), onProgress)
            }
            if (temp.length() < maxOf(totalBytes, (result as Check.Valid).info.bytes)) {
                return Check.Invalid("Only part of the map was copied. Try again.")
            }
            if (!temp.renameTo(target)) {
                target.delete()
                kotlin.check(temp.renameTo(target)) { "Couldn't move the map into place." }
            }
        } finally {
            temp.delete()
        }
        onProgress(1f)
        return result
    }

    private fun copy(input: InputStream, out: OutputStream, total: Long, alreadyRead: Long, onProgress: (Float) -> Unit) {
        val buffer = ByteArray(1 shl 20)
        var done = alreadyRead
        var lastReported = 0f
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            done += n
            if (total > 0) {
                val p = (done.toFloat() / total).coerceAtMost(0.99f)
                if (p - lastReported >= 0.01f) { lastReported = p; onProgress(p) }
            }
        }
    }

    private fun InputStream.readNBytesCompat(into: ByteArray): Int {
        var read = 0
        while (read < into.size) {
            val n = read(into, read, into.size - read)
            if (n < 0) break
            read += n
        }
        return read
    }
}
