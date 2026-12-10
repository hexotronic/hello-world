package app.flowpilot.editor.style

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** FlowPilot's own neon palette (dark "night city" and a toned-down day variant). */
object Neon {
    val Cyan = Color(0xFF00E5FF)
    val Magenta = Color(0xFFFF2E97)
    val Violet = Color(0xFFB76BFF)
    val Lime = Color(0xFFC6FF3D)
    val Amber = Color(0xFFFFB300)
    val Red = Color(0xFFFF3D6E)
    val Green = Color(0xFF2BFF88)
    val Blue = Color(0xFF29B6FF)

    val Night = Color(0xFF07090F)
    val NightSurface = Color(0xFF0D111A)
    val NightPanel = Color(0xFF121826)
    val NightPanelHigh = Color(0xFF182033)
    val NightLine = Color(0xFF2A3550)
    val Terminal = Color(0xFF05070B)

    /** Lighter slate "canvas" behind the flowchart and dialogs, so dark tiles and boxes stand out. */
    val Canvas = Color(0xFF1A2335)
    val CanvasEdge = Color(0xFF111827)
    val CanvasLine = Color(0xFF2C3A57)

    /** Dark fill of flowchart tiles and input boxes on the canvas. */
    val Tile = Color(0xFF0A0E17)
    val TileHigh = Color(0xFF111827)

    /** Border of unchecked checkboxes and radio buttons: bright enough to read on the canvas. */
    val Unchecked = Color(0xFFC3D2EC)
}

/**
 * How strongly the UI glows. [dark] selects the neon colours of the flowchart; [glow] scales
 * every bloom effect (0 = off).
 */
@Immutable
data class NeonStyle(val dark: Boolean, val glow: Float) {
    companion object {
        val Night = NeonStyle(dark = true, glow = 1f)
        val Day = NeonStyle(dark = false, glow = 0.35f)
    }
}

val LocalNeon = staticCompositionLocalOf { NeonStyle.Night }

@Composable
fun ProvideNeon(style: NeonStyle, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalNeon provides style, content = content)

/**
 * Canvas look: a lighter slate gradient with a fine line grid every [cell] (like drawing paper),
 * used behind dialogs. The flowchart draws its own grid that follows zoom and scroll.
 */
fun Modifier.neonCanvas(cell: Dp = 16.dp): Modifier = drawBehind {
    drawRect(Brush.radialGradient(listOf(Neon.Canvas, Neon.CanvasEdge), radius = size.maxDimension * 0.9f))
    val step = cell.toPx()
    val line = Neon.CanvasLine.copy(alpha = 0.55f)
    var x = step
    while (x < size.width) {
        drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        x += step
    }
    var y = step
    while (y < size.height) {
        drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += step
    }
}

/** Checkbox colours with a bright unchecked border (default is too faint on the dark theme). */
@Composable
fun neonCheckboxColors(): CheckboxColors = CheckboxDefaults.colors(
    checkedColor = MaterialTheme.colorScheme.primary,
    uncheckedColor = Neon.Unchecked,
    checkmarkColor = Neon.Night,
)

/** Radio button colours matching [neonCheckboxColors]. */
@Composable
fun neonRadioColors(): RadioButtonColors = RadioButtonDefaults.colors(
    selectedColor = MaterialTheme.colorScheme.primary,
    unselectedColor = Neon.Unchecked,
)

/** Cut-corner shape used for blocks, cards and buttons. */
fun neonShape(cut: Dp = 12.dp): Shape = CutCornerShape(topEnd = cut, bottomStart = cut)

/**
 * Soft bloom around [shape]: several translucent strokes of growing width, so it looks the same
 * on every Android version (BlurMaskFilter is not hardware accelerated before API 28).
 */
fun Modifier.neonGlow(color: Color, shape: Shape, intensity: Float, radius: Dp = 10.dp): Modifier =
    if (intensity <= 0f) this else drawBehind {
        val outline = shape.createOutline(size, layoutDirection, this)
        val r = radius.toPx()
        // many thin layers with quadratic falloff: smooth bloom without visible rings
        val alpha = (GLOW_ALPHA * intensity).coerceAtMost(0.2f)
        for (i in GLOW_STEPS downTo 1) {
            val t = i.toFloat() / GLOW_STEPS
            drawOutline(outline, color.copy(alpha = alpha * (1.15f - t * t)), style = Stroke(width = 2 * r * t))
        }
    }

/** A path drawn as a neon tube: bloom, coloured core and (at night) a bright inner line. */
fun DrawScope.drawNeonPath(
    path: Path,
    color: Color,
    width: Float,
    intensity: Float,
    dashed: Boolean = false,
) {
    val effect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(width * 5, width * 3)) else null
    if (intensity > 0f) {
        for ((w, a) in listOf(6f to 0.06f, 4f to 0.10f, 2.4f to 0.18f)) {
            drawPath(
                path,
                color.copy(alpha = (a * intensity).coerceAtMost(1f)),
                style = Stroke(width = width * w, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect),
            )
        }
    }
    drawPath(path, color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect))
    if (intensity >= 0.6f) {
        drawPath(
            path,
            Color.White.copy(alpha = 0.45f),
            style = Stroke(width = width * 0.35f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect),
        )
    }
}

/** Glowing dot (ports, status lights). */
fun DrawScope.drawNeonDot(center: Offset, radius: Float, color: Color, intensity: Float, filled: Boolean, hole: Color) {
    if (intensity > 0f) {
        drawCircle(color.copy(alpha = 0.10f * intensity), radius * 2.4f, center)
        drawCircle(color.copy(alpha = 0.18f * intensity), radius * 1.7f, center)
    }
    if (filled) {
        drawCircle(color, radius, center)
        if (intensity >= 0.6f) drawCircle(Color.White.copy(alpha = 0.5f), radius * 0.35f, center)
    } else {
        drawCircle(hole, radius, center)
        drawCircle(color, radius - radius * 0.18f, center, style = Stroke(width = radius * 0.36f))
    }
}

/** Text shadow that makes glyphs glow. */
fun neonTextShadow(color: Color, intensity: Float, blur: Float = 14f): Shadow? =
    if (intensity <= 0f) null else Shadow(color.copy(alpha = (0.85f * intensity).coerceAtMost(1f)), Offset.Zero, blur * intensity)

/** Monospaced, letter-spaced label used for section titles and the log header. */
@Composable
fun neonLabelStyle(color: Color = MaterialTheme.colorScheme.primary): TextStyle {
    val neon = LocalNeon.current
    return MaterialTheme.typography.labelLarge.copy(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        color = color,
        shadow = neonTextShadow(color, neon.glow * 0.7f),
    )
}

/** Section title: `// TITLE` with a fading accent line. */
@Composable
fun NeonSectionTitle(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("// " + text.uppercase(), style = neonLabelStyle(color))
        Box(
            Modifier
                .padding(start = 10.dp)
                .weight(1f)
                .height(1.dp)
                .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.7f), Color.Transparent))),
        )
    }
}

/** Hairline under top bars: cyan → magenta with bloom. */
@Composable
fun NeonDivider(modifier: Modifier = Modifier) {
    val neon = LocalNeon.current
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .drawBehind {
                if (neon.glow > 0f) {
                    for ((h, a) in listOf(8f to 0.06f, 4f to 0.12f)) {
                        drawRect(
                            Brush.horizontalGradient(colors.map { it.copy(alpha = a * neon.glow) }),
                            topLeft = Offset(0f, size.height / 2 - h * density / 2),
                            size = size.copy(height = h * density),
                        )
                    }
                }
            }
            .background(Brush.horizontalGradient(colors)),
    )
}

/** Floating action button: cut corners, cyan → magenta gradient, bloom. */
@Composable
fun NeonFab(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val neon = LocalNeon.current
    val shape = neonShape(14.dp)
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    Box(
        modifier
            .size(60.dp)
            .neonGlow(primary, shape, neon.glow * 1.2f, 14.dp)
            .clip(shape)
            .background(Brush.linearGradient(listOf(primary, secondary)))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = if (neon.dark) Neon.Night else Color.White, modifier = Modifier.size(28.dp))
    }
}

/** Outlined neon button with a translucent fill; [glow] adds bloom (primary actions). */
@Composable
fun NeonButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    icon: ImageVector? = null,
    glow: Boolean = true,
    enabled: Boolean = true,
) {
    val neon = LocalNeon.current
    val shape = neonShape(10.dp)
    val c = if (enabled) color else MaterialTheme.colorScheme.outline
    Row(
        modifier
            .height(46.dp)
            .neonGlow(c, shape, if (glow && enabled) neon.glow else 0f, 8.dp)
            .clip(shape)
            .background(c.copy(alpha = if (neon.dark) 0.14f else 0.10f))
            .border(1.5.dp, c, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides c) {
            if (icon != null) Icon(icon, null, Modifier.size(20.dp).padding(end = 0.dp))
            Text(
                text.uppercase(),
                modifier = Modifier.padding(start = if (icon != null) 8.dp else 0.dp),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    shadow = if (glow) neonTextShadow(c, neon.glow * 0.8f) else null,
                ),
                color = c,
            )
        }
    }
}

private const val GLOW_STEPS = 12
private const val GLOW_ALPHA = 0.075f
