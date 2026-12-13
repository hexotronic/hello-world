package app.flowpilot.ui.dialog

import android.text.format.DateFormat
import android.util.Patterns
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.flowpilot.R
import app.flowpilot.blocks.ChoiceItem
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.InputTypes
import app.flowpilot.editor.style.Neon
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonCheckboxColors
import app.flowpilot.editor.style.neonGlow
import app.flowpilot.editor.style.neonRadioColors
import app.flowpilot.editor.style.neonShape
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** A flow, or a Flow beginning of it, offered by the flow pickers. */
data class FlowChoice(
    val flowId: String,
    val title: String,
    val description: String,
    val beginningBlock: Int?,
    val beginningTitle: String?,
)

/**
 * The dialog card for [request]; [choices] are the flows for the flow pickers (null while loading).
 * Every answer goes to [onAnswer]; the window closes afterwards.
 */
@Composable
fun DialogContent(
    flowTitle: String,
    request: DialogRequest,
    choices: List<FlowChoice>?,
    onAnswer: (DialogResult) -> Unit,
    /** Root of the in-app file browser of File pick?; null = not available. */
    fileRoot: File? = null,
    /** Devices of Bluetooth device pick?, null while loading. */
    bluetooth: BluetoothPickState? = null,
    /** Settings → First day of week; null = from the device language. */
    firstDayOfWeek: java.time.DayOfWeek? = null,
    /** Map tiles of Location pick?; null = no map images. */
    tiles: TileSource? = null,
    /** Last known device location (latitude, longitude) for Location pick?. */
    deviceLocation: Pair<Double, Double>? = null,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .safeDrawingPadding()
            .padding(20.dp),
    ) {
        val shape = neonShape(16.dp)
        val primary = MaterialTheme.colorScheme.primary
        Surface(
            shape = shape,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .neonGlow(primary, shape, 0.8f)
                .clip(shape)
                .neonCanvas()
                .border(1.dp, primary.copy(alpha = 0.7f), shape),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NeonSectionTitle(flowTitle)
                val title = request.title ?: defaultTitle(request)
                if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
                when (request) {
                    is DialogRequest.Message -> MessageDialog(request, onAnswer)
                    is DialogRequest.Confirm -> ConfirmDialog(request, onAnswer)
                    is DialogRequest.Input -> InputDialog(request, onAnswer)
                    is DialogRequest.Choice -> ChoiceDialog(request, onAnswer)
                    is DialogRequest.Number -> NumberDialog(request, onAnswer)
                    is DialogRequest.TimePick -> TimeDialog(request, onAnswer)
                    is DialogRequest.DatePick -> DateDialog(request, onAnswer, firstDayOfWeek)
                    is DialogRequest.DurationPick -> DurationDialog(request, onAnswer)
                    is DialogRequest.FlowPick -> FlowDialog(request, choices, onAnswer)
                    is DialogRequest.BluetoothPick -> BluetoothDialog(bluetooth, onAnswer)
                    is DialogRequest.LocationPick -> LocationDialog(request, tiles, deviceLocation, onAnswer)
                    is DialogRequest.FilePick -> if (fileRoot != null) FileDialog(request, fileRoot, onAnswer)
                    is DialogRequest.ColorPick -> ColorDialog(request, onAnswer)
                    is DialogRequest.Web -> WebDialog(request, onAnswer)
                    is DialogRequest.IconPick -> IconDialog(request, onAnswer)
                    is DialogRequest.NfcWrite -> NfcWriteDialog(request, onAnswer)
                    // shown by system screens (SystemPicker)
                    is DialogRequest.AccountPick, is DialogRequest.ContentPick, is DialogRequest.ActivityStart,
                    is DialogRequest.KeychainPick -> Unit
                }
            }
        }
    }
}

@Composable
private fun defaultTitle(request: DialogRequest): String? = when (request) {
    is DialogRequest.FlowPick -> stringResource(if (request.beginnings) R.string.dialog_choose_beginning else R.string.dialog_choose_flow)
    is DialogRequest.FilePick -> stringResource(if (request.directory) R.string.dialog_choose_folder else R.string.dialog_choose_file)
    is DialogRequest.LocationPick -> stringResource(R.string.dialog_choose_location)
    is DialogRequest.ColorPick -> stringResource(R.string.dialog_choose_color)
    is DialogRequest.IconPick -> stringResource(R.string.dialog_choose_icon)
    is DialogRequest.NfcWrite -> stringResource(R.string.dialog_nfc_title)
    else -> null
}

/** OK/Cancel row; [ok] null hides the OK button. */
@Composable
internal fun Buttons(
    onCancel: () -> Unit,
    ok: (() -> Unit)?,
    okEnabled: Boolean = true,
    cancelText: String = stringResource(R.string.dialog_cancel),
    okText: String = stringResource(R.string.dialog_ok),
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onCancel) { Text(cancelText) }
        if (ok != null) TextButton(onClick = ok, enabled = okEnabled) { Text(okText) }
    }
}

/** [text] with web URLs, e-mail addresses and phone numbers as links, as chosen by [kinds]. */
fun linkify(text: String, kinds: Set<String>, linkColor: Color): AnnotatedString {
    if (kinds.isEmpty()) return AnnotatedString(text)
    val found = sortedMapOf<Int, Pair<Int, String>>()
    fun scan(pattern: java.util.regex.Pattern, url: (String) -> String) {
        val m = pattern.matcher(text)
        while (m.find()) {
            if (found.keys.any { it < m.end() && found[it]!!.first > m.start() }) continue
            found[m.start()] = m.end() to url(m.group())
        }
    }
    if ("email" in kinds) scan(Patterns.EMAIL_ADDRESS) { "mailto:$it" }
    if ("web" in kinds) scan(Patterns.WEB_URL) { if (it.contains("://")) it else "https://$it" }
    if ("phone" in kinds) scan(Patterns.PHONE) { "tel:" + it.filter { c -> c.isDigit() || c == '+' } }
    val styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        var at = 0
        for ((start, value) in found) {
            val (end, url) = value
            append(text.substring(at, start))
            withLink(LinkAnnotation.Url(url, styles)) { append(text.substring(start, end)) }
            at = end
        }
        append(text.substring(at))
    }
}

@Composable
private fun Message(text: String, kinds: Set<String>) {
    val linked = linkify(text, kinds, MaterialTheme.colorScheme.primary)
    Text(
        linked,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .heightIn(max = 360.dp)
            .verticalScroll(rememberScrollState()),
    )
}

@Composable
private fun MessageDialog(request: DialogRequest.Message, onAnswer: (DialogResult) -> Unit) {
    Message(request.message, request.linkify)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { onAnswer(DialogResult.Confirmed) }) { Text(request.dismissButton) }
    }
}

@Composable
private fun ConfirmDialog(request: DialogRequest.Confirm, onAnswer: (DialogResult) -> Unit) {
    Message(request.message, request.linkify)
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { onAnswer(DialogResult.Confirmed) },
        cancelText = request.noButton,
        okText = request.yesButton,
    )
}

private fun keyboardFor(type: String): KeyboardOptions = when (type) {
    InputTypes.CAP_SENTENCES -> KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
    InputTypes.CAP_WORDS -> KeyboardOptions(capitalization = KeyboardCapitalization.Words)
    InputTypes.CAP_CHARACTERS -> KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
    InputTypes.EMAIL -> KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false)
    InputTypes.URI -> KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)
    InputTypes.PASSWORD -> KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    InputTypes.NUMBER -> KeyboardOptions(keyboardType = KeyboardType.Number)
    InputTypes.NUMBER_DECIMAL, InputTypes.NUMBER_SIGNED -> KeyboardOptions(keyboardType = KeyboardType.Decimal)
    InputTypes.PHONE -> KeyboardOptions(keyboardType = KeyboardType.Phone)
    else -> KeyboardOptions.Default
}

@Composable
private fun InputDialog(request: DialogRequest.Input, onAnswer: (DialogResult) -> Unit) {
    var text by rememberSaveable { mutableStateOf(request.prefill.orEmpty()) }
    val regex = remember(request.pattern) { runCatching { Regex(request.pattern) }.getOrNull() }
    val valid = regex?.matches(text) ?: true
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = request.hint?.let { { Text(it) } },
        isError = text.isNotEmpty() && !valid,
        singleLine = request.inputType != InputTypes.TEXT_MULTILINE,
        minLines = if (request.inputType == InputTypes.TEXT_MULTILINE) 3 else 1,
        keyboardOptions = keyboardFor(request.inputType),
        visualTransformation = if (request.inputType == InputTypes.PASSWORD) PasswordVisualTransformation() else VisualTransformation.None,
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )
    val matching = remember(text, request.suggestions) {
        request.suggestions.filter { it != text && (text.isEmpty() || it.contains(text, ignoreCase = true)) }.take(6)
    }
    if (matching.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in matching) AssistChip(onClick = { text = s }, label = { Text(s) })
        }
    }
    Buttons(onCancel = { onAnswer(DialogResult.Cancelled) }, ok = { onAnswer(DialogResult.Text(text)) }, okEnabled = valid)
}

@Composable
private fun ChoiceDialog(request: DialogRequest.Choice, onAnswer: (DialogResult) -> Unit) {
    val items = remember(request) { if (request.sort) request.items.sortedBy { it.title.lowercase() } else request.items }
    var selected by remember(request) { mutableStateOf(request.preselected.toSet().let { if (request.multiSelect) it else it.take(1).toSet() }) }
    LazyColumn(Modifier.heightIn(max = 400.dp)) {
        items(items, key = { it.key.toString() }) { item ->
            val checked = item.key in selected
            val toggle = { on: Boolean ->
                selected = when {
                    !request.multiSelect -> setOf(item.key)
                    on -> selected + item.key
                    else -> selected - item.key
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .let {
                        if (request.multiSelect) it.toggleable(checked) { on -> toggle(on) } else it.selectable(checked) { toggle(true) }
                    }
                    .padding(vertical = 6.dp),
            ) {
                if (request.multiSelect) Checkbox(checked, onCheckedChange = null, colors = neonCheckboxColors()) else RadioButton(checked, onClick = null, colors = neonRadioColors())
                ChoiceText(item, Modifier.padding(start = 12.dp))
            }
        }
    }
    val ok = selected.isNotEmpty() || (request.multiSelect && request.allowNone)
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        // keys in the order of the choices, not of the clicks
        ok = { onAnswer(DialogResult.Chosen(request.items.map { it.key }.filter { it in selected })) },
        okEnabled = ok,
    )
}

@Composable
private fun ChoiceText(item: ChoiceItem, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(item.title, style = MaterialTheme.typography.bodyLarge)
        item.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun formatNumber(d: Double): String =
    if (d == floor(d) && abs(d) < 1e15) d.toLong().toString() else d.toString()

@Composable
private fun NumberDialog(request: DialogRequest.Number, onAnswer: (DialogResult) -> Unit) {
    val count = (floor(request.max - request.min).toLong() + 1).coerceAtLeast(1)
    var value by remember(request) { mutableFloatStateOf(request.initial.toFloat()) }
    if (request.style == "slider" || count > MAX_WHEEL_ROWS) {
        Text(
            formatNumber(request.min + (value - request.min).roundToLong()),
            style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Slider(
            value = value,
            onValueChange = { value = it },
            valueRange = request.min.toFloat()..request.max.toFloat(),
            steps = if (count in 3..MAX_SLIDER_STEPS) (count - 2).toInt() else 0,
        )
    } else {
        NumberWheel(request.min, count.toInt(), (request.initial - request.min).roundToLong().toInt()) {
            value = (request.min + it).toFloat()
        }
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { onAnswer(DialogResult.Number((request.min + (value - request.min).roundToLong()).coerceIn(request.min, request.max))) },
    )
}

/** Vertical wheel of [count] numbers from [min]; the centred row is the value. */
@Composable
private fun NumberWheel(min: Double, count: Int, initialIndex: Int, onChange: (Int) -> Unit) {
    val rowHeight = 44.dp
    val state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val centre by remember { derivedStateOf { state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > 0) 1 else 0 } }
    val selected = if (state.isScrollInProgress) state.firstVisibleItemIndex else centre.coerceAtMost(count - 1)
    LaunchedEffect(selected) { onChange(selected) }
    Box(Modifier.fillMaxWidth().height(rowHeight * 5), contentAlignment = Alignment.Center) {
        val primary = MaterialTheme.colorScheme.primary
        Box(
            Modifier
                .fillMaxWidth()
                .height(rowHeight)
                .border(1.dp, primary.copy(alpha = 0.6f), neonShape(8.dp)),
        )
        LazyColumn(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state),
            contentPadding = PaddingValues(vertical = rowHeight * 2),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(count) { i ->
                Box(Modifier.height(rowHeight).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        formatNumber(min + i),
                        style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (i == selected) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(request: DialogRequest.TimePick, onAnswer: (DialogResult) -> Unit) {
    val initial = request.initial?.toLong() ?: 0L
    val state = rememberTimePickerState(
        initialHour = (initial / 3600 % 24).toInt(),
        initialMinute = (initial / 60 % 60).toInt(),
        is24Hour = DateFormat.is24HourFormat(LocalContext.current),
    )
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (request.style == "radial") TimePicker(state) else TimeInput(state)
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = { onAnswer(DialogResult.Number(state.hour * 3600.0 + state.minute * 60.0)) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(request: DialogRequest.DatePick, onAnswer: (DialogResult) -> Unit, firstDayOfWeek: java.time.DayOfWeek?) {
    // the picker works with UTC midnight of the shown date
    val initialDate = request.initial?.let { Instant.ofEpochSecond(it.toLong()).atZone(request.zone).toLocalDate() }
    val initialMillis = initialDate?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
    val mode = if (request.style == "calendar") DisplayMode.Picker else DisplayMode.Input
    val state = if (firstDayOfWeek == null) {
        rememberDatePickerState(initialSelectedDateMillis = initialMillis, initialDisplayMode = mode)
    } else {
        // the calendar takes the first day of the week from its locale
        remember(firstDayOfWeek) {
            DatePickerState(
                locale = app.flowpilot.settings.WeekStart.locale(java.util.Locale.getDefault(), firstDayOfWeek),
                initialSelectedDateMillis = initialMillis,
                initialDisplayMode = mode,
            )
        }
    }
    DatePicker(state, title = null, headline = null, showModeToggle = true, modifier = Modifier.heightIn(max = 520.dp))
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = {
            val millis = state.selectedDateMillis ?: return@Buttons
            val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
            onAnswer(DialogResult.Number(date.atStartOfDay(request.zone).toEpochSecond().toDouble()))
        },
        okEnabled = state.selectedDateMillis != null,
    )
}

@Composable
private fun DurationDialog(request: DialogRequest.DurationPick, onAnswer: (DialogResult) -> Unit) {
    val initial = request.initial ?: 0.0
    val total = abs(initial).toLong()
    var negative by remember { mutableStateOf(initial < 0 && request.signed) }
    var hours by remember { mutableStateOf((total / 3600).toString()) }
    var minutes by remember { mutableStateOf((total / 60 % 60).toString()) }
    var seconds by remember { mutableStateOf((total % 60).toString()) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun part(value: String, label: Int, onChange: (String) -> Unit) = OutlinedTextField(
            value = value,
            onValueChange = { v -> onChange(v.filter(Char::isDigit).take(6)) },
            label = { Text(stringResource(label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
            colors = fieldColors(),
            modifier = Modifier.width(92.dp),
        )
        part(hours, R.string.dialog_hours) { hours = it }
        part(minutes, R.string.dialog_minutes) { minutes = it }
        if (request.secondsPrecision) part(seconds, R.string.dialog_seconds) { seconds = it }
    }
    if (request.signed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = negative, onCheckedChange = { negative = it })
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.dialog_negative))
        }
    }
    Buttons(
        onCancel = { onAnswer(DialogResult.Cancelled) },
        ok = {
            val s = (hours.toLongOrNull() ?: 0) * 3600 + (minutes.toLongOrNull() ?: 0) * 60 +
                (if (request.secondsPrecision) seconds.toLongOrNull() ?: 0 else 0)
            onAnswer(DialogResult.Number(if (negative) -s.toDouble() else s.toDouble()))
        },
    )
}

@Composable
private fun FlowDialog(request: DialogRequest.FlowPick, choices: List<FlowChoice>?, onAnswer: (DialogResult) -> Unit) {
    when {
        choices == null -> Text(stringResource(R.string.dialog_loading))
        choices.isEmpty() -> Text(stringResource(R.string.dialog_no_flows))
        else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(choices, key = { "${it.flowId}/${it.beginningBlock}" }) { choice ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            onAnswer(DialogResult.Flow(choice.flowId, choice.title, choice.description, choice.beginningBlock, choice.beginningTitle))
                        }
                        .padding(vertical = 10.dp),
                ) {
                    Text(if (request.beginnings) choice.beginningTitle.orEmpty() else choice.title, style = MaterialTheme.typography.bodyLarge)
                    val second = if (request.beginnings) choice.title else choice.description
                    if (second.isNotEmpty()) Text(second, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
    Buttons(onCancel = { onAnswer(DialogResult.Cancelled) }, ok = null)
}

/** Dark field fill so text boxes stand out on the lighter dialog canvas. */
@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Neon.Tile,
    unfocusedContainerColor = Neon.Tile,
    errorContainerColor = Neon.Tile,
    unfocusedBorderColor = Neon.Unchecked.copy(alpha = 0.6f),
)

private const val MAX_WHEEL_ROWS = 100_000L
private const val MAX_SLIDER_STEPS = 1_000L
