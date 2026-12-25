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
            add(Issue("Battery optimisation is on", "Tap Allow", Fix.BATTERY))
        }
        if (context.getSystemService(ActivityManager::class.java).isBackgroundRestricted) {
            add(Issue("Background use is restricted", "App info → Battery → Unrestricted", Fix.APP_INFO))
        }
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            add(Issue("Precise location is off", "App info → Location → Use precise location", Fix.APP_INFO))
        }
        if (!granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            add(Issue("Location isn't allowed all the time", "App info → Location → Allow all the time", Fix.APP_INFO))
        }
        if (!context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            add(Issue("Notifications are off", "Needed for SOS alerts", Fix.APP_INFO))
        } else if (!PartnerAlerts.canAlert(context)) {
            add(Issue("Partner SOS alerts are off", "App info → Notifications → Partner SOS", Fix.APP_INFO))
        }
        if (app.homing.data.SpareSpace.low(context)) {
            add(Issue("Storage is almost full", "Free up some space", Fix.NONE))
        }
    }

    const val SAMSUNG_TIP = "Samsung: Battery → Background usage limits → add Homing to Never sleeping apps"

    /** One line per problem, for the diagnostics text. */
    fun summary(context: Context): String {
        val found = issues(context)
        val lines = if (found.isEmpty()) listOf("No problems found") else found.map { it.title }
        return "Phone settings (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}): " + lines.joinToString("; ")
    }
}
