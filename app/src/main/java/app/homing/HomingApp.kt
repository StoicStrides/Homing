package app.homing

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File

class HomingApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        app.homing.safety.LostPhone.finishErase(this)
        app.homing.data.DatabaseHealth.install(this)
        app.homing.ui.Buzz.init(this)
        app.homing.ui.glass.Look.init(this)
        app.homing.map.MapNetwork.block(this)
    }
}

/**
 * Keeps the details of the last crash in a file on this phone only. Nothing is sent anywhere:
 * the app shows the details next time it's opened, and you choose whether to copy and share them.
 * Only the error itself is saved: never locations, keys, names or PINs.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val file = File(context.filesDir, FILE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                file.writeText(
                    "Homing ${BuildConfig.VERSION_NAME} on Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
                        error.stackTraceToString().take(12_000),
                )
            }
            if (generateSequence(error) { it.cause }.any { e -> e.stackTrace.any { it.className.startsWith("app.homing.ui.glass") } }) {
                runCatching { app.homing.ui.glass.Look.backToSolid(context) }
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String? = File(context.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
    }
}
