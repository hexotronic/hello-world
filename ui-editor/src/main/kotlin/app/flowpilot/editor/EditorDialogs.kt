package app.flowpilot.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.flowpilot.editor.style.neonRadioColors

/** Long-press menu of a block: Edit, Duplicate, Delete. */
@Composable
fun BlockMenuDialog(
    title: String,
    locked: Boolean,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
        title = { Text(title) },
        text = {
            Column {
                MenuRow(stringResource(R.string.menu_edit), true, onEdit)
                MenuRow(stringResource(R.string.menu_duplicate), !locked, onDuplicate)
                MenuRow(stringResource(R.string.menu_delete), !locked, onDelete)
            }
        },
    )
}

@Composable
private fun MenuRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 12.dp),
    )
}

/** Asks for a block number and reports whether it exists. */
@Composable
fun GoToDialog(exists: (Int) -> Boolean, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val number = text.trim().toIntOrNull()
    val missing = number != null && !exists(number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.go_to_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.go_to_label)) },
                isError = missing,
                supportingText = if (missing) ({ Text(stringResource(R.string.go_to_missing, number!!)) }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(enabled = number != null && !missing, onClick = { onGo(number!!) }) {
                Text(stringResource(R.string.dialog_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

/** Lists the flow's variables; the selected one can be renamed in every block. */
@Composable
fun VariablesDialog(
    variables: List<String>,
    readOnly: Boolean,
    onRename: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    val trimmed = newName.trim()
    val invalid = trimmed.isNotEmpty() && !ParamValues.isValidVariable(trimmed)
    val exists = trimmed.isNotEmpty() && trimmed in variables && trimmed != selected
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.variables_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (variables.isEmpty()) {
                    Text(stringResource(R.string.variables_empty))
                } else {
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(variables) { name ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(selected = name == selected) {
                                        selected = name
                                        newName = name
                                    },
                            ) {
                                RadioButton(selected = name == selected, onClick = null, colors = neonRadioColors())
                                Text(name, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 10.dp))
                            }
                        }
                    }
                    if (selected != null && !readOnly) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text(stringResource(R.string.variables_new_name)) },
                            isError = invalid || exists,
                            supportingText = when {
                                invalid -> ({ Text(stringResource(R.string.field_invalid_variable)) })
                                exists -> ({ Text(stringResource(R.string.variables_exists)) })
                                else -> null
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        )
                    }
                }
            }
        },
        confirmButton = {
            val from = selected
            if (from != null && !readOnly) {
                TextButton(
                    enabled = trimmed.isNotEmpty() && !invalid && !exists && trimmed != from,
                    onClick = { onRename(from, trimmed) },
                ) { Text(stringResource(R.string.variables_rename)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

/** Title and description of the flow. */
@Composable
fun PropertiesDialog(
    title: String,
    description: String,
    readOnly: Boolean,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var t by remember { mutableStateOf(title) }
    var d by remember { mutableStateOf(description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.properties_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = t,
                    onValueChange = { t = it },
                    enabled = !readOnly,
                    label = { Text(stringResource(R.string.properties_name)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = d,
                    onValueChange = { d = it },
                    enabled = !readOnly,
                    label = { Text(stringResource(R.string.properties_description)) },
                    minLines = 3,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !readOnly && t.isNotBlank(), onClick = { onSave(t.trim(), d.trim()) }) {
                Text(stringResource(R.string.dialog_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}
