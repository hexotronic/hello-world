package app.flowpilot.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.flowpilot.editor.style.Neon

val TerminalText = Color(0xFFB8F7FF)
val TerminalDim = Color(0xFF5D6F8C)

/** Space above and below each line. */
val TerminalLinePadding = 2.dp

/**
 * Log line colours: timestamp dim, level letter by severity, block entries dimmer than messages.
 * Failure lines are red as a whole, as in Automate.
 */
fun colorizeLog(line: String): AnnotatedString = buildAnnotatedString {
    // format: "MM-dd HH:mm:ss.SSS L where: message"
    val levelAt = 19
    if (line.length > levelAt + 1 && line[levelAt + 1] == ' ') {
        val level = line[levelAt]
        if (level == 'F') {
            withStyle(SpanStyle(color = Neon.Red)) { append(line) }
            return@buildAnnotatedString
        }
        withStyle(SpanStyle(color = TerminalDim)) { append(line.substring(0, levelAt)) }
        val levelColor = when (level) {
            'W' -> Neon.Amber
            'D' -> TerminalDim
            else -> Neon.Cyan
        }
        withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.Bold)) { append(level) }
        withStyle(SpanStyle(color = if (level == 'W') Neon.Amber else TerminalText)) { append(line.substring(levelAt + 1)) }
    } else {
        withStyle(SpanStyle(color = TerminalText)) { append(line) }
    }
}

@Composable
fun TerminalLine(text: AnnotatedString, dim: Boolean = false, inset: Dp = 16.dp) {
    Text(
        text,
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
        color = if (dim) TerminalDim else TerminalText,
        softWrap = false,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = inset)
            .background(Neon.Terminal)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = TerminalLinePadding),
    )
}

/** Top/bottom edge of the terminal panel with a neon rim. */
@Composable
fun TerminalEdge(top: Boolean, inset: Dp = 16.dp) {
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset)
            .height(10.dp)
            .background(Neon.Terminal)
            .drawBehind {
                val y = if (top) 0f else size.height
                drawLine(color.copy(alpha = 0.8f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            },
    )
}

/** "430 B", "1.2 kB" — log size as Automate shows it next to the log title. */
fun formatBytes(bytes: Int): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f kB", bytes / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
