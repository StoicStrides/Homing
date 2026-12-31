package app.homing.places

import app.homing.data.PlaceEntity
import app.homing.transport.WireMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceLogicTest {
    private val home = Zone("home", "Home", 51.5000, -0.1200, 100)
    private val work = Zone("work", "Work", 51.5200, -0.1000, 150)
    private val Zone.latitude get() = circles[0].latitude
    private val Zone.longitude get() = circles[0].longitude
    private val zones = listOf(home, work)
    private val min = 60_000L

    /** [north] metres north of home. */
    private fun fixNorth(north: Double, time: Long = 0, accuracy: Float = 10f) =
        Fix(time, home.latitude + north / 111_320.0, home.longitude, accuracy)

    @Test
    fun insideThePlaceNextDoorIsntStillHere() {
        val both = listOf(Zone("centre", "Centre", 51.5, -0.12, 100), Zone("gym", "Gym", 51.5 + 170 / 111_320.0, -0.12, 60))
        fun fix(m: Double) = Fix(0, 51.5 + m / 111_320.0, -0.12, 30f)
        assertEquals("centre", GeoFence.step("centre", fix(105.0), both))
        assertEquals("gym", GeoFence.step("centre", fix(125.0), both))
    }

    @Test
    fun arrivesInsideAndLeavesOnlyWhenClearlyOutside() {
        assertEquals("home", GeoFence.step(null, fixNorth(60.0), zones))
        assertNull(GeoFence.step(null, fixNorth(120.0), zones))
        // Already home: the edge plus a margin still counts as home.
        assertEquals("home", GeoFence.step("home", fixNorth(120.0), zones))
        assertNull(GeoFence.step("home", fixNorth(200.0), zones))
    }

    @Test
    fun inaccurateFixesChangeNothing() {
        assertNull(GeoFence.step(null, fixNorth(0.0, accuracy = 400f), zones))
        assertEquals("home", GeoFence.step("home", fixNorth(5_000.0, accuracy = 400f), zones))
    }

    @Test
    fun deletedPlaceIsLeft() {
        assertNull(GeoFence.step("gone", fixNorth(5_000.0), zones))
        assertEquals("home", GeoFence.step("gone", fixNorth(10.0), zones))
    }

    @Test
    fun buildsVisitsAndJourneys() {
        val fixes = mutableListOf<Fix>()
        // Home 07:00–08:00, every 15 minutes.
        for (i in 0..4) fixes += fixNorth(5.0 * (i % 2), time = i * 15 * min)
        // Walk to work over 30 minutes, a point every 3 minutes.
        val start = 60 * min
        for (i in 1..9) {
            val t = i / 10.0
            fixes += Fix(start + i * 3 * min, home.latitude + (work.latitude - home.latitude) * t, home.longitude + (work.longitude - home.longitude) * t, 8f)
        }
        // Work for an hour.
        for (i in 0..4) fixes += Fix(start + 30 * min + i * 15 * min, work.latitude, work.longitude, 12f)

        val entries = Timeline.build(fixes, zones)
        assertEquals(3, entries.size)
        val first = entries[0] as TimelineEntry.Visit
        assertEquals("Home", first.zone?.name)
        assertFalse(first.ongoing)
        val walk = entries[1] as TimelineEntry.Journey
        assertTrue("walk was ${walk.distanceM} m", walk.distanceM in 2_400.0..2_800.0)
        val last = entries[2] as TimelineEntry.Visit
        assertEquals("Work", last.zone?.name)
        assertTrue(last.ongoing)
    }

    @Test
    fun shortStopsAreNotVisitsAndBriefWandersMerge() {
        // Two minutes somewhere isn't a visit.
        assertTrue(Timeline.build(listOf(fixNorth(0.0, 0), fixNorth(5.0, 2 * min)), zones).isEmpty())
        // Home, a 3-minute wander 150 m away, home again: one visit.
        val fixes = listOf(
            fixNorth(0.0, 0), fixNorth(5.0, 15 * min), fixNorth(150.0, 17 * min), fixNorth(0.0, 20 * min), fixNorth(3.0, 35 * min),
        )
        val entries = Timeline.build(fixes, zones)
        assertEquals(1, entries.count { it is TimelineEntry.Visit })
        assertEquals(35 * min, (entries.first { it is TimelineEntry.Visit } as TimelineEntry.Visit).let { it.end - it.start })
    }

    @Test
    fun unmarkedStopsHaveNoPlace() {
        val far = Fix(0, 51.6, -0.2, 10f)
        val entries = Timeline.build(listOf(far, far.copy(time = 20 * min)), zones)
        assertNull((entries.single() as TimelineEntry.Visit).zone)
    }

    @Test
    fun newestPlaceEditWinsTheSameWayOnBothPhones() {
        val local = PlaceEntity("p", "Home", 51.5, -0.12, 100, updatedAt = 1_000)
        fun msg(time: Long, name: String = "Home", deleted: Boolean = false) =
            WireMessage.Place(1, "p", name, 51.5, -0.12, 100, time, deleted)
        assertTrue(PlaceStore.newer(msg(2_000), local))
        assertFalse(PlaceStore.newer(msg(500), local))
        assertTrue(PlaceStore.newer(msg(1_000, deleted = true), local))
        assertTrue(PlaceStore.newer(msg(1_000, name = "Home 2"), local))
        assertFalse(PlaceStore.newer(msg(1_000, name = "Hom"), local))
    }
}
