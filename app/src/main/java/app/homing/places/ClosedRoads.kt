package app.homing.places

import android.content.Context
import app.homing.data.ClosedRoadEntity
import app.homing.data.HomingDatabase
import app.homing.data.OutboxEntity
import app.homing.data.PartnerEntity
import app.homing.location.LocationPolicy
import app.homing.location.LocationService
import app.homing.map.Roads
import app.homing.transport.WireMessage
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Streets on the offline map that can't be walked down any more. A closure is a spot on a street: the
 * street stops either side of it, so no route or drawn journey goes through, and both ends stay usable.
 */
object ClosedRoads {
    /** How near a street a tap has to be to mean that street. */
    const val TAP_M = 20.0

    /** How near a closure a tap has to be to mean that closure. */
    const val REOPEN_M = 25.0

    /** A closure belongs to the street at most this far from it (a newer map can move streets slightly). */
    private const val ON_STREET_M = 15.0

    /** How much of the street goes, either side. Wide enough to take its pavements, drawn as their own lines, too. */
    private const val CUT_M = 18.0

    /** Lines running within about 35° of the street count as part of it; ones crossing it don't. */
    private const val ALONGSIDE = 0.82

    /** A spot on a street and which way the street runs there, in metres from where it was looked up. */
    private class On(val x: Double, val y: Double, val ux: Double, val uy: Double)

    private const val KY = 110_574.0
    private fun kx(lat: Double) = 111_320.0 * cos(Math.toRadians(lat))

    private fun nearestTo(roads: List<Road>, lat: Double, lon: Double, withinM: Double): On? {
        val kx = kx(lat)
        var best: On? = null
        var bestD = withinM
        for (road in roads) {
            if (road.kind == "rail") continue
            for (i in 1 until road.lat.size) {
                val ax = (road.lon[i - 1] - lon) * kx
                val ay = (road.lat[i - 1] - lat) * KY
                val dx = (road.lon[i] - lon) * kx - ax
                val dy = (road.lat[i] - lat) * KY - ay
                val long = hypot(dx, dy)
                if (long < 0.01) continue
                val t = (-(ax * dx + ay * dy) / (long * long)).coerceIn(0.0, 1.0)
                val d = hypot(ax + t * dx, ay + t * dy)
                if (d <= bestD) {
                    bestD = d
                    best = On(ax + t * dx, ay + t * dy, dx / long, dy / long)
                }
            }
        }
        return best
    }

    /** The nearest spot on a street to a tap, as (latitude, longitude), or null if there's no street there. */
    fun streetAt(roads: List<Road>, lat: Double, lon: Double): Pair<Double, Double>? =
        nearestTo(roads, lat, lon, TAP_M)?.let { (lat + it.y / KY) to (lon + it.x / kx(lat)) }

    /** [roads] with the streets cut at each of [closed] (latitude, longitude). */
    fun cut(roads: List<Road>, closed: List<Pair<Double, Double>>): List<Road> {
        var out = roads
        var nextId = -1
        for ((lat, lon) in closed) {
            val at = nearestTo(out, lat, lon, ON_STREET_M) ?: continue
            val kx = kx(lat)
            out = out.flatMap { road ->
                if (road.kind == "rail") return@flatMap listOf(road)
                pieces(road, lat, lon, kx, at)?.map { (la, lo) -> Road(nextId--, road.kind, la, lo) } ?: listOf(road)
            }
        }
        return out
    }

    /** What's left of [road] once the stretch at [at] is gone, or null if it isn't touched. */
    private fun pieces(road: Road, lat: Double, lon: Double, kx: Double, at: On): List<Pair<DoubleArray, DoubleArray>>? {
        val out = ArrayList<Pair<DoubleArray, DoubleArray>>()
        val piece = ArrayList<Pair<Double, Double>>()
        var touched = false
        fun finish() {
            if (piece.size >= 2) out += DoubleArray(piece.size) { piece[it].first } to DoubleArray(piece.size) { piece[it].second }
            piece.clear()
        }
        for (i in road.lat.indices) {
            val here = road.lat[i] to road.lon[i]
            if (i > 0) {
                val before = road.lat[i - 1] to road.lon[i - 1]
                val ax = (before.second - lon) * kx - at.x
                val ay = (before.first - lat) * KY - at.y
                val dx = (here.second - before.second) * kx
                val dy = (here.first - before.first) * KY
                val long = hypot(dx, dy)
                if (long > 0.01 && abs(dx * at.ux + dy * at.uy) / long >= ALONGSIDE) {
                    // Where this bit goes into and out of the circle round the closure, as parts of its length.
                    val middle = -(ax * dx + ay * dy) / (long * long)
                    val off = hypot(ax + middle * dx, ay + middle * dy)
                    val half = if (off < CUT_M) sqrt(CUT_M * CUT_M - off * off) / long else 0.0
                    val start = max(0.0, middle - half)
                    val end = min(1.0, middle + half)
                    if (half > 0 && start < end) {
                        fun along(t: Double) = (before.first + (here.first - before.first) * t) to (before.second + (here.second - before.second) * t)
                        touched = true
                        if (start > 0) piece += along(start)
                        finish()
                        if (end < 1) piece += along(end)
                    }
                }
            }
            piece += here
        }
        finish()
        // A piece left as a single point is a corner at the edge of the cut: nothing to keep.
        return out.takeIf { touched }
    }
}

/** The offline map's roads with the closed ones cut. A new one is made whenever the closures change. */
class OpenRoads(private val roads: Roads, val closed: List<Pair<Double, Double>>) {
    fun near(points: List<Pair<Double, Double>>, marginM: Double = 150.0): List<Road>? {
        val near = roads.near(points, marginM) ?: return null
        return if (closed.isEmpty()) near else ClosedRoads.cut(near, closed)
    }

    fun inBuilding(latitude: Double, longitude: Double) = roads.inBuilding(latitude, longitude)
}

/** Closed roads as kept on this phone and shared with the partner's. */
object ClosedRoadStore {
    fun flow(context: Context): Flow<List<ClosedRoadEntity>> = HomingDatabase.get(context).dao().closedRoads()

    suspend fun close(context: Context, latitude: Double, longitude: Double) =
        save(context, ClosedRoadEntity(UUID.randomUUID().toString(), latitude, longitude, System.currentTimeMillis()))

    suspend fun reopen(context: Context, id: String) {
        val road = HomingDatabase.get(context).dao().closedRoad(id) ?: return
        save(context, road.copy(deleted = true, updatedAt = PlaceStore.nextEdit(road.updatedAt)))
    }

    private suspend fun save(context: Context, road: ClosedRoadEntity) {
        val dao = HomingDatabase.get(context).dao()
        dao.saveClosedRoad(road)
        if (dao.partner()?.status != PartnerEntity.STATUS_ACTIVE) return
        dao.addOutbox(OutboxEntity(createdAt = System.currentTimeMillis(), body = toWire(road).encode()))
        LocationService.kickLink()
    }

    suspend fun onRemote(context: Context, m: WireMessage.ClosedRoad) {
        if (!LocationPolicy.onEarth(m.latitude, m.longitude)) return
        val dao = HomingDatabase.get(context).dao()
        val local = dao.closedRoad(m.roadId)
        if (local != null && local.updatedAt >= m.updatedAt) return
        dao.saveClosedRoad(ClosedRoadEntity(m.roadId, m.latitude, m.longitude, m.updatedAt, m.deleted))
    }

    fun toWire(r: ClosedRoadEntity) = WireMessage.ClosedRoad(0, r.id, r.latitude, r.longitude, r.updatedAt, r.deleted)
}
