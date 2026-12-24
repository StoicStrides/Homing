package app.homing.places

import app.homing.location.LocationPolicy
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Walking distances to one destination along the offline map's streets and paths. The whole neighbourhood
 * is worked out once, outwards from the destination, so asking from anywhere after that is quick.
 */
class WayTo(roads: List<Road>, destinationLat: Double, destinationLon: Double) {
    private val streets = Streets(roads.filter { Trace.allowed(it.kind, RoadMatch.Mode.WALK) }, destinationLat, destinationLon)
    private val reach: Streets.Reach

    init {
        // Start from every street close by: the very nearest can be a courtyard path joined to nothing.
        val close = streets.around(0.0, 0.0, MAX_DESTINATION_M)
        val nearest = close.firstOrNull()?.distance ?: 0.0
        reach = streets.Reach(close.filter { it.distance <= nearest + 40 }, Double.MAX_VALUE) { it.distance }
    }

    /** Metres to walk from here, or null if no street here leads there on the part of the map that was read. */
    fun distance(lat: Double, lon: Double): Double? {
        val x = streets.x(lon)
        val y = streets.y(lat)
        val straight = hypot(x, y)
        if (straight < 60) return straight
        return streets.around(x, y, MAX_FROM_M).firstNotNullOfOrNull { spot -> reach.distance(spot)?.let { max(it + spot.distance, straight) } }
    }

    private companion object {
        const val MAX_DESTINATION_M = 150.0
        const val MAX_FROM_M = 80.0
    }
}

/** Rough arrival times from recent positions: how far is left, over how fast they've been going. */
object Eta {
    /** Streets are longer than a straight line by about this much, for when the map can't say. */
    const val DETOUR = 1.3
    private const val WALK_MPS = 1.3
    private const val WINDOW_MS = 10 * 60_000L

    /** Beyond this there's no point reading the map's streets: a straight line with [DETOUR] is as good. */
    const val MAX_ROUTE_M = 6_000.0

    data class Fix(val latitude: Double, val longitude: Double, val time: Long)

    private fun metres(a: Fix, b: Fix) = LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)

    /** Average speed over the last few minutes including pauses, or null with too little to go on. */
    fun pace(recent: List<Fix>, now: Long, window: Long = WINDOW_MS): Double? {
        val used = recent.filter { now - it.time <= window }
        if (used.size < 3 || used.last().time - used.first().time < 90_000) return null
        val far = used.zipWithNext().sumOf { (a, b) -> metres(a, b) }
        return far / ((used.last().time - used.first().time) / 1000.0)
    }

    /** Minutes left on a walk: their own pace once known, within what's believable on foot. */
    fun walkMinutes(distanceM: Double, recent: List<Fix>, now: Long): Int =
        minutes(distanceM, (pace(recent, now, 5 * 60_000) ?: WALK_MPS).coerceIn(0.8, 2.2))

    private fun minutes(distanceM: Double, mps: Double) = ceil(distanceM / mps / 60 - 0.25).toInt().coerceAtLeast(1)

    /**
     * The marked place someone on the move has been getting steadily nearer to, if there is one. It isn't
     * a guess at where they're going, so say how far away it is rather than that they'll arrive.
     */
    fun <P> approaching(recent: List<Fix>, now: Long, places: List<P>, distance: (P, Fix) -> Double): P? {
        val used = recent.filter { now - it.time <= WINDOW_MS }
        if (used.size < 4 || now - used.last().time > 3 * 60_000) return null
        if ((pace(used, now) ?: return null) < 0.8) return null
        val third = used.size / 3
        val early = used.first()
        val middle = used[used.size - 1 - third]
        val last = used.last()
        return places.mapNotNull { p ->
            val start = distance(p, early)
            val left = distance(p, last)
            val gained = start - left
            if (left > 100 && gained >= max(300.0, start * 0.2) && left < distance(p, middle)) p to left else null
        }.minByOrNull { it.second }?.first
    }

    fun journeyMinutes(distanceM: Double, recent: List<Fix>, now: Long): Int? {
        val pace = pace(recent, now) ?: return null
        return minutes(distanceM, pace.coerceIn(0.8, 45.0)).takeIf { it <= 180 }
    }

    /** "1 min", "12 min", "35 min", "1 h 10 min": coarser the further off it is. */
    fun text(minutes: Int): String {
        val m = if (minutes > 20) (minutes / 5.0).roundToInt() * 5 else minutes
        return when {
            m < 60 -> "$m min"
            m % 60 == 0 -> "${m / 60} h"
            else -> "${m / 60} h ${m % 60} min"
        }
    }
}
