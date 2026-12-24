package app.homing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Permissions the code needs that fail silently, rather than crashing, when they're missing. */
class ManifestTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val code = File("src/main/java/app/homing").walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }

    private fun declares(permission: String) = manifest.contains("android:name=\"android.permission.$permission\"")

    @Test
    fun vibratingNeedsThePermission() {
        if (code.contains(".vibrate(")) assertTrue("Vibrator is used but VIBRATE isn't declared", declares("VIBRATE"))
    }

    @Test
    fun textsNeedTheirPermissions() {
        if (code.contains("sendDataMessage") || code.contains("sendTextMessage")) assertTrue(declares("SEND_SMS"))
        if (code.contains("SMS_RECEIVED")) assertTrue(declares("RECEIVE_SMS"))
    }

    @Test
    fun everyAppThatCanBeUpdatedIsVisible() {
        assertTrue(declares("REQUEST_INSTALL_PACKAGES"))
        // Without a <queries> entry Android pretends the app isn't installed.
        app.homing.updates.Updates.APPS.keys.filter { it != "app.homing" }.forEach {
            assertTrue("$it isn't under <queries>", manifest.contains("<package android:name=\"$it\" />"))
        }
    }
}
