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

/**
 * One recorded position. [corrected]: moved by a timeline correction. [solid]: from satellites with good
 * accuracy, rather than a rough Wi-Fi or mobile-mast estimate (see LocationPointEntity.isSolid).
 */
data class Fix(
    val time: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float,
    val corrected: Boolean = false,
    val solid: Boolean = accuracyM <= 30f,
    /** Moved by a learned false spot rather than a correction you made for this stretch. */
    val learned: Boolean = false,
    /** The phone's own measure of speed, when it had one. */
    val speedMps: Float? = null,
)

/**
 * A spot where rough readings have been wrong before, learned from "Didn't happen" and other
 * corrections. Rough readings landing within [radiusM] are taken to mean [zone] (or ignored if null).
 */
data class FalseSpot(val latitude: Double, val longitude: Double, val radiusM: Double, val zone: Zone?, val times: Int) {
    fun contains(fix: Fix) = LocationPolicy.distanceM(fix.latitude, fix.longitude, latitude, longitude) <= radiusM
}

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
            val out = current.edgeDistance(fix.latitude, fix.longitude)
            // Just outside still counts, unless that's inside the place next door.
            val nextDoor = out > 0 && zones.any { it.id != current.id && it.edgeDistance(fix.latitude, fix.longitude) <= 0 }
            if (out <= margin && !nextDoor) return current.id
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

    data class Journey(
        override val start: Long,
        override val end: Long,
        val distanceM: Double,
        /** The way travelled as (latitude, longitude), from the stop before to the stop after. */
        val path: List<Pair<Double, Double>> = emptyList(),
        /** The readings along the way, between the stops. */
        val readings: List<Fix> = emptyList(),
        val fromStop: Boolean = false,
        val toStop: Boolean = false,
    ) : TimelineEntry()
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

    /** Two visits to the same place this close together are one visit (GPS wandered off and back). */
    const val SAME_PLACE_GAP_MS = 15 * 60_000L

    /** Up to this long away from a place counts as drift if no solid reading shows the trip. */
    const val ROUGH_EXCURSION_MS = 2 * 60 * 60_000L

    fun build(
        fixes: List<Fix>,
        zones: List<Zone>,
        corrections: List<Correction> = emptyList(),
        falseSpots: List<FalseSpot> = emptyList(),
    ): List<TimelineEntry> {
        val points = Steady.keep(
            removeSpikes(
                applyFalseSpots(applyCorrections(fixes, corrections), falseSpots)
                    .filter { it.accuracyM <= MAX_ACCURACY_M }.sortedBy { it.time },
            ),
        )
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

        // Fold together stays at the same spot separated only by a brief wander; stays at the same place
        // a few minutes apart; and stays at the same place where nothing solid in between shows a real
        // trip (only rough readings, or corrected ones), even with a false stop somewhere else in the middle.
        val merged = mutableListOf<Stay>()
        for (stay in stays) {
            val last = merged.lastOrNull()
            val zone = zoneAt(stay.lat, stay.lon)
            val brief = last != null &&
                points[stay.from].time - points[last.to].time <= MERGE_GAP_MS &&
                LocationPolicy.distanceM(last.lat, last.lon, stay.lat, stay.lon) <= STAY_RADIUS_M
            if (brief) {
                merged[merged.lastIndex] = last!!.copy(to = stay.to)
                continue
            }
            val back = if (zone == null) -1 else merged.indexOfLast { zoneAt(it.lat, it.lon) == zone }
            if (back >= 0) {
                val earlier = merged[back]
                val gap = points[stay.from].time - points[earlier.to].time
                val between = (earlier.to + 1 until stay.from).map { points[it] }
                val sameAgainSoon = back == merged.lastIndex && gap <= SAME_PLACE_GAP_MS
                val nothingSolid = gap <= ROUGH_EXCURSION_MS && between.none { it.solid && !it.corrected }
                if (sameAgainSoon || nothingSolid) {
                    while (merged.lastIndex > back) merged.removeAt(merged.lastIndex)
                    merged[back] = earlier.copy(to = stay.to)
                    continue
                }
            }
            merged += stay
        }

        val entries = mutableListOf<TimelineEntry>()
        // A journey's path runs from the centre of the stop before to the centre of the stop after, so the
        // drawn route joins up with the stops rather than the GPS wander inside them.
        fun journey(from: Int, to: Int, startAt: Pair<Double, Double>?, endAt: Pair<Double, Double>?) {
            if (to <= from) return
            var distance = 0.0
            for (k in from + 1..to) {
                distance += LocationPolicy.distanceM(points[k - 1].latitude, points[k - 1].longitude, points[k].latitude, points[k].longitude)
            }
            if (distance < 100) return
            val path = buildList {
                add(startAt ?: (points[from].latitude to points[from].longitude))
                for (k in from + 1 until to) add(points[k].latitude to points[k].longitude)
                add(endAt ?: (points[to].latitude to points[to].longitude))
            }
            val between = points.subList(if (startAt == null) from else from + 1, if (endAt == null) to + 1 else to).toList()
            entries += TimelineEntry.Journey(points[from].time, points[to].time, distance, path, between, startAt != null, endAt != null)
        }
        var cursor = 0
        var lastCentre: Pair<Double, Double>? = null
        for (stay in merged) {
            journey(cursor, stay.from, lastCentre, stay.lat to stay.lon)
            val zone = zoneAt(stay.lat, stay.lon)
            entries += TimelineEntry.Visit(
                points[stay.from].time, points[stay.to].time, stay.lat, stay.lon, zone,
                ongoing = stay.to == points.lastIndex,
                corrected = (stay.from..stay.to).any { points[it].corrected && !points[it].learned },
            )
            cursor = stay.to
            lastCentre = stay.lat to stay.lon
        }
        journey(cursor, points.lastIndex, lastCentre, null)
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

    /** Rough readings at learned false spots: moved to the place they really meant, or left out. */
    fun applyFalseSpots(fixes: List<Fix>, spots: List<FalseSpot>): List<Fix> {
        if (spots.isEmpty()) return fixes
        return fixes.mapNotNull { fix ->
            if (fix.solid || fix.corrected) return@mapNotNull fix
            val spot = spots.firstOrNull { it.contains(fix) } ?: return@mapNotNull fix
            val zone = spot.zone ?: return@mapNotNull null
            val circle = zone.circles.minBy { LocationPolicy.distanceM(fix.latitude, fix.longitude, it.latitude, it.longitude) }
            fix.copy(latitude = circle.latitude, longitude = circle.longitude, accuracyM = 15f, corrected = true, learned = true)
        }
    }

    /**
     * Drops rough readings that jump away and straight back: one or two readings far from the readings
     * either side of them, when those agree with each other. A real trip doesn't look like that.
     */
    fun removeSpikes(points: List<Fix>): List<Fix> {
        val out = points.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            for (width in 1..2) {
                var i = 1
                while (i + width < out.size) {
                    val before = out[i - 1]
                    val after = out[i + width]
                    val middle = out.subList(i, i + width)
                    fun d(a: Fix, b: Fix) = LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)
                    val anchorsAgree = d(before, after) <= SPIKE_AGREE_M
                    val spike = middle.all { !it.solid && !it.corrected && d(it, before) > SPIKE_AWAY_M && d(it, after) > SPIKE_AWAY_M }
                    if (anchorsAgree && spike) {
                        repeat(width) { out.removeAt(i) }
                        changed = true
                    } else {
                        i++
                    }
                }
            }
        }
        return out
    }

    private const val SPIKE_AGREE_M = 100.0
    private const val SPIKE_AWAY_M = 150.0

    /**
     * Turns corrections that carry a spot into false spots, grouping ones within 100 m of each other.
     * Each entry is (latitude, longitude, the place it really meant or null if the readings were simply wrong).
     */
    fun learnSpots(learned: List<Triple<Double, Double, Zone?>>): List<FalseSpot> {
        val spots = mutableListOf<FalseSpot>()
        for ((lat, lon, zone) in learned) {
            val near = spots.indexOfFirst { it.zone?.id == zone?.id && LocationPolicy.distanceM(it.latitude, it.longitude, lat, lon) <= 100 }
            if (near >= 0) {
                val s = spots[near]
                val n = s.times + 1
                spots[near] = s.copy(latitude = s.latitude + (lat - s.latitude) / n, longitude = s.longitude + (lon - s.longitude) / n, times = n)
            } else {
                spots += FalseSpot(lat, lon, FALSE_SPOT_RADIUS_M, zone, 1)
            }
        }
        return spots
    }

    const val FALSE_SPOT_RADIUS_M = 120.0
}
