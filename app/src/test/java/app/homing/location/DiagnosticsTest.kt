package app.homing.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    private val hour = 3_600_000L
    private val now = 48 * hour

    @Test
    fun summarisesUpdatesGapsAndEvents() {
        val points = listOf(
            Triple(now - 30 * hour, 10f, "gps"), // outside the 24 h period
            Triple(now - 20 * hour, 8f, "gps"),
            Triple(now - 19 * hour, 12f, "gps"),
            Triple(now - 15 * hour, 300f, "passive"), // 4 h gap before this
            Triple(now - 14 * hour, 20f, "gps"),
        )
        val events = listOf(
            now - 20 * hour to DiagnosticsSummary.EVENT_SERVICE_START,
            now - 15 * hour to DiagnosticsSummary.EVENT_WATCHDOG_RESTART,
            now - 14 * hour to DiagnosticsSummary.EVENT_REJECTED_JUMP,
            now - 40 * hour to DiagnosticsSummary.EVENT_SERVICE_START,
        )
        val s = DiagnosticsSummary.from(now, 24, points, events)
        assertEquals(4, s.fixes)
        assertEquals(mapOf("gps" to 3, "passive" to 1), s.bySource)
        assertEquals(20, s.medianAccuracyM)
        assertEquals(240, s.longestGapMinutes)
        assertEquals(3, s.gapsOver30Min) // the 4 h gap and both 1 h gaps
        assertEquals(1, s.serviceStarts)
        assertEquals(1, s.restartsByWatchdog)
        assertEquals(1, s.rejectedJumps)
    }

    @Test
    fun pausedTimeIsNotAGap() {
        val points = listOf(Triple(now - 10 * hour, 10f, "gps"), Triple(now - 2 * hour, 10f, "gps"))
        val paused = listOf(now - 9 * hour to now - 2 * hour)
        val s = DiagnosticsSummary.from(now, 24, points, emptyList(), paused)
        assertEquals(60, s.longestGapMinutes)
        assertEquals(1, s.gapsOver30Min)
    }

    @Test
    fun textHasNoCoordinates() {
        val s = DiagnosticsSummary.from(now, 24, listOf(Triple(now - hour, 9f, "gps")), emptyList())
        val text = s.asText()
        assertTrue(text.contains("Location updates: 1"))
        assertFalse(Regex("""\d+\.\d{3,}""").containsMatchIn(text))
    }

    @Test
    fun handlesNoData() {
        val s = DiagnosticsSummary.from(now, 24, emptyList(), emptyList())
        assertEquals(0, s.fixes)
        assertEquals(null, s.medianAccuracyM)
        assertEquals(0, s.longestGapMinutes)
    }
}
