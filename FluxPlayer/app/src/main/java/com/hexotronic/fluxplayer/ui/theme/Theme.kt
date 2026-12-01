package com.hexotronic.fluxplayer.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.hexotronic.fluxplayer.data.Prefs

/** Akzentfarbe des aktuellen Designs (wie bisher überall als „Accent“ verwendet). */
val Accent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
val AccentDim: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primaryContainer
val Teal: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

fun hexColor(hex: String): Color {
    val (r, g, b) = ThemeSpec.hexToRgb(hex).toList()
    return Color(r, g, b)
}

/** Darstellung zur Laufzeit (geladen aus den Einstellungen, Änderungen wirken sofort in allen Bildschirmen). */
object ThemeState {
    var base by mutableStateOf("dark")
    var accent by mutableStateOf(ThemeSpec.DEFAULT_ACCENT)
    var dynamic by mutableStateOf(false)
    var radius by mutableIntStateOf(16)
    var textScale by mutableFloatStateOf(1f)
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = Prefs(context)
        base = p.themeBase
        accent = p.accentColor
        dynamic = p.dynamicColor
        radius = p.cornerRadius
        textScale = p.textScale
    }

    fun save(context: Context) {
        val p = Prefs(context)
        p.themeBase = base
        p.accentColor = accent
        p.dynamicColor = dynamic
        p.cornerRadius = radius
        p.textScale = textScale
    }

    val isLight: Boolean get() = ThemeSpec.BASES[base]?.light == true
}

/** Farbschema aus Grund-Design und Akzentfarbe (gleiche Werte wie FluxPlayer für Windows). */
fun schemeFor(base: String, accent: String): ColorScheme {
    val p = ThemeSpec.palette(base, accent)
    val c = { h: String -> hexColor(h) }
    val secondary = c(ThemeSpec.mix("#3dd9c1", p.text, if (p.light) 0.35 else 0.0))
    return if (p.light) lightColorScheme(
        primary = c(p.accentText), onPrimary = c(p.onAccent), primaryContainer = c(p.accentDim), onPrimaryContainer = c(p.text),
        // ausgewählte Chips, Reglerspur, Navigation: getönt in der Akzentfarbe
        secondary = secondary, onSecondary = Color.White, secondaryContainer = c(p.accentDim), onSecondaryContainer = c(p.text),
        background = c(p.bg), onBackground = c(p.text), surface = c(p.surface), onSurface = c(p.text),
        surfaceVariant = c(p.surface2), onSurfaceVariant = c(p.muted),
        surfaceContainerLowest = c(p.surface), surfaceContainerLow = c(p.surface), surfaceContainer = c(p.surface2),
        surfaceContainerHigh = c(p.surface3), surfaceContainerHighest = c(p.surface3),
        outline = c(p.line), outlineVariant = c(ThemeSpec.mix(p.line, p.surface, 0.5)), error = c(p.error)
    ) else darkColorScheme(
        primary = c(p.accent), onPrimary = c(p.onAccent), primaryContainer = c(p.accentDim), onPrimaryContainer = c(ThemeSpec.mix(p.accent, "#ffffff", 0.75)),
        secondary = c("#3dd9c1"), onSecondary = c("#00201b"), secondaryContainer = c(p.accentDim), onSecondaryContainer = c(ThemeSpec.mix(p.accent, "#ffffff", 0.8)),
        background = c(p.bg), onBackground = c(p.text), surface = c(p.surface), onSurface = c(p.text),
        surfaceVariant = c(p.surface2), onSurfaceVariant = c(p.muted),
        surfaceContainerLowest = c(p.bg), surfaceContainerLow = c(ThemeSpec.mix(p.bg, p.surface, 0.5)), surfaceContainer = c(p.surface),
        surfaceContainerHigh = c(p.surface2), surfaceContainerHighest = c(p.surface3),
        outline = c(ThemeSpec.mix(p.line, p.text, 0.15)), outlineVariant = c(p.line), error = c(p.error)
    )
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
fun FluxTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    ThemeState.load(context)
    val light = ThemeState.isLight
    val scheme = if (ThemeState.dynamic && Build.VERSION.SDK_INT >= 31) {
        val d = if (light) dynamicLightColorScheme(context) else dynamicDarkColorScheme(context)
        // AMOLED: Systemfarben, aber echtes Schwarz
        if (ThemeState.base == "amoled") d.copy(background = Color.Black, surface = Color(0xFF0A0A0C), surfaceContainer = Color(0xFF111114)) else d
    } else schemeFor(ThemeState.base, ThemeState.accent)
    val r = ThemeState.radius.coerceIn(0, 32)
    val shapes = Shapes(
        extraSmall = RoundedCornerShape((r / 4).dp),
        small = RoundedCornerShape((r / 2).dp),
        medium = RoundedCornerShape((r * 3 / 4).dp),
        large = RoundedCornerShape(r.dp),
        extraLarge = RoundedCornerShape((r * 3 / 2).dp)
    )
    // Statusleisten-Symbole dunkel bei hellem Design
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            context.activity()?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
    }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * ThemeState.textScale.coerceIn(0.7f, 1.6f))) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
    }
}
