package app.homing.ui.glass

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.abs
import kotlin.math.hypot

/** How Homing looks, kept on this phone only: solid, or liquid glass. */
object Look {
    private const val PREFS = "homing_look"
    private const val KEY_GLASS = "glass"

    /** Android can only bend what's behind something from version 13 on. */
    val canBeGlass = Build.VERSION.SDK_INT >= 33

    var glass by mutableStateOf(false)
        private set

    fun init(context: Context) {
        glass = canBeGlass && prefs(context).getBoolean(KEY_GLASS, false)
    }

    fun setGlass(context: Context, on: Boolean) {
        glass = canBeGlass && on
        prefs(context).edit().putBoolean(KEY_GLASS, on).apply()
    }

    /** After a crash in the glass itself: Homing has to open next time, whatever it looks like. */
    fun backToSolid(context: Context) {
        prefs(context).edit().putBoolean(KEY_GLASS, false).commit()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Whether the phone is saving its battery or getting warm. Everything is solid then, which takes less work. */
@Composable
internal fun rememberThrifty(): Boolean {
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    // Not every phone can say how warm it is.
    fun now() = power.isPowerSaveMode || runCatching { power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE }.getOrDefault(false)
    var thrifty by remember { mutableStateOf(now()) }
    DisposableEffect(power) {
        val saver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { thrifty = now() }
        }
        val warm = PowerManager.OnThermalStatusChangedListener { thrifty = now() }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(saver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        }
        runCatching { power.addThermalStatusListener(context.mainExecutor, warm) }
        onDispose {
            runCatching { context.unregisterReceiver(saver) }
            runCatching { power.removeThermalStatusListener(warm) }
        }
    }
    return thrifty
}

/** Where the light on the glass comes from. It stays put in the room, so it moves along the edges as the phone tilts. */
@Stable
class Sun : SensorEventListener {
    /** The way to the light, one long. */
    var direction by mutableStateOf(REST)
        private set
    private var smooth: Offset? = null
    internal var rotation = Surface.ROTATION_0

    override fun onSensorChanged(event: SensorEvent) {
        when (rotation) {
            Surface.ROTATION_90 -> tilt(-event.values[1], event.values[0])
            Surface.ROTATION_180 -> tilt(-event.values[0], -event.values[1])
            Surface.ROTATION_270 -> tilt(event.values[1], -event.values[0])
            else -> tilt(event.values[0], event.values[1])
        }
    }

    /** Gravity along the screen: [x] to its right and [y] to its top. */
    internal fun tilt(x: Float, y: Float) {
        // Held as people hold a phone, gravity along the screen is about (0, 6.5): that's where the light rests.
        val to = Offset(REST.x + x / G * 1.5f, REST.y + (y - 6.5f) / G * 0.7f)
        val s = smooth?.let { it + (to - it) * 0.12f } ?: to
        smooth = s
        val long = hypot(s.x, s.y)
        if (long < 0.05f) return
        val now = s / long
        // A phone lying still, or held steadily, has nothing to draw again.
        if (abs(now.x - direction.x) + abs(now.y - direction.y) > 0.025f) direction = now
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** From the top left. */
        val REST = Offset(-0.552f, -0.834f)
        const val G = 9.81f
    }
}

/** Follows the phone's tilt while Homing is on screen and [on]. */
@Composable
internal fun rememberSun(on: Boolean): Sun {
    val context = LocalContext.current
    val sun = remember { Sun() }
    LifecycleResumeEffect(on) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val gravity = if (on) sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) else null
        if (gravity != null) {
            sun.rotation = runCatching { context.display.rotation }.getOrNull() ?: Surface.ROTATION_0
            runCatching { sensors?.registerListener(sun, gravity, SensorManager.SENSOR_DELAY_GAME) }
        }
        onPauseOrDispose { sensors?.unregisterListener(sun) }
    }
    return sun
}
