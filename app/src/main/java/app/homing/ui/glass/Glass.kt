package app.homing.ui.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Null where things are solid, and inside glass, where more glass would only see itself. */
val LocalBehind = staticCompositionLocalOf<Behind?> { null }

/** Whether things are glass right now: it's chosen, and the phone isn't saving its battery or warm. */
val LocalGlassy = staticCompositionLocalOf { false }

private val LocalSun = staticCompositionLocalOf<Sun?> { null }

/** What's behind all the glass on one screen: soft light, or a [picture] of something drawn there. */
@Stable
class Behind internal constructor(internal val sun: Sun) {
    @get:RequiresApi(33) internal val background by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(BACKGROUND) }
    @get:RequiresApi(33) internal val light by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(OVER_LIGHT) }
    @get:RequiresApi(33) internal val lens by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(OVER_ALL) }
    internal var place: LayoutCoordinates? = null
    internal var room by mutableStateOf(Size.Zero)
    internal var drift: () -> Float = { 0f }
    internal var picture: GraphicsLayer? = null

    /** Goes up whenever the picture was drawn again, so the glass over it is too. */
    internal var drawn by mutableLongStateOf(0L)
        private set
    private var times = 0L

    /** (Never reads [drawn]: whoever draws the picture would then be told to draw it again, for ever.) */
    internal fun drewPicture() { drawn = ++times }

    /** How many screens cover the soft light completely. It needn't move then. */
    internal var covered by mutableIntStateOf(0)

    @RequiresApi(33)
    internal fun RuntimeShader.settle() = apply {
        setFloatUniform("room", room.width, room.height)
        setFloatUniform("drift", drift())
        setColorUniform("back", HomingColors.Background.toArgb())
        LIGHTS.forEachIndexed { i, c -> setColorUniform("c$i", c.toArgb()) }
    }

    private companion object {
        val LIGHTS = listOf(HomingColors.Pink, HomingColors.Magenta, Color(0xFF6B3BFF), HomingColors.Blush)
    }
}

private fun DrawScope.canBend() = Build.VERSION.SDK_INT >= 33 && drawContext.canvas.nativeCanvas.isHardwareAccelerated

/**
 * The background of the whole app. With glass on, that's soft light which drifts for a moment after each
 * touch and then comes to rest, so nothing is drawn while nobody does anything.
 */
@Composable
fun GlassBackground(plain: Modifier, content: @Composable BoxScope.() -> Unit) {
    val glassy = Look.glass && !rememberThrifty()
    val sun = rememberSun(glassy)
    val behind = remember { Behind(sun) }
    val turn = remember { Animatable(0f) }
    val steps by remember { derivedStateOf { (turn.value * STEPS).roundToInt() } }
    behind.drift = { steps / STEPS % 1f }
    val scope = rememberCoroutineScope()
    val stirs = if (!glassy) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (behind.covered == 0) scope.launch { turn.animateTo(turn.value + 0.22f, tween(14_000, easing = LinearOutSlowInEasing)) }
        }
    }
    Box(Modifier.fillMaxSize().then(stirs)) {
        Box(
            Modifier.matchParentSize()
                .onGloballyPositioned { behind.place = it; behind.room = Size(it.size.width.toFloat(), it.size.height.toFloat()) }
                .then(
                    if (!glassy) plain else Modifier
                        // Kept as a picture, as it's drawn again far less often than what's over it.
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawBehind {
                            if (Build.VERSION.SDK_INT >= 33 && canBend() && behind.room != Size.Zero) {
                                drawRect(with(behind) { ShaderBrush(background.settle()) })
                            } else {
                                drawRect(HomingColors.Background)
                            }
                        },
                ),
        )
        CompositionLocalProvider(LocalGlassy provides glassy, LocalSun provides sun, LocalBehind provides behind.takeIf { glassy }) { content() }
    }
}

/**
 * [under] with [content] over it, which can be glass that bends [under], live. For the map. Turning solid
 * and back (say, when the phone gets warm) leaves [under] as it is.
 */
@Composable
fun GlassOver(modifier: Modifier, under: (@Composable () -> Unit)?, content: @Composable BoxScope.() -> Unit) {
    if (under == null) return Box(modifier, content = content)
    val glassy = LocalGlassy.current
    val around = LocalBehind.current
    val sun = LocalSun.current ?: remember { Sun() }
    val picture = rememberGraphicsLayer()
    val behind = remember(sun) { Behind(sun) }
    behind.picture = picture
    DisposableEffect(around) {
        around?.let { it.covered++ }
        onDispose { around?.let { it.covered-- } }
    }
    Box(modifier) {
        Box(
            // In a layer of its own, so that glass being drawn is never a reason to draw this again: the two would keep each other going.
            Modifier.matchParentSize()
                .onGloballyPositioned { behind.place = it; behind.room = Size(it.size.width.toFloat(), it.size.height.toFloat()) }
                .graphicsLayer {}
                .drawWithContent {
                    if (!glassy || !canBend()) return@drawWithContent drawContent()
                    picture.record { this@drawWithContent.drawContent() }
                    drawLayer(picture)
                    behind.drewPicture()
                },
        ) {
            CompositionLocalProvider(LocalBehind provides null) { under() }
        }
        CompositionLocalProvider(LocalBehind provides behind.takeIf { glassy }) { content() }
    }
}

/** How much of its own colour glass has: little for buttons, more where there's a lot to read. */
object Depth {
    const val CONTROL = 0.26f
    const val CARD = 0.42f
    const val SHEET = 0.62f
}

/**
 * A surface: glass where that's on, or else [plain] (which does its own shadow, clipping and filling).
 * [halo] is light around it, [edge] a coloured line that matters (such as a warning), and [follow] reads
 * whatever moves it without laying it out again.
 */
@Composable
fun Modifier.pane(
    round: Dp, plain: Modifier, depth: Float = Depth.CONTROL, halo: Color = Color.Transparent, edge: Color? = null, follow: (() -> Unit)? = null,
): Modifier {
    val behind = LocalBehind.current ?: return this then plain
    val shape = RoundedCornerShape(round)
    return this then Glass(behind, round, TINT.copy(alpha = depth), halo, follow) then Modifier.clip(shape) then
        if (edge != null) Modifier.border(1.dp, edge, shape) else Modifier
}

/** The glass's own colour: dark, for white text on it, but lighter than the map. */
private val TINT = Color(0xFF26222E)

/** What a surface on top of another is filled with: a solid colour, or on glass a little light. */
val HomingColors.inset: Color
    @Composable get() = if (LocalGlassy.current) Color.White.copy(alpha = 0.07f) else Surface

val HomingColors.insetRaised: Color
    @Composable get() = if (LocalGlassy.current) Color.White.copy(alpha = 0.11f) else SurfaceRaised

/** The light along the edge of something that isn't glass itself, like a coloured button. */
val RimLight = Brush.linearGradient(
    0f to Color.White.copy(alpha = 0.62f), 0.35f to Color.White.copy(alpha = 0.10f), 0.7f to Color.White.copy(alpha = 0.05f), 1f to Color.White.copy(alpha = 0.38f),
)

private data class Glass(val behind: Behind, val round: Dp, val tint: Color, val halo: Color, val follow: (() -> Unit)?) : ModifierNodeElement<GlassNode>() {
    override fun create() = GlassNode(this)
    override fun update(node: GlassNode) = node.change(this)
}

private class GlassNode(private var what: Glass) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var me: LayoutCoordinates? = null
    private var at = Offset.Zero
    private var layer: GraphicsLayer? = null

    /** What the lens was made for. It only has to be made again when that changes. */
    private var made: Any? = null

    fun change(what: Glass) {
        this.what = what
        invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        me = coordinates
        val was = at
        find()
        if (at != was) invalidateDraw()
    }

    private fun find() {
        val place = what.behind.place?.takeIf { it.isAttached } ?: return
        val here = me?.takeIf { it.isAttached } ?: return
        at = place.localPositionOf(here, Offset.Zero)
    }

    override fun onDetach() {
        layer?.let(requireGraphicsContext()::releaseGraphicsLayer)
        layer = null
        made = null
        me = null
    }

    override fun ContentDrawScope.draw() {
        what.follow?.let { it(); find() }
        val picture = what.behind.picture
        when {
            // Without a graphics chip there's no glass.
            Build.VERSION.SDK_INT < 33 || !canBend() -> drawRoundRect(HomingColors.Surface, cornerRadius = CornerRadius(what.round.toPx()))
            picture == null -> light()
            else -> through(picture)
        }
        drawContent()
    }

    @RequiresApi(33)
    private fun RuntimeShader.piece(size: Size, round: Float, dp: Float) = apply {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("bow", minOf(round, size.minDimension / 2))
        setFloatUniform("soft", if (round >= size.minDimension / 2 - 1) 2f else 2.4f)
        setFloatUniform("gain", if (what.behind.picture == null) 1f else 1.9f)
        setFloatUniform("dp", dp)
        what.behind.sun.direction.let { setFloatUniform("sun", it.x, it.y) }
        setColorUniform("tint", what.tint.toArgb())
        setColorUniform("halo", what.halo.toArgb())
    }

    @RequiresApi(33)
    private fun DrawScope.light() {
        val behind = what.behind
        if (behind.room == Size.Zero) return
        val spare = SPARE.toPx()
        val shader = with(behind) { light.settle() }.piece(size, what.round.toPx(), density).apply { setFloatUniform("at", at.x, at.y) }
        drawRect(ShaderBrush(shader), Offset(-spare, -spare), Size(size.width + 2 * spare, size.height + 2 * spare))
    }

    @RequiresApi(33)
    private fun DrawScope.through(picture: GraphicsLayer) {
        val behind = what.behind
        behind.drawn
        val spare = SPARE.toPx().roundToInt()
        val mine = layer ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        val key = listOf(size, what.round, what.tint, what.halo, density, behind.sun.direction)
        if (made != key) {
            made = key
            val shader = behind.lens.piece(size, what.round.toPx(), density).apply { setFloatUniform("spare", spare.toFloat()) }
            // More to read on it means more blur behind it.
            val blur = (if (what.tint.alpha > 0.6f) 14.dp else 6.dp).toPx()
            mine.renderEffect = RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
            ).asComposeRenderEffect()
        }
        mine.record(this, layoutDirection, IntSize(size.width.roundToInt() + 2 * spare, size.height.roundToInt() + 2 * spare)) {
            translate(spare - at.x, spare - at.y) { drawLayer(picture) }
        }
        mine.topLeft = IntOffset(-spare, -spare)
        drawLayer(mine)
    }

    private companion object {
        /** Room around it for its shadow and glow, and for what it bends in from outside. */
        val SPARE = 32.dp
    }
}

/** Light gathers under the finger. */
fun Modifier.lightsUp(touch: InteractionSource): Modifier = this then Lit(touch)

private data class Lit(val touch: InteractionSource) : ModifierNodeElement<LitNode>() {
    override fun create() = LitNode(touch)
    override fun update(node: LitNode) = Unit
}

private class LitNode(private val touch: InteractionSource) : Modifier.Node(), DrawModifierNode {
    private var finger = Offset.Zero
    private val strength = Animatable(0f)

    // Always the same light, that's only moved.
    private val light = Brush.radialGradient(listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f), Color.Transparent), Offset.Zero, 1f)

    override fun onAttach() {
        coroutineScope.launch {
            touch.interactions.collect { i ->
                if (i is PressInteraction.Press) finger = i.pressPosition
                val down = i is PressInteraction.Press
                launch { strength.animateTo(if (down) 1f else 0f, if (down) tween(90) else tween(420)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = strength.value
        if (s > 0.004f) {
            val r = (size.maxDimension * (0.35f + 0.2f * s)).coerceAtLeast(24.dp.toPx())
            withTransform({ translate(finger.x, finger.y); scale(r, r, Offset.Zero) }) { drawCircle(light, 1f, Offset.Zero, s) }
        }
        drawContent()
    }
}

/** The light moves in steps this small, which is about 30 a second. */
private const val STEPS = 1_900f
