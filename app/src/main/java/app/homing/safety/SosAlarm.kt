package app.homing.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.homing.R

/**
 * Rings for the partner's SOS the way an alarm clock does: Homing plays the sound itself, as an alarm and at
 * full alarm volume. A notification's own sound isn't enough, because some phones (Samsung's among them)
 * mute every notification on silent, even one marked as an alarm.
 *
 * It rings until someone answers it (opens Homing, or taps Stop), the SOS ends, or [LASTS_MS] is up.
 */
object SosAlarm {
    const val LASTS_MS = 10 * 60_000L
    const val TEST_MS = 6_000L

    /** Wall-clock time a real alarm rings until (0: not ringing), and the alarm volume to put back (-1: unchanged). */
    private const val KEY_UNTIL = "until"
    private const val KEY_VOLUME = "volumeBefore"

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var timeout: Runnable? = null

    /** Starts ringing, or keeps ringing for longer. Returns whether the sound is playing. */
    @Synchronized
    fun start(context: Context, forMs: Long = LASTS_MS, test: Boolean = false): Boolean {
        val app = context.applicationContext
        val prefs = prefs(app)
        if (!test) prefs.edit().putLong(KEY_UNTIL, System.currentTimeMillis() + forMs).commit()
        // A test never cuts a real alarm short.
        else if (player != null) return true
        timeout?.let(handler::removeCallbacks)
        timeout = Runnable { stop(app) }.also { handler.postDelayed(it, forMs) }
        vibrate(app)
        if (player != null) return true
        louder(app)
        runCatching {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build()
            audio(app).requestAudioFocus(request)
            focus = request
        }
        val p = MediaPlayer()
        return runCatching {
            app.resources.openRawResourceFd(R.raw.sos_alarm).use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            p.setAudioAttributes(attributes)
            p.isLooping = true
            p.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            p.prepare()
            p.start()
            player = p
        }.onFailure { runCatching { p.release() } }.isSuccess
    }

    /** Stops ringing and puts the alarm volume back. */
    @Synchronized
    fun stop(context: Context) {
        val app = context.applicationContext
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val was = player
        player = null
        if (was != null) {
            runCatching { was.stop() }
            runCatching { was.release() }
        }
        runCatching { vibrator(app)?.cancel() }
        focus?.let { runCatching { audio(app).abandonAudioFocusRequest(it) } }
        focus = null
        val prefs = prefs(app)
        val before = prefs.getInt(KEY_VOLUME, -1)
        // Only if it's still where this put it: a volume someone chose since is left alone.
        if (before >= 0) runCatching {
            val audio = audio(app)
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)) {
                audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0)
            }
        }
        if (before >= 0 || prefs.getLong(KEY_UNTIL, 0) != 0L) prefs.edit().clear().commit()
    }

    /** Someone is there: they touched Homing. Does nothing unless it's ringing. */
    fun answered(context: Context) {
        if (player != null || timeout != null) stop(context)
    }

    /** After Homing was closed by the phone and started again: carries on ringing if nobody had answered. */
    @Synchronized
    fun resume(context: Context, sosActive: Boolean) {
        if (player != null) return
        val prefs = prefs(context.applicationContext)
        val left = prefs.getLong(KEY_UNTIL, 0) - System.currentTimeMillis()
        if (sosActive && left in 1_000..LASTS_MS) start(context, left) else if (prefs.all.isNotEmpty()) stop(context)
    }

    private fun louder(app: Context) = runCatching {
        val audio = audio(app)
        val now = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (audio.isVolumeFixed || now >= most) return@runCatching
        val prefs = prefs(app)
        if (prefs.getInt(KEY_VOLUME, -1) < 0) prefs.edit().putInt(KEY_VOLUME, now).commit()
        audio.setStreamVolume(AudioManager.STREAM_ALARM, most, 0)
    }

    private fun vibrate(app: Context) {
        runCatching {
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0)
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator(app)?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                vibrator(app)?.vibrate(effect, attributes)
            }
        }
    }

    /** A few firm buzzes that are felt on silent too, without a sound. */
    fun nudge(context: Context) {
        val app = context.applicationContext
        if (player != null) return
        runCatching {
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 600, 250, 600, 250, 600), -1)
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator(app)?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                vibrator(app)?.vibrate(effect, attributes)
            }
        }
    }

    private fun vibrator(app: Context): Vibrator? =
        (if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java))?.takeIf { it.hasVibrator() }

    private fun audio(app: Context) = app.getSystemService(AudioManager::class.java)

    private fun prefs(app: Context) = app.getSharedPreferences("sos_alarm", Context.MODE_PRIVATE)
}

/** The SOS notification's Stop button, or the notification swiped away. */
class SosAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = SosAlarm.stop(context)
}
