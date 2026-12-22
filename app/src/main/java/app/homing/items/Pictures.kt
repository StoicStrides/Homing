package app.homing.items

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Pictures for people and items. A chosen photo is cut to a centred square, shrunk to [SIZE] pixels and
 * saved as WebP. Re-encoding drops everything but the pixels, including where and when it was taken.
 */
object Pictures {
    const val SIZE = 160
    private const val MAX_BYTES = 40_000

    /** Reads, crops and shrinks a photo the person picked. Null if it can't be read. */
    fun fromUri(context: Context, uri: Uri): ByteArray? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val shortest = min(info.size.width, info.size.height)
            if (shortest > SIZE * 2) {
                val scale = SIZE * 2.0 / shortest
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
        }
        encode(square(bitmap, SIZE))
    }.getOrNull()

    /** A centred square of [size] pixels. */
    fun square(bitmap: Bitmap, size: Int): Bitmap {
        val side = min(bitmap.width, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        return Bitmap.createScaledBitmap(cropped, size, size, true)
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        var quality = 85
        while (true) {
            val out = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            bitmap.compress(format, quality, out)
            if (out.size() <= MAX_BYTES || quality <= 30) return out.toByteArray()
            quality -= 15
        }
    }

    @Volatile private var cache: Map<String, Pair<Long, Bitmap>> = emptyMap()

    /** The pictures from the last [decodeAll], by key. */
    val lastDecoded: Map<String, Bitmap> get() = cache.mapValues { it.value.second }

    /** Decodes stored pictures, reusing any already decoded at the same version. */
    fun decodeAll(rows: List<app.homing.data.PictureEntity>): Map<String, Bitmap> {
        val next = rows.mapNotNull { row ->
            val known = cache[row.key]
            val bitmap = if (known != null && known.first == row.updatedAt) known.second else decode(row.image)
            bitmap?.let { row.key to (row.updatedAt to it) }
        }.toMap()
        cache = next
        return next.mapValues { it.value.second }
    }

    fun decode(bytes: ByteArray?): Bitmap? = bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }

    /**
     * A round badge for the map: the [picture] if there is one, otherwise [emoji] or [initial] on
     * [background], with a white ring. Sized in dp for the screen it's drawn on.
     */
    fun badge(context: Context, picture: Bitmap?, emoji: String?, initial: String?, background: Int, sizeDp: Float, ring: Int = 0xFFFFFFFF.toInt()): Bitmap {
        val metrics = context.resources.displayMetrics
        val px = max(8, (sizeDp * metrics.density).toInt())
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        out.density = metrics.densityDpi
        val canvas = Canvas(out)
        val ringWidth = 2.5f * metrics.density
        val r = px / 2f
        canvas.drawCircle(r, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring })
        val inner = r - ringWidth
        if (picture != null) {
            val shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val scale = (inner * 2) / min(picture.width, picture.height)
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(r - picture.width * scale / 2, r - picture.height * scale / 2)
                    },
                )
            }
            canvas.drawCircle(r, r, inner, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        } else {
            canvas.drawCircle(r, r, inner, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background })
            val text = emoji ?: initial ?: ""
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = inner * if (emoji != null) 1.05f else 0.95f
                color = 0xFF07070A.toInt()
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val y = r - (paint.descent() + paint.ascent()) / 2
            canvas.drawText(text, r, y, paint)
        }
        return out
    }
}
