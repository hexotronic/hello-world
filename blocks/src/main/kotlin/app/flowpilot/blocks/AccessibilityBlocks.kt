package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.w3c.dom.Element

private val CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

/** XPath of Interact when none is given: the element with input focus. */
internal const val FOCUSED_XPATH = "//*[@android:focused='true']"

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private val UI_PACKAGE = ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE,
    help = "Package of the app whose UI to use; default is the active window, whichever app it belongs to.")

private val UI_DISPLAY = ParamSpec("displayId", "Display id", ParamType.NUMBER, Value.ZERO,
    help = "Id of the display, see Display query; default is 0, the primary display.")

private val UI_SCHEMA = ParamSpec("schema", "Schema", ParamType.CHOICE, Value.Text(UiSchema.ACTIVE_WINDOW.id),
    choices = UiSchema.entries.map { Choice(it.id, it.label) },
    help = "Structure of the UI XML document: the view tree of the active window, or all windows of the display " +
        "as <display><window><layout>…</layout></window></display>.")

private val UI_STRICT = ParamSpec("strict", "Strict", ParamType.BOOLEAN, Value.FALSE,
    help = "Fail instead of evaluating when parts of the layout are unavailable; otherwise they are <omitted/> elements.")

private fun BlockContext.uiQuery(): UiQuery {
    val id = text("schema")
    val schema = UiSchema.of(id) ?: invalidArgument("Schema", "unknown schema '$id'")
    return UiQuery(
        schema,
        argText("package"),
        number("displayId", "Display id")?.toInt() ?: 0,
        param("strict").truthy,
    )
}

private data class UiQuery(val schema: UiSchema, val packageName: String?, val displayId: Int, val strict: Boolean) {
    fun document(host: AccessibilityHost): UiDocument? =
        host.snapshot(schema, packageName, displayId, strict)?.let { UiXml.document(it) }
}

// ---------------------------------------------------------------- Interact

/** Interact: performs an action on a UI element, or a global action like Back or Home. */
class InteractBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    private val whenAppeared = ProceedMode("when_appeared", "When UI element appeared",
        "Pause until the XPath expression selects an element after the UI changed.")
    override val typeId = "interface.interact"
    override val displayName = "Interact"
    override val description = "Performs an action on a UI element of the screen, or a global action like Back. YES " +
        "when done, NO when the action failed or no element matched. Global actions ignore XPath, package and display. " +
        "The XPath expression is evaluated on the UI XML document with the root as context node; attributes are in the " +
        "android namespace, e.g. //*[@android:text='OK'] or //*[@android:id='com.example:id/send']. Use Inspect layout " +
        "to see the document."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenAppeared)
    override val permissions = listOf(AccessibilityPermissions.service)
    override val notice = "Needs FlowPilot's accessibility service. Apps can hide parts of their UI from it."
    override val params = listOf(
        ParamSpec("action", "Action", ParamType.CHOICE, Value.Text(NodeAction.INSPECT.id),
            choices = ACTION_CHOICES, help = "What to do; default is Inspect, which only reads the element."),
        ParamSpec("xpath", "XPath expression", ParamType.TEXT,
            help = "Selects the UI element; the first match is used. Default is the element with input focus."),
        UI_SCHEMA,
        UI_PACKAGE,
        UI_DISPLAY,
        UI_STRICT,
        ParamSpec("argX", "ArgX", ParamType.ANY,
            help = "Set text: the text. Set selection: start. Set progress: value. Scroll to position: row. Move " +
                "window: x. Granularity: 1 character, 2 word, 4 line, 8 paragraph, 16 page. HTML element: kind, default " +
                "INPUT. Press and hold: seconds."),
        ParamSpec("argY", "ArgY", ParamType.ANY,
            help = "Set selection: end. Scroll to position: column. Move window: y. Granularity: extend the selection (true)."),
    )
    override val outputs = listOf(OutputSpec("content", "Inspected content",
        "Text of the element, else its content description; null if it has neither."))

    override fun summary(block: Block): String {
        val id = block.paramText("action") ?: NodeAction.INSPECT.id
        val label = ACTION_CHOICES.firstOrNull { it.id == id }?.label ?: id
        return block.paramText("xpath")?.let { "$label $it" } ?: label
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val id = ctx.text("action") ?: NodeAction.INSPECT.id
        GlobalAction.entries.firstOrNull { it.id == id }?.let { return if (host.performGlobal(it)) Port.YES else Port.NO }
        val action = NodeAction.entries.firstOrNull { it.id == id } ?: invalidArgument("Action", "unknown action '$id'")
        val xpath = ctx.argText("xpath") ?: FOCUSED_XPATH
        val query = ctx.uiQuery()

        fun find(): Pair<UiDocument, Element>? {
            val doc = query.document(host) ?: return null
            val element = UiXml.select(doc, xpath) ?: return null
            return doc to element
        }

        val found = if (ctx.proceed == whenAppeared.id) {
            ctx.waitFor { host.layoutChanges(query.packageName).map { find() }.first { it != null } }
        } else {
            find()
        } ?: return Port.NO
        val (doc, element) = found
        ctx.setOutput("content", Value.of(UiXml.content(element)))
        if (action == NodeAction.INSPECT) return Port.YES
        val view = doc.view(element) ?: return Port.NO
        return if (host.perform(view, action, ctx.param("argX"), ctx.param("argY"))) Port.YES else Port.NO
    }

    companion object {
        val ACTION_CHOICES = NodeAction.entries.map { Choice(it.id, it.label) } +
            GlobalAction.entries.map { Choice(it.id, "${it.label} (global)") }
    }
}

/** Inspect layout: evaluates an XPath expression on the UI of the screen. */
class InspectLayoutBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_layout_changed", "When UI layout changed",
        "Pause until the UI changed, then evaluate.")
    override val typeId = "interface.inspect_layout"
    override val displayName = "Inspect layout"
    override val description = "Evaluates an XPath expression on the UI XML document of the screen. YES if the result " +
        "is a number, a text, true, an element or a non-empty node-set, else NO. Elements are given as XML, so '.' " +
        "returns the whole document."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val permissions = listOf(AccessibilityPermissions.service)
    override val notice = "Needs FlowPilot's accessibility service. Apps can hide parts of their UI from it."
    override val params = listOf(
        ParamSpec("xpath", "XPath expression", ParamType.TEXT, Value.Text("."),
            help = "Evaluated with the root as context node; default is '.', the whole document."),
        ParamSpec("resultType", "Result type", ParamType.CHOICE, Value.Text(XPathResultType.NODE.id),
            choices = XPathResultType.entries.map { Choice(it.id, it.label) }, help = "Type of the result; default is Node."),
        UI_SCHEMA,
        UI_PACKAGE,
        UI_DISPLAY,
        UI_STRICT,
    )
    override val outputs = listOf(OutputSpec("result", "Result",
        "Number, text or boolean; an element as XML text, a node-set as array of them."))

    override fun summary(block: Block) = block.paramText("xpath")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val xpath = ctx.argText("xpath") ?: "."
        val typeId = ctx.text("resultType") ?: XPathResultType.NODE.id
        val type = XPathResultType.entries.firstOrNull { it.id == typeId } ?: invalidArgument("Result type", "unknown type '$typeId'")
        val query = ctx.uiQuery()
        if (ctx.proceed == whenChanged.id) ctx.waitFor { host.layoutChanges(query.packageName).first() }
        val doc = query.document(host)
        val result = doc?.let { UiXml.evaluate(it, xpath, type) }
        ctx.setOutput("result", UiXml.toValue(result))
        return if (UiXml.found(result) == true) Port.YES else Port.NO
    }
}

/** Inspect text edit: awaits a change in a text field of any app. */
class InspectTextEditBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.inspect_text_edit"
    override val displayName = "Inspect text edit"
    override val description = "Awaits a text change, selection change or focus in a text field of any app, then " +
        "proceeds with its content. Password fields give no text."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(
        ParamSpec("inputTypes", "Input type", ParamType.CHOICES, choices = TextFieldKind.entries.map { Choice(it.id, it.label) },
            help = "Kinds of text fields to watch; a kind includes its sub-kinds (Text includes E-mail address). None checked = any."),
        UI_PACKAGE.copy(help = "Package of the app; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("after", "Text after", "Content of the field now."),
        OutputSpec("before", "Text before", "Content before the change; null if unknown."),
        OutputSpec("selectionStart", "Selection start"),
        OutputSpec("selectionEnd", "Selection end"),
        OutputSpec("maxLength", "Max length", "Maximum length of the content; null if none."),
        OutputSpec("inputType", "Input type", "Kind of the field, e.g. \"email\"; null if unknown."),
        OutputSpec("package", "Package"),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val kinds = ctx.choiceIds("inputTypes").map { id ->
            TextFieldKind.entries.firstOrNull { it.id == id } ?: invalidArgument("Input type", "unknown type '$id'")
        }
        val pkg = ctx.argText("package")
        val edit = ctx.waitFor {
            host.textEdits().first { e ->
                (pkg == null || e.packageName == pkg) && (kinds.isEmpty() || kinds.any { it.matches(e.inputType) })
            }
        }
        ctx.setOutput("after", Value.of(edit.after))
        ctx.setOutput("before", Value.of(edit.before))
        ctx.setOutput("selectionStart", Value.of(edit.selectionStart))
        ctx.setOutput("selectionEnd", Value.of(edit.selectionEnd))
        ctx.setOutput("maxLength", edit.maxLength?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("inputType", Value.of(TextFieldKind.of(edit.inputType)?.id))
        ctx.setOutput("package", Value.of(edit.packageName))
        return Port.OK
    }
}

/** Interact touch: dispatches a click, swipe or zoom gesture on the touchscreen. */
class InteractTouchBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.interact_touch"
    override val displayName = "Interact touch"
    override val description = "Performs a touchscreen gesture, as if the user did it. YES when it completed, NO when " +
        "it was cancelled, e.g. by a real touch. Coordinates are in percent of the display, 0 is left or top."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(
        ParamSpec("gesture", "Gesture", ParamType.CHOICE, Value.Text(TouchKind.CLICK.id),
            choices = TouchKind.entries.map { Choice(it.id, it.label) }, help = "Gesture to perform; default is Click."),
        ParamSpec("x0", "X0", ParamType.NUMBER, Value.of(50), unit = "%", help = "Start, or the point of a click; default 50."),
        ParamSpec("y0", "Y0", ParamType.NUMBER, Value.of(50), unit = "%", help = "Start, or the point of a click; default 50."),
        ParamSpec("x1", "X1", ParamType.NUMBER, Value.of(50), unit = "%",
            help = "End of a swipe; the second finger of a zoom. Default 50."),
        ParamSpec("y1", "Y1", ParamType.NUMBER, Value.of(50), unit = "%",
            help = "End of a swipe; the second finger of a zoom. Default 50."),
        ParamSpec("speed", "Speed", ParamType.NUMBER, unit = "dp/s",
            help = "Speed of a swipe or zoom; default 1000 for a swipe, 250 for a zoom."),
        UI_DISPLAY,
    )

    override fun summary(block: Block): String {
        val id = block.paramText("gesture") ?: TouchKind.CLICK.id
        return "Touch " + (TouchKind.entries.firstOrNull { it.id == id }?.label?.lowercase() ?: id)
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val id = ctx.text("gesture") ?: TouchKind.CLICK.id
        val kind = TouchKind.entries.firstOrNull { it.id == id } ?: invalidArgument("Gesture", "unknown gesture '$id'")
        fun coord(name: String, label: String): Double {
            val v = ctx.number(name, label) ?: 50.0
            if (v < 0 || v > 100) invalidArgument(label, "must be between 0 and 100")
            return v
        }
        val speed = ctx.number("speed", "Speed")
        if (speed != null && speed <= 0) invalidArgument("Speed", "must be greater than 0")
        val gesture = TouchGesture(
            kind, coord("x0", "X0"), coord("y0", "Y0"), coord("x1", "X1"), coord("y1", "Y1"), speed,
            ctx.number("displayId", "Display id")?.toInt() ?: 0,
        )
        return if (ctx.waitFor { host.gesture(gesture) }) Port.YES else Port.NO
    }
}

// ---------------------------------------------------------------- Keys

private val MODIFIER_CHOICES = KeyFilter.MODIFIERS.map { (id, label) -> Choice(id, label) }

private fun BlockContext.metaMask(id: String, label: String, table: List<Triple<String, String, Int>>) =
    choiceIds(id).fold(0) { acc, c -> acc or (table.firstOrNull { it.first == c }?.third ?: invalidArgument(label, "unknown value '$c'")) }

/** Key codes of a block argument: a number, an array of numbers, or null for any. */
internal fun keyCodes(value: Value, label: String): Set<Int> {
    val items = when (value) {
        Value.Null -> return emptySet()
        is Value.Arr -> value.items
        else -> listOf(value)
    }
    return items.mapTo(LinkedHashSet()) { v ->
        val n = v.toNumber()
        if (n.isNaN() || n < 0) invalidArgument(label, "'${v.toText()}' is no key code")
        n.toInt()
    }
}

/** Key pressed: awaits a hardware key being pressed (YES) or released (UP). */
class KeyPressedBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.key_pressed"
    override val displayName = "Key pressed"
    override val description = "Awaits a hardware key event: proceeds through YES when a key was pressed down, UP when " +
        "it was released. Key codes are Android's KEYCODE values, e.g. 24 volume up, 25 volume down, 79 headset hook."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.YES, Port.UP)
    override val permissions = listOf(AccessibilityPermissions.service)
    override val notice = "Some keys never reach accessibility services, e.g. Power, and on many devices volume keys " +
        "while the screen is off."
    override val params = listOf(
        ParamSpec("keyCodes", "Key codes", ParamType.ANY, help = "Key code or array of key codes to await; default is any key."),
        ParamSpec("modifiers", "Modifiers", ParamType.CHOICES, choices = MODIFIER_CHOICES,
            help = "Modifier keys that must be held; none checked = any."),
        ParamSpec("flags", "Flags", ParamType.CHOICES, choices = KeyFilter.FLAGS.map { (id, label) -> Choice(id, label) },
            help = "Flags the key event must have; none checked = any."),
        ParamSpec("consume", "Consume", ParamType.BOOLEAN, Value.FALSE,
            help = "Keep the matching key event from the app in front and the system."),
    )
    override val outputs = listOf(
        OutputSpec("keyCode", "Key code"),
        OutputSpec("modifiers", "Modifiers", "Bits of the modifier keys held (KeyEvent META_* values)."),
        OutputSpec("unicode", "Unicode character", "Code point the key produces; null if none."),
        OutputSpec("dead", "Dead character", "Code point of an accent key that combines with the next one; null if none."),
    )

    override fun summary(block: Block) = block.paramText("keyCodes")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val filter = KeyFilter(
            keyCodes(ctx.param("keyCodes"), "Key codes"),
            ctx.metaMask("modifiers", "Modifiers", KeyFilter.MODIFIERS),
            ctx.metaMask("flags", "Flags", KeyFilter.FLAGS),
            ctx.param("consume").truthy,
        )
        val key = ctx.waitFor { host.awaitKey(filter) }
        ctx.setOutput("keyCode", Value.of(key.keyCode))
        ctx.setOutput("modifiers", Value.of(key.meta))
        ctx.setOutput("unicode", key.unicode?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("dead", key.dead?.let { Value.of(it) } ?: Value.Null)
        return if (key.down) Port.YES else Port.UP
    }
}

/** Key send: sends a key event to the focused text field. */
class KeySendBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.key_send"
    override val displayName = "Key send"
    override val description = "Sends a key event to the focused text field of any app. OK when sent, NO when no text " +
        "field has input focus. Uses the accessibility service's input connection (Android 13+)."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.NO)
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(
        ParamSpec("action", "Action", ParamType.CHOICE, Value.Text(KeySendAction.DOWN_UP.id),
            choices = KeySendAction.entries.map { Choice(it.id, it.label) }, help = "Which events to send; default is Down & up."),
        ParamSpec("keyCode", "Key code", ParamType.NUMBER, help = "Android KEYCODE value, e.g. 66 Enter, 67 Delete."),
        ParamSpec("modifiers", "Modifiers", ParamType.CHOICES, choices = MODIFIER_CHOICES, help = "Modifier keys to hold; default none."),
    )

    override fun summary(block: Block) = block.paramText("keyCode")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val id = ctx.text("action") ?: KeySendAction.DOWN_UP.id
        val action = KeySendAction.entries.firstOrNull { it.id == id } ?: invalidArgument("Action", "unknown action '$id'")
        val code = ctx.number("keyCode", "Key code")?.toInt() ?: invalidArgument("Key code", "is required")
        if (code < 0) invalidArgument("Key code", "must not be negative")
        val meta = ctx.metaMask("modifiers", "Modifiers", KeyFilter.MODIFIERS)
        return if (host.sendKey(action, code, meta)) Port.OK else Port.NO
    }
}

/** Key send characters: types text into the focused text field. */
class KeySendCharactersBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.key_send_characters"
    override val displayName = "Key send characters"
    override val description = "Types characters into the focused text field of any app, at the cursor. OK when sent, " +
        "NO when no text field has input focus. Uses the accessibility service's input connection (Android 13+). To " +
        "replace the whole text use Interact with Set text."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.NO)
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(ParamSpec("characters", "Characters", ParamType.TEXT, help = "Text to type."))

    override fun summary(block: Block) = block.paramText("characters")?.let { "Type $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val text = ctx.text("characters").orEmpty()
        if (text.isEmpty()) return Port.OK
        return if (host.sendText(text)) Port.OK else Port.NO
    }
}

// ---------------------------------------------------------------- Events

/** Accessibility button: awaits a click of the accessibility button or shortcut. */
class AccessibilityButtonBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.accessibility_button"
    override val displayName = "Accessibility button"
    override val description = "Awaits a click of the accessibility button in the navigation bar, or the floating " +
        "accessibility button, assigned to FlowPilot."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AccessibilityPermissions.button)
    override val notice = "Assign the accessibility button to “FlowPilot button” in Android's accessibility settings."
    override val params = listOf(UI_DISPLAY)

    override suspend fun execute(ctx: BlockContext): Port {
        val display = ctx.number("displayId", "Display id")?.toInt() ?: 0
        ctx.waitFor { hosts.ui.accessibilityButtonClicks(display).first() }
        return Port.OK
    }
}

/** Fingerprint gesture: awaits a swipe on the fingerprint sensor. */
class FingerprintGestureBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.fingerprint_gesture"
    override val displayName = "Fingerprint gesture"
    override val description = "Awaits a swipe on the fingerprint sensor. Only sensors that support gestures, " +
        "usually on the back of the device."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(
        ParamSpec("gestures", "Gestures", ParamType.CHOICES, choices = FingerprintGesture.entries.map { Choice(it.id, it.label) },
            help = "Gestures to await; none checked = any."),
    )
    override val outputs = listOf(OutputSpec("gesture", "Gesture performed", "1 right, 2 left, 4 up, 8 down."))

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val wanted = ctx.choiceIds("gestures").map { id ->
            FingerprintGesture.entries.firstOrNull { it.id == id } ?: invalidArgument("Gestures", "unknown gesture '$id'")
        }
        val g = ctx.waitFor { host.fingerprintGestures().first { wanted.isEmpty() || it in wanted } }
        ctx.setOutput("gesture", Value.of(g.value))
        return Port.OK
    }
}

/** Toast posted: awaits a toast message of any app. */
class ToastPostedBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.toast_posted"
    override val displayName = "Toast posted"
    override val description = "Awaits a toast message of any app. Toasts with a custom view have no message."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AccessibilityPermissions.service)
    override val params = listOf(
        UI_PACKAGE.copy(help = "Package of the app that shows the toast; default is any."),
        ParamSpec("message", "Message", ParamType.TEXT, help = "Message to match, may contain * and ?; default is any."),
    )
    override val outputs = listOf(OutputSpec("package", "Package"), OutputSpec("message", "Message"))

    override fun summary(block: Block) =
        (block.paramText("message") ?: block.paramText("package"))?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = hosts.ui
        host.checkAccess()
        val pkg = ctx.argText("package")
        val message = ctx.argText("message")
        val toast = ctx.waitFor {
            host.toasts().first { (pkg == null || it.packageName == pkg) && (message == null || globMatches(message, it.message)) }
        }
        ctx.setOutput("package", Value.of(toast.packageName))
        ctx.setOutput("message", Value.of(toast.message))
        return Port.OK
    }
}

// ---------------------------------------------------------------- Window states

/** A decision on a window state of the accessibility service: Immediately or When changed. */
abstract class WindowStateBlock(protected val hosts: AccessibilityHosts) : BlockDefinition {
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CHANGED)
    override val permissions = listOf(AccessibilityPermissions.service)

    abstract val stateLabel: String

    abstract fun state(): Boolean

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        fun current() = listOf(CurrentValue(stateLabel, runCatching { hosts.ui.checkAccess(); state() }.getOrNull()?.let { if (it) "Yes" else "No" }))
        emit(current())
        hosts.ui.windowChanges().collect { emit(current()) }
    }.catch { emit(listOf(CurrentValue(stateLabel, null))) }

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.ui.checkAccess()
        if (ctx.proceed == CHANGED.id) {
            val initial = state()
            ctx.waitFor { hosts.ui.windowChanges().first { state() != initial } }
        }
        return if (state()) Port.YES else Port.NO
    }
}

/** Software keyboard visible?: checks or awaits the on-screen keyboard. */
class SoftwareKeyboardVisibleBlock(hosts: AccessibilityHosts) : WindowStateBlock(hosts) {
    override val typeId = "interface.software_keyboard_visible"
    override val displayName = "Software keyboard visible?"
    override val description = "Checks whether the on-screen keyboard is shown (YES) or not (NO), or awaits a change. " +
        "Android 11+."
    override val stateLabel = "Keyboard shown"
    override fun state() = hosts.ui.softKeyboardVisible()
}

/** Split-screen mode enabled?: checks or awaits split-screen. */
class SplitScreenModeEnabledBlock(hosts: AccessibilityHosts) : WindowStateBlock(hosts) {
    override val typeId = "interface.split_screen_mode_enabled"
    override val displayName = "Split-screen mode enabled?"
    override val description = "Checks whether two apps are shown in split-screen (YES) or not (NO), or awaits a change."
    override val stateLabel = "Split-screen"
    override fun state() = hosts.ui.splitScreen()
}

/** Fullscreen: awaits apps hiding or showing the system bars. */
class FullscreenBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.fullscreen"
    override val displayName = "Fullscreen"
    override val description = "Awaits fullscreen being activated (YES) or deactivated (NO), i.e. the app in front " +
        "hiding or showing the system bars."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val permissions = listOf(AppPermissions.overlay)
    override val params = listOf(
        ParamSpec("visibility", "Visibility", ParamType.CHOICE, Value.Text("any"),
            choices = listOf(
                Choice("any", "Any bar hidden"),
                Choice("status_bar", "Status bar hidden"),
                Choice("navigation_bar", "Navigation bar hidden"),
                Choice("both", "Both bars hidden"),
            ),
            help = "Which bars must be hidden for fullscreen; default is any of them."),
    )

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = hosts.bars.barStates().map { s ->
        listOf(
            CurrentValue("Status bar", if (s.statusBarVisible) "Shown" else "Hidden"),
            CurrentValue("Navigation bar", if (s.navigationBarVisible) "Shown" else "Hidden"),
        )
    }.catch { emit(listOf(CurrentValue("Status bar", null), CurrentValue("Navigation bar", null))) }

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("visibility") ?: "any"
        val full: (BarState) -> Boolean = when (id) {
            "any" -> { s -> !s.statusBarVisible || !s.navigationBarVisible }
            "status_bar" -> { s -> !s.statusBarVisible }
            "navigation_bar" -> { s -> !s.navigationBarVisible }
            "both" -> { s -> !s.statusBarVisible && !s.navigationBarVisible }
            else -> invalidArgument("Visibility", "unknown visibility '$id'")
        }
        var initial: Boolean? = null
        val now = ctx.waitFor {
            hosts.bars.barStates().map(full).first { f ->
                val first = initial
                if (first == null) {
                    initial = f
                    false
                } else {
                    f != first
                }
            }
        }
        return if (now) Port.YES else Port.NO
    }
}

// ---------------------------------------------------------------- Screen lock

/** Device lock: locks the device; the user must enter the PIN, pattern or password to unlock. */
class DeviceLockBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.device_lock"
    override val displayName = "Device lock"
    override val description = "Locks the device and turns the screen off. A secure lock screen then needs the PIN, " +
        "pattern or password; fingerprint or face unlock may not be accepted until then. The fiber proceeds immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AccessibilityPermissions.admin)

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.lock.lockNow()
        return Port.OK
    }
}

/** Screen lock set state: disables or reenables the insecure lock screen while the fiber runs. */
class ScreenLockSetStateBlock(private val hosts: AccessibilityHosts) : BlockDefinition {
    override val typeId = "interface.screen_lock_set_state"
    override val displayName = "Screen lock set state"
    override val description = "Disables the swipe lock screen, or enables it again. Disabled lasts as long as the fiber " +
        "runs. A secure lock screen (PIN, pattern, password) isn't affected. The fiber proceeds immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = "Android ignores this on many devices since Android 8, and always for secure lock screens."
    override val params = listOf(
        ParamSpec("enabled", "Lock screen", ParamType.BOOLEAN, Value.TRUE,
            help = "Enable (checked) or disable the lock screen.", section = ParamSection.INPUT),
    )

    override fun summary(block: Block) = when (block.paramText("enabled")) {
        "false" -> "Lock screen disable"
        "true" -> "Lock screen enable"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val key = ctx.fiberUri
        if (ctx.param("enabled").truthy) {
            hosts.lock.setKeyguardDisabled(key, false)
            ctx.removeOnFiberStop(STOP_KEY)
        } else {
            hosts.lock.setKeyguardDisabled(key, true)
            ctx.onFiberStop(STOP_KEY) { hosts.lock.setKeyguardDisabled(key, false) }
        }
        return Port.OK
    }

    private companion object {
        const val STOP_KEY = "interface.screen_lock_set_state"
    }
}
