package app.homing.crypto

import java.security.MessageDigest

/**
 * A 30-digit number both partners compare in person after scanning each other's
 * QR codes. It is derived from both phones' public keys and is the same on both
 * phones regardless of who scanned first. A mismatch means a code was swapped.
 */
object SafetyNumber {
    private const val ITERATIONS = 5200
    private const val VERSION: Byte = 1

    fun compute(
        myX25519: ByteArray, myEd25519: ByteArray,
        theirX25519: ByteArray, theirEd25519: ByteArray,
    ): String {
        val mine = fingerprintHalf(myX25519, myEd25519)
        val theirs = fingerprintHalf(theirX25519, theirEd25519)
        val (first, second) = if (compareUnsigned(mine, theirs) <= 0) mine to theirs else theirs to mine
        return digits(first, 3) + digits(second, 3)
    }

    /** Groups the 30 digits for display, e.g. "12345 67890 ...". */
    fun format(number: String): String = number.chunked(5).joinToString(" ")

    private fun fingerprintHalf(x25519: ByteArray, ed25519: ByteArray): ByteArray {
        val key = byteArrayOf(VERSION) + x25519 + ed25519
        val digest = MessageDigest.getInstance("SHA-512")
        var hash = key
        repeat(ITERATIONS) {
            digest.update(hash)
            hash = digest.digest(key)
        }
        return hash
    }

    private fun digits(hash: ByteArray, groups: Int): String = buildString {
        for (i in 0 until groups) {
            var value = 0L
            for (j in 0 until 5) value = (value shl 8) or (hash[i * 5 + j].toLong() and 0xff)
            append((value % 100_000).toString().padStart(5, '0'))
        }
    }

    private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (c != 0) return c
        }
        return 0
    }
}
