package app.homing.places

import android.content.Context
import app.homing.data.ArrivalSpotEntity
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.location.LocationPolicy

/** Learns where this phone thinks it is when it's really inside a place, from its owner saying "I've arrived". */
object Arrivals {
    /** A reading further from the place than this is too odd to learn from. */
    private const val NEAR_M = 200.0
    private const val RADIUS_M = 45
    private const val RECENT_MS = 5 * 60_000L
    private const val KEPT = 6

    suspend fun learn(context: Context, placeId: String, now: Long) {
        val dao = HomingDatabase.get(context).dao()
        val zone = dao.place(placeId)?.takeIf { !it.deleted }?.let(PlaceStore::zoneOf) ?: return
        val recent = dao.pointsBetween(LocationPointEntity.OWNER_ME, now - RECENT_MS, now + 60_000).ifEmpty { listOfNotNull(dao.latestPoint(LocationPointEntity.OWNER_ME)) }
        // Newest first, one for each separate spot. The last few minutes, as it may leap between two.
        val spots = ArrayList<LocationPointEntity>()
        for (p in recent.asReversed()) {
            if (zone.edgeDistance(p.latitude, p.longitude) !in 0.0..NEAR_M) continue
            if (spots.none { LocationPolicy.distanceM(it.latitude, it.longitude, p.latitude, p.longitude) <= RADIUS_M }) spots += p
            if (spots.size == 2) break
        }
        for (s in spots.asReversed()) {
            dao.arrivalSpots(placeId).filter { LocationPolicy.distanceM(it.latitude, it.longitude, s.latitude, s.longitude) <= RADIUS_M / 2 }
                .forEach { dao.deleteArrivalSpot(it.id) }
            dao.addArrivalSpot(ArrivalSpotEntity(placeId = placeId, latitude = s.latitude, longitude = s.longitude, radiusM = RADIUS_M, learnedAt = now))
        }
        dao.arrivalSpots(placeId).drop(KEPT).forEach { dao.deleteArrivalSpot(it.id) }
    }

    suspend fun circles(context: Context, placeId: String): List<Circle> =
        HomingDatabase.get(context).dao().arrivalSpots(placeId).map { Circle(it.latitude, it.longitude, it.radiusM) }
}
