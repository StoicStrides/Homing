package app.homing.stress

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.homing.ui.glass.Look
import app.homing.ui.glass.Sun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.hypot
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class LookTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun solidUntilChosenAndThenRemembered() {
        Look.init(context)
        assertFalse(Look.glass)
        Look.setGlass(context, true)
        Look.init(context)
        assertTrue(Look.glass)
        Look.setGlass(context, false)
        Look.init(context)
        assertFalse(Look.glass)
    }

    /** Homing has to open again, whatever happens to the glass. */
    @Test fun aCrashInTheGlassTurnsItOff() {
        Look.setGlass(context, true)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
            app.homing.CrashLog.install(context)
            fun crash(where: String) = Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(
                Thread.currentThread(), RuntimeException(IllegalStateException().apply { stackTrace = arrayOf(StackTraceElement(where, "draw", "X.kt", 1)) }),
            )
            crash("app.homing.places.Trace")
            Look.init(context)
            assertTrue(Look.glass)
            crash("app.homing.ui.glass.GlassNode")
            Look.init(context)
            assertFalse(Look.glass)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
            app.homing.CrashLog.clear(context)
        }
    }

    @Test fun theLightFollowsTheTiltAndRestsWithThePhone() {
        val sun = Sun()
        repeat(200) { sun.tilt(0f, 6.5f) }
        val still = sun.direction
        assertEquals(1f, hypot(still.x, still.y), 0.01f)
        // A steady hand is never quite still. That isn't a reason to draw anything again.
        repeat(500) { sun.tilt(0.12f * sin(it / 3f), 6.5f + 0.12f * sin(it / 5f)) }
        assertEquals(still, sun.direction)
        repeat(200) { sun.tilt(5f, 5f) }
        assertTrue(sun.direction.x > still.x + 0.3f)
        assertEquals(1f, hypot(sun.direction.x, sun.direction.y), 0.01f)
        // Upside down or flat on a table: still a direction, and never NaN.
        for ((x, y) in listOf(0f to 0f, 0f to -9.8f, 9.8f to 0f, -9.8f to 0f)) {
            repeat(200) { sun.tilt(x, y) }
            assertEquals(1f, hypot(sun.direction.x, sun.direction.y), 0.01f)
        }
    }
}
