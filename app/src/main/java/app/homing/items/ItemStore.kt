package app.homing.items

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.homing.data.DatabaseHealth
import app.homing.R
import app.homing.data.HomingDatabase
import app.homing.data.ItemEntity
import app.homing.data.LocationPointEntity
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.data.PictureEntity
import app.homing.location.LocationPolicy
import app.homing.location.LocationService
import app.homing.places.PlaceStore
import app.homing.transport.WireMessage
import app.homing.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Items you carry (keys, wallet…) and who has them, shared between both phones; and the pictures for
 * you, your partner and items. Like places, the newest edit wins.
 */
object ItemStore {
    const val AVATAR_ME = "avatar:me"
    const val AVATAR_PARTNER = "avatar:partner"
    private const val WIRE_AVATAR = "avatar"
    private const val CHANNEL = "items"
    private const val NOTIFICATION_ID = 20

    val suggestedEmoji = listOf("🔑", "👛", "🎒", "💻", "📱", "🎧", "👓", "☂️", "🚲", "🚗", "💊", "🐶")

    private val lock = Mutex()
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.guard)

    fun itemKey(id: String) = "item:$id"

    /**
     * The marked place an item was left at: the place saved with it if that still exists, otherwise
     * whichever place (any of its circles) contains the spot it was left. Saved places can go stale, for
     * example when two places are combined.
     */
    fun placeOf(item: ItemEntity, places: List<app.homing.data.PlaceEntity>): app.homing.data.PlaceEntity? {
        if (item.holder != ItemEntity.HOLDER_NONE) return null
        places.firstOrNull { it.id == item.leftPlaceId && !it.deleted }?.let { return it }
        val lat = item.leftLatitude ?: return null
        val lon = item.leftLongitude ?: return null
        return places.filter { !it.deleted }
            .map { it to app.homing.places.PlaceStore.zoneOf(it).edgeDistance(lat, lon) }
            .filter { (_, d) -> d <= 0 }
            .minByOrNull { it.second }?.first
    }

    fun itemsFlow(context: Context) = HomingDatabase.get(context).dao().itemsFlow()

    fun picturesFlow(context: Context) = HomingDatabase.get(context).dao().picturesFlow()

    /** Adds or edits an item and shares it. */
    suspend fun save(context: Context, item: ItemEntity): ItemEntity {
        val dao = HomingDatabase.get(context).dao()
        val edit = PlaceStore.nextEdit(maxOf(item.updatedAt, dao.item(item.id)?.updatedAt ?: 0))
        val saved = item.copy(id = item.id.ifEmpty { UUID.randomUUID().toString() }, name = item.name.trim().take(30).ifEmpty { "Item" }, updatedAt = edit)
        dao.saveItem(saved)
        share(context, saved)
        return saved
    }

    suspend fun delete(context: Context, id: String) {
        val dao = HomingDatabase.get(context).dao()
        val item = dao.item(id) ?: return
        save(context, item.copy(deleted = true))
        if (item.hasPicture) setPicture(context, itemKey(id), null)
    }

    /** Marks who has an item. */
    suspend fun setHolder(context: Context, id: String, holder: String) {
        val item = HomingDatabase.get(context).dao().item(id) ?: return
        save(context, item.copy(holder = holder, leftPlaceId = null, leftLatitude = null, leftLongitude = null))
    }

    /** Marks an item as left where this phone is. */
    suspend fun leaveHere(context: Context, id: String) {
        val item = HomingDatabase.get(context).dao().item(id) ?: return
        save(context, leftHere(context, item))
    }

    /** [item] marked as left where this phone is: its current marked place, and its latest position. */
    suspend fun leftHere(context: Context, item: ItemEntity): ItemEntity {
        val dao = HomingDatabase.get(context).dao()
        val place = dao.presence(LocationPointEntity.OWNER_ME)?.placeId
        val point = dao.latestPoint(LocationPointEntity.OWNER_ME)
        return item.copy(holder = ItemEntity.HOLDER_NONE, leftPlaceId = place, leftLatitude = point?.latitude, leftLongitude = point?.longitude)
    }

    /** Sets or removes ([image] null) a picture: [AVATAR_ME] or [itemKey]. */
    suspend fun setPicture(context: Context, key: String, image: ByteArray?) {
        val dao = HomingDatabase.get(context).dao()
        val now = PlaceStore.nextEdit(dao.picture(key)?.updatedAt)
        if (image == null) dao.deletePicture(key) else dao.savePicture(PictureEntity(key, image, now))
        queue(context, toWire(key, now, image ?: ByteArray(0)))
    }

    fun toWire(key: String, updatedAt: Long, image: ByteArray) = WireMessage.Picture(0, if (key == AVATAR_ME) WIRE_AVATAR else key, updatedAt, image)

    suspend fun onRemotePicture(context: Context, message: WireMessage.Picture) = lock.withLock {
        val dao = HomingDatabase.get(context).dao()
        val key = when {
            message.key == WIRE_AVATAR -> AVATAR_PARTNER
            message.key.startsWith("item:") -> message.key
            else -> return@withLock
        }
        val local = dao.picture(key)
        if (local != null && local.updatedAt >= message.updatedAt) return@withLock
        if (message.image.isEmpty()) dao.deletePicture(key) else dao.savePicture(PictureEntity(key, message.image, message.updatedAt))
    }

    suspend fun onRemoteItem(context: Context, message: WireMessage.Item) = lock.withLock {
        val dao = HomingDatabase.get(context).dao()
        val local = dao.item(message.itemId)
        if (local != null && !newer(message.updatedAt, message.deleted, message.name, local)) return@withLock
        dao.saveItem(fromWire(message))
    }

    /** Ties go to the deletion, then the alphabetically later name, so both phones agree. */
    internal fun newer(updatedAt: Long, deleted: Boolean, name: String, local: ItemEntity) = when {
        updatedAt != local.updatedAt -> updatedAt > local.updatedAt
        deleted != local.deleted -> deleted
        else -> name > local.name
    }

    /** "Sender" on the partner's phone is "partner" here, and the other way round. */
    internal fun fromWire(m: WireMessage.Item) = ItemEntity(
        id = m.itemId, name = m.name.take(30), emoji = m.emoji.take(8),
        holder = when (m.holder) {
            WireMessage.HOLDER_SENDER -> ItemEntity.HOLDER_PARTNER
            WireMessage.HOLDER_RECEIVER -> ItemEntity.HOLDER_ME
            else -> ItemEntity.HOLDER_NONE
        },
        leftPlaceId = m.leftPlaceId.ifEmpty { null },
        leftLatitude = m.leftLatitude.takeIf { LocationPolicy.onEarth(m.leftLatitude, m.leftLongitude) },
        leftLongitude = m.leftLongitude.takeIf { LocationPolicy.onEarth(m.leftLatitude, m.leftLongitude) },
        remind = m.remind, hasPicture = m.hasPicture, updatedAt = m.updatedAt, deleted = m.deleted,
    )

    internal fun toWire(item: ItemEntity) = WireMessage.Item(
        0, item.id, item.name, item.emoji,
        holder = when (item.holder) {
            ItemEntity.HOLDER_ME -> WireMessage.HOLDER_SENDER
            ItemEntity.HOLDER_PARTNER -> WireMessage.HOLDER_RECEIVER
            else -> WireMessage.HOLDER_NONE
        },
        leftPlaceId = item.leftPlaceId.orEmpty(),
        leftLatitude = item.leftLatitude ?: Double.NaN, leftLongitude = item.leftLongitude ?: Double.NaN,
        remind = item.remind, hasPicture = item.hasPicture, updatedAt = item.updatedAt, deleted = item.deleted,
    )

    private suspend fun share(context: Context, item: ItemEntity) = queue(context, toWire(item))

    private suspend fun queue(context: Context, message: WireMessage) {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = message.encode()))
        LocationService.kickLink()
    }

    /**
     * This phone just left a marked place: asks about items left there that have reminders on
     * ("Got your keys?"), with buttons to answer from the notification.
     */
    suspend fun onLeftPlace(context: Context, placeId: String, placeName: String) {
        val dao = HomingDatabase.get(context).dao()
        val places = dao.places()
        val left = dao.items().filter { it.remind && placeOf(it, places)?.id == placeId }
        if (left.isEmpty()) return
        val names = left.map { it.name.lowercase() }
        val list = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
        val ids = left.map { it.id }.toTypedArray()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Item reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "\"Got your keys?\" when you leave a place you left something at."
            },
        )
        fun action(code: Int, action: String) = PendingIntent.getBroadcast(
            context, code, Intent(context, ItemActionReceiver::class.java).setAction(action).putExtra(ItemActionReceiver.EXTRA_IDS, ids),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("Got your $list?")
                .setContentText("${left.first().emoji} Marked as at $placeName.")
                .setColor(0xFFF0388F.toInt())
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, 9, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .addAction(0, if (left.size == 1) "Got it" else "Got them", action(30, ItemActionReceiver.ACTION_GOT))
                .addAction(0, "Left it here", action(31, ItemActionReceiver.ACTION_LEFT))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun cancelReminder(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}

/** Answers from the "Got your keys?" notification. */
class ItemActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ids = intent.getStringArrayExtra(EXTRA_IDS) ?: return
        ItemStore.cancelReminder(context)
        if (intent.action != ACTION_GOT) return
        val pending = goAsync()
        ItemStore.scope.launch {
            try {
                ids.forEach { ItemStore.setHolder(context, it, ItemEntity.HOLDER_ME) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_GOT = "app.homing.ITEM_GOT"
        const val ACTION_LEFT = "app.homing.ITEM_LEFT"
        const val EXTRA_IDS = "ids"
    }
}
