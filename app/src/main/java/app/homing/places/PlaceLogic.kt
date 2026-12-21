package app.homing.places

import app.homing.location.LocationPolicy
import kotlin.math.max
import kotlin.math.min

/** One circle of a place. */
data class Circle(val latitude: Double, val longitude: Double, val radiusM: Int) {
    companion object {
        const val MAX_PER_PLACE = 8

        fun encode(circles: List<Circle>) = circles.joinToString(";") { "${it.latitude},${it.longitude},${it.radiusM}" }

        fun decode(text: String): List<Circle> = text.split(';').mapNotNull { part ->
            val f = part.split(',')
            if (f.size != 3) return@mapNotNull null
            val lat = f[0].toDoubleOrNull() ?: return@mapNotNull null
            val lon = f[1].toDoubleOrNull() ?: return@mapNotNull null
            val r = f[2].toIntOrNull() ?: return@mapNotNull null
            Circle(lat, lon, r)
        }
    }
}

/** A place to test against: its name and the circles that make it up (at least one). */
data class Zone(val id: String, val name: String, val circles: List<Circle>) {
    constructor(id: String, name: String, latitude: Double, longitude: Double, radiusM: Int) :
        this(id, name, listOf(Circle(latitude, longitude, radiusM)))

    /** How far a spot is outside the place: negative inside, 0 on the edge of the nearest circle. */
    fun edgeDistance(latitude: Double, longitude: Double) =
        circles.minOf { LocationPolicy.distanceM(latitude, longitude, it.latitude, it.longitude) - it.radiusM }
}

/** One recorded position. */
data class Fix(val time: Long, val latitude: Double, val longitude: Double, val accuracyM: Float)

/**
 * Arriving at and leaving marked places. Leaving needs the position to be clearly outside (the radius
 * plus a margin for GPS error), so a jittery fix at the edge doesn't flip between arrived and left.
 */
object GeoFence {
    /** Fixes less accurate than this are ignored for places. */
    const val MAX_ACCURACY_M = 150f

    /** Returns the place this fix puts the person in, starting from [currentId] (null: not at a place). */
    fun step(currentId: String?, fix: Fix, zones: List<Zone>): String? {
        if (fix.accuracyM > MAX_ACCURACY_M) return currentId
        val current = zones.firstOrNull { it.id == currentId }
        if (current != null) {
            val margin = max(30f, min(fix.accuracyM, 100f))
            if (current.edgeDistance(fix.latitude, fix.longitude) <= margin) return current.id
        }
        return zones
            .map { it to it.edgeDistance(fix.latitude, fix.longitude) }
            .filter { (_, d) -> d <= 0 }
            .minByOrNull { it.second }
            ?.first?.id
    }
}

/** An entry in the daily timeline. */
sealed class TimelineEntry {
    abstract val start: Long
    abstract val end: Long

    /** Stayed in one spot. [zone] is set when it's a marked place. [ongoing]: still there at the latest fix. */
    data class Visit(
        override val start: Long,
        override val end: Long,
        val latitude: Double,
        val longitude: Double,
        val zone: Zone?,
        val ongoing: Boolean,
    ) : TimelineEntry()

    data class Journey(override val start: Long, override val end: Long, val distanceM: Double) : TimelineEntry()
}

/**
 * Builds a day's visits and journeys from recorded positions: a visit is staying within about 75 m for
 * 5 minutes or more; the movement between visits is a journey.
 */
object Timeline {
    const val STAY_RADIUS_M = 75.0
    const val MIN_STAY_MS = 5 * 60_000L
    const val MAX_ACCURACY_M = 200f

    /** Journeys shorter than this between two visits at the same spot are folded into one visit. */
    const val MERGE_GAP_MS = 10 * 60_000L

    fun build(fixes: List<Fix>, zones: List<Zone>): List<TimelineEntry> {
        val points = fixes.filter { it.accuracyM <= MAX_ACCURACY_M }.sortedBy { it.time }
        if (points.isEmpty()) return emptyList()

        // Find the stays: runs of points that keep within STAY_RADIUS_M of their running centre.
        data class Stay(val from: Int, val to: Int, val lat: Double, val lon: Double)
        val stays = mutableListOf<Stay>()
        var i = 0
        while (i < points.size) {
            var lat = points[i].latitude
            var lon = points[i].longitude
            var j = i + 1
            while (j < points.size && LocationPolicy.distanceM(lat, lon, points[j].latitude, points[j].longitude) <= STAY_RADIUS_M) {
                val n = (j - i + 1).toDouble()
                lat += (points[j].latitude - lat) / n
                lon += (points[j].longitude - lon) / n
                j++
            }
            if (points[j - 1].time - points[i].time >= MIN_STAY_MS) {
                stays += Stay(i, j - 1, lat, lon)
                i = j
            } else {
                i++
            }
        }

        // Fold together stays at the same spot separated only by a brief wander.
        val merged = mutableListOf<Stay>()
        for (stay in stays) {
            val last = merged.lastOrNull()
            if (last != null &&
                points[stay.from].time - points[last.to].time <= MERGE_GAP_MS &&
                LocationPolicy.distanceM(last.lat, last.lon, stay.lat, stay.lon) <= STAY_RADIUS_M
            ) {
                merged[merged.lastIndex] = last.copy(to = stay.to)
            } else {
                merged += stay
            }
        }

        val entries = mutableListOf<TimelineEntry>()
        fun journey(from: Int, to: Int) {
            if (to <= from) return
            var distance = 0.0
            for (k in from + 1..to) {
                distance += LocationPolicy.distanceM(points[k - 1].latitude, points[k - 1].longitude, points[k].latitude, points[k].longitude)
            }
            if (distance >= 100) entries += TimelineEntry.Journey(points[from].time, points[to].time, distance)
        }
        var cursor = 0
        for (stay in merged) {
            journey(cursor, stay.from)
            val zone = zones
                .map { it to it.edgeDistance(stay.lat, stay.lon) }
                .filter { (_, d) -> d <= 25 }
                .minByOrNull { it.second }?.first
            entries += TimelineEntry.Visit(
                points[stay.from].time, points[stay.to].time, stay.lat, stay.lon, zone,
                ongoing = stay.to == points.lastIndex,
            )
            cursor = stay.to
        }
        journey(cursor, points.lastIndex)
        return entries
    }
}
