package app.homing.places

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.R
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.data.PlaceEntity
import app.homing.data.PresenceEntity
import app.homing.location.LocationPolicy
import app.homing.location.LocationService
import app.homing.safety.SosController
import app.homing.transport.WireMessage
import app.homing.ui.MainActivity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Marked places: saving and syncing them, working out when this phone arrives or leaves, and
 * handling the partner's arrivals and departures. Arrivals are worked out on the moving phone, which
 * has every position, and sent to the partner as events.
 */
object PlaceStore {
    /** Arrived at or left a place: the partner may be notified. */
    const val ARRIVE = "arrive:"
    const val LEAVE = "leave:"

    /** Already there (or no longer) because a place was added or changed: updates status without a notification. */
    const val AT = "at:"
    const val AWAY = "away:"

    const val MIN_RADIUS_M = 50
    const val MAX_RADIUS_M = 500
    const val DEFAULT_RADIUS_M = 100

    private val lock = Mutex()

    /** When this phone first seemed to be outside its current place, while that's being confirmed. */
    @Volatile private var outsideSince: Long? = null
    private const val CHANNEL = "partner_places"

    fun isPlaceEvent(kind: String) = listOf(ARRIVE, LEAVE, AT, AWAY).any { kind.startsWith(it) }

    fun placesFlow(context: Context) = HomingDatabase.get(context).dao().placesFlow()

    fun presenceFlow(context: Context) = HomingDatabase.get(context).dao().presenceFlow()

    fun circlesOf(place: PlaceEntity): List<Circle> =
        listOf(Circle(place.latitude, place.longitude, place.radiusM)) + Circle.decode(place.extraAreas)

    fun zoneOf(place: PlaceEntity) = Zone(place.id, place.name, circlesOf(place))

    /** Builds a place record from its circles (the first is stored in the main columns). */
    fun entity(
        id: String,
        name: String,
        circles: List<Circle>,
        updatedAt: Long,
        notifyArrive: Boolean,
        notifyLeave: Boolean,
        deleted: Boolean = false,
    ): PlaceEntity {
        val clean = circles.take(Circle.MAX_PER_PLACE).map { it.copy(radiusM = it.radiusM.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)) }
        val first = clean.first()
        return PlaceEntity(
            id = id, name = name.trim().take(MAX_NAME).ifEmpty { "Place" },
            latitude = first.latitude, longitude = first.longitude, radiusM = first.radiusM,
            updatedAt = updatedAt, deleted = deleted,
            notifyArrive = notifyArrive, notifyLeave = notifyLeave,
            extraAreas = Circle.encode(clean.drop(1)),
        )
    }

    /** Adds or edits a place, and shares it. */
    suspend fun save(
        context: Context,
        id: String?,
        name: String,
        circles: List<Circle>,
        notifyArrive: Boolean,
        notifyLeave: Boolean,
    ): PlaceEntity {
        require(circles.isNotEmpty())
        val dao = HomingDatabase.get(context).dao()
        val place = entity(
            id ?: UUID.randomUUID().toString(), name, circles, nextEdit(id?.let { dao.place(it) }?.updatedAt), notifyArrive, notifyLeave,
        )
        dao.savePlace(place)
        share(context, place)
        recheckMe(context)
        return place
    }

    /**
     * Combines two places into [keep], with both places' circles (at most 8 in all). The name and alerts
     * come from [detailsFrom], which is one of the two. The other place is deleted on both phones.
     */
    suspend fun combine(context: Context, keep: PlaceEntity, other: PlaceEntity, detailsFrom: PlaceEntity) {
        val circles = circlesOf(keep) + circlesOf(other)
        require(circles.size <= Circle.MAX_PER_PLACE)
        delete(context, other.id)
        save(context, keep.id, detailsFrom.name, circles, detailsFrom.notifyArrive, detailsFrom.notifyLeave)
        // Items left at the place that's gone now belong to the combined one.
        val dao = HomingDatabase.get(context).dao()
        dao.items().filter { it.leftPlaceId == other.id }.forEach {
            app.homing.items.ItemStore.save(context, it.copy(leftPlaceId = keep.id))
        }
    }

    /** Deletes a place on both phones. */
    suspend fun delete(context: Context, id: String) {
        val dao = HomingDatabase.get(context).dao()
        val place = dao.place(id) ?: return
        val gone = place.copy(deleted = true, updatedAt = nextEdit(place.updatedAt))
        dao.savePlace(gone)
        share(context, gone)
        clearPresenceAt(context, id)
    }

    /** When to say an edit was made: now, but always after the version it replaces, whichever phone's clock stamped that. */
    fun nextEdit(replaced: Long?) = maxOf(System.currentTimeMillis(), (replaced ?: 0) + 1)

    /** A place from the partner's phone. The newer edit wins; this phone's alert choices are kept. */
    suspend fun onRemote(context: Context, message: WireMessage.Place) = lock.withLock {
        val everywhere = message.extraAreas.map { it.latitude to it.longitude } + (message.latitude to message.longitude)
        if (!everywhere.all { (lat, lon) -> LocationPolicy.onEarth(lat, lon) }) return@withLock
        val dao = HomingDatabase.get(context).dao()
        val local = dao.place(message.placeId)
        if (local != null && !newer(message, local)) return@withLock
        dao.savePlace(
            entity(
                message.placeId, message.name, listOf(Circle(message.latitude, message.longitude, message.radiusM)) + message.extraAreas,
                message.updatedAt, notifyArrive = local?.notifyArrive ?: true, notifyLeave = local?.notifyLeave ?: false,
                deleted = message.deleted,
            ),
        )
        if (message.deleted) clearPresenceAt(context, message.placeId) else recheckMe(context)
    }

    /** Ties (same time) go to the deletion, then to the alphabetically later name, so both phones agree. */
    internal fun newer(message: WireMessage.Place, local: PlaceEntity): Boolean = when {
        message.updatedAt != local.updatedAt -> message.updatedAt > local.updatedAt
        message.deleted != local.deleted -> message.deleted
        else -> message.name > local.name
    }

    /** A new position on this phone: arrived somewhere, or left? */
    suspend fun onMyFix(context: Context, point: LocationPointEntity) = lock.withLock {
        val fix = Fix(point.time, point.latitude, point.longitude, point.accuracyM)
        update(context, fix, silent = false)
    }

    /** After places change: updates this phone's place from its latest position, without notifying anyone. */
    private suspend fun recheckMe(context: Context) {
        val point = HomingDatabase.get(context).dao().latestPoint(LocationPointEntity.OWNER_ME) ?: return
        // Only a recent position says where the phone is now.
        if (System.currentTimeMillis() - point.time > 30 * 60_000L) return
        update(context, Fix(point.time, point.latitude, point.longitude, point.accuracyM), silent = true)
    }

    /** The walk got there, whatever the readings say: this phone is at [placeId] now. */
    suspend fun arrivedAt(context: Context, placeId: String, now: Long) = lock.withLock {
        val dao = HomingDatabase.get(context).dao()
        if (dao.place(placeId)?.deleted != false) return@withLock
        val current = dao.presence(LocationPointEntity.OWNER_ME)?.placeId
        if (current == placeId) return@withLock
        outsideSince = null
        dao.savePresence(PresenceEntity(LocationPointEntity.OWNER_ME, placeId, now))
        val time = now / 1000 * 1000
        current?.let { SosController.queue(context, AWAY + it, time) }
        // (Quietly: the walk's own message already says they got there.)
        SosController.queue(context, AT + placeId, time + if (current != null) 1000 else 0)
        LocationService.kickLink()
    }

    private suspend fun update(context: Context, fix: Fix, silent: Boolean) {
        val dao = HomingDatabase.get(context).dao()
        val marked = dao.places().map(::zoneOf)
        val current = dao.presence(LocationPointEntity.OWNER_ME)?.placeId?.takeIf { id -> marked.any { it.id == id } }
        // Once there, being where this phone wrongly thinks that place is doesn't mean leaving it.
        val learned = current?.let { Arrivals.circles(context, it) }.orEmpty()
        val zones = if (learned.isEmpty()) marked else marked.map { if (it.id == current) it.copy(circles = it.circles + learned) else it }
        val decision = if (silent) GeoFence.Decision(GeoFence.step(current, fix, zones), null) else GeoFence.decide(current, fix, zones, outsideSince)
        outsideSince = decision.outsideSince
        val next = decision.placeId
        if (next == current) return
        dao.savePresence(PresenceEntity(LocationPointEntity.OWNER_ME, next, fix.time))
        val time = fix.time / 1000 * 1000
        current?.let { SosController.queue(context, (if (silent) AWAY else LEAVE) + it, time) }
        if (current != null && !silent) {
            zones.firstOrNull { it.id == current }?.let { app.homing.items.ItemStore.onLeftPlace(context, it.id, it.name) }
        }
        next?.let { SosController.queue(context, (if (silent) AT else ARRIVE) + it, time + if (current != null) 1000 else 0) }
        LocationService.kickLink()
    }

    /** The partner arrived somewhere or left (already de-duplicated by the caller). */
    suspend fun onPartnerEvent(context: Context, kind: String, sentAt: Long) {
        // From a clock that's ahead: now is close enough, and later arrivals won't look older than it.
        val time = minOf(sentAt, System.currentTimeMillis())
        val dao = HomingDatabase.get(context).dao()
        val prefix = listOf(ARRIVE, LEAVE, AT, AWAY).first { kind.startsWith(it) }
        val placeId = kind.removePrefix(prefix)
        val presence = dao.presence(LocationPointEntity.OWNER_PARTNER)
        if (presence != null && time < presence.since) return // older than what we know
        when (prefix) {
            ARRIVE, AT -> dao.savePresence(PresenceEntity(LocationPointEntity.OWNER_PARTNER, placeId, time))
            else -> if (presence?.placeId == placeId) dao.savePresence(PresenceEntity(LocationPointEntity.OWNER_PARTNER, null, time))
        }
        val place = dao.place(placeId)?.takeIf { !it.deleted } ?: return
        val partner = dao.partner()?.takeIf { it.status == PartnerEntity.STATUS_ACTIVE } ?: return
        when {
            prefix == ARRIVE && place.notifyArrive -> notify(context, "${partner.displayName} arrived at ${place.name}")
            prefix == LEAVE && place.notifyLeave -> notify(context, "${partner.displayName} left ${place.name}")
        }
    }

    private suspend fun clearPresenceAt(context: Context, placeId: String) {
        val dao = HomingDatabase.get(context).dao()
        listOf(LocationPointEntity.OWNER_ME, LocationPointEntity.OWNER_PARTNER).forEach { owner ->
            val p = dao.presence(owner)
            if (p?.placeId == placeId) dao.savePresence(PresenceEntity(owner, null, p.since))
        }
    }

    private suspend fun share(context: Context, place: PlaceEntity) {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = toWire(place).encode()))
        LocationService.kickLink()
    }

    fun toWire(place: PlaceEntity) = WireMessage.Place(
        0, place.id, place.name, place.latitude, place.longitude, place.radiusM, place.updatedAt, place.deleted,
        extraAreas = Circle.decode(place.extraAreas),
    )

    private fun notify(context: Context, title: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Arrivals and departures", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When your partner arrives at or leaves a marked place. Choose which places in Homing."
            },
        )
        manager.notify(
            title.hashCode(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle(title)
                .setColor(0xFFF0388F.toInt())
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, 8, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .setAutoCancel(true)
                .build(),
        )
    }

    private const val MAX_NAME = 40
}
