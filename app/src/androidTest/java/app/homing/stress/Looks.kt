package app.homing.stress

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Point
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.homing.data.HomingDatabase
import app.homing.data.HomingRepository
import app.homing.places.Circle
import app.homing.places.PlaceStore
import app.homing.ui.glass.Look
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Pictures of the main screens, solid and glass, and whether glass is live over the map and comes to rest. */
@RunWith(AndroidJUnit4::class)
class Looks {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun say(text: String) { Log.i("STRESS", text) }

    private fun picture(): Bitmap = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)

    private fun save(name: String) {
        val b = picture()
        val small = Bitmap.createScaledBitmap(b, 540, 540 * b.height / b.width, true)
        File(context.filesDir, "looks").apply { mkdirs() }.resolve("$name.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 84, it) }
    }

    /** Taps [text], and waits for [then] to be there (emulators can be slow). */
    private fun tap(text: String, then: String? = null) {
        val by = if (text == "Menu") By.desc(text) else By.text(text)
        val found = device.wait(Until.findObject(by), 15_000)
        if (found == null) say("couldn't find $text") else found.click()
        if (then != null) device.wait(Until.hasObject(if (then == "Menu") By.desc(then) else By.text(then)), 15_000)
        Thread.sleep(2_000)
    }

    /** Opens [item] from the menu. The button slides in after a sheet closes, so a tap can just miss it. */
    private fun open(item: String, then: String) {
        repeat(3) {
            device.wait(Until.findObject(By.desc("Menu")), 15_000)?.click()
            device.wait(Until.findObject(By.text(item)), 8_000)?.let {
                Thread.sleep(1_000)
                device.findObject(By.text(item))?.click()
                device.wait(Until.hasObject(By.text(then)), 15_000)
                Thread.sleep(2_000)
                return
            }
        }
        say("couldn't open $item")
    }

    private fun frames() = Regex("Total frames rendered: (\\d+)").find(device.executeShellCommand("dumpsys gfxinfo app.homing"))?.groupValues?.get(1)?.toInt() ?: -1

    /** How different two pictures are in the box, from 0 to 255. */
    private fun change(a: Bitmap, b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var sum = 0L
        var n = 0
        for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            for (s in intArrayOf(0, 8, 16)) sum += abs((p shr s and 255) - (q shr s and 255))
            n += 3
        }
        return sum / n.toDouble()
    }

    @Test fun glass() = look("glass", true)
    @Test fun solid() = look("solid", false)

    private fun look(name: String, glass: Boolean) {
        val repo = HomingRepository(HomingDatabase.get(context).dao())
        runBlocking {
            repo.setScreenshotsAllowed(true)
            PlaceStore.save(context, null, "Home", listOf(Circle(43.7731, 11.2560, 90)), true, true)
            PlaceStore.save(context, null, "The gym", listOf(Circle(43.7762, 11.2590, 70)), false, false)
        }
        instrumentation.runOnMainSync { Look.setGlass(context, glass) }
        say("$name on=${Look.glass}")
        context.startActivity(Intent().setClassName(context, "app.homing.ui.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        device.wait(Until.hasObject(By.text("Enter your PIN")), 15_000)
        Thread.sleep(1_500)
        save("$name-1-lock")
        "4826".forEach { d -> device.findObject(By.text(d.toString()))?.click(); Thread.sleep(400) }
        device.findObject(By.text("Enter"))?.click()
        device.wait(Until.hasObject(By.desc("Menu")), 40_000)
        Thread.sleep(8_000)
        save("$name-2-map")

        // Moving the map has to move what's in the glass, too.
        val bar = device.findObject(By.desc("Menu"))?.visibleBounds
        val before = picture()
        val c = Point(device.displayWidth / 2, device.displayHeight / 2)
        device.swipe(c.x, c.y, c.x - 260, c.y - 330, 8)
        Thread.sleep(2_500)
        if (bar != null) {
            val after = picture()
            val inGlass = change(before, after, bar.left + 6, bar.top + 6, bar.right - 6, bar.bottom - 6)
            say("$name moved map=%.1f button=%.1f".format(change(before, after, c.x - 200, c.y - 200, c.x + 200, c.y + 200), inGlass))
        }
        save("$name-3-moved")
        tap("Menu", "Places"); save("$name-4-menu")
        device.pressBack(); Thread.sleep(1_500); open("Places", "Done"); save("$name-5-places")
        tap("Done", "Menu")
        open("Me", "Done"); save("$name-6-person")
        tap("Done", "Menu")
        open("Timeline", "Done"); save("$name-7-timeline")
        tap("Done", "Menu")
        open("Settings", "Duress PIN"); save("$name-8-settings")
        device.swipe(c.x, c.y + 500, c.x, c.y - 500, 20); Thread.sleep(1_500); save("$name-9-settings")
        // Back at the top, where nothing moves by itself. The light behind the glass drifts for a while after a touch.
        device.swipe(c.x, c.y - 500, c.x, c.y + 700, 20)
        Thread.sleep(36_000)
        val a = frames()
        Thread.sleep(5_000)
        say("$name at rest: ${frames() - a} frames in 5 s")
    }
}
