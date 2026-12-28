package app.homing.safety

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.EventEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.SafetyStateEntity
import app.homing.data.SafetyStore
import app.homing.data.SpareSpace
import app.homing.location.LocationService
import app.homing.transport.SmsLink
import app.homing.transport.SmsPayload
import app.homing.ui.MainActivity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What happens on this phone when the partner's phone reports a safety event, whether it arrived over
 * the internet (Tor) or by emergency text. The same event can arrive both ways; it's acted on once.
 */
object PartnerAlerts {
    const val KIND_SOS_START = "sos_start"
    const val KIND_SOS_END = "sos_end"
    const val KIND_DURESS = EventEntity.TYPE_DURESS
    const val KIND_LAST_GASP = "last_gasp"

    /** The reply to an SOS when this phone's notifications are off, so no alarm could show. */
    const val KIND_SOS_MUTED = "sos_muted"

    /** Location stopped on the other phone, without it being paused. */
    const val KIND_LOCATION_OFF = "location_off"

    private val lock = Mutex()

    private const val CHANNEL_SOS = "partner_sos"

    /** For when Homing rings by itself (see [SosAlarm]), so the notification needn't as well. */
    private const val CHANNEL_SOS_RINGING = "partner_sos_ringing"
    private const val CHANNEL_ALERTS = "partner_alerts"
    private const val CHANNEL_INFO = "partner_info"
    private const val ID_SOS = 10
    private const val ID_LOST_CONTACT = 11
    private const val ID_INFO = 12

    /** Anything at all arrived from the partner's phone. */
    suspend fun heard(context: Context, at: Long = System.currentTimeMillis()) {
        // (A time still to come was saved while this phone's clock was wrong.)
        SafetyStore.update(context) {
            if (at > it.partnerLastHeardAt || it.partnerLastHeardAt > at + 60_000) it.copy(partnerLastHeardAt = at) else it
        }
    }

    /**
     * A safety or sharing event from the partner. Returns false if it was already handled, or is over.
     * [sosStartedAt] is when the SOS it belongs to began, where the message says so (texts do).
     *
     * It's logged only once it's been handled: if Homing is stopped half way, it's handled again, not lost.
     */
    suspend fun onEvent(context: Context, kind: String, time: Long, sosStartedAt: Long = 0): Boolean = lock.withLock {
        val dao = HomingDatabase.get(context).dao()
        // Nothing from a phone marked lost is trusted: whoever has it now could be sending it.
        if (LostPhone.isLost(dao.partner())) {
            if (LostPhone.isErasing(kind)) LostPhone.onErasing(context, kind)
            return false
        }
        if (LostPhone.isEraseRequest(kind)) {
            LostPhone.onEraseRequest(context, kind)
            return true
        }
        if (SmsLink.isCatchUp(kind)) {
            SmsLink.onCatchUp(context, kind)
            return true
        }
        // Map open on the other phone: frequent and short-lived, so not logged as an event.
        if (Watch.isWatch(kind)) {
            if (dao.sharingState()?.paused != true) Watch.onPartner(context, kind)
            return true
        }
        val at = SafetyStore.wholeSecond(time)
        val type = "partner_$kind"
        if (dao.countEvents(type, at) > 0) return false
        val new = when {
            (kind == KIND_SOS_START || kind == KIND_DURESS) && SafetyStore.get(context).let { isOver(it, at) || isOver(it, sosStartedAt) } -> false
            Find.isRequest(kind) -> true.also { Find.onRequest(context, kind) }
            WalkController.isWalkEvent(kind) -> true.also { WalkController.onPartnerEvent(context, kind, at) }
            app.homing.places.PlaceStore.isPlaceEvent(kind) -> true.also { app.homing.places.PlaceStore.onPartnerEvent(context, kind, at) }
            else -> true.also { act(context, kind, at, sosStartedAt) }
        }
        dao.addEvent(EventEntity(type = type, createdAt = at, sent = true))
        app.homing.widget.PartnerWidget.refresh(context, force = true)
        return new
    }

    /** Whether something sent at [time] belongs to the partner's last SOS, which has ended. */
    private fun isOver(state: SafetyStateEntity, time: Long) = time != 0L && state.partnerSosOverTo != 0L &&
        (time == state.partnerSosOverFrom || time > state.partnerSosOverFrom && time < state.partnerSosOverTo)

    private suspend fun act(context: Context, kind: String, at: Long, sosStartedAt: Long) {
        val dao = HomingDatabase.get(context).dao()
        val name = dao.partner()?.displayName ?: "Your partner"
        when (kind) {
            KIND_SOS_START, KIND_DURESS -> {
                val duress = kind == KIND_DURESS
                // The alarm comes first: nothing that can fail may stop it.
                SpareSpace.release(context)
                alarm(context, name, duress)
                SafetyStore.update(context) {
                    it.copy(
                        partnerSosActive = true,
                        partnerSosStartedAt = if (it.partnerSosActive) it.partnerSosStartedAt else at,
                        partnerSosDuress = it.partnerSosDuress || duress,
                    )
                }
                if (!canAlert(context)) SosController.queue(context, KIND_SOS_MUTED, at)
                LocationService.kickLink()
            }
            KIND_SOS_MUTED -> SafetyStore.update(context) {
                if (it.sosActive && at == it.sosStartedAt) it.copy(sosDeliveredAt = System.currentTimeMillis(), sosDeliveredVia = VIA_MUTED) else it
            }
            KIND_LOCATION_OFF -> info(context, "$name's location is off", "Their phone stopped sharing. SOS still works.")
            KIND_SOS_END -> {
                val before = SafetyStore.get(context)
                val wasDuress = before.partnerSosDuress
                // A late text ending an earlier SOS doesn't end one started since.
                if (before.partnerSosActive && sosStartedAt != 0L && sosStartedAt < before.partnerSosStartedAt && at < before.partnerSosStartedAt) return
                val from = if (sosStartedAt != 0L) sosStartedAt else if (before.partnerSosActive) before.partnerSosStartedAt else at
                SafetyStore.update(context) {
                    it.copy(partnerSosActive = false, partnerSosDuress = false, partnerSosOverFrom = minOf(from, at), partnerSosOverTo = at)
                }
                SosAlarm.stop(context)
                manager(context).cancel(ID_SOS)
                info(
                    context, "$name ended their SOS",
                    if (wasDuress) "Their phone earlier sent a duress alert, so check in carefully." else "They've marked themselves safe.",
                )
            }
            KIND_LAST_GASP -> {
                val battery = dao.latestPoint(LocationPointEntity.OWNER_PARTNER)?.batteryPercent
                info(
                    context, "$name's phone is about to go off",
                    "Battery nearly flat or switching off" + (battery?.let { " ($it%)" } ?: "") +
                        ". Their last position is on the map.",
                )
            }
        }
    }

    /** An emergency text from the partner, already decrypted and checked. */
    suspend fun onText(context: Context, payload: SmsPayload) {
        val dao = HomingDatabase.get(context).dao()
        if (payload.kind == SmsPayload.Kind.ACK) LostPhone.onConfirmed(context, textRef = payload.ref)
        if (LostPhone.isLost(dao.partner())) return
        if (payload.kind == SmsPayload.Kind.WIPE) return LostPhone.onEraseText(context, payload)
        // Neither of these may stop an alarm.
        runCatching { heard(context) }
        if (payload.hasLocation && app.homing.location.LocationPolicy.onEarth(payload.latitude!!, payload.longitude!!)) {
            runCatching {
                dao.addPoint(
                    LocationPointEntity(
                        owner = LocationPointEntity.OWNER_PARTNER, time = minOf(payload.time, System.currentTimeMillis()),
                        latitude = payload.latitude, longitude = payload.longitude,
                        accuracyM = payload.accuracyM.toFloat(), speedMps = null,
                        batteryPercent = payload.batteryPercent.coerceAtLeast(0), source = SOURCE_TEXT,
                    ),
                )
            }
        }
        when (payload.kind) {
            SmsPayload.Kind.SOS_START -> if (onEvent(context, KIND_SOS_START, payload.time)) acknowledge(context, payload.time)
            SmsPayload.Kind.DURESS -> if (onEvent(context, KIND_DURESS, payload.time, sosStartedAt = payload.ref)) acknowledge(context, payload.time)
            // An update during an SOS: if the start never arrived, this starts it.
            SmsPayload.Kind.SOS -> if (!SafetyStore.get(context).partnerSosActive && onEvent(context, KIND_SOS_START, payload.ref)) acknowledge(context, payload.ref)
            SmsPayload.Kind.SOS_END -> onEvent(context, KIND_SOS_END, payload.time, sosStartedAt = payload.ref)
            SmsPayload.Kind.LAST_GASP -> onEvent(context, KIND_LAST_GASP, payload.time)
            SmsPayload.Kind.TEST -> {
                acknowledge(context, payload.time, alarm = false)
                val name = dao.partner()?.displayName ?: "your partner"
                info(context, "Test text from $name received", "Emergency texts work between your phones.")
            }
            SmsPayload.Kind.WIPE -> Unit
            SmsPayload.Kind.ACK, SmsPayload.Kind.ACK_MUTED -> {
                val ref = payload.ref
                val via = if (payload.kind == SmsPayload.Kind.ACK) VIA_TEXT else VIA_MUTED
                val now = System.currentTimeMillis()
                SafetyStore.update(context) {
                    when {
                        it.sosActive && ref == it.sosStartedAt && it.sosDeliveredAt == 0L ->
                            it.copy(sosDeliveredAt = now, sosDeliveredVia = via)
                        ref == it.testTextSentAt -> it.copy(testTextConfirmedAt = now)
                        else -> it
                    }
                }
            }
        }
    }

    /** The SOS start was acknowledged over the internet (its outbox row was confirmed). */
    suspend fun onAcknowledged(context: Context, outboxIds: List<Long>) {
        val now = System.currentTimeMillis()
        SafetyStore.update(context) {
            if (it.sosActive && it.sosDeliveredAt == 0L && it.sosOutboxId != 0L && it.sosOutboxId in outboxIds) {
                it.copy(sosDeliveredAt = now, sosDeliveredVia = VIA_INTERNET)
            } else {
                it
            }
        }
    }

    /** Whether an SOS alarm can show on this phone at all. */
    fun canAlert(context: Context): Boolean {
        val manager = manager(context)
        return manager.areNotificationsEnabled() &&
            listOf(CHANNEL_SOS, CHANNEL_SOS_RINGING).none { manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE }
    }

    /** Confirms a text arrived. An SOS that couldn't sound its alarm is confirmed as just that. */
    private suspend fun acknowledge(context: Context, ref: Long, alarm: Boolean = true) {
        val kind = if (!alarm || canAlert(context)) SmsPayload.Kind.ACK else SmsPayload.Kind.ACK_MUTED
        SmsLink.send(context, SmsPayload(kind, time = System.currentTimeMillis(), ref = ref))
    }

    /**
     * Loud, insistent alert: the partner may need help. Homing rings by itself, on silent too. The
     * notification makes the sound as well unless Homing is sure to keep running: without its sharing
     * service the phone can stop it at any moment, and Android 17 doesn't let it make a sound at all.
     */
    private fun alarm(context: Context, name: String, duress: Boolean) {
        val manager = manager(context)
        val rings = canAlert(context) && runCatching { SosAlarm.start(context) }.getOrDefault(false) && LocationService.status.value.running
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS_RINGING, "Partner SOS (rings on silent)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Homing rings like an alarm clock, even on silent."
                enableVibration(false)
                setSound(null, null)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SOS, "Partner SOS", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Loud alerts when your partner sends an SOS or uses their duress PIN."
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
            },
        )
        val title = if (duress) "$name may need help" else "$name sent an SOS"
        val body = if (duress) {
            "$name unlocked Homing with their duress PIN, so they may not be able to talk freely. " +
                "Their location now updates every 10 seconds. Don't contact them in a way that could put them at risk."
        } else {
            "$name held the SOS button. Their location now updates every 10 seconds. Open Homing to see where they are."
        }
        val stop = PendingIntent.getBroadcast(
            context, 7, Intent(context, SosAlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, if (rings) CHANNEL_SOS_RINGING else CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_stat_homing)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setColor(0xFFFF4D4F.toInt())
            .setContentIntent(openApp(context, 3, answers = true))
            .setDeleteIntent(stop)
            .addAction(0, "Stop alarm", stop)
            .setAutoCancel(true)
        // (Opening by itself on a locked phone isn't an answer: nobody may have seen it yet.)
        if (Build.VERSION.SDK_INT < 34 || manager.canUseFullScreenIntent()) builder.setFullScreenIntent(openApp(context, 4), true)
        manager.notify(ID_SOS, builder.build().apply { flags = flags or Notification.FLAG_INSISTENT })
    }

    fun lostContact(context: Context, name: String, minutes: Long, thisPhoneOffline: Boolean) {
        val manager = manager(context)
        alertsChannel(manager)
        val body = (if (thisPhoneOffline) "This phone can't reach the internet right now either. " else "") +
            "$name's phone may be switched off, out of signal, or Homing may have been closed. Their last position is on the map."
        manager.notify(
            ID_LOST_CONTACT,
            NotificationCompat.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("No contact with $name for ${minutesText(minutes)}")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setColor(0xFFFF4D4F.toInt())
                .setContentIntent(openApp(context, 5))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun clearLostContact(context: Context) = manager(context).cancel(ID_LOST_CONTACT)

    private fun info(context: Context, title: String, body: String) {
        val manager = manager(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_INFO, "Partner updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "SOS ended, low battery and test messages."
            },
        )
        manager.notify(
            ID_INFO,
            NotificationCompat.Builder(context, CHANNEL_INFO)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(openApp(context, 6))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun alertsChannel(manager: NotificationManager) = manager.createNotificationChannel(
        NotificationChannel(CHANNEL_ALERTS, "Partner safety alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When your partner may need help."
            enableVibration(true)
        },
    )

    private fun minutesText(minutes: Long) = if (minutes < 120) "$minutes minutes" else "${minutes / 60} hours"

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun openApp(context: Context, code: Int, answers: Boolean = false) = PendingIntent.getActivity(
        context, code,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_ANSWERS_SOS, answers),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** On the intent that opens Homing: the SOS notification was tapped, so the alarm can stop. */
    const val EXTRA_ANSWERS_SOS = "answersSos"

    const val SOURCE_TEXT = "text"
    const val VIA_INTERNET = "internet"
    const val VIA_TEXT = "text"

    /** It arrived, but the partner's notifications are off. */
    const val VIA_MUTED = "muted"
}
