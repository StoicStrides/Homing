package app.homing.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import app.homing.ui.theme.HomingColors

/** A raised card: gradient-free surface, hairline border and a soft shadow for depth. */
@Composable
fun HomingCard(modifier: Modifier = Modifier, glow: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier
            .shadow(
                elevation = if (glow) 28.dp else 16.dp,
                shape = shape,
                ambientColor = if (glow) HomingColors.Pink else Color.Black,
                spotColor = if (glow) HomingColors.Pink else Color.Black,
            )
            .clip(shape)
            .background(HomingColors.Surface)
            .border(1.dp, HomingColors.Outline, shape)
            .padding(24.dp),
        content = content,
    )
}

/** The main action button: pink gradient pill that presses in with a spring. */
@Composable
fun GradientButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.96f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    val shape = RoundedCornerShape(50)
    val view = androidx.compose.ui.platform.LocalView.current
    // Now and then a soft sheen sweeps across, so the main button never looks flat.
    val sheen by androidx.compose.animation.core.rememberInfiniteTransition(label = "sheen").animateFloat(
        initialValue = -0.6f, targetValue = 1.6f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.keyframes {
                durationMillis = 5200
                -0.6f at 0
                -0.6f at 3400
                1.6f at 4600 using androidx.compose.animation.core.FastOutSlowInEasing
                1.6f at 5200
            },
        ),
        label = "sheenX",
    )
    Box(
        modifier
            .scale(scale)
            .shadow(if (enabled) 18.dp else 0.dp, shape, ambientColor = HomingColors.Pink, spotColor = HomingColors.Pink)
            .clip(shape)
            .background(if (enabled) HomingColors.Gradient else androidx.compose.ui.graphics.SolidColor(HomingColors.SurfaceRaised))
            .drawWithContent {
                drawContent()
                if (enabled) {
                    val x = size.width * sheen
                    drawRect(
                        androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent),
                            start = androidx.compose.ui.geometry.Offset(x - size.height * 1.5f, 0f),
                            end = androidx.compose.ui.geometry.Offset(x + size.height * 1.5f, size.height),
                        ),
                    )
                }
            }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
            .height(56.dp)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) Color.White else HomingColors.TextMuted)
    }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = HomingColors.TextMuted) {
    Box(
        modifier.tactile(onClick = onClick)
            .clip(RoundedCornerShape(50))
            
            .height(48.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

/**
 * PIN entry: a row of dots that fill with a spring as digits are typed, and a keypad.
 * [shakeKey] changes to trigger a short horizontal shake after a wrong PIN.
 */
@Composable
fun PinPad(
    length: Int,
    maxLength: Int,
    onDigit: (Char) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    shakeKey: Int = 0,
    extraKey: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakeKey) {
        if (shakeKey == 0) return@LaunchedEffect
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        for (x in listOf(18f, -16f, 12f, -8f, 4f, 0f)) shake.animateTo(x, tween(45))
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .graphicsLayer { translationX = shake.value }
                .semantics { contentDescription = "$length digits entered" },
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            repeat(maxOf(length, 4).coerceAtMost(maxLength)) { i -> PinDot(filled = i < length) }
        }
        Spacer(Modifier.height(40.dp))
        val rows = listOf("123", "456", "789")
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                row.forEach { d -> KeyButton(d.toString()) { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onDigit(d) } }
            }
            Spacer(Modifier.height(16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) { extraKey?.invoke() }
            KeyButton("0") { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onDigit('0') }
            Box(
                Modifier.tactile(onClick = onDelete).size(76.dp).clip(CircleShape)
                    .semantics { contentDescription = "Delete" },
                contentAlignment = Alignment.Center,
            ) { Text("⌫", fontSize = 22.sp, color = HomingColors.TextMuted) }
        }
    }
}

@Composable
private fun PinDot(filled: Boolean) {
    val scale by animateFloatAsState(
        if (filled) 1f else 0.6f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "dot",
    )
    val color by animateColorAsState(if (filled) HomingColors.Pink else HomingColors.SurfaceRaised, label = "dotColor")
    Box(
        Modifier
            .size(14.dp)
            .scale(scale)
            .then(if (filled) Modifier.shadow(8.dp, CircleShape, ambientColor = HomingColors.Pink, spotColor = HomingColors.Pink) else Modifier)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
private fun KeyButton(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(if (pressed) HomingColors.Magenta else HomingColors.Surface, tween(90), label = "key")
    Box(
        Modifier
            .size(76.dp)
            .shadow(6.dp, CircleShape)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, HomingColors.Outline, CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 26.sp, fontWeight = FontWeight.Medium, color = HomingColors.Text)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        if (subtitle != null) {
            Spacer(Modifier.height(8.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun HSpace(dp: Int) = Spacer(Modifier.width(dp.dp))
