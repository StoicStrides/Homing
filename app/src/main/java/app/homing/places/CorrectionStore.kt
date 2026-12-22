package app.homing.places

import android.content.Context
import app.homing.data.CorrectionEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.location.LocationService
import app.homing.transport.WireMessage
import java.util.UUID

/** Timeline corrections: you correct only your own timeline, and both phones see the result. */
object CorrectionStore {
    /** Records that between [start] and [end] you were at [placeId] (null: those positions were wrong). */
    suspend fun add(context: Context, start: Long, end: Long, placeId: String?) {
        val c = CorrectionEntity(UUID.randomUUID().toString(), LocationPointEntity.OWNER_ME, start, end, placeId, System.currentTimeMillis())
        HomingDatabase.get(context).dao().saveCorrection(c)
        share(context, c)
    }

    /** Removes your corrections touching [start]..[end]. */
    suspend fun undo(context: Context, start: Long, end: Long) {
        val dao = HomingDatabase.get(context).dao()
        dao.correctionsBetween(LocationPointEntity.OWNER_ME, start, end + 1).forEach {
            val gone = it.copy(deleted = true, updatedAt = System.currentTimeMillis())
            dao.saveCorrection(gone)
            share(context, gone)
        }
    }

    suspend fun onRemote(context: Context, m: WireMessage.Correction) {
        val dao = HomingDatabase.get(context).dao()
        val local = dao.correction(m.correctionId)
        if (local != null && local.updatedAt >= m.updatedAt) return
        dao.saveCorrection(
            CorrectionEntity(
                m.correctionId, LocationPointEntity.OWNER_PARTNER, m.start, m.end, m.placeId.ifEmpty { null }, m.updatedAt, m.deleted,
            ),
        )
    }

    /** The corrections for one person's day, ready for [Timeline.build]. Corrections to deleted places are skipped. */
    suspend fun forDay(context: Context, owner: String, from: Long, to: Long, zones: List<Zone>): List<Correction> =
        HomingDatabase.get(context).dao().correctionsBetween(owner, from, to)
            .sortedBy { it.updatedAt }
            .mapNotNull { c ->
                if (c.placeId == null) {
                    Correction(c.start, c.end, null)
                } else {
                    zones.firstOrNull { it.id == c.placeId }?.let { Correction(c.start, c.end, it) }
                }
            }

    private suspend fun share(context: Context, c: CorrectionEntity) {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        val message = WireMessage.Correction(0, c.id, c.start, c.end, c.placeId.orEmpty(), c.updatedAt, c.deleted)
        dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = message.encode()))
        LocationService.kickLink()
    }
}
