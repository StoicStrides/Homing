package app.homing.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StatusChannelTest {
    @Test
    fun hidingTheEverydayNotificationNeverHidesAnSosOrWalk() {
        val everyday = LocationService.channelFor(sosVisible = false, walking = false)
        assertNotEquals(everyday, LocationService.channelFor(sosVisible = true, walking = false))
        assertNotEquals(everyday, LocationService.channelFor(sosVisible = false, walking = true))
        assertEquals(LocationService.CHANNEL_ACTIVE, LocationService.channelFor(sosVisible = true, walking = true))
    }
}
