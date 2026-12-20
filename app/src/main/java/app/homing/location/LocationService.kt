package app.homing.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.homing.R
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.SharingStateEntity
import app.homing.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the location service is doing, for the app's screens. */
data class SharingStatus(
    val running: Boolean = false,
    val paused: Boolean = false,
    val mode: MotionMode = MotionMode.MOVING,
)

/**
 * Records this phone's location in the background, using the phone's own GPS only
 * (never Google's location service, which can send nearby Wi-Fi and cell data to Google).
 * Fixes are stored in the encrypted database. Nothing is sent anywhere in this version.
 */
class LocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val policy = LocationPolicy()
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private var listening = false
    private var lastCleanup = 0L

    private val gpsListener = LocationListener { location -> onLocation(location) }

    private val motionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (policy.onMotionDetected()) restartUpdates()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        sensorManager = getSystemService(SensorManager::class.java)
        createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasLocationPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val paused = when (intent?.action) {
            ACTION_PAUSE -> true
            ACTION_RESUME -> false
            else -> _status.value.paused
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(paused), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        intent?.action?.let { action ->
            if (action == ACTION_PAUSE || action == ACTION_RESUME) scope.launch { savePaused(paused) }
        }
        if (intent?.action == null) {
            // Started fresh (app, boot or restart): read the saved pause state.
            scope.launch {
                val saved = HomingDatabase.get(this@LocationService).dao().sharingState()?.paused == true
                ContextCompat.getMainExecutor(this@LocationService).execute { applyPaused(saved) }
            }
        } else {
            applyPaused(paused)
        }
        return START_STICKY
    }

    private fun applyPaused(paused: Boolean) {
        _status.value = _status.value.copy(running = true, paused = paused, mode = policy.mode)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(paused))
        if (paused) stopUpdates() else restartUpdates()
    }

    @SuppressLint("MissingPermission")
    private fun restartUpdates() {
        stopUpdates()
        if (!hasLocationPermission(this) || !locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) return
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER, policy.intervalMs(), 0f, gpsListener, Looper.getMainLooper(),
        )
        listening = true
        if (policy.mode != MotionMode.MOVING) {
            sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensorManager.requestTriggerSensor(motionListener, it) }
        }
        _status.value = _status.value.copy(mode = policy.mode)
    }

    private fun stopUpdates() {
        if (listening) locationManager.removeUpdates(gpsListener)
        listening = false
        sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensorManager.cancelTriggerSensor(motionListener, it) }
    }

    private fun onLocation(location: Location) {
        val battery = batteryPercent()
        val fix = Fix(
            time = location.time,
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else 50f,
            speedMps = if (location.hasSpeed()) location.speed else null,
        )
        val modeChanged = policy.onFix(fix, battery)
        scope.launch {
            val dao = HomingDatabase.get(this@LocationService).dao()
            dao.addPoint(
                LocationPointEntity(
                    owner = LocationPointEntity.OWNER_ME, time = fix.time, latitude = fix.latitude, longitude = fix.longitude,
                    accuracyM = fix.accuracyM, speedMps = fix.speedMps, batteryPercent = battery,
                ),
            )
            val now = System.currentTimeMillis()
            if (now - lastCleanup > 60 * 60_000L) {
                lastCleanup = now
                val days = dao.sharingState()?.historyDays ?: 30
                dao.deletePointsBefore(now - days * 24L * 60 * 60_000L)
            }
        }
        if (modeChanged) restartUpdates()
    }

    private suspend fun savePaused(paused: Boolean) {
        val dao = HomingDatabase.get(this).dao()
        val current = dao.sharingState() ?: SharingStateEntity(enabled = true)
        dao.saveSharingState(SharingStateEntity(enabled = true, paused = paused, historyDays = current.historyDays))
    }

    private fun batteryPercent(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun notification(paused: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggle = PendingIntent.getService(
            this, 1,
            Intent(this, LocationService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_homing)
            .setContentTitle(if (paused) "Location sharing paused" else "Sharing your location")
            .setContentText(if (paused) "Tap Resume to start again." else "Only with your partner, end-to-end encrypted.")
            .setColor(0xFFF0388F.toInt())
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, if (paused) "Resume" else "Pause", toggle)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        stopUpdates()
        _status.value = SharingStatus()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "sharing"
        private const val NOTIFICATION_ID = 1
        const val ACTION_PAUSE = "app.homing.PAUSE"
        const val ACTION_RESUME = "app.homing.RESUME"

        private val _status = MutableStateFlow(SharingStatus())
        val status: StateFlow<SharingStatus> = _status.asStateFlow()

        fun hasLocationPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun hasBackgroundPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context, action: String? = null) {
            val intent = Intent(context, LocationService::class.java).apply { this.action = action }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationService::class.java))
        }

        private fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, "Location sharing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while Homing is sharing your location."
                setShowBadge(false)
            }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
