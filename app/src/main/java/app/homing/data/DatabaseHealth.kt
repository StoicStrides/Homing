package app.homing.data

import android.content.Context
import kotlinx.coroutines.CoroutineExceptionHandler

/** Whether Homing's saved data can be opened. If it can't, the app says so instead of crashing each time. */
object DatabaseHealth {
    enum class State {
        FINE,

        /** Android has lost the key, or the file is damaged. */
        UNREADABLE,

        /** The phone's storage is full. */
        NO_SPACE,
    }

    private const val FULL_BYTES = 20L * 1024 * 1024
    @Volatile private var app: Context? = null

    fun install(context: Context) {
        app = context.applicationContext
    }

    /** Tries to open it. Don't call on the main thread. */
    fun check(context: Context): State {
        if (opens(context)) return State.FINE
        if (context.filesDir.usableSpace >= FULL_BYTES) return State.UNREADABLE
        SpareSpace.release(context)
        return if (opens(context)) State.FINE else State.NO_SPACE
    }

    private fun opens(context: Context) = runCatching {
        HomingDatabase.get(context).openHelper.writableDatabase.query("SELECT COUNT(*) FROM sqlite_schema").use { it.moveToFirst() }
    }.isSuccess

    /** For work in the background: a database that can't be opened isn't a crash; anything else still is. */
    val guard = handler {}

    fun handler(onUnreadable: () -> Unit) = CoroutineExceptionHandler { _, error ->
        val context = app
        if (context != null && check(context) != State.FINE) {
            onUnreadable()
        } else {
            val thread = Thread.currentThread()
            (thread.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler())?.uncaughtException(thread, error)
        }
    }
}
