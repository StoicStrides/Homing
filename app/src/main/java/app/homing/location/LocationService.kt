package app.homing.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.PowerManager
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.homing.R
import app.homing.data.DatabaseHealth
import app.homing.data.DiagnosticEventEntity
import app.homing.data.EventEntity
import app.homing.data.SpareSpace
import app.homing.data.HomingDatabase
import app.homing.data.OutboxEntity
import app.homing.transport.DbPeerStore
import app.homing.transport.EraseStore
import app.homing.transport.LinkStatus
import app.homing.transport.OnionKeys
import app.homing.transport.PeerLink
import app.homing.transport.TorLink
import app.homing.transport.WireMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.homing.data.LocationPointEntity
import app.homing.data.SharingStateEntity
import app.homing.ui.MainActivity
import app.homing.ui.SosActivity
import app.homing.data.SafetyStore
import app.homing.safety.LastGasp
import app.homing.safety.LostContact
import app.homing.safety.PartnerAlerts
import app.homing.safety.SosAlarm
import app.homing.safety.SosController
import app.homing.safety.WalkController
import app.homing.places.PlaceStore
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What the location service is doing, for the app's screens. */
data class SharingStatus(
    val running: Boolean = false,
    val paused: Boolean = false,
    val mode: MotionMode = MotionMode.MOVING,
    /** False when location is switched off in the phone's settings. */
    val gpsEnabled: Boolean = true,
    /** Satellites the GPS can see, and how many it's using for a fix. */
    val satellitesInView: Int = 0,
    val satellitesUsed: Int = 0,
    val preciseLocation: Boolean = true,
    /** Nothing can be shared: location is off for the phone, not allowed for Homing, or only allowed while it's open. */
    val locationOff: Boolean = false,
)

/**
 * Records this phone's location in the background, using the phone's own GPS only
 * (never Google's location service, which can send nearby Wi-Fi and cell data to Google).
 * Fixes are stored in the encrypted database and sent only to the partner's phone, end-to-end encrypted.
 */
class LocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + DatabaseHealth.handler { stopSelf() })
    private var policy = LocationPolicy()
    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private var listening = false
    private var lastCleanup = 0L

    /** Positions saved with a time still to come have been looked for since the service started. */
    @Volatile private var futureCleared = false

    private val gpsListener = Listener { location -> onGpsFix(location) }
    private val passiveListener = Listener { location -> onPassiveFix(location) }

    /** Android 10 calls every one of these, and crashes on any that's missing. */
    private class Listener(private val onFix: (Location) -> Unit) : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Only called by Android 10 and older")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
    private var lastStoredTime: Long? = null
    private val trackFilter = TrackFilter()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wakeLock: PowerManager.WakeLock
    private var gpsAvailable = false
    private var refining = false
    private var bestInWindow: Fix? = null

    /** The time of the last ordinary GPS reading used. Asking GPS again gives one straight away, before it's due. */
    private var lastGpsUsed = 0L

    /** When GPS last read anything (time since boot), and whether that's too long ago to keep trying so often. */
    @Volatile private var gpsHeardAt = 0L
    private var noSignal = false

    /** When a position last woke the link to the other phone (time since boot). */
    private var lastKick = -SEND_GAP_MS
    private val refineTimeout = Runnable { endRefining(keepBest = true) }

    /** Location isn't allowed for this run of the service (see [mayUseLocation]). */
    private var blocked = false

    // Connection to the partner's phone (milestone 3).
    private var torLink: TorLink? = null
    private var peerLink: PeerLink? = null
    private var linkJob: Job? = null
    @Volatile private var partnerReady = false

    /** Connections that only take an erase request to a lost phone that's been replaced. */
    private var eraseLinks: List<PeerLink> = emptyList()

    // SOS (milestone 4): GPS every 10 seconds, shared straight away, even while sharing is paused.
    @Volatile private var sosMode = false
    @Volatile private var sosVisible = false
    @Volatile private var walkMode = false

    /** Live sharing (finding each other) runs until this time; 0 when off. */
    @Volatile private var liveUntil = 0L
    private val liveMode get() = liveUntil > System.currentTimeMillis()
    private val liveEnd = Runnable { setLive(0) }

    /** Until when the partner's map is open, and this phone's own ([app.homing.safety.Watch]). */
    @Volatile private var watchedUntil = 0L
    @Volatile private var viewingUntil = 0L
    private val watchMode get() = maxOf(watchedUntil, viewingUntil) > System.currentTimeMillis()
    private var watchWas = false
    private val watchEnd = Runnable { onWatchChanged() }

    /** Moving while someone's looking: positions every few seconds so the markers glide. */
    private val fastMoving get() = watchMode && policy.mode == MotionMode.MOVING

    /** "Update now" was pressed: the next stored fix goes straight out, and the result is reported. */
    @Volatile private var manualUpdate = false
    private var lastHeardSaved = 0L
    private var lastWidgetTick = 0L

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> {
                    val pending = goAsync()
                    scope.launch {
                        try {
                            withTimeoutOrNull(4_000) { LastGasp.send(context) }
                        } finally {
                            pending.finish()
                        }
                    }
                }
                LocationManager.MODE_CHANGED_ACTION -> if (_status.value.running) onLocationSwitched()
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    val percent = level * 100 / scale
                    if (percent !in 1..LastGasp.BATTERY_PERCENT) return
                    val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    scope.launch {
                        val now = System.currentTimeMillis()
                        if (LastGasp.shouldSendForBattery(percent, charging, SafetyStore.get(context).lastGaspAt, now)) LastGasp.send(context)
                    }
                }
            }
        }
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
            _status.value = _status.value.copy(satellitesInView = status.satelliteCount, satellitesUsed = used)
        }

        override fun onStopped() {
            _status.value = _status.value.copy(satellitesInView = 0, satellitesUsed = 0)
        }
    }

    /** When the motion sensor was last armed with the phone still; cleared when it feels movement. */
    @Volatile private var stillSince: Long? = null
    private var driftGuard = DriftGuard()

    /** Spots learned from your corrections where rough readings are wrong (refreshed every 30 seconds). */
    @Volatile private var falseSpots: List<app.homing.places.FalseSpot> = emptyList()

    private val motionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            stillSince = null
            if (policy.onMotionDetected()) restartUpdates()
            else {
                handler.removeCallbacks(rearm)
                handler.postDelayed(rearm, REARM_MS)
            }
        }
    }

    private val rearm = Runnable { if (listening) feelForMotion() }

    /**
     * Has the motion sensor say when the phone next moves. On the move, too: estimates that leap about look
     * like moving, and only the sensor can tell that the phone is lying still.
     */
    private fun feelForMotion() {
        sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let {
            if (sensorManager.requestTriggerSensor(motionListener, it) && stillSince == null) stillSince = System.currentTimeMillis()
        }
    }

    /** Since when the phone surely hasn't moved. Walking sets the sensor off well within [SURELY_STILL_MS]. */
    private fun surelyStillSince(): Long? =
        stillSince?.takeIf { policy.mode != MotionMode.MOVING || System.currentTimeMillis() - it >= SURELY_STILL_MS }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LocationManager::class.java)
        sensorManager = getSystemService(SensorManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Homing:gpsWindow")
        wakeLock.setReferenceCounted(false)
        createChannel(this)
        instance = this
        scope.launch {
            val dao = HomingDatabase.get(this@LocationService).dao()
            combine(
                dao.partnerFlow().map { p -> p?.let { listOf(it.onionAddress, it.x25519Public.toList(), it.displayName, it.status) } },
                dao.erasesWaitingFlow().map { waiting -> waiting.map { it.partner } },
            ) { partner, erases -> partner to erases }
                .distinctUntilChanged()
                .collect { restartLink() }
        }
        scope.launch { SpareSpace.keep(this@LocationService) }
        scope.launch { WalkController.clearLeftover(this@LocationService) }
        scope.launch { SosAlarm.resume(this@LocationService, SafetyStore.get(this@LocationService).partnerSosActive) }
        scope.launch {
            SafetyStore.flow(this@LocationService)
                .map { Triple(it.sosActive, it.sosActive && !it.sosSilent, it.walkActive) }
                .distinctUntilChanged()
                .collect { (active, visible, walking) ->
                    sosMode = active
                    sosVisible = visible
                    walkMode = walking
                    updateUrgency()
                    ContextCompat.getMainExecutor(this@LocationService).execute { if (_status.value.running) applyPaused(_status.value.paused) }
                }
        }
        // Every 30 seconds: SOS text updates when the internet link isn't getting through, and lost-contact checks.
        scope.launch {
            while (true) {
                delay(30_000)
                runCatching { safetyTick() }
            }
        }
        ContextCompat.registerReceiver(
            this, powerReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SHUTDOWN)
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(LocationManager.MODE_CHANGED_ACTION)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private suspend fun safetyTick() {
        val now = System.currentTimeMillis()
        runCatching {
            val zones = HomingDatabase.get(this).dao().places().map(PlaceStore::zoneOf)
            falseSpots = app.homing.places.CorrectionStore.falseSpots(this, LocationPointEntity.OWNER_ME, zones)
        }
        if (SystemClock.elapsedRealtime() - gpsHeardAt > NO_SIGNAL_MS) handler.post {
            val ordinary = !(sosMode || walkMode || liveMode || watchMode)
            if (ordinary && policy.mode == MotionMode.MOVING && !noSignal && listening && gpsAvailable && !refining) {
                noSignal = true
                requestGps(currentInterval())
            }
        }
        val safety = SafetyStore.get(this)
        SosController.requeue(this)
        // (A last text "in the future" was sent before the clock was put back.)
        if (safety.sosActive && (now - safety.lastSosTextAt >= SosController.TEXT_INTERVAL_MS || safety.lastSosTextAt > now)) {
            val link = _link.value
            val linkWorking = link.state == LinkStatus.State.CONNECTED &&
                link.lastContact?.let { now - it < SosController.TEXT_INTERVAL_MS } == true
            if (!linkWorking || safety.sosDeliveredAt == 0L) SosController.textUpdate(this)
        }
        LostContact.check(this, thisPhoneOffline = _torState.value != TorLink.State.READY, now = now)
        WalkController.tick(this, now)
        if (partnerReady) app.homing.updates.Updates.engine(this).tick()
        // Keeps "2 min ago" on the widget roughly right.
        if (now - lastWidgetTick >= 5 * 60_000L) {
            lastWidgetTick = now
            app.homing.widget.PartnerWidget.refresh(this, force = true)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Without location it still runs: an SOS has to get out, and the partner's has to get in.
        blocked = !mayUseLocation()
        _status.value = _status.value.copy(locationOff = blocked || !locationManager.isLocationEnabled)
        val paused = when (intent?.action) {
            ACTION_PAUSE -> true
            ACTION_RESUME -> false
            else -> _status.value.paused
        }
        if (!goForeground(paused)) {
            Watchdog.notifyStopped(this)
            stopSelf()
            return START_NOT_STICKY
        }
        Watchdog.schedule(this)
        when (intent?.action) {
            ACTION_UPDATE_NOW -> updateNow()
            ACTION_PAUSE, ACTION_RESUME -> {
                scope.launch {
                    savePaused(paused)
                    logEvent(if (paused) DiagnosticsSummary.EVENT_PAUSED else DiagnosticsSummary.EVENT_RESUMED)
                    queueEvent(if (paused) EVENT_KIND_PAUSED else EVENT_KIND_RESUMED)
                }
                applyPaused(paused)
            }
            else -> {
                // Started fresh (app, boot, watchdog or system restart): read the saved pause state.
                val reason = if (intent?.getStringExtra(EXTRA_REASON) == REASON_WATCHDOG) {
                    DiagnosticsSummary.EVENT_WATCHDOG_RESTART
                } else {
                    DiagnosticsSummary.EVENT_SERVICE_START
                }
                scope.launch {
                    logEvent(reason)
                    val saved = HomingDatabase.get(this@LocationService).dao().sharingState()?.paused == true
                    ContextCompat.getMainExecutor(this@LocationService).execute { applyPaused(saved) }
                }
            }
        }
        return START_STICKY
    }

    /** Whether Android lets this service read the location: "while using the app" only counts if it was started from the open app. */
    private fun mayUseLocation() = (hasLocationPermission(this) || hasApproximatePermission(this)) &&
        (hasBackgroundPermission(this) || appIsOpen() || _status.value.running && !blocked)

    private fun appIsOpen() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** Shows the ongoing notification, as Android requires. False if it won't let the service run at all. */
    private fun goForeground(paused: Boolean): Boolean {
        val messaging = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
        fun show(type: Int) = runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(paused), type) }.isSuccess
        if (!blocked) {
            if (show(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)) return true
            blocked = true
            _status.value = _status.value.copy(locationOff = true)
        }
        return show(messaging)
    }

    /** Location was switched on or off for the whole phone. */
    private fun onLocationSwitched() {
        _status.value = _status.value.copy(locationOff = blocked || !locationManager.isLocationEnabled)
        applyPaused(_status.value.paused)
    }

    /** Says so, here and on the partner's phone, when sharing stops without being paused; and clears it once it's back. */
    private suspend fun tellIfOff(off: Boolean, paused: Boolean) {
        val dao = HomingDatabase.get(this).dao()
        val told = dao.latestEventOfTypes(listOf(EVENT_LOCATION_OFF, EVENT_LOCATION_ON))?.type == EVENT_LOCATION_OFF
        val now = SafetyStore.wholeSecond(System.currentTimeMillis())
        if (off && !paused && !told) {
            if (dao.sharingState()?.enabled != true) return
            dao.addEvent(EventEntity(type = EVENT_LOCATION_OFF, createdAt = now))
            Watchdog.notifyStopped(this)
            SosController.queue(this, PartnerAlerts.KIND_LOCATION_OFF, now)
            peerLink?.kick()
        } else if (!off && told) {
            dao.addEvent(EventEntity(type = EVENT_LOCATION_ON, createdAt = now))
            Watchdog.clearStopped(this)
        }
    }

    private fun applyPaused(paused: Boolean) {
        _status.value = _status.value.copy(running = true, paused = paused, mode = policy.mode)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(paused))
        if (paused && !sosMode && !walkMode) stopUpdates() else restartUpdates()
        val off = _status.value.locationOff
        scope.launch {
            // A moment's grace, for location switched off and straight back on.
            if (off) delay(10_000)
            runCatching { tellIfOff(_status.value.locationOff, _status.value.paused) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun restartUpdates() {
        stopUpdates()
        gpsAvailable = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) && hasLocationPermission(this)
        _status.value = _status.value.copy(
            gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER),
            preciseLocation = hasLocationPermission(this),
        )
        if (blocked || !hasLocationPermission(this) && !hasApproximatePermission(this)) return
        seedFromLastKnown()
        // Positions the phone has already worked out for other apps. Listening costs no battery
        // and sends nothing anywhere; it just means Homing doesn't wait for its own GPS fix indoors.
        locationManager.requestLocationUpdates(
            LocationManager.PASSIVE_PROVIDER, 30_000L, 0f, passiveListener, Looper.getMainLooper(),
        )
        listening = true
        noSignal = false
        gpsHeardAt = SystemClock.elapsedRealtime()
        lastGpsUsed = 0L
        if (gpsAvailable) {
            requestGps(currentInterval())
            locationManager.registerGnssStatusCallback(gnssCallback, Handler(Looper.getMainLooper()))
        }
        feelForMotion()
        _status.value = _status.value.copy(mode = policy.mode)
    }

    /** Faster reconnecting while every update matters. */
    private fun updateUrgency() {
        val urgent = sosMode || walkMode || liveMode || watchMode
        peerLink?.urgent = urgent
        app.homing.updates.Updates.busy = urgent
    }

    /** Shares every 10 seconds until [until] (0 stops it now). */
    private fun setLive(until: Long) {
        handler.removeCallbacks(liveEnd)
        liveUntil = until
        _live.value = until
        val remaining = until - System.currentTimeMillis()
        if (remaining > 0) handler.postDelayed(liveEnd, remaining)
        updateUrgency()
        if (_status.value.running) applyPaused(_status.value.paused)
    }

    private fun setWatch(partner: Boolean, until: Long) {
        if (partner) watchedUntil = until else viewingUntil = until
        handler.removeCallbacks(watchEnd)
        val remaining = maxOf(watchedUntil, viewingUntil) - System.currentTimeMillis()
        if (remaining > 0) handler.postDelayed(watchEnd, remaining + 100)
        onWatchChanged()
    }

    private fun onWatchChanged() {
        val now = watchMode
        if (now == watchWas) return
        watchWas = now
        updateUrgency()
        // Only moving changes the pace; standing still stays at the still pace either way.
        if (_status.value.running && policy.mode == MotionMode.MOVING) applyPaused(_status.value.paused)
    }

    private fun currentInterval() = when {
        fastMoving -> WATCH_GPS_MS
        sosMode || liveMode -> SOS_INTERVAL_MS
        walkMode -> WalkController.INTERVAL_MS
        noSignal && policy.mode == MotionMode.MOVING -> LocationPolicy.NO_SIGNAL_INTERVAL_MS
        else -> policy.intervalMs()
    }

    @SuppressLint("MissingPermission")
    private fun requestGps(intervalMs: Long) {
        locationManager.removeUpdates(gpsListener)
        locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, gpsListener, Looper.getMainLooper())
    }

    private fun stopUpdates() {
        endRefining(keepBest = false)
        if (listening) {
            locationManager.removeUpdates(gpsListener)
            locationManager.removeUpdates(passiveListener)
            locationManager.unregisterGnssStatusCallback(gnssCallback)
        }
        listening = false
        handler.removeCallbacks(rearm)
        sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensorManager.cancelTriggerSensor(motionListener, it) }
    }

    /** Shows the phone's most recent known position straight away, if it's from the last few hours. */
    @SuppressLint("MissingPermission")
    private fun seedFromLastKnown() {
        if (lastStoredTime != null) return
        val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { provider -> runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull() }
            .map(::toFix)
        FixFilter.bestSeed(candidates, System.currentTimeMillis())?.let { accept(it, LocationPointEntity.SOURCE_SEED, updatePolicy = false) }
    }

    /** Remembered from a while ago, not worked out now. By time since the phone started, so a wrong clock doesn't matter. */
    private fun stale(location: Location) =
        SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos > FixFilter.WRONG_CLOCK_MS * 1_000_000

    private fun toFix(location: Location) = Fix(
        time = location.time,
        latitude = location.latitude,
        longitude = location.longitude,
        accuracyM = if (location.hasAccuracy()) location.accuracy else 500f,
        speedMps = if (location.hasSpeed()) location.speed else null,
    )

    /**
     * GPS fixes. A good fix (within [GOOD_ACCURACY_M]) is kept straight away. Otherwise GPS stays on
     * for up to [REFINE_WINDOW_MS] ([REFINE_MOVING_MS] on the move), reading every second, and the most
     * accurate reading is kept.
     */
    private fun onGpsFix(location: Location) {
        if (stale(location)) return
        gpsHeardAt = SystemClock.elapsedRealtime()
        if (noSignal) {
            noSignal = false
            if (!refining) requestGps(currentInterval())
        }
        val fix = toFix(location)
        if (fastMoving) {
            // GPS reads every 2 seconds; one goes out every 4 (travelling) or 8 (walking).
            val last = lastStoredTime
            if (last == null || fix.time - last >= app.homing.safety.Watch.gapMs(fix.speedMps) - 500) {
                accept(fix, LocationPointEntity.SOURCE_GPS, FixFilter.affectsPolicy(fix))
            }
            return
        }
        if (sosMode || walkMode || liveMode) {
            // During an SOS, a walk or live sharing every reading goes straight out; there's no time to wait for a better one.
            accept(fix, LocationPointEntity.SOURCE_GPS, FixFilter.affectsPolicy(fix))
            return
        }
        if (!refining) {
            if (fix.time - lastGpsUsed in 0 until currentInterval() * 7 / 10) return
            lastGpsUsed = fix.time
            if (fix.accuracyM <= GOOD_ACCURACY_M) accept(fix, LocationPointEntity.SOURCE_GPS, FixFilter.affectsPolicy(fix)) else startRefining(fix)
            return
        }
        val best = bestInWindow
        if (best == null || fix.accuracyM < best.accuracyM) bestInWindow = fix
        if (fix.accuracyM <= GOOD_ACCURACY_M) endRefining(keepBest = true)
    }

    /** Takes a fresh GPS reading straight away, whatever the timers say, and sends it. */
    private fun updateNow() {
        if (_status.value.paused && !sosMode && !walkMode) {
            _manual.value = ManualUpdate.Paused
            return
        }
        if (!gpsAvailable || !listening) {
            _manual.value = ManualUpdate.Failed("GPS unavailable")
            return
        }
        manualUpdate = true
        _manual.value = ManualUpdate.Locating(System.currentTimeMillis())
        if (!refining) startRefining(null)
    }

    private fun startRefining(first: Fix?) {
        refining = true
        bestInWindow = first
        val window = if (policy.mode == MotionMode.MOVING && !manualUpdate) REFINE_MOVING_MS else REFINE_WINDOW_MS
        if (!wakeLock.isHeld) wakeLock.acquire(window + 5_000)
        requestGps(1_000)
        handler.postDelayed(refineTimeout, window)
    }

    private fun endRefining(keepBest: Boolean) {
        if (!refining) return
        handler.removeCallbacks(refineTimeout)
        refining = false
        val best = bestInWindow
        bestInWindow = null
        if (gpsAvailable && listening) requestGps(currentInterval())
        if (wakeLock.isHeld) wakeLock.release()
        if (keepBest && best != null) accept(best, LocationPointEntity.SOURCE_GPS, FixFilter.affectsPolicy(best))
        if (manualUpdate && best == null) {
            manualUpdate = false
            _manual.value = ManualUpdate.Failed("No GPS signal · try outside")
        }
    }

    /** Fixes worked out for other apps. Ignores GPS fixes while Homing's own GPS is running, to avoid duplicates. */
    private fun onPassiveFix(location: Location) {
        if (gpsAvailable && location.provider == LocationManager.GPS_PROVIDER) return
        if (stale(location)) return
        val fix = toFix(location)
        // Keep where it came from (gps, network, fused…), so rough estimates can be told apart later.
        accept(fix, "${LocationPointEntity.SOURCE_PASSIVE}:${location.provider ?: "unknown"}", FixFilter.affectsPolicy(fix))
    }

    private fun accept(fix: Fix, source: String, updatePolicy: Boolean) {
        if (!FixFilter.shouldStore(fix, lastStoredTime)) return
        if (FixFilter.lastWasFuture(fix, lastStoredTime)) {
            // The clock was wrong and has been put right: nothing learned from those times holds.
            trackFilter.reset()
            driftGuard = DriftGuard()
            policy = LocationPolicy()
        }
        val clockPutRight = FixFilter.lastWasFuture(fix, lastStoredTime)
        val rough = !LocationPointEntity.isSolid(source, fix.accuracyM)
        val placesFix = app.homing.places.Fix(fix.time, fix.latitude, fix.longitude, fix.accuracyM, solid = !rough)
        val atFalseSpot = rough && falseSpots.any { it.contains(placesFix) }
        // Sudden moves don't count in SOS, walks or live sharing: little should be held back then.
        val urgent = sosMode || walkMode || liveMode
        val leaps = driftGuard.leaps(fix, rough, if (sosMode || liveMode) DriftGuard.HOLD_SOS_MS else DriftGuard.HOLD_MS)
        val contradicted = leaps || walkMode && !sosMode && atFalseSpot || driftGuard.contradicts(fix, rough, if (urgent) DriftGuard.GPS_WINS_URGENT_MS else DriftGuard.GPS_WINS_MS)
        if (contradicted || !(sosMode || liveMode) && driftGuard.check(fix, rough, surelyStillSince(), atFalseSpot) == DriftGuard.Verdict.IGNORE) {
            scope.launch { logEvent(DiagnosticsSummary.EVENT_REJECTED_DRIFT) }
            return
        }
        val estimate = when (val result = trackFilter.add(fix)) {
            is TrackFilter.Result.Rejected -> {
                scope.launch { logEvent(DiagnosticsSummary.EVENT_REJECTED_JUMP) }
                return
            }
            is TrackFilter.Result.Accepted -> result.estimate
        }
        driftGuard.taken(fix, rough)
        lastStoredTime = fix.time
        val smoothed = fix.copy(latitude = estimate.latitude, longitude = estimate.longitude, accuracyM = estimate.accuracyM)
        val battery = batteryPercent()
        val modeChanged = updatePolicy && policy.onFix(smoothed, battery)
        val sinceBoot = SystemClock.elapsedRealtime()
        val send = urgent || watchMode || modeChanged || sinceBoot - lastKick >= SEND_GAP_MS
        if (send) lastKick = sinceBoot
        scope.launch {
            val dao = HomingDatabase.get(this@LocationService).dao()
            val point = LocationPointEntity(
                owner = LocationPointEntity.OWNER_ME, time = smoothed.time, latitude = smoothed.latitude,
                longitude = smoothed.longitude, accuracyM = smoothed.accuracyM, speedMps = smoothed.speedMps,
                batteryPercent = battery, source = source,
            )
            // Satellites know the time: anything saved as later than this came from a wrong clock.
            val gps = source == LocationPointEntity.SOURCE_GPS
            if (gps && (clockPutRight || !futureCleared) && Cleanup.believable(fix.time)) {
                futureCleared = true
                dao.deletePointsAfter(LocationPointEntity.OWNER_ME, fix.time + FixFilter.WRONG_CLOCK_MS)
            }
            dao.addPoint(point)
            if (manualUpdate) {
                manualUpdate = false
                _manual.value = ManualUpdate.Done(point.time, point.accuracyM)
                kickLink()
            }
            if (partnerReady) {
                dao.addOutbox(
                    OutboxEntity(
                        createdAt = smoothed.time,
                        body = WireMessage.Location(
                            0, smoothed.time, smoothed.latitude, smoothed.longitude, smoothed.accuracyM,
                            smoothed.speedMps, battery, source,
                        ).encode(),
                    ),
                )
                // (Otherwise it goes with the next one, or when the link next says it's still there: a minute at most.)
                if (send) peerLink?.kick()
            }
            if (walkMode) runCatching { WalkController.onMyFix(this@LocationService, point, errorM = fix.accuracyM) }
            // Arrived at or left a marked place? (Sent after the position, so it arrives in that order.)
            runCatching { PlaceStore.onMyFix(this@LocationService, point) }
            val now = System.currentTimeMillis()
            if (abs(now - lastCleanup) > 60 * 60_000L) {
                lastCleanup = now
                val autoClock = Settings.Global.getInt(contentResolver, Settings.Global.AUTO_TIME, 0) == 1
                Cleanup.trueTime(if (gps) fix.time else null, now, autoClock)?.let { Cleanup.run(dao, it) }
                if (!sosMode) SpareSpace.keep(this@LocationService)
            }
        }
        if (modeChanged) restartUpdates()
    }

    /** Tells the partner's phone about something that happened here (paused, resumed, duress). */
    private suspend fun queueEvent(kind: String) {
        if (!partnerReady) return
        val now = System.currentTimeMillis()
        HomingDatabase.get(this).dao().addOutbox(OutboxEntity(createdAt = now, body = WireMessage.Event(0, now, kind).encode()))
        peerLink?.kick()
    }

    /** (Re)connects to the partner's phone whenever the pairing changes. */
    private suspend fun restartLink() {
        stopLinks()
        peerLink = null
        torLink = null
        val dao = HomingDatabase.get(this).dao()
        val partner = dao.partner()
        val me = dao.identity()
        partnerReady = partner != null && partner.status == app.homing.data.PartnerEntity.STATUS_ACTIVE
        val erases = dao.erasesWaiting()
        val reachable = partner != null && OnionKeys.parse(partner.onionAddress) != null
        if (me == null || !reachable && erases.isEmpty()) {
            _link.value = LinkStatus(LinkStatus.State.STOPPED)
            _torState.value = TorLink.State.OFF
            return
        }
        val seed = me.onionSeed ?: OnionKeys.generate().seed.also { dao.setOnionSeed(it) }
        val identity = app.homing.crypto.Identity(me.x25519Private, me.ed25519Private)
        var peer: PeerLink? = null
        val tor = TorLink(this, OnionKeys(seed)) { socket -> peer?.onIncoming(socket) ?: runCatching { socket.close() } }
        if (partner != null && reachable) {
            peer = PeerLink(
                scope = scope,
                myPrivate = identity.x25519Private,
                myPublic = identity.x25519Public,
                partnerPublic = partner.x25519Public,
                connector = { tor.connect(partner.onionAddress) },
                store = DbPeerStore(this, dao),
                via = "Tor",
                bulk = if (partnerReady) app.homing.updates.Updates.engine(this) else null,
            )
            peer.urgent = sosMode || walkMode || liveMode || watchMode
            _addresses.value = OnionKeys(seed).address.take(6) to partner.onionAddress.take(6)
        }
        eraseLinks = erases.map { lost ->
            PeerLink(
                scope = scope,
                myPrivate = identity.x25519Private,
                myPublic = identity.x25519Public,
                partnerPublic = lost.x25519Public,
                connector = { tor.connect(lost.onionAddress) },
                store = EraseStore(this, scope, lost) { dao.eraseDelivered(it) },
                via = "Tor",
                maxBackoffMs = ERASE_RETRY_MS,
            )
        }
        torLink = tor
        peerLink = peer
        if (partnerReady) {
            // Says how many emergency texts have arrived, so both phones count them alike (see SmsLink).
            runCatching { app.homing.transport.SmsLink.catchUpKind(this)?.let { queueEvent(it) } }
        }
        linkJob = scope.launch {
            launch { tor.state.collect { _torState.value = it } }
            launch { tor.detail.collect { _torDetail.value = it } }
            launch { tor.selfTest.collect { _selfTest.value = it } }
            if (peer == null) _link.value = LinkStatus(LinkStatus.State.STOPPED)
            peer?.let { p ->
                launch {
                    p.status.collect { status ->
                        _link.value = status
                        val heard = status.lastContact ?: return@collect
                        if (heard - lastHeardSaved >= 60_000 || heard < lastHeardSaved) {
                            lastHeardSaved = heard
                            PartnerAlerts.heard(this@LocationService, heard)
                        }
                    }
                }
            }
            while (!tor.start()) delay(60_000)
            peer?.start()
            eraseLinks.forEach { it.start() }
            // Give the new onion service a few minutes to publish, then check it can be reached.
            delay(3 * 60_000L)
            tor.runSelfTest()
        }
    }

    private fun stopLinks() {
        linkJob?.cancel()
        peerLink?.stop()
        eraseLinks.forEach { it.stop() }
        eraseLinks = emptyList()
        torLink?.stop()
    }

    private suspend fun logEvent(kind: String) {
        HomingDatabase.get(this).dao().addDiagnostic(DiagnosticEventEntity(time = System.currentTimeMillis(), kind = kind))
    }

    private suspend fun savePaused(paused: Boolean) {
        val dao = HomingDatabase.get(this).dao()
        val current = dao.sharingState() ?: SharingStateEntity(enabled = true)
        dao.saveSharingState(SharingStateEntity(enabled = true, paused = paused, historyDays = current.historyDays))
    }

    private fun batteryPercent(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun notification(paused: Boolean): Notification {
        if (sosVisible) {
            val sos = PendingIntent.getActivity(
                this, 2, Intent(this, SosActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(this, channelFor(sosVisible = true, walking = walkMode))
                .setSmallIcon(R.drawable.ic_stat_homing)
                .setContentTitle("SOS active")
                .setContentText("Every 10 s · tap to check")
                .setColor(0xFFFF4D4F.toInt())
                .setColorized(true)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(sos)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggle = PendingIntent.getService(
            this, 1,
            Intent(this, LocationService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, channelFor(sosVisible = false, walking = walkMode))
            .setSmallIcon(R.drawable.ic_stat_homing)
            .setContentTitle(
                when {
                    walkMode -> "Walk me is on"
                    liveMode -> "Sharing live"
                    paused -> "Location sharing paused"
                    _status.value.locationOff -> "Location is off"
                    else -> "Sharing your location"
                },
            )
            .setContentText(
                when {
                    walkMode -> "Every 20 s · tap to end"
                    liveMode -> "Every 10 s for a few minutes"
                    !paused && _status.value.locationOff -> "Tap to share again"
                    else -> null
                },
            )
            .setColor(0xFFF0388F.toInt())
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, if (paused) "Resume" else "Pause", toggle)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        instance = null
        runCatching { unregisterReceiver(powerReceiver) }
        stopLinks()
        _link.value = LinkStatus()
        _torState.value = TorLink.State.OFF
        stopUpdates()
        handler.removeCallbacksAndMessages(null)
        _status.value = SharingStatus()
        scope.cancel()
        super.onDestroy()
    }

    /** The state of an "Update now" request, for the screen. */
    sealed class ManualUpdate {
        data object Idle : ManualUpdate()
        data class Locating(val since: Long) : ManualUpdate()
        data class Done(val at: Long, val accuracyM: Float) : ManualUpdate()
        data class Failed(val reason: String) : ManualUpdate()
        data object Paused : ManualUpdate()
    }

    companion object {
        private val _live = MutableStateFlow(0L)

        /** When live sharing ends (0 when off). */
        val live: StateFlow<Long> = _live

        /** How long "Find" shares live for, on both phones. */
        const val LIVE_MS = 10 * 60_000L

        /** Starts (or with 0, stops) live sharing on this phone. Needs the service running, as it is whenever sharing is on. */
        fun setLive(context: Context, until: Long) {
            val service = instance
            if (service == null) {
                runCatching { start(context) }
                return
            }
            service.handler.post { service.setLive(until) }
        }

        /** A map is open until [until] (0: closed): the partner's when [partner], else this phone's own. */
        fun setWatched(context: Context, partner: Boolean, until: Long) {
            val service = instance ?: return
            service.handler.post { service.setWatch(partner, until) }
        }

        /** Asks for a fresh reading now, from anywhere in the app (including the partner's request). */
        fun requestUpdateNow() {
            val service = instance ?: return
            service.handler.post { service.updateNow() }
        }

        private val _manual = MutableStateFlow<ManualUpdate>(ManualUpdate.Idle)
        val manual: StateFlow<ManualUpdate> = _manual

        /** Asks for a fresh fix now (see [updateNow]). */
        fun updateNow(context: Context) = start(context, ACTION_UPDATE_NOW)

        private const val CHANNEL_ID = "sharing"
        private const val NOTIFICATION_ID = 1
        const val CHANNEL_ACTIVE = "active_sos_walk"
        const val ACTION_PAUSE = "app.homing.PAUSE"
        const val ACTION_UPDATE_NOW = "app.homing.UPDATE_NOW"
        const val ACTION_RESUME = "app.homing.RESUME"
        const val EXTRA_REASON = "reason"
        const val REASON_WATCHDOG = "watchdog"

        /** A fix this accurate is kept straight away; anything rougher gets a short refining window. */
        const val GOOD_ACCURACY_M = 15f
        const val REFINE_WINDOW_MS = 30_000L
        const val REFINE_MOVING_MS = 10_000L

        /** No GPS reading for this long: no signal here. */
        const val NO_SIGNAL_MS = 3 * 60_000L

        /** Ordinary positions go out together, at least this far apart, so the radio isn't woken for each one. */
        const val SEND_GAP_MS = 75_000L

        const val REARM_MS = 30_000L
        const val SURELY_STILL_MS = 2 * 60_000L
        const val SOS_INTERVAL_MS = 10_000L
        const val WATCH_GPS_MS = 2_000L

        private val _status = MutableStateFlow(SharingStatus())
        val status: StateFlow<SharingStatus> = _status.asStateFlow()

        private val _link = MutableStateFlow(LinkStatus())
        /** The connection to the partner's phone. */
        val link: StateFlow<LinkStatus> = _link.asStateFlow()

        private val _torState = MutableStateFlow(TorLink.State.OFF)
        val torState: StateFlow<TorLink.State> = _torState.asStateFlow()

        private val _selfTest = MutableStateFlow("not run yet")
        val selfTest: StateFlow<String> = _selfTest.asStateFlow()

        /** Runs the onion self-test now, and tries the partner again. */
        fun checkConnection() {
            val service = instance ?: return
            service.peerLink?.kick()
            service.torLink?.let { tor -> service.scope.launch { tor.runSelfTest() } }
        }

        /** Tor's recent log lines, redacted, for diagnostics. */
        fun torLog(): List<String> {
            val tor = instance?.torLink ?: return emptyList()
            return listOf("Own descriptor: " + tor.descriptorStatus()) + tor.recentLog()
        }

        private val _torDetail = MutableStateFlow("Off")
        val torDetail: StateFlow<String> = _torDetail.asStateFlow()

        /** First characters of this phone's onion address and the partner's, to compare across the two phones. */
        private val _addresses = MutableStateFlow<Pair<String, String>?>(null)
        val addresses: StateFlow<Pair<String, String>?> = _addresses.asStateFlow()

        /** This phone's own record of whether sharing has stopped by itself (see [tellIfOff]). */
        const val EVENT_LOCATION_OFF = "location_off"
        const val EVENT_LOCATION_ON = "location_on"

        /** How often, at most, to try a lost phone that has an erase request waiting. */
        private const val ERASE_RETRY_MS = 15 * 60_000L

        const val EVENT_KIND_PAUSED = "paused"
        const val EVENT_KIND_RESUMED = "resumed"

        @Volatile private var instance: LocationService? = null

        /** Something new is in the outbox (for example a duress event): send it now if possible. */
        fun kickLink() {
            instance?.peerLink?.kick()
        }

        fun hasLocationPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun hasApproximatePermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun hasBackgroundPermission(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context, action: String? = null, reason: String? = null) {
            val intent = Intent(context, LocationService::class.java).apply {
                this.action = action
                reason?.let { putExtra(EXTRA_REASON, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationService::class.java))
        }

        /**
         * The everyday sharing notification can be hidden by turning its channel off. An SOS or walk you
         * started has its own channel, so it still shows. A silent SOS is never [sosVisible], so it stays hidden.
         */
        fun channelFor(sosVisible: Boolean, walking: Boolean) = if (sosVisible || walking) CHANNEL_ACTIVE else CHANNEL_ID

        /** Whether the everyday "Sharing your location" notification shows. */
        fun statusNotificationShown(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return false
            return manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        /** Android's own switch for it: apps can't turn a background service's notification off themselves. */
        fun statusNotificationSettings(context: Context): Intent {
            createChannel(context)
            return Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
        }

        private fun createChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Location sharing", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Safe to turn off. Sharing carries on."
                    setShowBadge(false)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ACTIVE, "Your SOS and walks", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "While your SOS or walk is running."
                    setShowBadge(false)
                },
            )
        }
    }
}
