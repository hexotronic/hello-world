package com.hexotronic.fluxplayer.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.ui.theme.ThemeSpec
import kotlin.math.abs

/** Zahl deutsch formatieren (Komma, ohne unnötige Nachkommastellen), mit Einheit. */
fun fmtValue(v: Double, unit: String = ""): String {
    val r = Math.round(v * 10000) / 10000.0
    val s = (if (r == Math.floor(r) && abs(r) < 1e9) r.toLong().toString() else r.toString()).replace('.', ',')
    return when {
        unit.isEmpty() -> s
        unit == "×" -> "$s×"
        else -> "$s $unit"
    }
}

/** Grenzen eines frei wählbaren Werts. */
data class ValueSpec(val title: String, val min: Double, val max: Double, val step: Double, val unit: String = "") {
    fun parse(text: String): Double? = ThemeSpec.customValue(text, min, max, step)
    val hint: String get() = "Erlaubt: ${fmtValue(min, unit)} bis ${fmtValue(max, unit)} · Komma oder Punkt"
}

/**
 * Auswahl-Chips mit „✎ Eigener Wert…“. Ist der aktuelle Wert keine der Vorgaben, erscheint er markiert als
 * „✎ Wert“. Ein Tipp darauf öffnet die Eingabe.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ValueChips(
    spec: ValueSpec,
    options: List<Pair<Double, String>>,
    current: Double,
    enabled: Boolean = true,
    customLabel: (Double) -> String = { fmtValue(it, spec.unit) },
    onSelect: (Double) -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    val known = options.any { abs(it.first - current) < 1e-6 }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) ->
            FilterChip(selected = abs(v - current) < 1e-6, enabled = enabled, onClick = { onSelect(v) }, label = { Text(label) })
        }
        FilterChip(
            selected = !known,
            enabled = enabled,
            onClick = { editing = true },
            label = { Text(if (known) "✎ Eigener Wert…" else "✎ " + customLabel(current)) }
        )
    }
    if (editing) CustomValueDialog(spec, current, onDismiss = { editing = false }) { onSelect(it); editing = false }
}

/** Eingabe eines eigenen Werts mit Prüfung (deutsches Komma, Grenzen, Schrittweite). */
@Composable
fun CustomValueDialog(
    spec: ValueSpec,
    current: Double?,
    parse: (String) -> Double? = { spec.parse(it) },
    hint: String = spec.hint,
    initialText: String? = null,
    onDismiss: () -> Unit,
    onSet: (Double) -> Unit
) {
    var text by remember { mutableStateOf(initialText ?: current?.let { fmtValue(it) } ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    fun apply() {
        val v = parse(text)
        if (v == null) error = "Ungültiger Wert" else onSet(v)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(spec.title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    singleLine = true,
                    suffix = { if (spec.unit.isNotEmpty()) Text(spec.unit) },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    error?.let { "$it · $hint" } ?: hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = { apply() }) { Text("Übernehmen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

/** Schieberegler mit Wertanzeige; Tipp auf „✎“ = exakten Wert eingeben (auch außerhalb des Reglerbereichs). */
@Composable
fun ValueSlider(
    spec: ValueSpec,
    value: Double,
    sliderMin: Double = spec.min,
    sliderMax: Double = spec.max,
    enabled: Boolean = true,
    description: String? = null,
    onChange: (Double) -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${spec.title}: ${fmtValue(value, spec.unit)}", modifier = Modifier.weight(1f))
            TextButton(onClick = { editing = true }, enabled = enabled) { Text("✎") }
        }
        Slider(
            value = value.coerceIn(sliderMin, sliderMax).toFloat(),
            onValueChange = { v ->
                val st = spec.step
                val r = if (st > 0) Math.round(v / st) * st else v.toDouble()
                onChange(Math.round(r * 1e6) / 1e6)
            },
            valueRange = sliderMin.toFloat()..sliderMax.toFloat(),
            enabled = enabled
        )
        if (description != null) {
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (editing) CustomValueDialog(spec, value, onDismiss = { editing = false }) { onChange(it); editing = false }
}
