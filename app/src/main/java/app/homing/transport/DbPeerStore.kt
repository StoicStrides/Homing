package app.homing.transport

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.EventEntity
import app.homing.data.HomingDao
import app.homing.data.LocationPointEntity
import app.homing.data.ReceivedIdEntity
import app.homing.ui.MainActivity

/** The encrypted database behind the peer link: the outbox going out, the partner's updates coming in. */
class DbPeerStore(
    private val context: Context,
    private val dao: HomingDao,
    private val partnerName: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : PeerStore {
    override suspend fun pendingAfter(afterId: Long, limit: Int) =
        dao.outboxAfter(afterId, limit).map { it.id to it.body }

    override suspend fun acknowledge(ids: List<Long>) = dao.deleteOutbox(ids)

    override suspend fun firstTimeReceived(remoteId: Long) =
        dao.markReceived(ReceivedIdEntity(remoteId, clock())) != -1L

    override suspend fun onLocation(message: WireMessage.Location) {
        dao.addPoint(
            LocationPointEntity(
                owner = LocationPointEntity.OWNER_PARTNER, time = message.time, latitude = message.latitude,
                longitude = message.longitude, accuracyM = message.accuracyM, speedMps = message.speedMps,
                batteryPercent = message.batteryPercent, source = message.source,
            ),
        )
    }

    override suspend fun onEvent(message: WireMessage.Event) {
        dao.addEvent(EventEntity(type = "partner_" + message.kind, createdAt = message.time, sent = true))
        if (message.kind == EventEntity.TYPE_DURESS) alertDuress()
    }

    /** The partner unlocked Homing with their duress PIN: a loud, high-priority alert on this phone. */
    private fun alertDuress() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Partner safety alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When your partner may need help."
                enableVibration(true)
            },
        )
        val open = PendingIntent.getActivity(
            context, 3, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ALERT_ID,
            NotificationCompat.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("$partnerName may need help")
                .setContentText("$partnerName unlocked Homing with their duress PIN. Open Homing to see where they are.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$partnerName unlocked Homing with their duress PIN. Open Homing to see where they are. Don't contact them in a way that could put them at risk."))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setColor(0xFFFF4D4F.toInt())
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL_ALERTS = "partner_alerts"
        const val ALERT_ID = 10
    }
}
