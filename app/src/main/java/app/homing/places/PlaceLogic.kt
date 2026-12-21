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

/** One recorded position. [corrected]: moved by a timeline correction. */
data class Fix(val time: Long, val latitude: Double, val longitude: Double, val accuracyM: Float, val corrected: Boolean = false)

/**
 * A fix to the timeline made by the person whose timeline it is: between [start] and [end] they were
 * at [zone], or, with no zone, the recorded positions were wrong and are left out. Recorded positions
 * are never changed; corrections are applied on top and can be removed.
 */
data class Correction(val start: Long, val end: Long, val zone: Zone?)

/**
 * Arriving at and leaving marked places. Leaving needs the position to be clearly outside (the radius
 * plus a margin for GPS error), so a jittery fix at the edge doesn't flip between arrived and left.
 */
object GeoFence {
    /** Fixes less accurate than this are ignored for places. */
    const val MAX_ACCURACY_M = 150f

    /** Beyond this far outside a place, leaving counts straight away. */
    const val CLEARLY_GONE_M = 300.0

    /** Otherwise leaving needs fixes outside for this long, so a stray fix indoors isn't a departure. */
    const val CONFIRM_LEAVE_MS = 90_000L

    /** The result of [decide]: the place now, and since when the person has seemed to be outside it. */
    data class Decision(val placeId: String?, val outsideSince: Long?)

    /**
     * Like [step], but a departure needs confirming: either a fix clearly away, or fixes outside for
     * [CONFIRM_LEAVE_MS]. Pass back the [Decision.outsideSince] from the previous call.
     */
    fun decide(currentId: String?, fix: Fix, zones: List<Zone>, outsideSince: Long?): Decision {
        val next = step(currentId, fix, zones)
        val current = zones.firstOrNull { it.id == currentId }
        if (current == null || next == currentId || fix.accuracyM > MAX_ACCURACY_M) return Decision(next, null)
        val since = outsideSince ?: fix.time
        val far = current.edgeDistance(fix.latitude, fix.longitude) > CLEARLY_GONE_M
        return if (far || fix.time - since >= CONFIRM_LEAVE_MS) Decision(next, null) else Decision(currentId, since)
    }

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
        /** Includes positions moved by a correction. */
        val corrected: Boolean = false,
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

    fun build(fixes: List<Fix>, zones: List<Zone>, corrections: List<Correction> = emptyList()): List<TimelineEntry> {
        val points = applyCorrections(fixes, corrections).filter { it.accuracyM <= MAX_ACCURACY_M }.sortedBy { it.time }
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

        fun zoneAt(lat: Double, lon: Double) = zones
            .map { it to it.edgeDistance(lat, lon) }
            .filter { (_, d) -> d <= 25 }
            .minByOrNull { it.second }?.first

        // Fold together stays at the same spot separated only by a brief wander, and stays at the same
        // place where everything in between was corrected to that place.
        val merged = mutableListOf<Stay>()
        for (stay in stays) {
            val last = merged.lastOrNull()
            val brief = last != null &&
                points[stay.from].time - points[last.to].time <= MERGE_GAP_MS &&
                LocationPolicy.distanceM(last.lat, last.lon, stay.lat, stay.lon) <= STAY_RADIUS_M
            val correctedBetween = last != null && run {
                val zone = zoneAt(stay.lat, stay.lon)
                zone != null && zone == zoneAt(last.lat, last.lon) &&
                    (last.to + 1 until stay.from).all { points[it].corrected }
            }
            if (brief || correctedBetween) merged[merged.lastIndex] = last!!.copy(to = stay.to) else merged += stay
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
            val zone = zoneAt(stay.lat, stay.lon)
            entries += TimelineEntry.Visit(
                points[stay.from].time, points[stay.to].time, stay.lat, stay.lon, zone,
                ongoing = stay.to == points.lastIndex,
                corrected = (stay.from..stay.to).any { points[it].corrected },
            )
            cursor = stay.to
        }
        journey(cursor, points.lastIndex)
        return entries
    }

    /** Positions with corrections applied: moved to the corrected place, or left out. */
    fun applyCorrections(fixes: List<Fix>, corrections: List<Correction>): List<Fix> {
        if (corrections.isEmpty()) return fixes
        return fixes.mapNotNull { fix ->
            val c = corrections.lastOrNull { fix.time in it.start..it.end } ?: return@mapNotNull fix
            val zone = c.zone ?: return@mapNotNull null
            val circle = zone.circles.minBy { LocationPolicy.distanceM(fix.latitude, fix.longitude, it.latitude, it.longitude) }
            fix.copy(latitude = circle.latitude, longitude = circle.longitude, accuracyM = 5f, corrected = true)
        }
    }

    /**
     * The span a correction of [entries][index] (a visit) to [zone] should cover. If the visits either
     * side were already at that place, it stretches over the journeys to them, so
     * Home → somewhere → Home becomes one stay at Home.
     */
    fun correctionSpan(entries: List<TimelineEntry>, index: Int, zone: Zone?): Pair<Long, Long> {
        val visit = entries[index]
        fun neighbour(step: Int): TimelineEntry.Visit? {
            var i = index + step
            while (i in entries.indices) {
                val e = entries[i]
                if (e is TimelineEntry.Visit) return e
                i += step
            }
            return null
        }
        val target = zone?.id
        val before = neighbour(-1)?.takeIf { target != null && it.zone?.id == target }
        val after = neighbour(1)?.takeIf { target != null && it.zone?.id == target }
        return (before?.end ?: visit.start) to (after?.start ?: visit.end)
    }

    /** "Didn't happen" between two visits to the same place means being at that place all along. */
    fun placeForRemoval(entries: List<TimelineEntry>, index: Int): Zone? {
        val before = entries.subList(0, index).lastOrNull { it is TimelineEntry.Visit } as TimelineEntry.Visit?
        val after = entries.subList(index + 1, entries.size).firstOrNull { it is TimelineEntry.Visit } as TimelineEntry.Visit?
        return before?.zone?.takeIf { it.id == after?.zone?.id }
    }
}
