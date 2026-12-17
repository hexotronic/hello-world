package app.flowpilot.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.flowpilot.editor.style.Neon
import app.flowpilot.engine.ArgumentPicker
import app.flowpilot.engine.PickOption
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.model.ParamValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Yellow warning on top of the block editor (Automate: "not officially supported", video V6). */
@Composable
internal fun NoticeBanner(text: String) {
    val amber = Neon.Amber
    Surface(
        color = amber.copy(alpha = 0.12f),
        contentColor = amber,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, amber.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.WarningAmber, contentDescription = null)
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** Result of loading the entries of an [ArgumentPicker]. */
private sealed interface PickerLoad {
    data object Loading : PickerLoad
    data class Ready(val options: List<PickOption>) : PickerLoad
    data class Failed(val message: String) : PickerLoad
}

/** Arguments an entry sets: a value per argument id; null removes the argument (back to its default). */
internal fun pickedParams(params: Map<String, ParamValue>, option: PickOption): Map<String, ParamValue> {
    var result = params
    for ((id, value) in option.values) {
        result = if (value == Value.Null) result - id else result + (id to ParamValue.Fixed.text(value.toText()))
    }
    return result
}

/** Button such as "Pick device" that fills arguments from a list ([ArgumentPicker]). */
@Composable
internal fun ArgumentPickerButton(picker: ArgumentPicker, enabled: Boolean, onPick: (PickOption) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var launched by remember { mutableStateOf<PickOption?>(null) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val option = launched ?: return@rememberLauncherForActivityResult
        launched = null
        if (result.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val values = runCatching { picker.result(option, result.data) }.getOrNull() ?: return@rememberLauncherForActivityResult
        onPick(option.copy(values = option.values + values, launch = null))
    }
    fun choose(option: PickOption) {
        val intent = option.launch as? android.content.Intent
        if (intent == null) {
            onPick(option)
            return
        }
        launched = option
        try {
            launcher.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            launched = null
        } catch (_: SecurityException) {
            launched = null
        }
    }
    OutlinedButton(onClick = { open = true }, enabled = enabled) { Text(picker.label.uppercase()) }
    if (!open) return
    val load by produceState<PickerLoad>(PickerLoad.Loading, picker) {
        value = withContext(Dispatchers.Default) {
            try {
                PickerLoad.Ready(picker.options())
            } catch (e: Exception) {
                PickerLoad.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(picker.label) },
        text = {
            when (val state = load) {
                PickerLoad.Loading -> Text(stringResource(R.string.picker_loading))
                is PickerLoad.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
                is PickerLoad.Ready -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(state.options) { option ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    choose(option)
                                    open = false
                                }
                                .padding(vertical = 10.dp),
                        ) {
                            Text(option.label, style = MaterialTheme.typography.bodyLarge)
                            if (option.detail.isNotEmpty()) Text(option.detail, style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.picker_cancel)) } },
    )
}
