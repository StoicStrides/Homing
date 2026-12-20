package app.homing.pairing

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Draws the pairing QR code, then checks that it can be read back before it's shown.
 * A small share of codes confuse QR readers (part of the data looks like a corner marker),
 * so if a drawing doesn't read back, it's redrawn with another of the eight QR mask patterns.
 */
object PairingQr {
    private val levels = listOf(ErrorCorrectionLevel.M, ErrorCorrectionLevel.L)

    fun render(text: String, size: Int): BitMatrix {
        val decoder = QrDecoder()
        var fallback: BitMatrix? = null
        for (level in levels) {
            for (mask in listOf<Int?>(null) + (0..7)) {
                val matrix = encode(text, size, level, mask)
                if (fallback == null) fallback = matrix
                if (readsBack(decoder, matrix, text)) return matrix
            }
        }
        return checkNotNull(fallback)
    }

    private fun encode(text: String, size: Int, level: ErrorCorrectionLevel, mask: Int?): BitMatrix {
        val hints = mutableMapOf<EncodeHintType, Any>(
            EncodeHintType.ERROR_CORRECTION to level,
            EncodeHintType.MARGIN to 0,
        )
        if (mask != null) hints[EncodeHintType.QR_MASK_PATTERN] = mask
        return QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    }

    /** Renders the matrix with a white border, as on screen, and at a smaller size, as a camera might see it. */
    private fun readsBack(decoder: QrDecoder, matrix: BitMatrix, text: String): Boolean =
        intArrayOf(1, 2).all { step -> decoder.decode(luminance(matrix, step), width(matrix, step), width(matrix, step)) == text }

    private fun width(matrix: BitMatrix, step: Int) = matrix.width / step + BORDER * 2

    private fun luminance(matrix: BitMatrix, step: Int): ByteArray {
        val inner = matrix.width / step
        val w = inner + BORDER * 2
        val data = ByteArray(w * w) { 0xFF.toByte() }
        for (y in 0 until inner) for (x in 0 until inner) {
            if (matrix[x * step, y * step]) data[(y + BORDER) * w + (x + BORDER)] = DARK
        }
        return data
    }

    private const val BORDER = 40
    private const val DARK: Byte = 0x07
}
