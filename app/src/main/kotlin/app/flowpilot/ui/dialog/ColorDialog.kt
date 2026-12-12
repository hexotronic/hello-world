package app.flowpilot.ui.dialog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.flowpilot.R
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult

/** ARGB as #AARRGGBB. */
internal fun argbHex(argb: Int): String = "#%08X".format(argb)

/** #RRGGBB or #AARRGGBB (the # is optional) as ARGB; null if it isn't one. */
internal fun parseArgbHex(text: String): Int? {
    val hex = text.trim().removePrefix("#")
    if (hex.length != 6 && hex.length != 8 || hex.any { Character.digit(it, 16) < 0 }) return null
    val value = hex.toLong(16).toInt()
    return if (hex.length == 6) value or (0xFF shl 24) else value
}

/**
 * Color pick? (RESEARCH §31): hue, saturation and brightness sliders, an opacity slider unless the
 * block hides it, a preview over a checkerboard and the ARGB value as editable hex text.
 */
@Composable
internal fun ColorDialog(request: DialogRequest.ColorPick, onAnswer: (DialogResult) -> Unit) {
    val initial = remember(request) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(request.initial, hsv)
        hsv to ((request.initial ushr 24) / 255f)
    }
    var hue by remember(request) { mutableFloatStateOf(initial.first[0]) }
    var saturation by remember(request) { mutableFloatStateOf(initial.first[1]) }
    var brightness by remember(request) { mutableFloatStateOf(initial.first[2]) }
    var alpha by remember(request) { mutableFloatStateOf(if (request.opacity) initial.second else 1f) }
    fun argb(): Int = android.graphics.Color.HSVToColor((alpha * 255).toInt().coerceIn(0, 255), floatArrayOf(hue, saturation, brightness))
    var hex by remember(request) { mutableStateOf(argbHex(argb())) }
    fun slidersChanged() {
        hex = argbHex(argb())
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkerboard(
            Modifier
                .width(72.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
            Color(argb()),
        )
        OutlinedTextField(
            value = hex,
            onValueChange = { text ->
                hex = text
                parseArgbHex(text)?.let { parsed ->
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(parsed, hsv)
                    hue = hsv[0]
                    saturation = hsv[1]
                    brightness = hsv[2]
                    alpha = if (request.opacity) (parsed ushr 24) / 255f else 1f
                }
            },
            label = { Text(stringResource(R.string.dialog_color_hex)) },
            isError = parseArgbHex(hex) == null,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        )
    }
    Column {
        ColorSlider(stringResource(R.string.dialog_color_hue), hue, 0f..360f) {
            hue = it
            slidersChanged()
        }
        ColorSlider(stringResource(R.string.dialog_color_saturation), saturation, 0f..1f) {
            saturation = it
            slidersChanged()
        }
        ColorSlider(stringResource(R.string.dialog_color_brightness), brightness, 0f..1f) {
            brightness = it
            slidersChanged()
        }
        if (request.opacity) {
            ColorSlider(stringResource(R.string.dialog_color_opacity), alpha, 0f..1f) {
                alpha = it
                slidersChanged()
            }
        }
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { onAnswer(DialogResult.Number((argb().toLong() and 0xFFFFFFFFL).toDouble())) },
    )
}

@Composable
private fun ColorSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(value = value, onValueChange = onChange, valueRange = range)
}

/** A checkerboard behind [color], so transparency stays visible. */
@Composable
private fun Checkerboard(modifier: Modifier, color: Color) {
    Box(modifier.background(Color(0xFF9E9E9E))) {
        Canvas(Modifier.fillMaxSize()) {
            val cell = 8.dp.toPx()
            var y = 0f
            var row = 0
            while (y < size.height) {
                var x = if (row % 2 == 0) 0f else cell
                while (x < size.width) {
                    drawRect(Color(0xFF616161), Offset(x, y), Size(cell, cell))
                    x += cell * 2
                }
                y += cell
                row++
            }
            drawRect(color)
        }
    }
}
