package app.homing.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import app.homing.ui.theme.HomingColors
import kotlin.math.roundToInt

/**
 * A click with some give: the thing shrinks a touch while pressed, springs back when let go, and the
 * phone gives a light tick. Used for everything tappable, in place of the flat ripple. ([touch] is for
 * something else that wants to know where the finger is, such as glass lighting up under it.)
 */
fun Modifier.tactile(
    enabled: Boolean = true, pressedScale: Float = 0.95f, touch: MutableInteractionSource? = null, onClick: () -> Unit,
): Modifier = composed {
    val interaction = touch ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && enabled) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    val view = LocalView.current
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = if (pressed && enabled) 0.92f else 1f
        }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
            Buzz.tap()
            onClick()
        }
}

/** Whatever scrolls up behind the clock and battery fades out there, so they can be read. */
@Composable
fun Modifier.fadesUnderStatusBar(): Modifier {
    val bar = WindowInsets.statusBars.getTop(LocalDensity.current)
    return drawWithContent {
        drawContent()
        val tall = bar + 14.dp.toPx()
        drawRect(
            Brush.verticalGradient(0f to HomingColors.Background, bar / tall * 0.8f to HomingColors.Background.copy(alpha = 0.88f), 1f to Color.Transparent, endY = tall),
            size = Size(size.width, tall),
        )
    }
}

/** Haptic feedback from anywhere with a view: a light tick, or a firmer "done". */
object Haptics {
    @Suppress("UNUSED_PARAMETER")
    fun tick(view: android.view.View) = Buzz.bigStep()

    @Suppress("UNUSED_PARAMETER")
    fun confirm(view: android.view.View) = Buzz.done()
}

/**
 * Soft rings rippling out from behind something (an avatar while finding someone, a live marker).
 * Drawn only while [active].
 */
@Composable
fun PulseRings(active: Boolean, size: Dp, color: Color = HomingColors.Pink, content: @Composable () -> Unit) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (active) {
            val t by rememberInfiniteTransition(label = "rings").animateFloat(
                0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "ringPhase",
            )
            Canvas(Modifier.size(size)) {
                for (i in 0 until 2) {
                    val phase = (t + i * 0.5f) % 1f
                    val eased = FastOutSlowInEasing.transform(phase)
                    drawCircle(
                        color.copy(alpha = 0.5f * (1f - phase)),
                        radius = this.size.minDimension / 2 * (0.55f + 0.45f * eased),
                        style = Stroke(width = 2 * density),
                    )
                }
            }
        }
        content()
    }
}

/** A gentle, endless breathing value between [from] and [to], for things that should look alive. */
@Composable
fun breathing(from: Float, to: Float, periodMs: Int = 2400): Float {
    val v by rememberInfiniteTransition(label = "breathe").animateFloat(
        from, to, infiniteRepeatable(tween(periodMs / 2, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breatheValue",
    )
    return v
}

/** The display's fastest refresh rate at its current resolution, such as 120. */
fun Context.topRefreshRate(): Float {
    @Suppress("DEPRECATION")
    val display = if (Build.VERSION.SDK_INT >= 30) display else (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
    display ?: return 60f
    val now = display.mode
    return display.supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        .maxOfOrNull { it.refreshRate } ?: display.refreshRate
}

/**
 * Asks for the display's fastest mode (such as 120 Hz) while this screen is open, so scrolling and
 * animations are as smooth as the phone allows. Only while Homing is on screen; it doesn't affect
 * battery when the screen is off or another app is open.
 */
fun Activity.preferTopRefreshRate() {
    @Suppress("DEPRECATION")
    val display = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
    display ?: return
    val now = display.mode
    val best = display.supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        .maxByOrNull { it.refreshRate } ?: return
    window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
}

/** Rounds a refresh rate for MapLibre's frame cap. */
fun Float.fps(): Int = roundToInt().coerceIn(30, 144)
