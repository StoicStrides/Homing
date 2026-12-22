package app.homing.safety

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Phone settings that stop Homing working in the background. Samsung and some other makers add their
 * own sleep lists on top of Android's, which Homing can't see, so those get a tip instead.
 */
object Reliability {
    enum class Fix { BATTERY, APP_INFO, NONE }

    data class Issue(val title: String, val detail: String, val fix: Fix)

    val isSamsung get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun issues(context: Context): List<Issue> = buildList {
        val power = context.getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) {
            add(Issue("Battery optimisation is on", "Android may pause Homing when the screen is off. Allow Homing to run unrestricted.", Fix.BATTERY))
        }
        if (context.getSystemService(ActivityManager::class.java).isBackgroundRestricted) {
            add(Issue("Background use is restricted", "Open App info → Battery and choose Unrestricted.", Fix.APP_INFO))
        }
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            add(Issue("Precise location is off", "Positions can be out by a kilometre or more. Turn on Use precise location in App info → Permissions → Location.", Fix.APP_INFO))
        }
        if (!granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            add(Issue("Location isn't allowed all the time", "In App info → Permissions → Location, choose Allow all the time.", Fix.APP_INFO))
        }
        if (!context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            add(Issue("Notifications are off", "You won't hear SOS or other alerts. Turn notifications on in App info.", Fix.APP_INFO))
        }
    }

    const val SAMSUNG_TIP = "On Samsung phones, also open Settings → Battery → Background usage limits: make sure Homing " +
        "isn't under Sleeping apps or Deep sleeping apps, and add it to Never sleeping apps. Samsung can stop apps " +
        "even when everything above looks fine."

    /** One line per problem, for the diagnostics text. */
    fun summary(context: Context): String {
        val found = issues(context)
        val lines = if (found.isEmpty()) listOf("No problems found") else found.map { it.title }
        return "Phone settings (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}): " + lines.joinToString("; ")
    }
}
