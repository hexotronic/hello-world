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

// "Night city": near-black blue surfaces, neon cyan primary, magenta secondary, violet tertiary.
private val NightScheme = darkColorScheme(
    primary = Neon.Cyan,
    onPrimary = Color(0xFF001F24),
    primaryContainer = Color(0xFF003A44),
    onPrimaryContainer = Color(0xFF9EF3FF),
    secondary = Neon.Magenta,
    onSecondary = Color(0xFF2A0016),
    secondaryContainer = Color(0xFF4A0F2E),
    onSecondaryContainer = Color(0xFFFFC2DC),
    tertiary = Neon.Violet,
    onTertiary = Color(0xFF22003F),
    error = Neon.Red,
    onError = Color(0xFF2B0010),
    background = Neon.Night,
    onBackground = Color(0xFFE6F1FF),
    surface = Neon.NightSurface,
    onSurface = Color(0xFFE6F1FF),
    surfaceVariant = Neon.NightPanel,
    onSurfaceVariant = Color(0xFF8DA2C0),
    surfaceContainerLowest = Neon.Night,
    surfaceContainerLow = Color(0xFF0B0F17),
    surfaceContainer = Neon.NightPanel,
    surfaceContainerHigh = Neon.NightPanelHigh,
    surfaceContainerHighest = Color(0xFF1F2940),
    outline = Neon.NightLine,
    outlineVariant = Color(0xFF1C2538),
    // snackbars: dark panel with neon text instead of the default light grey
    inverseSurface = Color(0xFF1F2940),
    inverseOnSurface = Color(0xFFE6F1FF),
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
 * FlowPilot theme. The app is always dark (decision E12): the neon palette is its identity, so
 * neither the system light mode nor wallpaper-based dynamic colour is applied.
 */
@Composable
fun FlowPilotTheme(content: @Composable () -> Unit) {
    ProvideNeon(NeonStyle.Night) {
        MaterialTheme(colorScheme = NightScheme, shapes = NeonShapes, typography = NeonTypography, content = content)
    }
}
