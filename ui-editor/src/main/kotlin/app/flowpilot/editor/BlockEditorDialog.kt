package app.flowpilot.editor

import app.flowpilot.model.Port
import app.flowpilot.engine.BlockKind
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.Neon
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonCheckboxColors
import app.flowpilot.editor.style.neonGlow
import app.flowpilot.editor.style.neonRadioColors
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSection
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.model.Block
import app.flowpilot.model.FlowIssue
import app.flowpilot.model.ParamValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Full-screen editor of one block: Options (proceed), Input arguments, Output variables,
 * Conditions and a comment. Every argument has an fx switch between fixed value and expression.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockEditorDialog(
    block: Block,
    definition: BlockDefinition?,
    variables: List<String>,
    issues: List<FlowIssue>,
    readOnly: Boolean,
    onSave: (Block) -> Unit,
    onDismiss: () -> Unit,
    currentValues: List<Pair<String, String>> = emptyList(),
    blockOptions: (blockType: String?) -> List<Pair<Int, String>> = { emptyList() },
) {
    var params by remember(block) { mutableStateOf(block.params) }
    var outputs by remember(block) { mutableStateOf(block.outputs) }
    var proceed by remember(block) { mutableStateOf(block.proceed) }
    var comment by remember(block) { mutableStateOf(block.comment.orEmpty()) }
    var showHelp by remember { mutableStateOf(false) }
    val outputsValid = outputs.values.all { it.isEmpty() || ParamValues.isValidVariable(it) }
    // live "Current values" (sensor readings …), following the arguments as edited (video V11)
    val liveFlow = remember(definition, params) { definition?.liveValues(block.copy(params = params)) }
    val live by produceState<List<CurrentValue>?>(null, liveFlow) {
        liveFlow?.flowOn(Dispatchers.Default)?.catch { }?.collect { value = it }
    }
    val power = remember(definition) { definition?.powerUsage() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize().neonCanvas(),
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(Modifier.imePadding()) {
                TopAppBar(
                    title = { Text(definition?.displayName ?: block.type) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.block_close))
                        }
                    },
                    actions = {
                        if (definition != null) {
                            IconButton(onClick = { showHelp = true }) {
                                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = stringResource(R.string.block_help))
                            }
                        }
                        if (!readOnly && definition != null) {
                            TextButton(
                                enabled = outputsValid,
                                onClick = {
                                    onSave(
                                        block.copy(
                                            params = params,
                                            outputs = outputs.filterValues { it.isNotEmpty() },
                                            proceed = proceed,
                                            comment = comment.ifBlank { null },
                                        ),
                                    )
                                },
                            ) { Text(stringResource(R.string.block_save)) }
                        }
                    },
                )
                NeonDivider()
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (definition == null) {
                        Text(stringResource(R.string.block_unknown, block.type), color = MaterialTheme.colorScheme.error)
                        return@Column
                    }
                    // one-line subtitle as in Automate (video V12); the full text is on the help page
                    Text(
                        shortDescription(definition.description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    definition.notice?.let { NoticeBanner(it) }
                    if (power != null) PowerNotice(power)
                    if (issues.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.block_problems))
                        for (issue in issues) {
                            Text("• ${issue.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val variableOutputs = definition.outputs.filter { it.section == OutputSection.VARIABLE }
                    if (variableOutputs.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_variable))
                        for (spec in variableOutputs) {
                            OutputField(spec, outputs[spec.id].orEmpty(), variables, !readOnly) { name ->
                                outputs = outputs + (spec.id to name.trim())
                            }
                        }
                    }
                    for (spec in definition.params.filter { it.section == ParamSection.VARIABLES }) {
                        SectionTitle(spec.label)
                        VariablesField(spec, params[spec.id], variables, !readOnly) { v ->
                            params = if (v == null) params - spec.id else params + (spec.id to v)
                        }
                    }
                    val options = definition.params.filter { it.section == ParamSection.OPTIONS }
                    if (definition.proceedModes.size > 1 || options.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_options))
                        if (definition.proceedModes.size > 1) {
                            ProceedField(definition, proceed, enabled = !readOnly) { proceed = it }
                        }
                        for (spec in options) {
                            if (spec.type == ParamType.GESTURE) {
                                GestureField(
                                    value = params[spec.id] as? ParamValue.Fixed,
                                    accuracy = params[ACCURACY],
                                    movementsChosen = when (val m = params[MOVEMENTS]) {
                                        is ParamValue.Fixed -> ParamValues.fixedText(m).let { it.isNotBlank() && it != "[]" }
                                        else -> m != null
                                    },
                                    enabled = !readOnly,
                                    onAccuracy = { params = params + (ACCURACY to ParamValue.Fixed.number(it)) },
                                ) { v -> params = if (v == null) params - spec.id else params + (spec.id to v) }
                                continue
                            }
                            ParamField(spec, params[spec.id], variables, !readOnly, blockOptions) { v ->
                                params = if (v == null) params - spec.id else params + (spec.id to v)
                            }
                        }
                    }
                    val inputs = definition.params.filter { it.section == ParamSection.INPUT }
                    if (inputs.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_inputs))
                        definition.argumentPicker?.let { picker ->
                            ArgumentPickerButton(picker, enabled = !readOnly) { option -> params = pickedParams(params, option) }
                        }
                        for (spec in inputs) {
                            ParamField(spec, params[spec.id], variables, !readOnly, blockOptions) { v ->
                                params = if (v == null) params - spec.id else params + (spec.id to v)
                            }
                        }
                    }
                    val plainOutputs = definition.outputs.filter { it.section == OutputSection.OUTPUT }
                    if (plainOutputs.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_outputs))
                        for (spec in plainOutputs) {
                            OutputField(spec, outputs[spec.id].orEmpty(), variables, !readOnly) { name ->
                                outputs = outputs + (spec.id to name.trim())
                            }
                        }
                    }
                    val conditions = definition.params.filter { it.section == ParamSection.CONDITION }
                    if (conditions.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_conditions))
                        for (spec in conditions) {
                            ParamField(spec, params[spec.id], variables, !readOnly, blockOptions) { v ->
                                params = if (v == null) params - spec.id else params + (spec.id to v)
                            }
                        }
                    }
                    val shownValues = currentValues.map { (label, value) -> CurrentValue(label, value) } + live.orEmpty()
                    if (shownValues.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.section_current_values))
                        for (v in shownValues) CurrentValueField(v)
                    }
                    SectionTitle(stringResource(R.string.section_comment))
                    OutlinedTextField(
                        value = comment,
                        onValueChange = { comment = it },
                        enabled = !readOnly,
                        placeholder = { Text(stringResource(R.string.block_comment_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
    if (showHelp && definition != null) BlockHelpDialog(definition) { showHelp = false }
}

/** Arguments of Motion gesture that belong to its recorded gesture. */
private const val ACCURACY = "accuracy"
private const val MOVEMENTS = "movements"

@Composable
private fun SectionTitle(text: String) = NeonSectionTitle(text)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProceedField(definition: BlockDefinition, proceed: String?, enabled: Boolean, onChange: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = definition.proceedModes.firstOrNull { it.id == proceed } ?: definition.proceedModes.first()
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { if (enabled) open = it }) {
        OutlinedTextField(
            value = current.label,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(stringResource(R.string.block_proceed)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (mode in definition.proceedModes) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(mode.label)
                            Text(mode.help, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = {
                        // the first mode is the default and is not stored
                        onChange(if (mode == definition.proceedModes.first()) null else mode.id)
                        open = false
                    },
                )
            }
        }
    }
}

/** One input argument with its fx switch. */
@Composable
private fun ParamField(
    spec: ParamSpec,
    value: ParamValue?,
    variables: List<String>,
    enabled: Boolean,
    blockOptions: (String?) -> List<Pair<Int, String>>,
    onChange: (ParamValue?) -> Unit,
) {
    if (spec.type == ParamType.BLOCK) {
        BlockRefField(spec, value as? ParamValue.Fixed, blockOptions(spec.blockType), enabled, onChange)
        return
    }
    if (spec.type == ParamType.VARIABLES) {
        VariablesField(spec, value, variables, enabled, onChange)
        return
    }
    val isExpr = value is ParamValue.Expr
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            if (isExpr) {
                ExpressionField(spec.label, (value as ParamValue.Expr).source, variables, enabled) {
                    onChange(ParamValue.Expr(it))
                }
            } else {
                FixedField(spec, value as ParamValue.Fixed?, variables, enabled, onChange)
            }
        }
        IconToggleButton(
            checked = isExpr,
            enabled = enabled,
            onCheckedChange = { onChange(ParamValues.toggle(spec, value)) },
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Icon(
                Icons.Default.Functions,
                contentDescription = stringResource(if (isExpr) R.string.fx_toggle_on else R.string.fx_toggle_off),
                tint = if (isExpr) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = if (isExpr) {
                    Modifier.neonGlow(MaterialTheme.colorScheme.primary, CircleShape, LocalNeon.current.glow * 0.5f, 6.dp)
                } else {
                    Modifier
                },
            )
        }
    }
}

@Composable
private fun ExpressionField(
    label: String,
    source: String,
    variables: List<String>,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    val error = if (source.isBlank()) null else ParamValues.expressionError(source)
    OutlinedTextField(
        value = source,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        prefix = { Text("=") },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    Suggestions(ParamValues.suggestions(source, variables)) { onChange(ParamValues.complete(source, it)) }
}

@Composable
private fun Suggestions(items: List<String>, onPick: (String) -> Unit) {
    if (items.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (name in items) AssistChip(onClick = { onPick(name) }, label = { Text(name) })
    }
}

@Composable
private fun FixedField(
    spec: ParamSpec,
    value: ParamValue.Fixed?,
    variables: List<String>,
    enabled: Boolean,
    onChange: (ParamValue?) -> Unit,
) {
    val defaultText = spec.default.takeIf { it !== Value.Null }?.toText()
    val placeholder: @Composable (() -> Unit)? = defaultText?.let { { Text(stringResource(R.string.field_default, it)) } }
    when (spec.type) {
        ParamType.TEXT, ParamType.ANY -> {
            var picking by remember { mutableStateOf(false) }
            val text = value?.let(ParamValues::fixedText).orEmpty()
            val picker = spec.picker
            val folder = when (picker) {
                ParamPicker.FOLDER, ParamPicker.FILE_FOLDER -> FolderMode.FOLDER
                ParamPicker.FILE -> FolderMode.FILE
                ParamPicker.PATH -> FolderMode.BOTH
                else -> null
            }
            val openSystemPicker = rememberSystemPicker(picker) {
                onChange(ParamValue.Fixed.text(if (picker == ParamPicker.EMAIL && text.isNotBlank()) "${text.trim().trimEnd(',')}, $it" else it))
            }
            if (picking && folder != null) {
                FolderDialog(spec.label, text, folder, onPick = {
                    val path = if (folder == FolderMode.FOLDER) {
                        FolderPaths.pick(text, it, keepName = picker == ParamPicker.FILE_FOLDER)
                    } else {
                        FolderPaths.escape(it.path)
                    }
                    onChange(ParamValue.Fixed.text(path))
                    picking = false
                }, onDismiss = { picking = false })
            } else if (picking) {
                ParamPickerDialog(spec.label, picker, onPick = {
                    onChange(ParamValue.Fixed.text(it))
                    picking = false
                }, onDismiss = { picking = false }, values = spec.suggestions)
            }
            val error = if (spec.type == ParamType.TEXT) ParamValues.templateError(text) else null
            val hint = error ?: if (picker == ParamPicker.CAMERA) cameraName(text.trim()) else null
            OutlinedTextField(
                value = text,
                onValueChange = { onChange(if (it.isEmpty()) null else ParamValue.Fixed.text(it)) },
                enabled = enabled,
                label = { Text(spec.label) },
                placeholder = placeholder,
                isError = error != null,
                supportingText = hint?.let { { Text(it) } },
                trailingIcon = if (picker == null && spec.suggestions.isEmpty()) null else {
                    {
                        IconButton(onClick = { openSystemPicker?.invoke() ?: run { picking = true } }, enabled = enabled) {
                            Icon(
                                when (picker) {
                                    ParamPicker.FOLDER, ParamPicker.FILE_FOLDER, ParamPicker.FILE, ParamPicker.PATH -> Icons.Default.FolderOpen
                                    ParamPicker.PHONE, ParamPicker.EMAIL -> Icons.Default.Contacts
                                    ParamPicker.SOUND -> Icons.Default.MusicNote
                                    else -> Icons.Default.ArrowDropDown
                                },
                                contentDescription = stringResource(R.string.picker_field_open, spec.label),
                            )
                        }
                    }
                },
                singleLine = !spec.multiline,
                minLines = if (spec.multiline) 3 else 1,
                modifier = Modifier.fillMaxWidth(),
            )
            if (spec.type == ParamType.TEXT && text.lastIndexOf('{') > text.lastIndexOf('}')) {
                Suggestions(ParamValues.suggestions(text, variables)) {
                    onChange(ParamValue.Fixed.text(ParamValues.complete(text, it) + "}"))
                }
            } else if (spec.suggestions.isNotEmpty()) {
                Suggestions(ParamValues.matching(text, spec.suggestions)) { onChange(ParamValue.Fixed.text(it)) }
            }
        }
        ParamType.NUMBER -> NumberField(spec, value, enabled, placeholder, onChange)
        ParamType.DURATION -> DurationField(spec, value, enabled, onChange)
        ParamType.BOOLEAN -> BooleanField(spec, value, enabled, onChange)
        ParamType.CHOICE -> ChoiceField(spec, value, enabled, onChange)
        ParamType.CHOICES -> ChoicesField(spec, value, enabled, onChange)
        // shown by their own fields (ParamField), never as fixed text
        ParamType.VARIABLES, ParamType.BLOCK, ParamType.GESTURE -> Unit
    }
}

/** List of variable names (fixed JSON array); empty rows skip a position. */
@Composable
private fun VariablesField(
    spec: ParamSpec,
    value: ParamValue?,
    variables: List<String>,
    enabled: Boolean,
    onChange: (ParamValue?) -> Unit,
) {
    val names = ParamValues.variableList(value)
    fun update(list: List<String>) = onChange(ParamValues.variableListValue(list))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, name ->
            val invalid = name.isNotEmpty() && !ParamValues.isValidVariable(name)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { new -> update(names.toMutableList().also { it[i] = new.trim() }) },
                    enabled = enabled,
                    label = { Text("${i + 1}") },
                    placeholder = { Text(stringResource(R.string.field_variable_skip)) },
                    isError = invalid,
                    supportingText = if (invalid) ({ Text(stringResource(R.string.field_invalid_variable)) }) else null,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.weight(1f),
                )
                IconButton(enabled = enabled, onClick = { update(names.toMutableList().also { it.removeAt(i) }) }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.field_remove_variable))
                }
            }
            if (name.isNotEmpty()) {
                Suggestions(ParamValues.suggestions(name, variables)) { pick ->
                    update(names.toMutableList().also { it[i] = ParamValues.complete(name, pick) })
                }
            }
        }
        TextButton(enabled = enabled, onClick = { update(names + "") }) {
            Text(stringResource(R.string.field_add_variable))
        }
    }
}

/** Choice of another block of the flow by number. */
@Composable
private fun BlockRefField(
    spec: ParamSpec,
    value: ParamValue.Fixed?,
    options: List<Pair<Int, String>>,
    enabled: Boolean,
    onChange: (ParamValue?) -> Unit,
) {
    val selected = ParamValues.numberOf(value)?.toInt()
    Column {
        Text(spec.label, style = MaterialTheme.typography.labelLarge)
        if (options.isEmpty()) {
            Text(stringResource(R.string.field_no_blocks), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
        for ((id, label) in options) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = id == selected, enabled = enabled) { onChange(ParamValue.Fixed.number(id)) },
            ) {
                RadioButton(selected = id == selected, onClick = null, enabled = enabled, colors = neonRadioColors())
                Text(stringResource(R.string.field_block_option, id, label), Modifier.padding(start = 8.dp))
            }
        }
        if (selected != null && options.none { it.first == selected }) {
            Text(stringResource(R.string.go_to_missing, selected), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Read-only value with selectable text (e.g. the Flow URI of a Flow beginning). */
@Composable
private fun CurrentValueField(value: CurrentValue) {
    // read-only field with the unit in front, as Automate shows it ("lx 599.00")
    OutlinedTextField(
        value = value.value.orEmpty(),
        onValueChange = {},
        readOnly = true,
        label = { Text(value.label) },
        prefix = value.unit.takeIf { it.isNotEmpty() }?.let { { Text("$it ") } },
        supportingText = value.note.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The power a sensor draws in continuous use (Automate shows it as a yellow notice, video V11). */
@Composable
private fun PowerNotice(milliamps: Double) {
    val amber = Neon.Amber
    val shown = java.text.DecimalFormat("0.###", java.text.DecimalFormatSymbols(java.util.Locale.ROOT)).format(milliamps)
    Surface(
        color = amber.copy(alpha = 0.12f),
        contentColor = amber,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, amber.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Bolt, contentDescription = null)
            Text(
                stringResource(R.string.block_power, shown),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun NumberField(
    spec: ParamSpec,
    value: ParamValue.Fixed?,
    enabled: Boolean,
    placeholder: @Composable (() -> Unit)?,
    onChange: (ParamValue?) -> Unit,
) {
    var text by remember(value) { mutableStateOf(ParamValues.numberOf(value)?.let(ParamValues::formatNumber).orEmpty()) }
    val invalid = text.isNotBlank() && text.trim().toDoubleOrNull() == null
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            val number = it.trim().toDoubleOrNull()
            if (it.isBlank()) onChange(null) else if (number != null) onChange(ParamValue.Fixed.number(number))
        },
        enabled = enabled,
        label = { Text(spec.label) },
        placeholder = placeholder,
        prefix = spec.unit.takeIf { it.isNotEmpty() }?.let { { Text("$it ") } },
        isError = invalid,
        supportingText = (if (invalid) stringResource(R.string.field_invalid_number) else null)
            ?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DurationField(spec: ParamSpec, value: ParamValue.Fixed?, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    val seconds = ParamValues.numberOf(value) ?: spec.default.toText().toDoubleOrNull() ?: 0.0
    val (h0, m0, s0) = ParamValues.durationParts(seconds)
    var h by remember(value) { mutableStateOf(h0.toString()) }
    var m by remember(value) { mutableStateOf(m0.toString()) }
    var s by remember(value) { mutableStateOf(ParamValues.formatNumber(s0)) }
    fun update() {
        ParamValues.durationSeconds(h, m, s)?.let { onChange(ParamValue.Fixed.number(it)) }
    }
    Column {
        Text(spec.label, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, getter, setter) in listOf(
                Triple(R.string.duration_hours, { h }, { v: String -> h = v }),
                Triple(R.string.duration_minutes, { m }, { v: String -> m = v }),
                Triple(R.string.duration_seconds, { s }, { v: String -> s = v }),
            )) {
                OutlinedTextField(
                    value = getter(),
                    onValueChange = { setter(it); update() },
                    enabled = enabled,
                    suffix = { Text(stringResource(label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.width(96.dp),
                )
            }
        }
    }
}

@Composable
private fun BooleanField(spec: ParamSpec, value: ParamValue.Fixed?, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    val triState = spec.default === Value.Null
    val stored = (value?.value as? JsonPrimitive)?.booleanOrNull
    val isNull = value == null || value.value == JsonNull
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        if (triState) {
            val state = when {
                isNull -> ToggleableState.Indeterminate
                stored == true -> ToggleableState.On
                else -> ToggleableState.Off
            }
            TriStateCheckbox(
                state = state,
                enabled = enabled,
                colors = neonCheckboxColors(),
                onClick = {
                    // indeterminate → on → off → indeterminate
                    onChange(
                        when (state) {
                            ToggleableState.Indeterminate -> ParamValue.Fixed.bool(true)
                            ToggleableState.On -> ParamValue.Fixed.bool(false)
                            ToggleableState.Off -> null
                        },
                    )
                },
            )
        } else {
            val checked = stored ?: (spec.default.toText() == "1")
            Checkbox(checked = checked, enabled = enabled, onCheckedChange = { onChange(ParamValue.Fixed.bool(it)) }, colors = neonCheckboxColors())
        }
        Column {
            Text(spec.label)
            }
    }
}

@Composable
private fun ChoiceField(spec: ParamSpec, value: ParamValue.Fixed?, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    val selected = value?.let(ParamValues::fixedText) ?: spec.default.toText()
    if (spec.choices.size > LONG_CHOICE_LIST) {
        ChoiceDropdown(spec, selected, enabled, onChange)
        return
    }
    Column {
        Text(spec.label, style = MaterialTheme.typography.labelLarge)
        for (choice in spec.choices) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = choice.id == selected, enabled = enabled) {
                        onChange(ParamValue.Fixed.text(choice.id))
                    },
            ) {
                RadioButton(selected = choice.id == selected, onClick = null, enabled = enabled, colors = neonRadioColors())
                Column(Modifier.padding(start = 8.dp)) {
                    Text(choice.label)
                    if (choice.help.isNotEmpty()) Text(choice.help, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** Lists longer than this open as a dropdown instead of radio buttons (e.g. the 47 actions of Interact). */
private const val LONG_CHOICE_LIST = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceDropdown(spec: ParamSpec, selected: String, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = spec.choices.firstOrNull { it.id == selected }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { if (enabled) open = it }) {
        OutlinedTextField(
            value = current?.label ?: selected,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(spec.label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (choice in spec.choices) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(choice.label)
                            if (choice.help.isNotEmpty()) Text(choice.help, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    onClick = {
                        onChange(ParamValue.Fixed.text(choice.id))
                        open = false
                    },
                )
            }
        }
    }
}

/** Any number of choices (check boxes); nothing checked leaves the argument unset. */
@Composable
private fun ChoicesField(spec: ParamSpec, value: ParamValue.Fixed?, enabled: Boolean, onChange: (ParamValue?) -> Unit) {
    val selected = ParamValues.choiceList(value)
    Column {
        Text(spec.label, style = MaterialTheme.typography.labelLarge)
        for (choice in spec.choices) {
            val checked = choice.id in selected
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = checked, enabled = enabled) { on ->
                        // keep the order of the choices, not the order of clicks
                        val ids = spec.choices.map { it.id }.filter { if (it == choice.id) on else it in selected }
                        onChange(ParamValues.choiceListValue(ids))
                    },
            ) {
                Checkbox(checked = checked, onCheckedChange = null, enabled = enabled, colors = neonCheckboxColors())
                Text(choice.label, Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun OutputField(spec: OutputSpec, name: String, variables: List<String>, enabled: Boolean, onChange: (String) -> Unit) {
    val invalid = name.isNotEmpty() && !ParamValues.isValidVariable(name)
    OutlinedTextField(
        value = name,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(spec.label) },
        placeholder = { Text(stringResource(R.string.field_variable_hint)) },
        isError = invalid,
        supportingText = (if (invalid) stringResource(R.string.field_invalid_variable) else null)
            ?.let { { Text(it) } },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    Suggestions(ParamValues.suggestions(name, variables)) { onChange(ParamValues.complete(name, it)) }
}

/** In-app help of a block: description, arguments, outputs and proceed options. */
@Composable
fun BlockHelpDialog(definition: BlockDefinition, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_ok)) } },
        title = { Text(definition.displayName, textDecoration = if (definition.deprecated) TextDecoration.LineThrough else null) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.help_kind, definition.category.displayName, kindLabel(definition.kind)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (definition.deprecated) {
                    Text(stringResource(R.string.help_deprecated), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text(definition.description)
                definition.notice?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                if (definition.ports.isNotEmpty()) {
                    Text(stringResource(R.string.help_exits), style = MaterialTheme.typography.titleSmall)
                    Text(definition.ports.joinToString(" · ") { portLabel(it) }, style = MaterialTheme.typography.bodySmall)
                }
                if (definition.permissions.isNotEmpty()) {
                    Text(stringResource(R.string.help_permissions), style = MaterialTheme.typography.titleSmall)
                    for (p in definition.permissions) {
                        Text("• ${permissionLabel(p.permission)} – ${p.rationale}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (definition.proceedModes.size > 1) {
                    Text(stringResource(R.string.help_proceed), style = MaterialTheme.typography.titleSmall)
                    for (mode in definition.proceedModes) Text("• ${mode.label} – ${mode.help}", style = MaterialTheme.typography.bodySmall)
                }
                if (definition.params.isNotEmpty()) {
                    Text(stringResource(R.string.help_inputs), style = MaterialTheme.typography.titleSmall)
                    for (p in definition.params) {
                        Text("• ${p.label}" + (if (p.help.isNotEmpty()) " – ${p.help}" else ""), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (definition.outputs.isNotEmpty()) {
                    Text(stringResource(R.string.help_outputs), style = MaterialTheme.typography.titleSmall)
                    for (o in definition.outputs) {
                        Text("• ${o.label}" + (if (o.help.isNotEmpty()) " – ${o.help}" else ""), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}

@Composable
private fun kindLabel(kind: BlockKind): String = stringResource(
    when (kind) {
        BlockKind.ACTION -> R.string.help_kind_action
        BlockKind.DECISION -> R.string.help_kind_decision
        BlockKind.SPECIAL -> R.string.help_kind_special
    },
)

/** Name of an exit as the help page lists it. */
internal fun portLabel(port: Port): String = when (port) {
    Port.OK -> "OK"
    Port.YES -> "Yes"
    Port.NO -> "No"
    Port.FAIL -> "Catch"
    Port.NEW -> "New fiber"
    Port.DO -> "Do"
    Port.GO -> "Go"
    Port.NA -> "N/A"
    Port.UP -> "Up"
    Port.SET -> "Set"
}

/** Short name of a permission for the help page; Shizuku's API permission stands for the privileged service. */
internal fun permissionLabel(permission: String): String =
    if (permission.startsWith("moe.shizuku.")) "Privileged service" else permission.substringAfterLast('.')

/** First sentence of a block description, the editor's subtitle; abbreviations like "e.g." don't end it. */
internal fun shortDescription(description: String): String {
    val end = Regex("""(?<![.]\w)[.!?](?=\s+[A-Z(])""").find(description) ?: return description.trim()
    return description.substring(0, end.range.last + 1).trim()
}
