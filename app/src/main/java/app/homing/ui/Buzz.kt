package app.homing.ui

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import java.util.concurrent.Executors

/**
 * Short, quiet touch vibrations, built from the phone's crisp "tick" and "click" effects where it has
 * them. Strength is Off, Light or Full in Settings; the phone's own touch-vibration switch still wins.
 * (Alerts such as SOS vibrate through their notifications and aren't affected.)
 */
object Buzz {
    const val OFF = 0
    const val LIGHT = 1
    const val FULL = 2

    private class P(val prim: Int, val scale: Float, val delay: Int = 0)

    private const val TICK = Composition.PRIMITIVE_TICK
    private const val CLICK = Composition.PRIMITIVE_CLICK
    private const val THUD = Composition.PRIMITIVE_THUD
    private const val PREFS = "homing_feel"

    private lateinit var app: Context
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "buzz").apply { isDaemon = true } } }
    private val vib: Vibrator? by lazy {
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java).defaultVibrator
            else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)
        }.getOrNull()?.takeIf { it.hasVibrator() }
    }
    private val rich by lazy { vib?.areAllPrimitivesSupported(TICK, CLICK) == true }
    private val thuds by lazy { Build.VERSION.SDK_INT >= 31 && vib?.areAllPrimitivesSupported(THUD) == true }
    @Volatile private var lastTick = 0L
    @Volatile private var levelCache = -1

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** Off, Light or Full. Stored on the phone only (it's a feel setting, not personal data). */
    var level: Int
        get() {
            if (levelCache < 0) levelCache = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("level", LIGHT)
            return levelCache
        }
        set(value) {
            levelCache = value
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("level", value).apply()
        }

    private fun send(fallback: Int, vararg ps: P) {
        if (!::app.isInitialized) return
        val level = level
        if (level == OFF) return
        worker.execute { // never on the drawing thread
            runCatching {
                val v = vib ?: return@execute
                val k = if (level == LIGHT) 0.5f else 1f
                val effect = if (rich) {
                    VibrationEffect.startComposition().also { c ->
                        ps.forEach { p ->
                            if (p.prim == THUD && !thuds) c.addPrimitive(CLICK, p.scale * k * 0.8f, p.delay)
                            else c.addPrimitive(p.prim, (p.scale * k).coerceIn(0.05f, 1f), p.delay)
                        }
                    }.compose()
                } else {
                    VibrationEffect.createPredefined(fallback)
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
                }
            }
        }
    }

    /** Ticks that come in a stream (scrolling, sliding): skipped when they'd run together. */
    private fun stream(scale: Float) {
        val t = SystemClock.uptimeMillis()
        if (t - lastTick < 20) return
        lastTick = t
        send(VibrationEffect.EFFECT_TICK, P(TICK, scale))
    }

    /** Tapping a button, chip or row. */
    fun tap() = send(VibrationEffect.EFFECT_TICK, P(TICK, 0.7f))

    /** A switch flipped. */
    fun toggle() = send(VibrationEffect.EFFECT_CLICK, P(THUD, 0.5f))

    /** One step while sliding or scrolling through options. */
    fun step() = stream(0.3f)

    /** A step that matters more: a round number on a slider, a filled-in item. */
    fun bigStep() = stream(0.65f)

    /** Reaching the end of a slider. */
    fun edge() = send(VibrationEffect.EFFECT_CLICK, P(CLICK, 0.9f))

    /** A card catching as it's pulled, and landing at its new size. */
    fun catch() = send(VibrationEffect.EFFECT_TICK, P(CLICK, 0.45f))
    fun land() = send(VibrationEffect.EFFECT_CLICK, P(THUD, 0.4f))

    /** Something important done: SOS sent, a place saved. */
    fun done() = send(VibrationEffect.EFFECT_HEAVY_CLICK, P(CLICK, 1f))

    /** Two quick ticks: added or confirmed. */
    fun twice() = send(VibrationEffect.EFFECT_DOUBLE_CLICK, P(CLICK, 0.6f), P(CLICK, 0.6f, 60))
}

/** A tick each time a new option scrolls into place in a horizontal or vertical list. */
@Composable
fun TickOnScroll(state: LazyListState) {
    LaunchedEffect(state) {
        snapshotFlow { state.firstVisibleItemIndex }.distinctUntilChanged().drop(1).collect { if (state.isScrollInProgress) Buzz.step() }
    }
}

/**
 * Slider feedback: a faint tick for every step, a firmer one on round numbers ([bigEvery]), and a click
 * at either end. Call with the new and previous stepped values.
 */
fun sliderTick(new: Int, old: Int, min: Int, max: Int, bigEvery: Int) {
    if (new == old) return
    when {
        new == min || new == max -> Buzz.edge()
        new % bigEvery == 0 -> Buzz.bigStep()
        else -> Buzz.step()
    }
}

/** Wraps a switch's change handler so flipping it gives a click. */
fun buzzed(onChange: (Boolean) -> Unit): (Boolean) -> Unit = { Buzz.toggle(); onChange(it) }
