package app.homing.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.PlaceEntity
import app.homing.location.LocationPolicy
import app.homing.places.Eta
import app.homing.places.OpenRoads
import app.homing.places.PlaceStore
import app.homing.places.WayTo
import app.homing.safety.WalkController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max

private const val FRESH_MS = 3 * 60_000L

/** Keeps the streets around one destination, worked out once and again only after moving well away. */
private class WayCache {
    private var key: Any? = null
    private var way: WayTo? = null
    private var from: Pair<Double, Double>? = null

    @Synchronized
    fun metres(roads: OpenRoads?, lat: Double, lon: Double, toLat: Double, toLon: Double): Double {
        val straight = LocationPolicy.distanceM(lat, lon, toLat, toLon)
        if (roads == null || straight > Eta.MAX_ROUTE_M) return straight * Eta.DETOUR
        val wanted = Triple(roads, toLat, toLon)
        if (key != wanted) {
            key = wanted
            way = null
            from = null
        }
        way?.distance(lat, lon)?.let { return it }
        val last = from
        if (last == null || LocationPolicy.distanceM(last.first, last.second, lat, lon) > 400) {
            from = lat to lon
            val steps = max(1, ceil(straight / 200).toInt())
            val line = (0..steps).map { i -> (lat + (toLat - lat) * i / steps) to (lon + (toLon - lon) * i / steps) }
            way = roads.near(line, max(400.0, straight * 0.2))?.let { WayTo(it, toLat, toLon) }
            way?.distance(lat, lon)?.let { return it }
        }
        return straight * Eta.DETOUR
    }
}

private suspend fun recent(context: Context, point: LocationPointEntity) =
    HomingDatabase.get(context).dao().pointsBetween(point.owner, point.time - 10 * 60_000, point.time + 1)
        .filter { it.accuracyM <= 60 }.map { Eta.Fix(it.latitude, it.longitude, it.time) }

/** Works [work] out in the background each time [point] or the rest changes; null while there's nothing fresh. */
@Composable
private fun rememberEta(point: LocationPointEntity?, vararg keys: Any?, work: suspend (Context, LocationPointEntity, Long) -> String?): String? {
    val context = LocalContext.current.applicationContext
    val text by produceState<String?>(null, point, *keys) {
        val now = System.currentTimeMillis()
        value = if (point == null || now - point.time > FRESH_MS) null else withContext(Dispatchers.Default) {
            try {
                work(context, point, now)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }
    return text
}

/** "About 12 min left" on a walk to a place or a spot on the map. */
@Composable
internal fun rememberWalkEta(active: Boolean, destinationId: String, places: List<PlaceEntity>, point: LocationPointEntity?, roads: OpenRoads?): String? {
    val cache = remember { WayCache() }
    return rememberEta(point.takeIf { active }, destinationId, places, roads) { context, p, now ->
        val to = places.firstOrNull { it.id == destinationId }?.let { it.latitude to it.longitude }
            ?: WalkController.spot(destinationId) ?: return@rememberEta null
        val left = cache.metres(roads, p.latitude, p.longitude, to.first, to.second)
        "About ${Eta.text(Eta.walkMinutes(left, recent(context, p), now))} left"
    }
}

/** "About 12 min from Home" for someone on the move and getting nearer to a marked place. */
@Composable
internal fun rememberJourneyEta(places: List<PlaceEntity>, point: LocationPointEntity?, roads: OpenRoads?): String? {
    val cache = remember { WayCache() }
    return rememberEta(point, places, roads) { context, p, now ->
        val fixes = recent(context, p)
        val place = Eta.approaching(fixes, now, places) { place, f -> PlaceStore.zoneOf(place).edgeDistance(f.latitude, f.longitude) }
            ?: return@rememberEta null
        val left = cache.metres(roads, p.latitude, p.longitude, place.latitude, place.longitude)
        Eta.journeyMinutes(left, fixes, now)?.let { "About ${Eta.text(it)} from ${place.name}" }
    }
}
