package app.homing.items

import app.homing.data.ItemEntity
import app.homing.data.PlaceEntity
import app.homing.places.Circle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemSyncTest {
    private fun item(holder: String) = ItemEntity(
        id = "keys", name = "Keys", emoji = "🔑", holder = holder,
        leftPlaceId = if (holder == ItemEntity.HOLDER_NONE) "home" else null, updatedAt = 1_000,
    )

    @Test
    fun whoHasItFlipsBetweenPhones() {
        // What I send as "with me" arrives on my partner's phone as "with partner", and the other way round.
        assertEquals(ItemEntity.HOLDER_PARTNER, ItemStore.fromWire(ItemStore.toWire(item(ItemEntity.HOLDER_ME))).holder)
        assertEquals(ItemEntity.HOLDER_ME, ItemStore.fromWire(ItemStore.toWire(item(ItemEntity.HOLDER_PARTNER))).holder)
        val left = ItemStore.fromWire(ItemStore.toWire(item(ItemEntity.HOLDER_NONE)))
        assertEquals(ItemEntity.HOLDER_NONE, left.holder)
        assertEquals("home", left.leftPlaceId)
        assertNull(left.leftLatitude)
    }

    @Test
    fun newestEditWins() {
        val local = item(ItemEntity.HOLDER_ME)
        assertTrue(ItemStore.newer(2_000, false, "Keys", local))
        assertFalse(ItemStore.newer(500, false, "Keys", local))
        assertTrue(ItemStore.newer(1_000, true, "Keys", local))
    }

    @Test
    fun leftItemShowsThePlaceWhicheverCircleItIsIn() {
        // Home has a second circle about 300 m east of the first.
        val home = PlaceEntity(
            "home", "Home", 51.5, -0.12, 80, updatedAt = 1,
            extraAreas = Circle.encode(listOf(Circle(51.5, -0.1157, 80))),
        )
        val gone = PlaceEntity("old", "Old", 51.6, -0.2, 80, updatedAt = 1, deleted = true)
        fun leftAt(placeId: String?, lat: Double, lon: Double) = item(ItemEntity.HOLDER_NONE)
            .copy(leftPlaceId = placeId, leftLatitude = lat, leftLongitude = lon)
        val places = listOf(home, gone)
        assertEquals("home", ItemStore.placeOf(leftAt("home", 51.5, -0.1157), places)?.id)
        // Saved against a place that no longer exists (or none): found by position in the second circle.
        assertEquals("home", ItemStore.placeOf(leftAt("old", 51.5, -0.1157), places)?.id)
        assertEquals("home", ItemStore.placeOf(leftAt(null, 51.5, -0.1157), places)?.id)
        // Outside every circle.
        assertNull(ItemStore.placeOf(leftAt(null, 51.5, -0.105), places))
        // Being carried means it isn't at a place.
        assertNull(ItemStore.placeOf(item(ItemEntity.HOLDER_ME), places))
    }
}
