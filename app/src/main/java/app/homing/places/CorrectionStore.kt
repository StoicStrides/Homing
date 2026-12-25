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

/**
 * Timeline corrections. Either of you can correct either timeline (you're often together), and both
 * phones see the result. A correction for a stop at no marked place also teaches a false spot.
 */
object CorrectionStore {
    /**
     * Records that between [start] and [end], [owner] ("me" or "partner") was at [placeId] (null: those
     * readings were wrong). [spot] is where the wrong stop appeared, to learn from.
     */
    suspend fun add(context: Context, owner: String, start: Long, end: Long, placeId: String?, spot: Pair<Double, Double>?) {
        val c = CorrectionEntity(
            UUID.randomUUID().toString(), owner, start, end, placeId, System.currentTimeMillis(),
            spotLat = spot?.first, spotLon = spot?.second,
        )
        HomingDatabase.get(context).dao().saveCorrection(c)
        share(context, c)
    }

    /** Removes [owner]'s corrections touching [start]..[end]; what they taught is forgotten too. */
    suspend fun undo(context: Context, owner: String, start: Long, end: Long) {
        val dao = HomingDatabase.get(context).dao()
        dao.correctionsBetween(owner, start, end + 1).forEach {
            val gone = it.copy(deleted = true, updatedAt = PlaceStore.nextEdit(it.updatedAt))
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
                m.correctionId,
                // The sender's own timeline is our partner's; a correction to ours comes the other way.
                if (m.senderTimeline) LocationPointEntity.OWNER_PARTNER else LocationPointEntity.OWNER_ME,
                m.start, m.end, m.placeId.ifEmpty { null }, m.updatedAt, m.deleted,
                spotLat = m.spotLat.takeUnless { it.isNaN() }, spotLon = m.spotLon.takeUnless { it.isNaN() },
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

    /** The false spots learned for [owner] so far. */
    suspend fun falseSpots(context: Context, owner: String, zones: List<Zone>): List<FalseSpot> =
        Timeline.learnSpots(
            HomingDatabase.get(context).dao().learnedCorrections(owner).mapNotNull { c ->
                val lat = c.spotLat ?: return@mapNotNull null
                val lon = c.spotLon ?: return@mapNotNull null
                val zone = c.placeId?.let { id -> zones.firstOrNull { it.id == id } ?: return@mapNotNull null }
                Triple(lat, lon, zone)
            },
        )

    private suspend fun share(context: Context, c: CorrectionEntity) {
        val dao = HomingDatabase.get(context).dao()
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = toWire(c).encode()))
        LocationService.kickLink()
    }

    fun toWire(c: CorrectionEntity) = WireMessage.Correction(
        0, c.id, c.start, c.end, c.placeId.orEmpty(), c.updatedAt, c.deleted,
        senderTimeline = c.owner == LocationPointEntity.OWNER_ME,
        spotLat = c.spotLat ?: Double.NaN, spotLon = c.spotLon ?: Double.NaN,
    )
}
