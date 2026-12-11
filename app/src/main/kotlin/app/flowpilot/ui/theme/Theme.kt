package app.flowpilot.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowpilot.editor.style.Neon
import app.flowpilot.editor.style.NeonStyle
import app.flowpilot.editor.style.ProvideNeon

// Calm dark theme (0.15.1): neutral graphite surfaces, one muted teal accent, grey secondary roles.
private val NightScheme = darkColorScheme(
    primary = Neon.Cyan,
    onPrimary = Color(0xFF0C1A1D),
    primaryContainer = Color(0xFF1F3236),
    onPrimaryContainer = Color(0xFFC6E3E8),
    secondary = Color(0xFFA3AAB3),
    onSecondary = Color(0xFF15181B),
    secondaryContainer = Color(0xFF2A2F35),
    onSecondaryContainer = Color(0xFFD9DDE2),
    tertiary = Color(0xFFB3ABC6),
    onTertiary = Color(0xFF1C1925),
    error = Neon.Red,
    onError = Color(0xFF2A0F12),
    background = Neon.Night,
    onBackground = Color(0xFFE4E6E9),
    surface = Neon.NightSurface,
    onSurface = Color(0xFFE4E6E9),
    surfaceVariant = Neon.NightPanel,
    onSurfaceVariant = Color(0xFF9BA1AA),
    surfaceContainerLowest = Neon.Night,
    surfaceContainerLow = Color(0xFF121417),
    surfaceContainer = Neon.NightPanel,
    surfaceContainerHigh = Neon.NightPanelHigh,
    surfaceContainerHighest = Color(0xFF272B31),
    outline = Neon.NightLine,
    outlineVariant = Color(0xFF262A30),
    // snackbars: dark panel with light text instead of the default light grey
    inverseSurface = Color(0xFF272B31),
    inverseOnSurface = Color(0xFFE4E6E9),
    inversePrimary = Neon.Cyan,
)

// Cut corners everywhere give the angular "tech" look.
private val NeonShapes = Shapes(
    extraSmall = CutCornerShape(4.dp),
    small = CutCornerShape(6.dp),
    medium = CutCornerShape(topEnd = 10.dp, bottomStart = 10.dp),
    large = CutCornerShape(topEnd = 14.dp, bottomStart = 14.dp),
    extraLarge = CutCornerShape(topEnd = 20.dp, bottomStart = 20.dp),
)

private val Base = Typography()
private val NeonTypography = Base.copy(
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
)

/**
 * FlowPilot theme. The app is always dark (decision E12) with a calm, low-saturation palette
 * (0.15.1), so neither the system light mode nor wallpaper-based dynamic colour is applied.
 */
@Composable
fun FlowPilotTheme(content: @Composable () -> Unit) {
    ProvideNeon(NeonStyle.Night) {
        MaterialTheme(colorScheme = NightScheme, shapes = NeonShapes, typography = NeonTypography, content = content)
    }
}
