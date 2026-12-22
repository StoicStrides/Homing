package app.homing.transport

import android.content.Context
import app.homing.data.HomingDao
import app.homing.data.LocationPointEntity
import app.homing.data.ReceivedIdEntity
import app.homing.safety.PartnerAlerts

/** The encrypted database behind the peer link: the outbox going out, the partner's updates coming in. */
class DbPeerStore(
    private val context: Context,
    private val dao: HomingDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : PeerStore {
    override suspend fun pendingAfter(afterId: Long, limit: Int) =
        dao.outboxAfter(afterId, limit).map { it.id to it.body }

    override suspend fun acknowledge(ids: List<Long>) {
        dao.deleteOutbox(ids)
        PartnerAlerts.onAcknowledged(context, ids)
    }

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

    override suspend fun onPlace(message: WireMessage.Place) {
        app.homing.places.PlaceStore.onRemote(context, message)
    }

    override suspend fun onPicture(message: WireMessage.Picture) {
        app.homing.items.ItemStore.onRemotePicture(context, message)
    }

    override suspend fun onItem(message: WireMessage.Item) {
        app.homing.items.ItemStore.onRemoteItem(context, message)
    }

    override suspend fun onEvent(message: WireMessage.Event) {
        PartnerAlerts.onEvent(context, message.kind, message.time)
    }
}
