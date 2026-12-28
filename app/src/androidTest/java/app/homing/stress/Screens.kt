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

    private fun openSos() = context.startActivity(Intent().setClassName(context, "app.homing.ui.SosActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun texts() = device.findObjects(By.pkg("app.homing")).mapNotNull { runCatching { it.text ?: it.contentDescription }.getOrNull() }.distinct().joinToString("/").take(300)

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
        say("draft before: ${texts()}")
        device.pressHome()
        Thread.sleep(4_000)
        open(); unlock()
        shot("draft-after")
        say("draft after: ${texts()}")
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

    /** Back closes the keyboard, but leaves the app if the keyboard isn't up (yet). */
    private fun hideKeyboard() {
        if ("mInputShown=true" in device.executeShellCommand("dumpsys input_method")) device.pressBack()
    }

    private var filled = ""

    private fun fillProfile() {
        open(); device.wait(Until.hasObject(By.text("Get started")), 15_000)
        device.findObject(By.text("Get started"))?.click()
        device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 10_000); Thread.sleep(1000)
        val fields = device.findObjects(By.clazz("android.widget.EditText"))
        fields.getOrNull(0)?.let { it.click(); it.text = "Toby" }
        device.findObjects(By.clazz("android.widget.EditText")).getOrNull(1)?.let { it.click(); it.text = "07700900001" }
        Thread.sleep(1000)
        filled = device.findObjects(By.clazz("android.widget.EditText")).joinToString { it.text.orEmpty() }
    }

    @Test fun setupAtLargeText() {
        fillProfile()
        val b = device.findObject(By.text("Continue"))
        val h = device.displayHeight
        say("setup fields=${device.findObjects(By.clazz("android.widget.EditText")).size} continueShown=${b != null} at=${b?.visibleBounds} screenHeight=$h")
        device.pressBack(); Thread.sleep(800)
        device.findObject(By.text("Continue"))?.click(); Thread.sleep(1500)
        say("setup withoutKeyboard reachedPin=${device.hasObject(By.text("Choose your PIN"))} nextShown=${device.findObject(By.text("Next"))?.visibleBounds} zero=${device.findObject(By.text("0"))?.visibleBounds}")
    }

    @Test fun setupInterrupted() {
        fillProfile(); hideKeyboard(); Thread.sleep(500)
        device.wait(Until.findObject(By.text("Continue")), 5_000)?.click()
        val before = device.wait(Until.hasObject(By.text("Choose your PIN")), 10_000) == true
        val instead = if (before) "" else " instead: ${texts()} | keyboard ${device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")} | filled $filled"
        device.setOrientationLeft(); Thread.sleep(1200); device.setOrientationNatural(); Thread.sleep(1200)
        val rotated = device.hasObject(By.text("Choose your PIN"))
        device.pressHome(); Thread.sleep(2500); open(); Thread.sleep(1500)
        say("setup atPin=$before afterRotating=$rotated afterSwitchingApps=${device.hasObject(By.text("Choose your PIN"))}$instead")
        device.unfreezeRotation()
    }

    /** With a screen reader only things marked as buttons can be pressed. */
    @Test fun sosButtonForScreenReaders() {
        openSos()
        val b = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)
        shot("sos")
        say("sos screen: ${texts()}")
        say("sosButton found=${b != null} clickable=${b?.isClickable}")
    }

    /** Lifts off early, then holds properly twice in a row. */
    @Test fun sosHold() {
        openSos()
        val b = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)!!
        val p = b.visibleCenter
        device.swipe(p.x, p.y, p.x, p.y, 60)
        Thread.sleep(1500)
        say("sosHold startedAfterShortPress=${device.hasObject(By.text("SOS active"))}")
        device.swipe(p.x, p.y, p.x, p.y, 520)
        device.wait(Until.hasObject(By.text("SOS active")), 6_000)
        shot("sos-active")
        say("sos screen: ${texts()}")
        say("sosHold startedAfterHold=${device.hasObject(By.text("SOS active"))}")
    }

    /** One light tap, as a pocket or a passing thumb would do. */
    @Test fun sosTap() {
        openSos()
        val b = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)!!
        val p = b.visibleCenter
        val began = System.currentTimeMillis()
        device.click(p.x, p.y)
        val took = System.currentTimeMillis() - began
        Thread.sleep(3_000)
        say("sosTap of $took ms started an SOS: ${device.hasObject(By.text("SOS active"))}")
    }

    /** Held for exactly this long. */
    private fun hold(ms: Long): Boolean {
        val p = device.wait(Until.findObject(By.descContains("Hold for two seconds")), 10_000)!!.visibleCenter
        val down = android.os.SystemClock.uptimeMillis()
        fun send(action: Int) = instrumentation.uiAutomation.injectInputEvent(
            android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, p.x.toFloat(), p.y.toFloat(), 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }, true)
        send(android.view.MotionEvent.ACTION_DOWN); Thread.sleep(ms); send(android.view.MotionEvent.ACTION_UP)
        Thread.sleep(2_000)
        return device.hasObject(By.text("SOS active"))
    }

    @Test fun sosHoldTimes() {
        openSos()
        val half = hold(1_000)
        val nearly = if (half) null else hold(1_700)
        val full = if (half || nearly == true) null else hold(2_600)
        say("sosHoldTimes 1.0 s: $half, 1.7 s: $nearly, 2.6 s: $full")
    }

    /** What a screen reader's double-tap does: presses without touching. */
    private fun press(find: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean): Boolean {
        fun search(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (node == null) return null
            if (find(node)) return node
            for (i in 0 until node.childCount) search(node.getChild(i))?.let { return it }
            return null
        }
        var node = instrumentation.uiAutomation.windows.firstNotNullOfOrNull { search(it.root) } ?: search(instrumentation.uiAutomation.rootInActiveWindow) ?: return false
        while (!node.isClickable) node = node.parent ?: return false
        return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }

    @Test fun sosByScreenReader() {
        openSos()
        device.wait(Until.hasObject(By.descContains("Hold for two seconds")), 10_000)
        val pressed = press { it.contentDescription?.contains("Hold for two seconds") == true }
        val asked = device.wait(Until.hasObject(By.text("Send an SOS?")), 5_000) == true
        val early = device.hasObject(By.text("SOS active"))
        val sent = press { it.text?.toString() == "Send SOS" }
        val active = device.wait(Until.hasObject(By.text("SOS active")), 8_000) == true
        say("screenReader pressed=$pressed asked=$asked sentBeforeConfirming=$early confirmed=$sent active=$active")
    }

    @Test fun whatShows() {
        open()
        Thread.sleep(8_000)
        say("shows: ${texts()}")
    }

    /** Homing can't read its data: start again, and get to setup. */
    @Test fun startAgain() {
        open()
        val offered = device.wait(Until.hasObject(By.text("Homing can't read its data")), 20_000) == true
        device.findObject(By.text("Start again"))?.click()
        device.wait(Until.hasObject(By.text("Start again?")), 5_000)
        device.findObjects(By.text("Start again")).lastOrNull()?.click()
        val setup = device.wait(Until.hasObject(By.text("Get started")), 20_000) == true
        say("startAgain offered=$offered reachedSetup=$setup")
    }
}
