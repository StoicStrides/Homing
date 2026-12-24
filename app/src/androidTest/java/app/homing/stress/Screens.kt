package app.homing.stress

import android.content.Intent
import android.graphics.Point
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Test
import java.io.File

/** Drives the real screens. Facts go to the log as "STRESS"; pictures to the app's cache for the script to collect. */
class Screens {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private fun say(text: String) { Log.i("STRESS", text) }
    private fun shot(name: String) {
        // Homing blocks screenshots until it's told otherwise, so read the texts on screen as well.
        val dir = File(context.cacheDir, "shots").also { it.mkdirs() }
        device.takeScreenshot(File(dir, "$name.png"))
        device.dumpWindowHierarchy(File(dir, "$name.xml"))
    }

    private fun open() {
        context.startActivity(Intent().setClassName(context, "app.homing.ui.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        device.wait(Until.hasObject(By.pkg("app.homing").depth(0)), 10_000)
    }

    private fun unlock(pin: String = "4826") {
        device.wait(Until.hasObject(By.text("Enter your PIN")), 15_000)
        pin.forEach { d -> device.findObject(By.text(d.toString()))?.click() }
        device.findObject(By.text("Enter"))?.click()
        device.wait(Until.gone(By.text("Enter your PIN")), 10_000)
        Thread.sleep(2_500)
    }

    /** Someone who has to pick up a call half way through marking a place. */
    @Test fun draftSurvivesSwitchingApps() {
        open(); unlock()
        val c = Point(device.displayWidth / 2, device.displayHeight / 3)
        device.swipe(c.x, c.y, c.x, c.y, 200) // a long press
        val editing = device.wait(Until.hasObject(By.textContains("circle")), 6_000)
        shot("draft-before")
        device.pressHome()
        Thread.sleep(4_000)
        open(); unlock()
        shot("draft-after")
        say("draft opened=$editing keptAfterSwitching=${device.hasObject(By.textContains("circle"))}")
    }

    @Test fun mapOpens() {
        open(); unlock()
        Thread.sleep(6_000)
        shot("map")
        say("map open=${device.hasObject(By.pkg("app.homing"))}")
    }

    @Test fun rotateOnTheMap() {
        open(); unlock()
        repeat(4) { device.setOrientationLeft(); Thread.sleep(700); device.setOrientationNatural(); Thread.sleep(700) }
        device.setOrientationLeft(); Thread.sleep(1500); shot("landscape"); device.setOrientationNatural()
        say("rotate open=${device.hasObject(By.pkg("app.homing"))} locked=${device.hasObject(By.text("Enter your PIN"))}")
        device.unfreezeRotation()
    }

    @Test fun lockScreen() {
        open(); device.wait(Until.hasObject(By.text("Enter your PIN")), 15_000); Thread.sleep(1000); shot("lock")
        say("lock enterVisible=${device.hasObject(By.text("Enter"))} zeroVisible=${device.hasObject(By.text("0"))}")
    }

    /** With a screen reader only things marked as buttons can be pressed. The script opens the SOS screen first. */
    @Test fun sosButtonForScreenReaders() {
        val b = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)
        shot("sos")
        say("sosButton found=${b != null} clickable=${b?.isClickable} longClickable=${b?.isLongClickable}")
    }

    /** Lifts off early, then holds properly twice in a row. */
    @Test fun sosHold() {
        val b = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)!!
        val p = b.visibleCenter
        device.swipe(p.x, p.y, p.x, p.y, 60)
        Thread.sleep(1500)
        say("sosHold startedAfterShortPress=${device.hasObject(By.text("SOS active"))}")
        device.swipe(p.x, p.y, p.x, p.y, 520)
        device.wait(Until.hasObject(By.text("SOS active")), 6_000)
        shot("sos-active")
        say("sosHold startedAfterHold=${device.hasObject(By.text("SOS active"))}")
    }
}
