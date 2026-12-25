package app.homing.stress

import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import app.homing.updates.ShareUpdateActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Sharing an app file to Homing, then changing your mind. */
@RunWith(RobolectricTestRunner::class)
class ShareStressTest {
    @Test
    fun b9_cancellingASharedAppLeavesNothingBehind() {
        val w = World()
        val uri = Uri.parse("content://files/filex.apk")
        shadowOf(w.context.contentResolver).registerInputStream(uri, ByteArray(5_000_000).inputStream())
        val temp = File(w.context.filesDir, "updates-given/incoming.tmp")
        @Suppress("DEPRECATION")
        shadowOf(w.context.packageManager).setPackageArchiveInfo(temp.path, PackageInfo().apply { packageName = "app.filex"; versionName = "9"; versionCode = 9 })
        val activity = Robolectric.buildActivity(ShareUpdateActivity::class.java, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri)).create().start().resume()
        var tries = 0
        while (!temp.exists() && tries++ < 400) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) }
        assertTrue("The file was never read", temp.exists())
        activity.get().finish()
        activity.pause().stop().destroy()
        assertFalse("${temp.length() / 1_000_000} MB left behind", temp.exists())
    }
}
