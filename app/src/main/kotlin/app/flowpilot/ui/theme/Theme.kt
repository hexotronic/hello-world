package app.flowpilot.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// FlowPilot's own palette (teal / amber), used when dynamic colour is unavailable (< Android 12).
private val Light = lightColorScheme(
    primary = Color(0xFF0B6A70),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFA2EFF4),
    onPrimaryContainer = Color(0xFF002022),
    secondary = Color(0xFF7A5900),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDEA1),
    onSecondaryContainer = Color(0xFF261900),
    tertiary = Color(0xFF4A6080),
    background = Color(0xFFF8FAFA),
    surface = Color(0xFFF8FAFA),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF86D3D8),
    onPrimary = Color(0xFF00373A),
    primaryContainer = Color(0xFF004F54),
    onPrimaryContainer = Color(0xFFA2EFF4),
    secondary = Color(0xFFF5BE48),
    onSecondary = Color(0xFF402D00),
    secondaryContainer = Color(0xFF5C4300),
    onSecondaryContainer = Color(0xFFFFDEA1),
    tertiary = Color(0xFFB2C8EB),
    background = Color(0xFF0F1415),
    surface = Color(0xFF0F1415),
)

@Composable
fun FlowPilotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
