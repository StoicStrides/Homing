package app.homing.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.homing.data.HomingDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Restarts location sharing after the phone restarts or Homing is updated, if it was switched on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!LocationService.hasBackgroundPermission(context)) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val enabled = HomingDatabase.get(context).dao().sharingState()?.enabled == true
                if (enabled) {
                    Watchdog.schedule(context)
                    LocationService.start(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
