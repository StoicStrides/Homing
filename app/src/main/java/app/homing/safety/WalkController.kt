package app.homing.safety

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.data.DatabaseHealth
import app.homing.R
import app.homing.data.EventEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.SafetyStore
import app.homing.location.LocationPolicy
import app.homing.location.LocationService
import app.homing.places.Arrivals
import app.homing.places.PlaceStore
import app.homing.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.hypot

/**
 * Walk me home: live updates every 20 seconds until you arrive or say you're safe. If you stop moving
 * for 5 minutes on the way, Homing asks "Are you OK?"; with no answer in 2 minutes, it sends an SOS.
 */
object WalkController {
    const val INTERVAL_MS = 20_000L
    const val STILL_MS = 5 * 60_000L
    const val ANSWER_MS = 2 * 60_000L
    private const val MOVED_M = 25.0

    /** How many times its stated error a still phone's position may wander. */
    private const val WANDER = 2.0

    const val START = "walk_start:"
    const val END = "walk_end:"
    const val STILL = "walk_still"
    const val OK = "walk_ok"

    private const val CHANNEL_CHECK = "walk_check"
    private const val CHANNEL_PARTNER = "partner_walk"
    private const val ID_CHECK = 40
    private const val ID_PARTNER = 41

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.guard)

    /** Where the walker last was when they counted as moving. Kept in memory; a restart just starts afresh. */
    @Volatile private var anchor: Reading? = null

    /** A position, and how far out it may be. */
    internal class Reading(val latitude: Double, val longitude: Double, val errorM: Double)

    private val lock = Mutex()

    private const val SPOT = "spot:"
    private const val ARRIVED_AT_SPOT_M = 75.0
    private const val ARRIVED_ERROR_M = 60f
    private const val ARRIVED_STAY_MS = 60_000L

    /** Longer than it takes to walk past a learned spot, which is usually out on the street. */
    private const val LEARNED_STAY_MS = 3 * 60_000L

    /** Since when estimates have put them at the destination. */
    @Volatile private var thereSince: Long? = null

    /** Since when readings have been where this phone wrongly thinks the destination is. */
    @Volatile private var learnedSince: Long? = null

    /** A destination that isn't a marked place: a spot picked on the map. */
    fun spotDestination(latitude: Double, longitude: Double) = "$SPOT$latitude,$longitude"

    fun isSpot(destination: String) = destination.startsWith(SPOT)

    fun spot(destination: String): Pair<Double, Double>? {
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

    suspend fun start(context: Context, destinationId: String?): Unit = lock.withLock {
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        // Pressed twice: it's already on.
        SafetyStore.get(context).let { if (it.walkActive && it.walkDestinationId == destinationId.orEmpty()) return@withLock }
        anchor = null
        thereSince = null
        learnedSince = null
        SafetyStore.update(context) {
            it.copy(walkActive = true, walkStartedAt = now, walkDestinationId = destinationId.orEmpty(), walkLastMoveAt = now, walkCheckAskedAt = 0)
        }
        HomingDatabase.get(context).dao().addEvent(EventEntity(type = "walk_start", createdAt = now))
        SosController.queue(context, START + destinationId.orEmpty(), now)
        runCatching { LocationService.start(context) }
        LocationService.kickLink()
    }

    /** They say they're there. The phone may show them somewhere else; it'll know next time. */
    suspend fun iveArrived(context: Context) {
        val state = SafetyStore.get(context)
        if (!state.walkActive) return
        runCatching { Arrivals.learn(context, state.walkDestinationId, System.currentTimeMillis()) }
        end(context, arrived = true)
    }

    /**
     * Before 0.17.1, a walk that turned into an SOS was never over for the partner's phone. Says so once, in
     * case that's still so.
     */
    suspend fun clearLeftover(context: Context) {
        val prefs = context.getSharedPreferences("walk", Context.MODE_PRIVATE)
        if (prefs.getBoolean("cleared", false)) return
        val state = SafetyStore.get(context)
        if (!state.walkActive && !state.sosActive && state.walkStartedAt != 0L) {
            SosController.queue(context, END + "ended", SafetyStore.wholeSecond(System.currentTimeMillis()))
            LocationService.kickLink()
        }
        prefs.edit().putBoolean("cleared", true).apply()
    }

    /** Ends the walk: [arrived] at the destination, or ended by hand. */
    suspend fun end(context: Context, arrived: Boolean) {
        val state = SafetyStore.get(context)
        if (!state.walkActive) return
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        SafetyStore.update(context) { it.copy(walkActive = false, walkCheckAskedAt = 0) }
        cancelCheck(context)
        if (arrived) runCatching { PlaceStore.arrivedAt(context, state.walkDestinationId, now) }
        SosController.queue(context, END + if (arrived) "arrived" else "ended", now)
        LocationService.kickLink()
    }

    /**
     * A new position during the walk; reaching the destination ends it. It only counts as moving if it's
     * further away than poor readings wander on their own ([errorM] is the reading's own stated error, before
     * smoothing). Once "Are you OK?" is showing, only an answer counts.
     */
    suspend fun onMyFix(context: Context, point: LocationPointEntity, errorM: Float = point.accuracyM, now: Long = System.currentTimeMillis()) {
        val state = SafetyStore.get(context)
        if (state.walkActive && atDestination(context, state.walkDestinationId, point)) {
            val solid = LocationPointEntity.isSolid(point.source, errorM)
            val since = thereSince ?: point.time.also { if (errorM <= ARRIVED_ERROR_M) thereSince = it }
            // An estimate could land there from a street away, and "arrived safely" has to be true: it has to stay there.
            if (solid || errorM <= ARRIVED_ERROR_M && point.time - since >= ARRIVED_STAY_MS) {
                end(context, arrived = true)
                return
            }
        } else {
            thereSince = null
        }
        if (state.walkActive) {
            val near = Arrivals.circles(context, state.walkDestinationId)
                .any { LocationPolicy.distanceM(it.latitude, it.longitude, point.latitude, point.longitude) <= it.radiusM }
            learnedSince = if (near) learnedSince ?: now else null
        }
        val last = anchor
        val here = Reading(point.latitude, point.longitude, errorM.toDouble())
        if (last == null || moved(last, here)) {
            anchor = here
            SafetyStore.update(context) { if (it.walkCheckAskedAt == 0L) it.copy(walkLastMoveAt = now) else it }
        } else if (here.errorM < last.errorM) {
            // The same spot, known better.
            anchor = here
        }
    }

    /** Whether [b] is really somewhere else than [a], given how far out each reading may be. */
    internal fun moved(a: Reading, b: Reading): Boolean =
        LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude) >= maxOf(MOVED_M, WANDER * hypot(a.errorM, b.errorM))

    /**
     * Whether a position is where the walk is going. Asked directly, and not by which place they're "at": next
     * door to another place, or in two that overlap, that can be the other one.
     */
    private suspend fun atDestination(context: Context, destination: String, point: LocationPointEntity): Boolean {
        spot(destination)?.let { (lat, lon) -> return LocationPolicy.distanceM(lat, lon, point.latitude, point.longitude) <= ARRIVED_AT_SPOT_M }
        val place = HomingDatabase.get(context).dao().place(destination)?.takeIf { !it.deleted } ?: return false
        return PlaceStore.zoneOf(place).edgeDistance(point.latitude, point.longitude) <= 0
    }

    /** Every 30 seconds while the location service runs. */
    suspend fun tick(context: Context, now: Long = System.currentTimeMillis()) {
        // Times still to come were saved before the phone's clock was put back: count from now.
        val state = SafetyStore.update(context) {
            if (!it.walkActive) it else it.copy(walkLastMoveAt = minOf(it.walkLastMoveAt, now), walkCheckAskedAt = minOf(it.walkCheckAskedAt, now))
        }
        if (!state.walkActive) return
        if (learnedSince?.let { now - it >= LEARNED_STAY_MS } == true) return end(context, arrived = true)
        when (decide(now, state.walkLastMoveAt, state.walkCheckAskedAt)) {
            Step.ASK -> {
                SafetyStore.update(context) { it.copy(walkCheckAskedAt = now) }
                SosController.queue(context, STILL, SafetyStore.wholeSecond(now))
                LocationService.kickLink()
                askAreYouOk(context)
            }
            Step.SOS -> {
                // The walk only ends once the SOS is running; until then, it's tried again.
                SosController.start(context, silent = false)
                if (SafetyStore.get(context).sosActive) {
                    SafetyStore.update(context) { it.copy(walkActive = false, walkCheckAskedAt = ENDED_IN_SOS) }
                    cancelCheck(context)
                }
            }
            // Buzzes again every 30 seconds while waiting for an answer.
            Step.WAIT -> if (state.walkCheckAskedAt != 0L) askAreYouOk(context)
        }
    }

    /** They've marked themselves safe after a walk that turned into an SOS: the partner's phone still shows the walk. */
    suspend fun onSosEnded(context: Context) {
        val state = SafetyStore.get(context)
        if (state.walkActive || state.walkCheckAskedAt != ENDED_IN_SOS) return
        SafetyStore.update(context) { it.copy(walkCheckAskedAt = 0) }
        SosController.queue(context, END + "ended", SafetyStore.wholeSecond(System.currentTimeMillis()))
        LocationService.kickLink()
    }

    private const val ENDED_IN_SOS = -1L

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
        SosAlarm.nudge(context)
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
                if (!state.partnerWalkActive) return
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
