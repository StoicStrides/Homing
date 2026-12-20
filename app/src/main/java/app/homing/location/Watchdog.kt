package app.homing.location

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.HomingDatabase
import app.homing.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Checks about every 15 minutes that location sharing is still running, and restarts it if the
 * phone has stopped it. If Android won't allow a restart from the background, it shows a
 * notification asking to open Homing instead, so sharing never stops silently.
 */
object Watchdog {
    private const val INTERVAL_MS = 15 * 60_000L

    fun schedule(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + INTERVAL_MS,
            INTERVAL_MS,
            pendingIntent(context),
        )
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, WatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    internal fun notifyStopped(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Sharing problems", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Tells you if location sharing stopped and couldn't restart by itself."
            },
        )
        val open = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("Location sharing stopped")
                .setContentText("Your phone stopped Homing. Tap to start sharing again.")
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    private const val CHANNEL_ID = "sharing_problems"
    private const val NOTIFICATION_ID = 2
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (LocationService.status.value.running) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val sharing = HomingDatabase.get(context).dao().sharingState()
                if (sharing?.enabled != true) {
                    Watchdog.cancel(context)
                    return@launch
                }
                if (!LocationService.hasLocationPermission(context) && !LocationService.hasApproximatePermission(context)) return@launch
                try {
                    LocationService.start(context, reason = LocationService.REASON_WATCHDOG)
                } catch (e: IllegalStateException) {
                    // Android refused to start it from the background (ForegroundServiceStartNotAllowedException).
                    Watchdog.notifyStopped(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
