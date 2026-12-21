package app.homing.safety

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.EventEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.SafetyStore
import app.homing.location.LocationPolicy
import app.homing.location.LocationService
import app.homing.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Walk me home: live updates every 20 seconds until you arrive or say you're safe. If you stop moving
 * for 5 minutes on the way, Homing asks "Are you OK?"; with no answer in 2 minutes, it sends an SOS.
 */
object WalkController {
    const val INTERVAL_MS = 20_000L
    const val STILL_MS = 5 * 60_000L
    const val ANSWER_MS = 2 * 60_000L
    private const val MOVED_M = 25.0

    const val START = "walk_start:"
    const val END = "walk_end:"
    const val STILL = "walk_still"
    const val OK = "walk_ok"

    private const val CHANNEL_CHECK = "walk_check"
    private const val CHANNEL_PARTNER = "partner_walk"
    private const val ID_CHECK = 40
    private const val ID_PARTNER = 41

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Where the walker last was when they counted as moving. Kept in memory; a restart just starts afresh. */
    @Volatile private var anchor: Pair<Double, Double>? = null

    private const val SPOT = "spot:"
    private const val ARRIVED_AT_SPOT_M = 75.0

    /** A destination that isn't a marked place: a spot picked on the map. */
    fun spotDestination(latitude: Double, longitude: Double) = "$SPOT$latitude,$longitude"

    fun isSpot(destination: String) = destination.startsWith(SPOT)

    private fun spot(destination: String): Pair<Double, Double>? {
        if (!isSpot(destination)) return null
        val parts = destination.removePrefix(SPOT).split(',')
        val lat = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val lon = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
        return lat to lon
    }

    /** The walk's name, after where it's going: "Walk me home", "Walk me to Work", "Walk me there", or "Walk me". */
    fun label(destinationName: String?, destinationId: String): String = when {
        destinationName?.trim().equals("home", ignoreCase = true) -> "Walk me home"
        destinationName != null -> "Walk me to $destinationName"
        isSpot(destinationId) -> "Walk me there"
        else -> "Walk me"
    }

    /** How to say someone is on the walk: "walking home", "walking to Work", "on a walk". */
    fun walking(destinationName: String?, destinationId: String): String = when {
        destinationName?.trim().equals("home", ignoreCase = true) -> "walking home"
        destinationName != null -> "walking to $destinationName"
        isSpot(destinationId) -> "walking to a spot on the map"
        else -> "on a walk"
    }

    fun isWalkEvent(kind: String) = kind.startsWith(START) || kind.startsWith(END) || kind == STILL || kind == OK

    suspend fun start(context: Context, destinationId: String?) {
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        anchor = null
        SafetyStore.update(context) {
            it.copy(walkActive = true, walkStartedAt = now, walkDestinationId = destinationId.orEmpty(), walkLastMoveAt = now, walkCheckAskedAt = 0)
        }
        HomingDatabase.get(context).dao().addEvent(EventEntity(type = "walk_start", createdAt = now))
        SosController.queue(context, START + destinationId.orEmpty(), now)
        runCatching { LocationService.start(context) }
        LocationService.kickLink()
    }

    /** Ends the walk: [arrived] at the destination, or ended by hand. */
    suspend fun end(context: Context, arrived: Boolean) {
        if (!SafetyStore.get(context).walkActive) return
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        SafetyStore.update(context) { it.copy(walkActive = false, walkCheckAskedAt = 0) }
        cancelCheck(context)
        SosController.queue(context, END + if (arrived) "arrived" else "ended", now)
        LocationService.kickLink()
    }

    /** A new position during the walk: moving at least 25 m counts as moving; reaching a spot destination ends it. */
    suspend fun onMyFix(context: Context, point: LocationPointEntity) {
        spot(SafetyStore.get(context).walkDestinationId)?.let { (lat, lon) ->
            if (point.accuracyM <= 100 && LocationPolicy.distanceM(lat, lon, point.latitude, point.longitude) <= ARRIVED_AT_SPOT_M) {
                end(context, arrived = true)
                return
            }
        }
        val last = anchor
        if (last == null || LocationPolicy.distanceM(last.first, last.second, point.latitude, point.longitude) >= MOVED_M) {
            anchor = point.latitude to point.longitude
            val wasAsking = SafetyStore.get(context).walkCheckAskedAt != 0L
            SafetyStore.update(context) { it.copy(walkLastMoveAt = point.time) }
            // Moving again while being asked counts as an answer.
            if (wasAsking && last != null) imOk(context)
        }
    }

    /** Arrived at a marked place: ends the walk if it's the destination. */
    suspend fun onArrived(context: Context, placeId: String) {
        val state = SafetyStore.get(context)
        if (state.walkActive && state.walkDestinationId == placeId) end(context, arrived = true)
    }

    /** Every 30 seconds while the location service runs. */
    suspend fun tick(context: Context, now: Long = System.currentTimeMillis()) {
        val state = SafetyStore.get(context)
        if (!state.walkActive) return
        when (decide(now, state.walkLastMoveAt, state.walkCheckAskedAt)) {
            Step.ASK -> {
                SafetyStore.update(context) { it.copy(walkCheckAskedAt = now) }
                SosController.queue(context, STILL, SafetyStore.wholeSecond(now))
                LocationService.kickLink()
                askAreYouOk(context)
            }
            Step.SOS -> {
                SafetyStore.update(context) { it.copy(walkActive = false, walkCheckAskedAt = 0) }
                cancelCheck(context)
                SosController.start(context, silent = false)
            }
            Step.WAIT -> Unit
        }
    }

    enum class Step { WAIT, ASK, SOS }

    fun decide(now: Long, lastMoveAt: Long, askedAt: Long): Step = when {
        askedAt != 0L && now - askedAt >= ANSWER_MS -> Step.SOS
        askedAt == 0L && now - lastMoveAt >= STILL_MS -> Step.ASK
        else -> Step.WAIT
    }

    suspend fun imOk(context: Context) {
        val now = System.currentTimeMillis()
        val asked = SafetyStore.get(context).walkCheckAskedAt != 0L
        SafetyStore.update(context) { it.copy(walkLastMoveAt = now, walkCheckAskedAt = 0) }
        cancelCheck(context)
        if (asked) {
            SosController.queue(context, OK, SafetyStore.wholeSecond(now))
            LocationService.kickLink()
        }
    }

    private fun askAreYouOk(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CHECK, "Walk me check", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "\"Are you OK?\" when you've stopped moving on a walk."
                enableVibration(true)
            },
        )
        val ok = PendingIntent.getBroadcast(
            context, 41, Intent(context, WalkActionReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ID_CHECK,
            NotificationCompat.Builder(context, CHANNEL_CHECK)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("Are you OK?")
                .setContentText("You haven't moved for 5 minutes. An SOS goes off in 2 minutes unless you answer.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("You haven't moved for 5 minutes on your walk. An SOS goes off in 2 minutes unless you answer."))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(open(context))
                .addAction(0, "I'm OK", ok)
                .setOngoing(true)
                .build(),
        )
    }

    private fun cancelCheck(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID_CHECK)

    /** The partner's walk started, ended, stalled or is fine again. */
    suspend fun onPartnerEvent(context: Context, kind: String, time: Long) {
        val dao = HomingDatabase.get(context).dao()
        val name = dao.partner()?.displayName ?: "Your partner"
        when {
            kind.startsWith(START) -> {
                val destination = kind.removePrefix(START)
                SafetyStore.update(context) { it.copy(partnerWalkActive = true, partnerWalkStartedAt = time, partnerWalkDestinationId = destination) }
                val place = dao.place(destination)?.takeIf { !it.deleted }?.name
                tell(context, "$name is ${walking(place, destination)}", "Their location updates every 20 seconds until they get there.")
            }
            kind.startsWith(END) -> {
                val state = SafetyStore.get(context)
                SafetyStore.update(context) { it.copy(partnerWalkActive = false) }
                val place = dao.place(state.partnerWalkDestinationId)?.takeIf { !it.deleted }?.name
                if (kind.endsWith("arrived")) {
                    tell(context, "$name got to ${place ?: "where they were going"} safely", "${label(place, state.partnerWalkDestinationId)} has ended.")
                } else {
                    tell(context, "$name ended ${label(place, state.partnerWalkDestinationId)}", "They marked themselves safe.")
                }
            }
            kind == STILL -> tell(
                context, "$name hasn't moved for 5 minutes",
                "Homing is asking if they're OK. If they don't answer in 2 minutes, you'll get an SOS.", important = true,
            )
            kind == OK -> tell(context, "$name says they're OK", "Their walk carries on.")
        }
    }

    private fun tell(context: Context, title: String, body: String, important: Boolean = false) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PARTNER, "Partner's walks", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When your partner starts or ends a walk, or stops moving on the way."
            },
        )
        manager.notify(
            ID_PARTNER,
            NotificationCompat.Builder(context, CHANNEL_PARTNER)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(if (important) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(open(context))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun open(context: Context) = PendingIntent.getActivity(
        context, 42, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** "I'm OK" from the walk check notification. */
class WalkActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        WalkController.scope.launch {
            try {
                WalkController.imOk(context)
            } finally {
                pending.finish()
            }
        }
    }
}
