package app.homing.transport

import android.content.Context
import app.homing.data.HomingDao
import app.homing.data.LocationPointEntity
import app.homing.data.PastPartnerEntity
import app.homing.data.ReceivedIdEntity
import app.homing.location.FixFilter
import app.homing.location.LocationPolicy
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The encrypted database behind the peer link: the outbox going out, the partner's updates coming in. */
class DbPeerStore(
    private val context: Context,
    private val dao: HomingDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : PeerStore {
    override suspend fun pendingAfter(afterId: Long, limit: Int) =
        dao.outboxAfter(afterId, limit).map { it.id to it.body }.let { rows ->
            // A lost phone gets nothing but the request to erase itself.
            if (lost()) rows.filter { (_, body) -> isErase(body) } else rows
        }

    override suspend fun urgentAfter(afterId: Long): List<Pair<Long, ByteArray>> {
        if (lost()) return emptyList()
        val sos = dao.outboxEventsAfter(afterId).filter { row -> kindOf(row.body)?.let(SosController::isUrgent) == true }
        return (sos + listOfNotNull(dao.newestInOutbox(afterId))).distinctBy { it.id }.map { it.id to it.body }
    }

    private fun kindOf(body: ByteArray) = (runCatching { WireMessage.decode(body) }.getOrNull() as? WireMessage.Event)?.kind

    private fun isErase(body: ByteArray) = kindOf(body)?.let(app.homing.safety.LostPhone::isEraseRequest) == true

    override suspend fun acknowledge(ids: List<Long>) {
        dao.deleteOutbox(ids)
        PartnerAlerts.onAcknowledged(context, ids)
        app.homing.safety.LostPhone.onConfirmed(context, outboxIds = ids)
    }

    override suspend fun received(remoteId: Long) = dao.countReceived(remoteId) > 0

    override suspend fun markReceived(remoteId: Long) {
        dao.markReceived(ReceivedIdEntity(remoteId, clock()))
    }

    /** Nothing from a phone marked lost is stored: whoever has it now could be sending it. */
    private suspend fun lost() = app.homing.safety.LostPhone.isLost(dao.partner())

    override suspend fun onLocation(message: WireMessage.Location) {
        if (lost() || !LocationPolicy.onEarth(message.latitude, message.longitude)) return
        // One clock is wrong. "Just now" is close, and doesn't sit on top of every later position.
        val time = if (message.time > clock() + FixFilter.WRONG_CLOCK_MS) clock() else message.time
        dao.addPoint(
            LocationPointEntity(
                owner = LocationPointEntity.OWNER_PARTNER, time = time, latitude = message.latitude,
                longitude = message.longitude, accuracyM = message.accuracyM, speedMps = message.speedMps,
                batteryPercent = message.batteryPercent, source = message.source,
            ),
        )
        app.homing.widget.PartnerWidget.refresh(context)
    }

    override suspend fun onPlace(message: WireMessage.Place) {
        if (lost()) return
        app.homing.places.PlaceStore.onRemote(context, message)
    }

    override suspend fun onPicture(message: WireMessage.Picture) {
        if (lost()) return
        app.homing.items.ItemStore.onRemotePicture(context, message)
    }

    override suspend fun onCorrection(message: WireMessage.Correction) {
        if (lost()) return
        app.homing.places.CorrectionStore.onRemote(context, message)
    }

    override suspend fun onClosedRoad(message: WireMessage.ClosedRoad) {
        if (lost()) return
        app.homing.places.ClosedRoadStore.onRemote(context, message)
    }

    override suspend fun onItem(message: WireMessage.Item) {
        if (lost()) return
        app.homing.items.ItemStore.onRemoteItem(context, message)
    }

    override suspend fun onEvent(message: WireMessage.Event) {
        PartnerAlerts.onEvent(context, message.kind, message.time)
    }
}

/** Takes an erase request to a lost phone whose replacement has already been paired. Trusts nothing else from it. */
class EraseStore(
    private val context: Context,
    private val scope: CoroutineScope,
    private val phone: PastPartnerEntity,
    private val delivered: suspend (partner: String) -> Unit,
) : PeerStore {
    override suspend fun pendingAfter(afterId: Long, limit: Int) =
        listOfNotNull(phone.eraseBody?.takeIf { phone.eraseId > afterId }?.let { phone.eraseId to it })

    override suspend fun acknowledge(ids: List<Long>) {
        if (phone.eraseId !in ids) return
        app.homing.safety.LostPhone.onConfirmed(context, outboxIds = ids)
        // Its last words ("erasing") follow within seconds; then there's nothing more to say.
        scope.launch {
            delay(30_000)
            delivered(phone.partner)
        }
    }

    override suspend fun received(remoteId: Long) = false
    override suspend fun markReceived(remoteId: Long) = Unit
    override suspend fun onLocation(message: WireMessage.Location) = Unit
    override suspend fun onEvent(message: WireMessage.Event) {
        if (app.homing.safety.LostPhone.isErasing(message.kind)) app.homing.safety.LostPhone.onErasing(context, message.kind)
    }
}
