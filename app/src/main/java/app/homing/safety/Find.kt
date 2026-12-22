package app.homing.safety

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.HomingDatabase
import app.homing.data.SafetyStore
import app.homing.location.LocationService
import app.homing.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Find Liv now": asks the partner's phone for a fresh reading straight away, and both phones share live
 * (every 10 seconds) for 10 minutes so you can find each other. The partner is told it happened.
 */
object Find {
    private const val KIND = "locate:"
    private const val CHANNEL = "find"
    private const val NOTIFICATION_ID = 50

    private val _requestedAt = MutableStateFlow(0L)

    /** When this phone last asked (0: not recently). */
    val requestedAt: StateFlow<Long> = _requestedAt

    fun isRequest(kind: String) = kind.startsWith(KIND)

    suspend fun request(context: Context) {
        val now = System.currentTimeMillis()
        val until = now + LocationService.LIVE_MS
        SosController.queue(context, KIND + until, SafetyStore.wholeSecond(now))
        LocationService.kickLink()
        LocationService.setLive(context, until)
        LocationService.requestUpdateNow()
        _requestedAt.value = now
    }

    /** The partner asked where this phone is. Answers unless sharing is paused, and says so either way. */
    suspend fun onRequest(context: Context, kind: String) {
        val now = System.currentTimeMillis()
        val until = kind.removePrefix(KIND).toLongOrNull()?.coerceAtMost(now + LocationService.LIVE_MS) ?: return
        if (until <= now) return // asked long ago; no longer useful
        val dao = HomingDatabase.get(context).dao()
        val name = dao.partner()?.displayName ?: "Your partner"
        val paused = dao.sharingState()?.paused == true
        if (!paused) {
            LocationService.setLive(context, until)
            LocationService.requestUpdateNow()
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Finding each other", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When your partner asks where you are."
            },
        )
        val body = if (paused) {
            "Your sharing is paused, so nothing was sent."
        } else {
            "Your location is shared every 10 seconds for 10 minutes. You can stop it from your card on the map."
        }
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("$name is looking for you")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, 51, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .setAutoCancel(true)
                .build(),
        )
    }
}
