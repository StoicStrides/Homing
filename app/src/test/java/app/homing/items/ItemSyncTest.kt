package app.homing.items

import app.homing.data.ItemEntity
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
}
