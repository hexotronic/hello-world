package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

private fun BlockContext.textOrNull(id: String) = text(id)?.trim()?.ifEmpty { null }

/**
 * A decision on a yes/no state of [DeviceUiHost]: Immediately or When changed, the shape of
 * Car mode enabled?, Device unlocked?, Hardware keyboard visible? and similar blocks.
 */
abstract class DeviceStateBlock(protected val host: DeviceUiHost, private val stateKind: UiStateKind) : BlockDefinition {
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    /** The current state; YES if true. */
    abstract fun state(ctx: BlockContext): Boolean

    /** Label of the state in Current values, e.g. "Car mode". */
    abstract val stateLabel: String

    /** Current value without block arguments; null = not shown. */
    open fun liveState(): Boolean? = null

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        fun current() = listOf(CurrentValue(stateLabel, runCatching { liveState() }.getOrNull()?.let { if (it) "Yes" else "No" }))
        emit(current())
        host.changes(stateKind).collect { emit(current()) }
    }.catch { emit(listOf(CurrentValue(stateLabel, null))) }

    override suspend fun execute(ctx: BlockContext): Port {
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = state(ctx)
            ctx.waitFor { host.changes(stateKind).first { state(ctx) != initial } }
        }
        return if (state(ctx)) Port.YES else Port.NO
    }
}

/** Car mode enabled?: checks or awaits the car UI mode. */
class CarModeEnabledBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.CAR_MODE) {
    override val typeId = "interface.car_mode_enabled"
    override val displayName = "Car mode enabled?"
    override val description = "Checks whether the car UI mode is on (YES) or off (NO), or awaits a change. Only " +
        "Android's official car mode counts, not car apps of device makers."
    override val stateLabel = "Car mode"
    override fun liveState() = host.carMode()
    override fun state(ctx: BlockContext) = host.carMode()
}

/** Car mode set state: turns the car UI mode on or off. */
class CarModeSetStateBlock(private val host: DeviceUiHost) : BlockDefinition {
    override val typeId = "interface.car_mode_set_state"
    override val displayName = "Car mode set state"
    override val description = "Turns the car UI mode on or off. The fiber proceeds immediately. Only Android's " +
        "official car mode, not car apps of device makers."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("enabled", "Car mode", ParamType.BOOLEAN, Value.FALSE, help = "Turn the car mode on (checked) or off."),
        ParamSpec("goHome", "Go home", ParamType.BOOLEAN, Value.FALSE,
            help = "Go to the car home screen when turning on, or the normal home screen when turning off."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        host.setCarMode(ctx.param("enabled").truthy, ctx.param("goHome").truthy)
        return Port.OK
    }
}

/** Device docked?: checks or awaits a dock. */
class DeviceDockedBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.DOCK) {
    override val typeId = "interface.device_docked"
    override val displayName = "Device docked?"
    override val description = "Checks whether the device is docked (YES) or undocked (NO), or awaits a change."
    override val stateLabel = "Docked"
    override val params = listOf(
        ParamSpec("dockedTo", "Docked to", ParamType.CHOICE, choices = DockKind.entries.map { Choice(it.id, it.label) },
            help = "What the device must be docked to; default is any dock."),
    )

    override fun liveState() = host.dockState() != 0

    override fun state(ctx: BlockContext): Boolean {
        val want = ctx.textOrNull("dockedTo")?.let { id -> DockKind.entries.firstOrNull { it.id == id } ?: invalidArgument("Docked to", "unknown dock '$id'") }
        val state = host.dockState()
        return state != 0 && (want == null || state == want.value)
    }
}

/** Device secure?: checks for a secure lock screen or a locked SIM. */
class DeviceSecureBlock(private val host: DeviceUiHost) : BlockDefinition {
    override val typeId = "interface.device_secure"
    override val displayName = "Device secure?"
    override val description = "Checks whether the lock screen is secure (PIN, pattern or password, not swipe or none) " +
        "or a locked SIM needs its PIN (YES), else NO. The fiber proceeds immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("ignoreSim", "Ignore SIM lock", ParamType.BOOLEAN, Value.FALSE, help = "Ignore a locked SIM that needs a PIN."),
    )

    override suspend fun execute(ctx: BlockContext) = if (host.secure(ctx.param("ignoreSim").truthy)) Port.YES else Port.NO
}

/** Device unlocked?: checks or awaits the lock screen. */
class DeviceUnlockedBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.LOCK) {
    override val typeId = "interface.device_unlocked"
    override val displayName = "Device unlocked?"
    override val description = "Checks whether the device is unlocked (YES) or locked (NO), or awaits a change. Use " +
        "Device secure? to check whether the lock needs a PIN, pattern or password."
    override val stateLabel = "Unlocked"
    override fun liveState() = host.unlocked()
    override fun state(ctx: BlockContext) = host.unlocked()
}

/** Hardware keyboard visible?: checks or awaits a physical keyboard. */
class HardwareKeyboardVisibleBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.CONFIGURATION) {
    override val typeId = "interface.hardware_keyboard_visible"
    override val displayName = "Hardware keyboard visible?"
    override val description = "Checks whether a physical keyboard is attached or slid out (YES) or not (NO), or " +
        "awaits a change."
    override val stateLabel = "Hardware keyboard"
    override fun liveState() = host.hardKeyboardVisible()
    override fun state(ctx: BlockContext) = host.hardKeyboardVisible()
}

/** Screen orientation?: checks or awaits portrait or landscape. */
class ScreenOrientationBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.CONFIGURATION) {
    override val typeId = "interface.screen_orientation"
    override val displayName = "Screen orientation?"
    override val description = "Checks whether the screen has the chosen orientation (YES) or not (NO), or awaits a " +
        "change. Display metrics get gives the rotation in degrees."
    override val stateLabel = "Portrait"
    override val params = listOf(
        ParamSpec("orientation", "Orientation", ParamType.CHOICE, Value.Text("portrait"),
            choices = listOf(Choice("portrait", "Portrait"), Choice("landscape", "Landscape")),
            help = "Orientation to match; default is Portrait."),
    )

    override fun liveState() = host.portrait()

    override fun state(ctx: BlockContext): Boolean = when (val o = ctx.text("orientation") ?: "portrait") {
        "portrait" -> host.portrait()
        "landscape" -> !host.portrait()
        else -> invalidArgument("Orientation", "unknown orientation '$o'")
    }
}

/** Wired headset plugged?: checks or awaits a wired headset. */
class WiredHeadsetPluggedBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.HEADSET) {
    override val typeId = "interface.wired_headset_plugged"
    override val displayName = "Wired headset plugged?"
    override val description = "Checks whether a wired headset or headphone is plugged in (YES) or not (NO), or awaits a change."
    override val stateLabel = "Wired headset"
    override val params = listOf(
        ParamSpec("microphone", "Microphone", ParamType.BOOLEAN, Value.FALSE, help = "Ignore headphones without a microphone."),
    )
    override val outputs = listOf(OutputSpec("name", "Display name", "Name of the headset, null if unknown."))

    override fun liveState() = host.headsets().isNotEmpty()

    private fun found(ctx: BlockContext): HeadsetInfo? {
        val mic = ctx.param("microphone").truthy
        return host.headsets().firstOrNull { !mic || it.microphone }
    }

    override fun state(ctx: BlockContext) = found(ctx) != null

    override suspend fun execute(ctx: BlockContext): Port {
        val port = super.execute(ctx)
        ctx.setOutput("name", Value.of(found(ctx)?.name))
        return port
    }
}

// ---------------------------------------------------------------- Displays

private val DISPLAY_ID = ParamSpec("displayId", "Display id", ParamType.NUMBER, Value.ZERO,
    help = "Id of the display, see Display query; default is 0, the primary display.")

private fun BlockContext.display(host: DeviceUiHost): DisplayInfo? {
    val id = number("displayId", "Display id")?.toInt() ?: 0
    return host.displays().firstOrNull { it.id == id }
}

/** Display on?: checks or awaits a display turning on or off. */
class DisplayOnBlock(host: DeviceUiHost) : DeviceStateBlock(host, UiStateKind.DISPLAY) {
    override val typeId = "interface.display_on"
    override val displayName = "Display on?"
    override val description = "Checks whether a display is on (YES) or off (NO), or awaits a change. Device " +
        "interactive? tells whether the user can use the device."
    override val stateLabel = "Display on"
    override val params = listOf(DISPLAY_ID)
    override fun liveState() = host.displays().firstOrNull { it.id == 0 }?.on
    override fun state(ctx: BlockContext) = ctx.display(host)?.on ?: false
}

/** Display metrics get?: gets the size, density, rotation and refresh rate of a display. */
class DisplayMetricsGetBlock(private val host: DeviceUiHost) : BlockDefinition {
    override val typeId = "interface.display_metrics_get"
    override val displayName = "Display metrics get?"
    override val description = "Gets the metrics of a display. YES, or NO if it isn't connected. When changed: pauses " +
        "until a metric with an assigned variable has changed, or the display was disconnected (NO). Width is " +
        "bounds[2] - bounds[0], height bounds[3] - bounds[1]."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(DISPLAY_ID)
    override val outputs = listOf(
        OutputSpec("bounds", "Bounds", "Array [left, top, right, bottom] in pixels."),
        OutputSpec("density", "Density", "Density factor: pixels divided by it give dp."),
        OutputSpec("rotation", "Rotation", "Rotation of the display in degrees."),
        OutputSpec("refreshRate", "Refresh rate", "In hertz."),
    )

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        fun current(): List<CurrentValue> {
            val d = runCatching { host.displays().firstOrNull { it.id == 0 } }.getOrNull()
            return listOf(
                CurrentValue("Size", d?.let { "${it.bounds[2] - it.bounds[0]} × ${it.bounds[3] - it.bounds[1]}" }, "px"),
                CurrentValue("Rotation", d?.rotation?.toString(), "°"),
            )
        }
        emit(current())
        host.changes(UiStateKind.DISPLAY).collect { emit(current()) }
    }

    private fun watched(ctx: BlockContext, d: DisplayInfo?): List<Any?> = listOf(
        d?.bounds.takeIf { ctx.hasOutput("bounds") },
        d?.density.takeIf { ctx.hasOutput("density") },
        d?.rotation.takeIf { ctx.hasOutput("rotation") },
        d?.refreshRate.takeIf { ctx.hasOutput("refreshRate") },
    )

    override suspend fun execute(ctx: BlockContext): Port {
        var display = ctx.display(host)
        if (ctx.proceed == WHEN_CHANGED.id && display != null) {
            val before = watched(ctx, display)
            ctx.waitFor {
                host.changes(UiStateKind.DISPLAY).first {
                    display = ctx.display(host)
                    display == null || watched(ctx, display) != before
                }
            }
        }
        val d = display ?: return Port.NO
        ctx.setOutput("bounds", Value.Arr(d.bounds.mapTo(ArrayList()) { Value.of(it) }))
        ctx.setOutput("density", Value.of(d.density))
        ctx.setOutput("rotation", Value.of(d.rotation))
        ctx.setOutput("refreshRate", Value.of(d.refreshRate))
        return Port.YES
    }
}

/** Display query: finds connected displays. */
class DisplayQueryBlock(private val host: DeviceUiHost) : BlockDefinition {
    override val typeId = "interface.display_query"
    override val displayName = "Display query"
    override val description = "Finds connected displays. YES if any matches, else NO. When changed: pauses until " +
        "a display was connected, disconnected or renamed. The primary display has id 0."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("name", "Device name", ParamType.TEXT, help = "Name of displays to include, may contain * and ?; default is any."),
        ParamSpec("flags", "Flags", ParamType.CHOICES, choices = DisplayFlags.ALL.map { (id, label) -> Choice(id, label) },
            help = "Flags a display must have to be included; none checked = any."),
    )
    override val outputs = listOf(
        OutputSpec("ids", "Display ids", "Array of display ids."),
        OutputSpec("names", "Display names", "Array of display names, in the same order as the ids."),
    )

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        fun current() = listOf(CurrentValue("Displays", runCatching { host.displays().joinToString { "${it.id}: ${it.name}" } }.getOrNull()))
        emit(current())
        host.changes(UiStateKind.DISPLAY).collect { emit(current()) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.textOrNull("name")
        val mask = ctx.choiceIds("flags").fold(0) { acc, id ->
            acc or (DisplayFlags.ALL.firstOrNull { it.first == id }?.third ?: invalidArgument("Flags", "unknown flag '$id'"))
        }
        fun matching() = host.displays()
            .filter { (name == null || globMatches(name, it.name)) && it.flags and mask == mask }
            .sortedBy { it.id }
        var found = matching()
        if (ctx.proceed == WHEN_CHANGED.id) {
            val before = found.map { it.id to it.name }
            ctx.waitFor { host.changes(UiStateKind.DISPLAY).first { matching().map { it.id to it.name } != before } }
            found = matching()
        }
        ctx.setOutput("ids", Value.Arr(found.mapTo(ArrayList()) { Value.of(it.id) }))
        ctx.setOutput("names", Value.Arr(found.mapTo(ArrayList()) { Value.Text(it.name) }))
        return if (found.isEmpty()) Port.NO else Port.YES
    }
}

/** Screen orientation set: forces a screen orientation while the fiber runs. */
class ScreenOrientationSetBlock(private val host: DeviceUiHost) : BlockDefinition {
    override val typeId = "interface.screen_orientation_set"
    override val displayName = "Screen orientation set"
    override val description = "Forces a screen orientation. It lasts as long as the fiber runs; Unspecified ends it. The fiber " +
        "proceeds immediately. To change the user's rotation for good use System setting set (System, user_rotation)."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = "Apps, including the launcher, may crash in an orientation they don't support. May not work " +
        "on the lock screen or on all devices."
    override val permissions = listOf(AppPermissions.overlay)
    override val params = listOf(
        ParamSpec("orientation", "Orientation", ParamType.CHOICE, Value.Text("unspecified"),
            choices = ScreenOrientation.entries.map { Choice(it.id, it.label) }, help = "Screen orientation; default is Unspecified."),
    )

    override fun summary(block: Block) = block.paramText("orientation")?.let { "Orientation $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("orientation") ?: "unspecified"
        val o = ScreenOrientation.of(id) ?: invalidArgument("Orientation", "unknown orientation '$id'")
        val key = ctx.fiberUri
        if (o == ScreenOrientation.UNSPECIFIED) {
            host.forceOrientation(key, null)
            ctx.removeOnFiberStop(STOP_KEY)
        } else {
            host.forceOrientation(key, o.value)
            ctx.onFiberStop(STOP_KEY) { host.forceOrientation(key, null) }
        }
        return Port.OK
    }

    private companion object {
        const val STOP_KEY = "interface.screen_orientation_set"
    }
}

// ---------------------------------------------------------------- Dialogs

/** Color pick?: lets the user choose a color. */
class ColorPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "interface.color_pick"
    override val displayName = "Color pick?"
    override val description = "Lets the user choose a color. The fiber pauses until a color was chosen (YES), or the " +
        "dialog was cancelled or the timeout expired (NO)."
    override val params = listOf(
        ParamSpec("hideOpacity", "Opacity", ParamType.BOOLEAN, Value.FALSE,
            help = "Hide the opacity slider; the picked color is then opaque."),
        ParamSpec("initial", "Initial color", ParamType.NUMBER, help = "ARGB color selected at first, e.g. 0xFF00E5FF; default is white."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("color", "Picked color", "ARGB color as number."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.ColorPick(
        null, ctx.number("initial", "Initial color")?.toLong()?.toInt() ?: -1, !ctx.param("hideOpacity").truthy,
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val argb = (result as? DialogResult.Number)?.value?.toLong()?.toInt() ?: return Port.NO
        val opaque = if (ctx.param("hideOpacity").truthy) argb or (0xFF shl 24) else argb
        // unsigned, like color literals 0xAARRGGBB
        ctx.setOutput("color", Value.of(opaque.toLong() and 0xFFFFFFFFL))
        return Port.YES
    }
}

// ---------------------------------------------------------------- Notifications of other apps

private val NOTIFICATION_KEY = ParamSpec("key", "Notification id", ParamType.TEXT,
    help = "Id of the notification, as Notification posted? gives it.")

/** Notification posted?: checks for, or awaits, status bar notifications of any app. */
class NotificationPostedBlock(private val hosts: DeviceUiHosts, private val content: ContentHosts) : BlockDefinition {
    private val whenTransition = ProceedMode("when_transition", "When transition",
        "Pause until a notification was posted or updated (YES) or removed (NO).")
    override val typeId = "interface.notification_posted"
    override val displayName = "Notification posted?"
    override val description = "Checks status bar notifications of all apps. Immediately: YES if a matching " +
        "notification is shown, with its details; Index walks " +
        "through all of them. When transition: pauses until a matching notification was posted or updated (YES) or " +
        "removed (NO). Titles may contain invisible direction characters. Group summaries rarely hold useful text; " +
        "exclude them with the flag Group summary."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenTransition)
    override val permissions = listOf(NotificationPermissions.access)
    override val params = listOf(
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package of the app that posts the notification; default is any."),
        ParamSpec("channel", "Channel id", ParamType.TEXT, help = "Channel id of the notification; default is any."),
        ParamSpec("title", "Title", ParamType.TEXT, help = "Title to match, may contain * and ?; default is any."),
        ParamSpec("excludeFlags", "Exclude flags", ParamType.CHOICES,
            choices = NotificationFlags.ALL.map { (id, label) -> Choice(id, label) },
            help = "Leave out notifications with any of these flags; default is none."),
        ParamSpec("visibility", "Visibility", ParamType.CHOICE,
            choices = listOf(Choice("public", "Public"), Choice("private", "Private"), Choice("secret", "Secret")),
            help = "Visibility on secure lock screens; default is any."),
        ParamSpec("picture", "Picture path", ParamType.TEXT,
            help = "File where to save the big picture as JPEG; overwritten each time. Default is not to save.", picker = ParamPicker.FILE_FOLDER),
        ParamSpec("index", "Index", ParamType.NUMBER, Value.ZERO,
            help = "Which of the matching notifications to output, from 0; only with Immediately."),
    )
    override val outputs = listOf(
        OutputSpec("package", "Package"),
        OutputSpec("channel", "Channel id"),
        OutputSpec("title", "Title"),
        OutputSpec("message", "Message"),
        OutputSpec("ticker", "Ticker text"),
        OutputSpec("persons", "Person URIs", "Array of contact, mailto:, tel: or name: URIs."),
        OutputSpec("category", "Category"),
        OutputSpec("when", "When timestamp"),
        OutputSpec("extras", "Extras", "Dictionary with the extended notification data."),
        OutputSpec("actions", "Action labels", "Array of the labels of its action buttons."),
        OutputSpec("key", "Notification id"),
        OutputSpec("reason", "Removal reason", "Bit of the reason, e.g. 0x2 dismissed by the user, 0x80 cancelled by the app."),
    )

    override fun summary(block: Block) =
        (block.paramText("title") ?: block.paramText("package"))?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val listener = hosts.listener
        listener.checkAccess()
        val pkg = ctx.textOrNull("package")
        val channel = ctx.textOrNull("channel")
        val title = ctx.textOrNull("title")
        val exclude = ctx.choiceIds("excludeFlags").fold(0) { acc, id ->
            acc or (NotificationFlags.ALL.firstOrNull { it.first == id }?.third ?: invalidArgument("Exclude flags", "unknown flag '$id'"))
        }
        val visibility = ctx.textOrNull("visibility")?.let {
            when (it) {
                "public" -> 1
                "private" -> 0
                "secret" -> -1
                else -> invalidArgument("Visibility", "unknown visibility '$it'")
            }
        }
        fun matches(n: PostedNotification) = (pkg == null || n.packageName == pkg) &&
            (channel == null || n.channelId == channel) &&
            (title == null || globMatches(title, n.title.orEmpty())) &&
            n.flags and exclude == 0 &&
            (visibility == null || n.visibility == visibility)

        val (found, port, reason) = if (ctx.proceed == whenTransition.id) {
            val event = ctx.waitFor { listener.events().first { matches(it.notification) } }
            Triple(event.notification, if (event.posted) Port.YES else Port.NO, event.reason)
        } else {
            val index = ctx.number("index", "Index")?.toInt() ?: 0
            if (index < 0) invalidArgument("Index", "must not be negative")
            val n = listener.active().filter(::matches).getOrNull(index) ?: return Port.NO
            Triple(n, Port.YES, null)
        }
        ctx.textOrNull("picture")?.let { path ->
            if (found.hasPicture) {
                content.storage.checkAccess()
                val file = content.storage.resolve(path)
                content.fileIo {
                    file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
                    listener.savePicture(found.key, file)
                }
            }
        }
        ctx.setOutput("package", Value.of(found.packageName))
        ctx.setOutput("channel", Value.of(found.channelId))
        ctx.setOutput("title", Value.of(found.title))
        ctx.setOutput("message", Value.of(found.message))
        ctx.setOutput("ticker", Value.of(found.ticker))
        ctx.setOutput("persons", Value.Arr(found.persons.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("category", Value.of(found.category))
        ctx.setOutput("when", if (found.whenMillis > 0) Value.of(found.whenMillis / 1000.0) else Value.Null)
        ctx.setOutput("extras", found.extras)
        ctx.setOutput("actions", Value.Arr(found.actions.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("key", Value.of(found.key))
        ctx.setOutput("reason", reason?.let { Value.of(NotificationFlags.removalBit(it)) } ?: Value.Null)
        return port
    }
}

/** Notification action: adds buttons to the fiber's notification and awaits a click. */
class NotificationActionBlock(private val ui: UiHosts) : BlockDefinition {
    override val typeId = "interface.notification_action"
    override val displayName = "Notification action"
    override val description = "Adds action buttons to the notification of this fiber. The fiber waits until one is " +
        "clicked (YES, buttons removed, notification stays), or the notification was cancelled or the timeout expired (NO). " +
        "Show it first with Notification show, proceed Immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("primary", "Primary action label", ParamType.TEXT, help = "Label of the first button."),
        ParamSpec("secondary", "Secondary action label", ParamType.TEXT, help = "Label of the second button."),
        ParamSpec("tertiary", "Tertiary action label", ParamType.TEXT, help = "Label of the third button."),
        ParamSpec("timeout", "Timeout", ParamType.DURATION, help = "Time until the block proceeds through NO; default is no timeout."),
    )
    override val outputs = listOf(OutputSpec("index", "Action index", "Index (0, 1 or 2) of the clicked button."))

    override fun summary(block: Block) = block.paramText("primary")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val labels = listOf("primary", "secondary", "tertiary").map { ctx.textOrNull(it) }
        // a missing label leaves its slot out, but keeps the indices of the others
        val shown = labels.withIndex().filter { it.value != null }
        if (shown.isEmpty()) invalidArgument("Primary action label", "at least one label is required")
        val timeout = ctx.number("timeout", "Timeout")
        if (timeout != null && timeout < 0) invalidArgument("Timeout", "must not be negative")
        val notifications = ui.notifications
        val id = notifications.idFor(ctx.fiberUri)
        val clicked = ctx.waitFor {
            val wait = suspend { notifications.awaitAction(id, shown.map { it.value!! }) }
            if (timeout == null) wait() else withTimeoutOrNull((timeout * 1000).toLong()) { wait() }
        } ?: return Port.NO
        ctx.setOutput("index", Value.of(shown[clicked].index))
        return Port.YES
    }
}

/** Notification interact: clicks, dismisses or presses an action of a notification of any app. */
class NotificationInteractBlock(private val hosts: DeviceUiHosts) : BlockDefinition {
    override val typeId = "interface.notification_interact"
    override val displayName = "Notification interact"
    override val description = "Interacts with a status bar notification of any app. The fiber proceeds immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(NotificationPermissions.access)
    override val params = listOf(
        ParamSpec("action", "Action", ParamType.CHOICE, Value.Text(NotificationInteraction.CLICK.id),
            choices = NotificationInteraction.entries.map { Choice(it.id, it.label) }, help = "What to do; default is Click."),
        NOTIFICATION_KEY,
        ParamSpec("arg", "ArgX", ParamType.TEXT, help = "Text to send if the action is a quick reply; default is none."),
    )

    override fun summary(block: Block) = block.paramText("action")?.let { "Notification $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val listener = hosts.listener
        listener.checkAccess()
        val id = ctx.text("action") ?: NotificationInteraction.CLICK.id
        val action = NotificationInteraction.entries.firstOrNull { it.id == id } ?: invalidArgument("Action", "unknown action '$id'")
        val key = ctx.textOrNull("key") ?: invalidArgument("Notification id", "is required")
        listener.interact(key, action, ctx.text("arg"))
        return Port.OK
    }
}

/** Notification snooze: hides a notification for a while. */
class NotificationSnoozeBlock(private val ui: UiHosts, private val hosts: DeviceUiHosts) : BlockDefinition {
    override val typeId = "interface.notification_snooze"
    override val displayName = "Notification snooze"
    override val description = "Snoozes a status bar notification; it comes back after the duration. The fiber " +
        "proceeds immediately."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(NotificationPermissions.access)
    override val params = listOf(
        NOTIFICATION_KEY.copy(help = "Id of the notification, as Notification posted? gives it; default is the notification of this fiber."),
        ParamSpec("duration", "Duration", ParamType.DURATION, Value.of(3600), help = "How long to snooze; default is 1 hour."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val listener = hosts.listener
        listener.checkAccess()
        val seconds = ctx.number("duration", "Duration") ?: 3600.0
        if (seconds <= 0) invalidArgument("Duration", "must be greater than 0")
        val key = ctx.textOrNull("key")
            ?: listener.ownKey(ui.notifications.idFor(ctx.fiberUri))
            ?: throw BlockFailure("This fiber shows no notification", "IllegalStateException")
        listener.snooze(key, (seconds * 1000).toLong())
        return Port.OK
    }
}
