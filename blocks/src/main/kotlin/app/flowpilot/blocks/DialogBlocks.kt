package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.FlowUris
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.TimeRule
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.withTimeoutOrNull

/** Text of an argument, or null if it is null (unset). */
internal fun BlockContext.text(id: String): String? = param(id).let { if (it == Value.Null) null else it.toText() }

/** Number of an argument, or null if it is null (unset); fails for values that are no number. */
internal fun BlockContext.number(id: String, label: String): Double? {
    val value = param(id)
    if (value == Value.Null) return null
    val n = value.toNumber()
    if (n.isNaN()) invalidArgument(label, "'${value.toText()}' is not a number")
    return n
}

/** Ids chosen in a CHOICES argument (fixed: choice ids; expression: an array or a single value). */
internal fun BlockContext.choiceIds(id: String): Set<String> = when (val value = param(id)) {
    Value.Null -> emptySet()
    is Value.Arr -> value.items.mapTo(LinkedHashSet()) { it.toText() }
    else -> setOf(value.toText())
}

internal fun BlockContext.origin() = UiOrigin(flow.id, flow.title, fiberUri, block.id)

internal val LINKIFY = ParamSpec(
    "linkify", "Linkify", ParamType.CHOICES,
    choices = listOf(Choice("web", "Web URLs"), Choice("email", "E-mail addresses"), Choice("phone", "Phone numbers")),
    help = "Make web URLs, e-mail addresses and/or phone numbers in the message clickable; default is none.",
)

/** Arguments every dialog block ends with, as in Automate. */
internal val DIALOG_TAIL = listOf(
    ParamSpec("timeout", "Timeout", ParamType.DURATION,
        help = "Time until the notification/dialog is cancelled automatically; may be late in power saving. Default is no timeout."),
    ParamSpec("channel", "Notification channel", ParamType.TEXT,
        help = "ID of the notification channel for the notification; default is the Flow channel.", picker = ParamPicker.CHANNEL),
    ParamSpec("showWindow", "Show window", ParamType.BOOLEAN, Value.FALSE,
        help = "Show the dialog window directly, without tapping the notification first. " +
            "Needs the \"appear on top\" privilege on Android 10+."),
)

internal val TITLE = ParamSpec("title", "Title", ParamType.TEXT, help = "Dialog title; default is no title.")

/** Base of all dialog blocks: shows [request] with timeout, channel and window options. */
abstract class DialogBlock(private val hosts: UiHosts) : BlockDefinition {
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION

    override fun summary(block: Block): String = block.paramText("title")?.let { "$displayName $it" } ?: displayName

    /** The dialog to show, built from the block's arguments. */
    abstract fun request(ctx: BlockContext): DialogRequest

    /** Assigns the outputs of an answer and picks the port. */
    abstract fun answer(ctx: BlockContext, result: DialogResult): Port

    /** Builds the request where that needs to wait (e.g. a scan); the default is [request]. */
    open suspend fun prepareRequest(ctx: BlockContext): DialogRequest = request(ctx)

    override suspend fun execute(ctx: BlockContext): Port {
        val request = prepareRequest(ctx)
        val timeout = ctx.number("timeout", "Timeout")
        if (timeout != null && timeout < 0) invalidArgument("Timeout", "must not be negative")
        val channel = ctx.text("channel")
        val showWindow = ctx.param("showWindow").truthy
        val origin = ctx.origin()
        val result = ctx.waitFor {
            if (timeout == null) {
                hosts.dialogs.show(origin, request, channel, showWindow)
            } else {
                withTimeoutOrNull((timeout * 1000).toLong()) { hosts.dialogs.show(origin, request, channel, showWindow) }
                    ?: DialogResult.Cancelled
            }
        }
        return if (result == DialogResult.Cancelled) Port.NO else answer(ctx, result)
    }
}

/** Dialog message: shows a message until the user dismisses it. */
class DialogMessageBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "interface.dialog_message"
    override val displayName = "Dialog message"
    override val description = "Shows a message. The fiber pauses until the user has dismissed the dialog or the timeout expired."
    override val kind = BlockKind.ACTION
    override val params = listOf(
        TITLE,
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Dialog message."),
        LINKIFY,
        ParamSpec("dismissButton", "Dismiss button", ParamType.TEXT, help = "Text in the dismiss button; default is \"Close\"."),
    ) + DIALOG_TAIL

    override fun request(ctx: BlockContext) = DialogRequest.Message(
        ctx.text("title"), ctx.text("message").orEmpty(), ctx.choiceIds("linkify"), ctx.text("dismissButton") ?: "Close",
    )

    override fun answer(ctx: BlockContext, result: DialogResult) = Port.OK

    override suspend fun execute(ctx: BlockContext): Port {
        super.execute(ctx)
        return Port.OK
    }
}

/** Dialog confirm?: shows a message; YES if the user confirms, NO if cancelled or timed out. */
class DialogConfirmBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "interface.dialog_confirm"
    override val displayName = "Dialog confirm?"
    override val description = "Shows a message and lets the user confirm. The fiber pauses until the user has " +
        "confirmed (YES), cancelled the dialog or the timeout expired (NO)."
    override val params = listOf(
        TITLE,
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Dialog message."),
        LINKIFY,
        ParamSpec("yesButton", "Yes button", ParamType.TEXT, help = "Text in the yes button; default is \"OK\"."),
        ParamSpec("noButton", "No button", ParamType.TEXT, help = "Text in the no button; default is \"Cancel\"."),
    ) + DIALOG_TAIL

    override fun request(ctx: BlockContext) = DialogRequest.Confirm(
        ctx.text("title"), ctx.text("message").orEmpty(), ctx.choiceIds("linkify"),
        ctx.text("yesButton") ?: "OK", ctx.text("noButton") ?: "Cancel",
    )

    override fun answer(ctx: BlockContext, result: DialogResult) = Port.YES
}

/** Dialog input?: lets the user enter text, checked against a regular expression. */
class DialogInputBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "interface.dialog_input"
    override val displayName = "Dialog input?"
    override val description = "Lets the user enter text. The fiber pauses until the user has entered text (YES), " +
        "cancelled the dialog or the timeout expired (NO). The result is always text, also for number input types."
    override val params = listOf(
        TITLE,
        ParamSpec("inputType", "Input type", ParamType.CHOICE, Value.Text(InputTypes.TEXT),
            choices = InputTypes.ALL.map { (id, label) -> Choice(id, label) },
            help = "Keyboard layout, allowed characters and capitalization; default is a single row of text."),
        ParamSpec("regex", "Regular expression", ParamType.TEXT,
            help = "Only allow text matching this regular expression; default is (?s).+ (one or more characters). Use (?s).* to allow empty text."),
        ParamSpec("hint", "Hint", ParamType.TEXT, help = "Example text shown while the field is empty."),
        ParamSpec("prefill", "Pre-populate", ParamType.TEXT, help = "Initial text."),
        ParamSpec("suggestions", "Suggestions", ParamType.ANY, help = "Array of auto-complete suggestions."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("text", "Text entered"))

    override fun request(ctx: BlockContext): DialogRequest {
        val pattern = ctx.text("regex") ?: DEFAULT_PATTERN
        val valid = runCatching { Regex(pattern) }
        if (valid.isFailure) invalidArgument("Regular expression", valid.exceptionOrNull()?.message ?: "invalid")
        val type = ctx.text("inputType") ?: InputTypes.TEXT
        if (InputTypes.ALL.none { it.first == type }) invalidArgument("Input type", "unknown input type '$type'")
        val suggestions = when (val s = ctx.param("suggestions")) {
            Value.Null -> emptyList()
            is Value.Arr -> s.items.map { it.toText() }
            is Value.Dict -> s.entries.values.map { it.toText() }
            else -> listOf(s.toText())
        }
        return DialogRequest.Input(ctx.text("title"), type, pattern, ctx.text("hint"), ctx.text("prefill"), suggestions)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("text", Value.Text((result as DialogResult.Text).text))
        return Port.YES
    }

    companion object {
        const val DEFAULT_PATTERN = "(?s).+"
    }
}

/** Dialog choice?: lets the user select one or several of a list of choices. */
class DialogChoiceBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "interface.dialog_choice"
    override val displayName = "Dialog choice?"
    override val description = "Lets the user select from a list of choices. The fiber pauses until the user has made " +
        "a choice (YES), cancelled the dialog or the timeout expired (NO). Choices come from an array (keys are the " +
        "indices) or a dictionary (keys are its keys). The output is always an array, e.g. selected[0]."
    override val params = listOf(
        TITLE,
        ParamSpec("titles", "Choice titles", ParamType.ANY, help = "Array or dictionary with the title of each choice."),
        ParamSpec("descriptions", "Choice descriptions", ParamType.ANY,
            help = "Array of equal size, or dictionary with the same keys, with the second line of each choice."),
        ParamSpec("preselect", "Pre-select", ParamType.ANY, help = "Array with the indices/keys of pre-selected choices."),
        ParamSpec("multiSelect", "Multi-select", ParamType.BOOLEAN, Value.FALSE, help = "Allow selecting several choices."),
        ParamSpec("noSelection", "No selection", ParamType.BOOLEAN, Value.FALSE,
            help = "Allow selecting nothing; only for multiple choice."),
        ParamSpec("sort", "Sort", ParamType.BOOLEAN, Value.TRUE, help = "Show the choices in alphabetical order."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("selected", "Selected indices/keys", "Array with the selected indices or keys."))

    override fun request(ctx: BlockContext): DialogRequest {
        val titles = ctx.param("titles")
        val descriptions = ctx.param("descriptions")
        val items = when (titles) {
            Value.Null -> emptyList()
            is Value.Arr -> titles.items.mapIndexed { i, t ->
                val d = (descriptions as? Value.Arr)?.items?.getOrNull(i)
                ChoiceItem(Value.of(i), t.toText(), d?.takeIf { it != Value.Null }?.toText())
            }
            is Value.Dict -> titles.entries.map { (key, t) ->
                val d = (descriptions as? Value.Dict)?.entries?.get(key)
                ChoiceItem(Value.Text(key), t.toText(), d?.takeIf { it != Value.Null }?.toText())
            }
            else -> listOf(
                ChoiceItem(Value.ZERO, titles.toText(), descriptions.takeIf { it != Value.Null && it !is Value.Arr && it !is Value.Dict }?.toText()),
            )
        }
        val preselected = when (val p = ctx.param("preselect")) {
            Value.Null -> emptyList()
            is Value.Arr -> p.items.toList()
            else -> listOf(p)
        }
        val keys = items.map { it.key }
        val pre = preselected.mapNotNull { wanted -> keys.firstOrNull { sameKey(it, wanted) } }
        return DialogRequest.Choice(
            ctx.text("title"), items, pre,
            multiSelect = ctx.param("multiSelect").truthy,
            allowNone = ctx.param("noSelection").truthy,
            sort = ctx.param("sort").truthy,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("selected", Value.Arr((result as DialogResult.Chosen).keys.toMutableList()))
        return Port.YES
    }

    private fun sameKey(key: Value, wanted: Value): Boolean = when (key) {
        is Value.Num -> wanted.toNumber() == key.value
        else -> wanted.toText() == key.toText()
    }
}

/** Dialog number?: lets the user select a number within a range. */
class DialogNumberBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "interface.dialog_number"
    override val displayName = "Dialog number?"
    override val description = "Lets the user select a number within a range. The fiber pauses until the user has " +
        "selected a number (YES), cancelled the dialog or the timeout expired (NO). For keyboard entry use Dialog input? " +
        "with a number input type."
    override val params = listOf(
        TITLE,
        ParamSpec("style", "Style", ParamType.CHOICE, Value.Text("wheel"),
            choices = listOf(Choice("wheel", "Wheel"), Choice("slider", "Slider")), help = "Style of the dialog; default is Wheel."),
        ParamSpec("min", "Minimum value", ParamType.NUMBER, Value.ZERO, help = "Default is 0."),
        ParamSpec("max", "Maximum value", ParamType.NUMBER, Value.of(999), help = "Default is 999."),
        ParamSpec("initial", "Initial value", ParamType.NUMBER, help = "Default is the minimum value."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("value", "Selected value"))

    override fun request(ctx: BlockContext): DialogRequest {
        val min = ctx.number("min", "Minimum value") ?: 0.0
        val max = ctx.number("max", "Maximum value") ?: 999.0
        if (max < min) invalidArgument("Maximum value", "is less than the minimum value")
        val initial = (ctx.number("initial", "Initial value") ?: min).coerceIn(min, max)
        return DialogRequest.Number(ctx.text("title"), ctx.text("style") ?: "wheel", min, max, initial)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("value", Value.Num((result as DialogResult.Number).value))
        return Port.YES
    }
}

/** Time pick?: lets the user choose a time of day (seconds past midnight). */
class TimePickBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "date_time.time_pick"
    override val displayName = "Time pick?"
    override val description = "Lets the user choose a time of day. The fiber pauses until the user has chosen a time " +
        "(YES), cancelled the dialog or the timeout expired (NO). The result is seconds past midnight; combine " +
        "date and time with the timeMerge function."
    override val category = BlockCategory.DATE_TIME
    override val params = listOf(
        TITLE,
        ParamSpec("style", "Style", ParamType.CHOICE, Value.Text("keypad"),
            choices = listOf(Choice("keypad", "Keypad"), Choice("radial", "Radial")), help = "Style of the dialog; default is Keypad."),
        ParamSpec("initial", "Initial time of day", ParamType.DURATION, help = "Initially entered time, seconds past midnight."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("time", "Picked time of day", "Seconds past midnight."))

    override fun request(ctx: BlockContext): DialogRequest {
        val initial = ctx.number("initial", "Initial time of day")
        if (initial != null && (initial < 0 || initial >= TimeRule.SECONDS_PER_DAY)) {
            invalidArgument("Initial time of day", "must be 0 to 86399 seconds")
        }
        return DialogRequest.TimePick(ctx.text("title"), ctx.text("style") ?: "keypad", initial)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("time", Value.Num((result as DialogResult.Number).value))
        return Port.YES
    }
}

/** Date pick?: lets the user choose a date (midnight of that date in the current time zone). */
class DatePickBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "date_time.date_pick"
    override val displayName = "Date pick?"
    override val description = "Lets the user choose a date. The fiber pauses until the user has chosen a date (YES), " +
        "cancelled the dialog or the timeout expired (NO). The result is midnight of the chosen date in the current " +
        "time zone; combine date and time with the timeMerge function."
    override val category = BlockCategory.DATE_TIME
    override val params = listOf(
        TITLE,
        ParamSpec("style", "Style", ParamType.CHOICE, Value.Text("keypad"),
            choices = listOf(Choice("keypad", "Keypad"), Choice("calendar", "Calendar")), help = "Style of the dialog; default is Keypad."),
        ParamSpec("initial", "Initial date", ParamType.NUMBER, help = "Unix timestamp of the initially entered date."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("date", "Picked date", "Unix timestamp of midnight of the chosen date."))

    override fun request(ctx: BlockContext) = DialogRequest.DatePick(
        ctx.text("title"), ctx.text("style") ?: "keypad", ctx.number("initial", "Initial date"), ctx.settings.zone,
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("date", Value.Num((result as DialogResult.Number).value))
        return Port.YES
    }
}

/** Duration pick?: lets the user choose a duration in seconds. */
class DurationPickBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "date_time.duration_pick"
    override val displayName = "Duration pick?"
    override val description = "Lets the user choose a duration. The fiber pauses until the user has chosen a duration " +
        "(YES), cancelled the dialog or the timeout expired (NO)."
    override val category = BlockCategory.DATE_TIME
    override val params = listOf(
        TITLE,
        ParamSpec("seconds", "Seconds precision", ParamType.BOOLEAN, Value.FALSE, help = "Show a field for seconds."),
        ParamSpec("signed", "Signed", ParamType.BOOLEAN, Value.FALSE, help = "Allow a negative duration."),
        ParamSpec("initial", "Initial duration", ParamType.DURATION, help = "Initially entered duration."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("duration", "Duration", "Chosen duration in seconds."))

    override fun request(ctx: BlockContext) = DialogRequest.DurationPick(
        ctx.text("title"), ctx.param("seconds").truthy, ctx.param("signed").truthy, ctx.number("initial", "Initial duration"),
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        ctx.setOutput("duration", Value.Num((result as DialogResult.Number).value))
        return Port.YES
    }
}

/** Flow pick?: lets the user choose a flow; the URI has no beginning (for Flow stop). */
class FlowPickBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "flow.flow_pick"
    override val displayName = "Flow pick?"
    override val description = "Lets the user choose a flow. The fiber pauses until the user has chosen a flow (YES), " +
        "cancelled the dialog or the timeout expired (NO). The Flow URI has no beginning block and can be used with Flow stop."
    override val category = BlockCategory.FLOW
    override val params = DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("flowUri", "Flow URI"),
        OutputSpec("flowTitle", "Flow title"),
        OutputSpec("flowDescription", "Flow description"),
    )

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.FlowPick(null, beginnings = false)

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val flow = result as DialogResult.Flow
        ctx.setOutput("flowUri", Value.Text(FlowUris.flow(flow.flowId)))
        ctx.setOutput("flowTitle", Value.Text(flow.title))
        ctx.setOutput("flowDescription", Value.Text(flow.description))
        return Port.YES
    }
}

/** Flow beginning pick?: lets the user choose a flow and a Flow beginning (for Flow start). */
class FlowBeginningPickBlock(hosts: UiHosts) : DialogBlock(hosts) {
    override val typeId = "flow.flow_beginning_pick"
    override val displayName = "Flow beginning pick?"
    override val description = "Lets the user choose a flow and one of its Flow beginning blocks. The fiber pauses " +
        "until the user has chosen (YES), cancelled the dialog or the timeout expired (NO). The Flow URI names the " +
        "beginning and can be used with Flow start. Hidden beginnings are not offered."
    override val category = BlockCategory.FLOW
    override val params = DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("flowUri", "Flow URI"),
        OutputSpec("flowTitle", "Flow title"),
        OutputSpec("flowDescription", "Flow description"),
        OutputSpec("beginningTitle", "Beginning title"),
    )

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.FlowPick(null, beginnings = true)

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val flow = result as DialogResult.Flow
        val beginning = flow.beginningBlock ?: invalidArgument("Flow URI", "no beginning chosen")
        ctx.setOutput("flowUri", Value.Text(FlowUris.beginning(flow.flowId, beginning)))
        ctx.setOutput("flowTitle", Value.Text(flow.title))
        ctx.setOutput("flowDescription", Value.Text(flow.description))
        ctx.setOutput("beginningTitle", Value.of(flow.beginningTitle))
        return Port.YES
    }
}
