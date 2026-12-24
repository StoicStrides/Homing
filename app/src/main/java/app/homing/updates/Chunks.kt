package app.homing.updates

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One piece of an app file: its length and the first 16 bytes of its SHA-256. */
class Chunk(val length: Int, val hash: ByteArray)

/**
 * Splits a file where its content says to (a rolling hash), not at fixed positions, so two versions of an
 * app split into mostly the same pieces even when something in the middle grew. The phone being updated
 * already has most pieces inside the version it's running, and only the rest are sent.
 */
object Chunks {
    const val MIN = 8 * 1024
    const val MAX = 56 * 1024
    const val HASH_BYTES = 16
    private const val MASK = (1L shl 15) - 1

    /** Fixed for good: both phones must split alike whatever version they're on. */
    private val GEAR = LongArray(256).also { table ->
        var s = 0x486F6D696E6731L
        for (i in table.indices) {
            s += -0x61c8864680b583ebL
            var z = s
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            table[i] = z xor (z ushr 31)
        }
    }

    /** [data] compressed, or null if that wouldn't make it smaller. */
    fun pack(data: ByteArray): ByteArray? {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArray(data.size)
            val n = deflater.deflate(out)
            return if (deflater.finished() && n < data.size) out.copyOf(n) else null
        } finally {
            deflater.end()
        }
    }

    /** Undoes [pack]; never gives more than one piece can hold, whatever was sent. */
    fun unpack(packed: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(packed)
            val out = ByteArray(MAX)
            var n = 0
            while (n < MAX && !inflater.finished()) {
                val got = inflater.inflate(out, n, MAX - n)
                if (got == 0) break
                n += got
            }
            return out.copyOf(n)
        } finally {
            inflater.end()
        }
    }

    fun hash(bytes: ByteArray, from: Int = 0, length: Int = bytes.size): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(bytes, from, length) }.digest().copyOf(HASH_BYTES)

    /** Calls [each] with every piece of [file] in order; returns the whole file's SHA-256. */
    fun scan(file: File, each: (offset: Long, chunk: Chunk) -> Unit): ByteArray {
        val whole = MessageDigest.getInstance("SHA-256")
        val piece = ByteArray(MAX)
        var n = 0
        var offset = 0L
        var h = 0L
        fun cut() {
            whole.update(piece, 0, n)
            each(offset, Chunk(n, hash(piece, 0, n)))
            offset += n
            n = 0
            h = 0
        }
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                for (i in 0 until read) {
                    val b = buffer[i]
                    piece[n++] = b
                    h = (h shl 1) + GEAR[b.toInt() and 0xff]
                    // The high bits depend on the last 64 bytes; the low ones on only a few.
                    if (n == MAX || (n >= MIN && ((h ushr 40) and MASK) == 0L)) cut()
                }
            }
        }
        if (n > 0) cut()
        return whole.digest()
    }

    fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest()
    }
}

/**
 * Builds a new version in [part] from pieces already on this phone and pieces sent. Every piece is checked
 * as it's written, so an interrupted download picks up where it left off.
 */
class Assembly(private val part: File, private val chunks: List<Chunk>) {
    private val offsets = LongArray(chunks.size + 1).also { for (i in chunks.indices) it[i + 1] = it[i] + chunks[i].length }
    private val missing = sortedSetOf<Int>()
    val size get() = offsets.last()
    val missingBytes get() = missing.sumOf { chunks[it].length.toLong() }
    val done get() = missing.isEmpty()

    /** Fills in what's already here: from an earlier attempt, and from [base], the installed version. */
    fun prepare(base: File?) {
        missing.clear()
        val local = HashMap<String, Pair<Long, Int>>()
        if (base != null && base.exists()) Chunks.scan(base) { offset, c -> local.putIfAbsent(key(c.hash), offset to c.length) }
        RandomAccessFile(part, "rw").use { out ->
            val had = out.length()
            if (had != size) out.setLength(size)
            val source = base?.takeIf { it.exists() }?.let { RandomAccessFile(it, "r") }
            source.use {
                val buffer = ByteArray(Chunks.MAX)
                for (i in chunks.indices) {
                    val c = chunks[i]
                    if (offsets[i + 1] <= had) {
                        out.seek(offsets[i])
                        out.readFully(buffer, 0, c.length)
                        if (Chunks.hash(buffer, 0, c.length).contentEquals(c.hash)) continue
                    }
                    val at = local[key(c.hash)]
                    if (at != null && at.second == c.length && source != null) {
                        source.seek(at.first)
                        source.readFully(buffer, 0, c.length)
                        if (Chunks.hash(buffer, 0, c.length).contentEquals(c.hash)) {
                            out.seek(offsets[i])
                            out.write(buffer, 0, c.length)
                            continue
                        }
                    }
                    missing += i
                }
            }
        }
    }

    /** The next pieces to ask for, leaving out those already [asked] for. */
    fun next(count: Int, asked: Set<Int>): List<Int> = missing.asSequence().filter { it !in asked }.take(count).toList()

    /** Writes a piece that arrived; false if it isn't the one expected. */
    fun put(index: Int, data: ByteArray): Boolean {
        val c = chunks.getOrNull(index) ?: return false
        if (index !in missing) return true
        if (data.size != c.length || !Chunks.hash(data).contentEquals(c.hash)) return false
        RandomAccessFile(part, "rw").use { it.seek(offsets[index]); it.write(data) }
        missing -= index
        return true
    }

    private fun key(hash: ByteArray) = String(hash, Charsets.ISO_8859_1)
}
