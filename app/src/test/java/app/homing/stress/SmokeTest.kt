package app.homing.stress

import app.homing.safety.PartnerAlerts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmokeTest {
    @Test
    fun anSosFromThePartnerShowsAnAlert() = runBlocking {
        val w = World()
        PartnerAlerts.onEvent(w.context, PartnerAlerts.KIND_SOS_START, 5_000)
        assertTrue(w.dao.safetyState()!!.partnerSosActive)
        assertTrue(w.notifications().toString(), w.notifications().any { "SOS" in it })
    }
}
