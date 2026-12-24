package app.homing.places

import app.homing.location.LocationPolicy
import app.homing.map.Roads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos

class EtaTest {
    private val lat0 = 51.5
    private val lon0 = -0.12
    private fun ll(east: Double, north: Double) = (lat0 + north / 110_574.0) to (lon0 + east / (111_320.0 * cos(Math.toRadians(lat0))))
    private fun road(id: Int, kind: String, vararg en: Pair<Double, Double>) =
        en.map { ll(it.first, it.second) }.let { p -> Road(id, kind, p.map { it.first }.toDoubleArray(), p.map { it.second }.toDoubleArray()) }
    private fun WayTo.from(east: Double, north: Double) = ll(east, north).let { distance(it.first, it.second) }

    @Test
    fun followsStreetsThroughAJunctionInTheMiddleOfAnother() {
        // North up one street, which meets the middle of an east-west one leading to the destination.
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 1000.0 to 0.0), road(2, "path", 500.0 to 1.0, 500.0 to 600.0))
        val way = ll(0.0, 0.0).let { WayTo(roads, it.first, it.second) }
        assertEquals(1100.0, way.from(500.0, 600.0)!!, 6.0)
        assertEquals(300.0, way.from(300.0, 0.0)!!, 3.0)
    }

    @Test
    fun crossesWhereTwoStreetsCrossWithoutASharedPoint() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 1000.0 to 0.0), road(2, "minor_road", 400.0 to -500.0, 400.0 to 500.0))
        val way = ll(0.0, 0.0).let { WayTo(roads, it.first, it.second) }
        assertEquals(900.0, way.from(400.0, 500.0)!!, 6.0)
    }

    @Test
    fun carriesOnWhereOneStreetIsCutAtATileEdge() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 510.0 to 0.0), road(2, "minor_road", 490.0 to 0.0, 1000.0 to 0.0))
        val way = ll(0.0, 0.0).let { WayTo(roads, it.first, it.second) }
        assertEquals(1000.0, way.from(1000.0, 0.0)!!, 6.0)
    }

    @Test
    fun noAnswerWhereNothingWalkableLeads() {
        val roads = listOf(road(1, "minor_road", 0.0 to 0.0, 300.0 to 0.0), road(2, "highway", 300.0 to 0.0, 2000.0 to 0.0))
        val way = ll(0.0, 0.0).let { WayTo(roads, it.first, it.second) }
        assertNull(way.from(2000.0, 0.0))
        assertNull(way.from(200.0, 500.0))
        assertNull(ll(0.0, 0.0).let { WayTo(emptyList(), it.first, it.second) }.from(500.0, 0.0))
    }

    /** Walking or riding north towards home from [startM] metres south of it, a reading every [every] s. */
    private fun trip(startM: Double, mps: Double, seconds: Int, every: Int = 20) =
        (0..seconds step every).map { s -> ll(0.0, -startM + mps * s).let { Eta.Fix(it.first, it.second, s * 1000L) } }

    @Test
    fun walkMinutesUseTheirOwnPaceOnceKnown() {
        assertEquals(10, Eta.walkMinutes(780.0, emptyList(), 0))
        val brisk = trip(2000.0, 1.8, 300)
        assertEquals(10, Eta.walkMinutes(1080.0, brisk, 300_000))
        // Standing still doesn't make it hours away.
        val still = trip(2000.0, 0.0, 300)
        assertEquals(20, Eta.walkMinutes(960.0, still, 300_000))
    }

    @Test
    fun onlyAPlaceBeingApproachedIsNamed() {
        val places = mapOf("Home" to ll(0.0, 0.0), "Work" to ll(0.0, -9000.0))
        fun far(name: String, f: Eta.Fix) = places.getValue(name).let { LocationPolicy.distanceM(it.first, it.second, f.latitude, f.longitude) }
        val bus = trip(6000.0, 8.0, 480, every = 60)
        assertEquals("Home", Eta.approaching(bus, 480_000, places.keys.toList(), ::far))
        assertEquals(5, Eta.journeyMinutes(2400.0, bus, 480_000))
        assertNull(Eta.approaching(trip(6000.0, 0.0, 480, 60), 480_000, places.keys.toList(), ::far))
        // Old news: they may have stopped since.
        assertNull(Eta.approaching(bus, 480_000 + 5 * 60_000, places.keys.toList(), ::far))
        assertNull(Eta.approaching(bus, 480_000, listOf("Work"), ::far))
    }

    @Test
    fun farOffTimesAreRounder() {
        assertEquals("1 min", Eta.text(1))
        assertEquals("12 min", Eta.text(12))
        assertEquals("35 min", Eta.text(33))
        assertEquals("1 h", Eta.text(59))
        assertEquals("1 h 10 min", Eta.text(71))
    }

    @Test
    fun aRealMapGivesSensibleWalks() {
        val path = System.getenv("HOMING_PMTILES_FIXTURE")
        assumeTrue(path != null && File(path).exists())
        val roads = Roads.of(File(path!!))!!
        // To Florence's Duomo from the station, Santa Croce and across the river at Palazzo Pitti.
        val duomo = 43.7731 to 11.2560
        val starts = listOf(43.7765 to 11.2480, 43.7686 to 11.2626, 43.7652 to 11.2500)
        val t = System.nanoTime()
        val near = roads.near(starts + duomo, 600.0)!!
        val way = WayTo(near, duomo.first, duomo.second)
        val ratios = starts.map { s ->
            val d = way.distance(s.first, s.second)
            assertNotNull(d)
            d!! / LocationPolicy.distanceM(s.first, s.second, duomo.first, duomo.second)
        }
        println("florence roads=${near.size} ms=${(System.nanoTime() - t) / 1_000_000} ratios=$ratios")
        assertTrue("$ratios", ratios.all { it in 1.0..1.7 })
    }
}
