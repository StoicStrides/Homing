package app.homing.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/** A few megabytes kept back, so an SOS can still be saved and sent when the phone's storage is full. */
object SpareSpace {
    private const val BYTES = 8L * 1024 * 1024
    private const val LOW_BYTES = 200L * 1024 * 1024

    private fun file(context: Context) = File(context.filesDir, "spare")

    fun low(context: Context) = context.filesDir.usableSpace < LOW_BYTES

    /** Sets the space aside, if there's room to spare. */
    fun keep(context: Context) {
        val file = file(context)
        if (file.length() >= BYTES || low(context)) return
        runCatching {
            FileOutputStream(file).use { out ->
                val block = ByteArray(64 * 1024) { it.toByte() }
                repeat((BYTES / block.size).toInt()) { out.write(block) }
                out.fd.sync()
            }
        }.onFailure { file.delete() }
    }

    /** Gives it up, for something that matters. */
    fun release(context: Context) {
        file(context).delete()
    }
}
