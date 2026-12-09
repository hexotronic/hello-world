package app.flowpilot.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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

// Day variant: same hues, darkened for contrast on light surfaces; bloom is toned down.
private val DayScheme = lightColorScheme(
    primary = Color(0xFF00788A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB8F3FB),
    onPrimaryContainer = Color(0xFF001F24),
    secondary = Color(0xFFC2185B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFD9E4),
    onSecondaryContainer = Color(0xFF3E0019),
    tertiary = Color(0xFF6A3FD0),
    error = Color(0xFFD81B4A),
    background = Color(0xFFF3F6FB),
    onBackground = Color(0xFF0D1420),
    surface = Color(0xFFF8FAFD),
    onSurface = Color(0xFF0D1420),
    surfaceVariant = Color(0xFFE3E9F3),
    onSurfaceVariant = Color(0xFF4A5872),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F4FA),
    surfaceContainer = Color(0xFFEAEFF7),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFDCE3EE),
    outline = Color(0xFFB4C0D4),
    outlineVariant = Color(0xFFD5DDEA),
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
 * FlowPilot theme. The neon palette is the identity of the app, so wallpaper-based dynamic colour
 * is off by default (it would replace cyan/magenta with the wallpaper hues).
 */
@Composable
fun FlowPilotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> NightScheme
        else -> DayScheme
    }
    ProvideNeon(if (darkTheme) NeonStyle.Night else NeonStyle.Day) {
        MaterialTheme(colorScheme = scheme, shapes = NeonShapes, typography = NeonTypography, content = content)
    }
}
