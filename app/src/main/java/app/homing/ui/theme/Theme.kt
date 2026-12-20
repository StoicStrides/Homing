package app.homing.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object HomingColors {
    val Midnight = Color(0xFF07070A)
    val Background = Color(0xFF0D0C11)
    val Surface = Color(0xFF17161C)
    val SurfaceRaised = Color(0xFF201E27)
    val Outline = Color(0x14FFFFFF)
    val Blush = Color(0xFFFF8CC6)
    val Pink = Color(0xFFF0388F)
    val Magenta = Color(0xFFA3166A)
    val Text = Color(0xFFF4F1F6)
    val TextMuted = Color(0xFFA9A3B0)
    /** SOS and errors use a true red so they're never confused with the brand pink. */
    val Alert = Color(0xFFFF4D4F)

    val Gradient = Brush.linearGradient(listOf(Blush, Pink, Magenta))
    val BackgroundGlow = Brush.radialGradient(
        colors = listOf(Color(0xFF2A1726), Background),
        center = Offset(200f, -100f),
        radius = 1400f,
    )
}

private val scheme = darkColorScheme(
    primary = HomingColors.Pink,
    onPrimary = Color.White,
    secondary = HomingColors.Blush,
    onSecondary = HomingColors.Midnight,
    tertiary = HomingColors.Magenta,
    background = HomingColors.Background,
    onBackground = HomingColors.Text,
    surface = HomingColors.Surface,
    onSurface = HomingColors.Text,
    surfaceVariant = HomingColors.SurfaceRaised,
    onSurfaceVariant = HomingColors.TextMuted,
    outline = HomingColors.Outline,
    error = HomingColors.Alert,
)

private val typography = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun HomingTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography) {
        // Text outside a Surface would otherwise default to black, which is unreadable on the dark background.
        CompositionLocalProvider(LocalContentColor provides HomingColors.Text, content = content)
    }
}

/** Full-screen background with a soft pink glow from the top corner, for depth. */
@Composable
fun HomingBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(HomingColors.Background)
            .background(HomingColors.BackgroundGlow),
        content = content,
    )
}
