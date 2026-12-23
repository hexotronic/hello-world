package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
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
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/** Toast show: briefly shows a message on screen. */
class ToastShowBlock(private val hosts: UiHosts) : BlockDefinition {
    private val immediately = ProceedMode("immediately", "Immediately",
        "Proceed at once; the toast is shown eventually and cannot be prevented.")
    private val whenShown = ProceedMode("when_shown", "When shown (Android 11+)",
        "Pause until the toast has begun showing; stopping the fiber prevents it.")
    private val whenHidden = ProceedMode("when_hidden", "When hidden (Android 11+)",
        "Pause until the toast was hidden again; stopping the fiber prevents or hides it.")

    override val typeId = "interface.toast_show"
    override val displayName = "Toast show"
    override val description = "Briefly shows a \"toast\" message on screen. Use it for short messages of up to two rows; " +
        "the system limits how often an app may show toasts."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(immediately, whenShown, whenHidden)
    override val params = listOf(
        ParamSpec("message", "Message", ParamType.TEXT, help = "Message to show."),
        ParamSpec("duration", "Duration", ParamType.CHOICE,
            choices = listOf(Choice("short", "Short"), Choice("long", "Long")),
            help = "Duration on screen; default is Short for messages with less than 30 characters, Long otherwise."),
    )

    override fun summary(block: Block) = block.paramText("message")?.let { "Toast $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val message = ctx.text("message").orEmpty()
        val long = when (ctx.text("duration")) {
            "long" -> true
            "short" -> false
            null -> message.length >= 30
            else -> invalidArgument("Duration", "must be short or long")
        }
        val wait = when (ctx.proceed) {
            whenShown.id -> ToastWait.SHOWN
            whenHidden.id -> ToastWait.HIDDEN
            else -> ToastWait.NONE
        }
        if (wait == ToastWait.NONE) hosts.toasts.show(message, long, wait) else ctx.waitFor { hosts.toasts.show(message, long, wait) }
        return Port.OK
    }
}

/** Notification show: shows a status bar notification; optionally waits for a click or dismissal. */
class NotificationShowBlock(private val hosts: UiHosts, private val interfaces: InterfaceHub = InterfaceHub.shared) : BlockDefinition {
    private val immediately = ProceedMode("immediately", "Immediately", "Show the notification without pausing (YES).")
    private val whenDismissed = ProceedMode("when_dismissed", "When dismissed",
        "Pause until the notification is clicked (YES) or cancelled (NO).")
    private val whenClicked = ProceedMode("when_clicked", "When clicked",
        "Like When dismissed, but the notification stays shown after a click.")

    override val typeId = "interface.notification_show"
    override val displayName = "Notification show"
    override val description = "Shows a status bar notification. A fiber shows at most one notification: showing " +
        "again updates it. The notification is removed when the fiber stops, or with Notification cancel. Use Fork " +
        "to show several notifications from one flow. Custom layouts get an interface URI for Interface clicked? and " +
        "Interface layout update? (experimental). On Android 16+ an ongoing notification with a title may become a " +
        "live update, if the \"live updates\" privilege is granted."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(immediately, whenDismissed, whenClicked)
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Notification title."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Notification message."),
        ParamSpec("shortCriticalText", "Short critical text", ParamType.TEXT,
            help = "Very short text, best under 7 characters, shown as a status bar chip of a live update. Android 16+."),
        ParamSpec("smallIcon", "Small icon URI", ParamType.TEXT,
            help = "URI or file of the status bar icon, always shown monochrome; default is the FlowPilot icon.", picker = ParamPicker.FILE),
        ParamSpec("largeIcon", "Large icon URI", ParamType.TEXT,
            help = "URI or file of the large icon; may be hidden by a picture. Default is none.", picker = ParamPicker.FILE),
        ParamSpec("collapsedLayout", "Collapsed layout XML", ParamType.TEXT, multiline = true,
            help = "Layout document shown when collapsed (as in Interface layout update?)."),
        ParamSpec("expandedLayout", "Expanded layout XML", ParamType.TEXT, multiline = true,
            help = "Layout document shown when expanded."),
        ParamSpec("headsUpLayout", "Heads-up layout XML", ParamType.TEXT, multiline = true,
            help = "Layout document shown as heads-up notification."),
        ParamSpec("color", "Accent color", ParamType.NUMBER,
            help = "Accent color as ARGB number, e.g. 0xFF00E5FF; the system may adjust it. Default is the system color."),
        ParamSpec("picture", "Picture URI", ParamType.TEXT,
            help = "URI or file of an image shown as big picture; may hide the large icon. Default is none.", picker = ParamPicker.FILE),
        ParamSpec("person", "Person URI", ParamType.TEXT,
            help = "contact, mailto:, tel: or name: URI of a person relevant to this notification."),
        ParamSpec("channel", "Channel", ParamType.TEXT, help = "ID of the notification channel; default is the Flow channel.", picker = ParamPicker.CHANNEL),
        ParamSpec("visibility", "Visibility", ParamType.CHOICE, Value.Text("private"),
            choices = listOf(
                Choice("public", "Public", "Show the whole notification on the lock screen."),
                Choice("private", "Private", "Hide its content on secure lock screens."),
                Choice("secret", "Secret", "Do not show it on secure lock screens."),
            ),
            help = "Whether to show the notification on secure lock screens."),
        ParamSpec("groupKey", "Group key", ParamType.TEXT,
            help = "Notifications of the same flow with the same key may be shown as a group."),
        ParamSpec("category", "Category", ParamType.CHOICE, choices = CATEGORIES.map { Choice(it, it.replace('_', ' ').replaceFirstChar(Char::titlecase)) },
            help = "Notification category; default is none."),
        ParamSpec("when", "When timestamp", ParamType.NUMBER,
            help = "Unix timestamp of the event, use Now for the current time; default is not shown."),
        ParamSpec("progress", "Progress bar", ParamType.NUMBER,
            help = "Completion in percent; a negative number shows an indeterminate bar. Default is no progress bar."),
        ParamSpec("ongoing", "Ongoing", ParamType.BOOLEAN, Value.FALSE, help = "The notification is about an ongoing event."),
        ParamSpec("cancellable", "Cancellable", ParamType.BOOLEAN, Value.TRUE,
            help = "Can be cancelled with a swipe or \"clear all\"; ignored for ongoing events and on Android 14+."),
    )
    override val outputs = listOf(
        OutputSpec("notificationId", "Notification id"),
        OutputSpec("interfaceUri", "Interface URI", "URI of the custom layouts, for Interface clicked?; null without layouts."),
    )

    override fun summary(block: Block) = block.paramText("title")?.let { "Notify $it" } ?: displayName

    private fun BlockContext.layout(key: String, label: String): LayoutNode? {
        val xml = text(key)?.ifBlank { null } ?: return null
        val layout = CustomLayout.parse(xml)
        // collection views (ListView, GridView, …) can't be shown in notifications
        layout.walk().firstOrNull { it.element.adapter }?.let { invalidArgument(label, "<${it.element.tag}> can't be shown in a notification") }
        return layout
    }

    private fun BlockContext.uri(key: String): String? = text(key)?.trim()?.ifEmpty { null }

    override suspend fun execute(ctx: BlockContext): Port {
        val color = ctx.number("color", "Accent color")?.let { it.toLong().toInt() }
        val progress = ctx.number("progress", "Progress bar")?.let { if (it < 0) -1 else it.toInt().coerceAtMost(100) }
        val visibility = ctx.text("visibility") ?: "private"
        if (visibility !in setOf("public", "private", "secret")) invalidArgument("Visibility", "unknown visibility '$visibility'")
        val notifications = hosts.notifications
        val id = notifications.idFor(ctx.fiberUri)
        val layouts = NotificationLayouts(
            ctx.layout("collapsedLayout", "Collapsed layout XML"),
            ctx.layout("expandedLayout", "Expanded layout XML"),
            ctx.layout("headsUpLayout", "Heads-up layout XML"),
        )
        val interfaceUri = if (layouts.any) InterfaceUris.of(InterfaceKind.NOTIFICATION, id) else null
        val spec = NotificationSpec(
            title = ctx.text("title"),
            message = ctx.text("message"),
            channel = ctx.text("channel"),
            visibility = visibility,
            groupKey = ctx.text("groupKey"),
            category = ctx.text("category"),
            whenMillis = ctx.number("when", "When timestamp")?.let { (it * 1000).toLong() },
            progress = progress,
            ongoing = ctx.param("ongoing").truthy,
            cancellable = ctx.param("cancellable").truthy,
            color = color,
            keepOnClick = ctx.proceed == whenClicked.id,
            shortCriticalText = ctx.text("shortCriticalText")?.ifBlank { null },
            smallIcon = ctx.uri("smallIcon"),
            largeIcon = ctx.uri("largeIcon"),
            picture = ctx.uri("picture"),
            person = ctx.uri("person"),
            layouts = layouts,
            interfaceUri = interfaceUri,
        )
        notifications.post(id, ctx.origin(), spec)
        val uri = InterfaceUris.of(InterfaceKind.NOTIFICATION, id)
        // without layouts now, the interface of an earlier layout is gone
        if (interfaceUri != null) interfaces.attach(interfaceUri, layouts.primary) else interfaces.dismissIfShown(uri)
        ctx.setOutput("notificationId", Value.of(id))
        ctx.setOutput("interfaceUri", interfaceUri?.let { Value.Text(it) } ?: Value.Null)
        ctx.onFiberStop(stopKey(id)) {
            notifications.cancel(id)
            interfaces.dismissIfShown(uri)
        }
        if (ctx.proceed == immediately.id) return Port.YES
        val clicked = ctx.waitFor { notifications.awaitResponse(id) }
        return if (clicked) Port.YES else Port.NO
    }

    companion object {
        fun stopKey(id: Int) = "notification:$id"

        /** Values of Notification.CATEGORY_* (Android 5+). */
        val CATEGORIES = listOf(
            "alarm", "call", "email", "err", "event", "location_sharing", "missed_call", "msg", "navigation", "progress",
            "promo", "recommendation", "reminder", "service", "social", "status", "stopwatch", "sys", "transport", "workout",
        )
    }
}

/** Notification cancel: removes a notification shown by Notification show. */
class NotificationCancelBlock(private val hosts: UiHosts, private val interfaces: InterfaceHub = InterfaceHub.shared) : BlockDefinition {
    override val typeId = "interface.notification_cancel"
    override val displayName = "Notification cancel"
    override val description = "Cancels a status bar notification. Notifications of ongoing events can't be cancelled by the user, but by this block."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("notificationId", "Notification id", ParamType.NUMBER,
            help = "Id of the notification to cancel; default is the notification shown by this fiber."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.number("notificationId", "Notification id")?.toInt() ?: hosts.notifications.idFor(ctx.fiberUri)
        hosts.notifications.cancel(id)
        interfaces.dismissIfShown(InterfaceUris.of(InterfaceKind.NOTIFICATION, id))
        ctx.removeOnFiberStop(NotificationShowBlock.stopKey(id))
        return Port.OK
    }
}

/** Clipboard get: reads the text of the clipboard, now or when it changes. */
class ClipboardGetBlock(private val hosts: UiHosts) : BlockDefinition {
    private val immediately = ProceedMode("immediately", "Immediately", "Get the current clipboard content.")
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the clipboard content has changed.")

    override val typeId = "interface.clipboard_get"
    override val displayName = "Clipboard get"
    override val description = "Gets the clipboard content as text; null if it is empty or not text. Since Android 10 " +
        "only the app in front may read the clipboard: FlowPilot briefly opens an invisible window, which needs the " +
        "\"appear on top\" privilege when FlowPilot is in the background."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(immediately, whenChanged)
    override val outputs = listOf(OutputSpec("text", "Text content"))

    override suspend fun execute(ctx: BlockContext): Port {
        if (ctx.proceed == whenChanged.id) ctx.waitFor { hosts.clipboard.awaitChange() }
        ctx.setOutput("text", Value.of(hosts.clipboard.read()))
        return Port.OK
    }
}

/** Clipboard set: sets (or clears) the clipboard content. */
class ClipboardSetBlock(private val hosts: UiHosts) : BlockDefinition {
    override val typeId = "interface.clipboard_set"
    override val displayName = "Clipboard set"
    override val description = "Sets the clipboard content; if text, HTML and URI are all null the clipboard is cleared. " +
        "Don't put sensitive information on the clipboard, other apps can read it."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("text", "Content text", ParamType.TEXT, multiline = true, help = "Text content; required if HTML is set."),
        ParamSpec("html", "Content HTML", ParamType.TEXT, multiline = true, help = "HTML content; text must be set too."),
        ParamSpec("uri", "Content URI", ParamType.TEXT, help = "URI of content."),
        ParamSpec("mimeType", "Content MIME type", ParamType.TEXT,
            help = "Default: the type of the URI, text/html with HTML, text/plain with text.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("label", "Label", ParamType.TEXT, help = "Label of the content; default is no label."),
        ParamSpec("sensitive", "Sensitive", ParamType.BOOLEAN, Value.FALSE,
            help = "Hide the content in clipboard previews (Android 13+)."),
    )

    override fun summary(block: Block) = block.paramText("text")?.let { "Clipboard = $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("text")
        val html = ctx.text("html")
        if (html != null && text == null) invalidArgument("Content text", "is required when HTML is set")
        hosts.clipboard.write(text, html, ctx.text("uri"), ctx.text("mimeType"), ctx.text("label"), ctx.param("sensitive").truthy)
        return Port.OK
    }
}

/** Time zone get: the device time zone, now or when it changes. */
class TimeZoneGetBlock(private val hosts: UiHosts) : BlockDefinition {
    private val immediately = ProceedMode("immediately", "Immediately", "Get the current time zone.")
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the time zone has changed.")

    override val typeId = "date_time.time_zone_get"
    override val displayName = "Time zone get"
    override val description = "Gets the time zone used by the device, now or when it has changed."
    override val category = BlockCategory.DATE_TIME
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(immediately, whenChanged)
    override val outputs = listOf(
        OutputSpec("zoneId", "Time zone ID", "e.g. Europe/Berlin."),
        OutputSpec("zoneOffset", "Time zone offset", "Current offset from UTC in seconds."),
    )

    private fun shown(zone: ZoneId) = listOf(
        CurrentValue("Time zone ID", zone.id),
        CurrentValue("Time zone offset", zone.rules.getOffset(Instant.now()).totalSeconds.toString(), "s"),
    )

    override fun liveValues(block: Block) = flow {
        var zone = hosts.system.timeZone()
        while (true) {
            emit(shown(zone))
            zone = hosts.system.awaitTimeZoneChange()
        }
    }.catch { }

    override suspend fun execute(ctx: BlockContext): Port {
        val zone = if (ctx.proceed == whenChanged.id) ctx.waitFor { hosts.system.awaitTimeZoneChange() } else hosts.system.timeZone()
        ctx.setOutput("zoneId", Value.Text(zone.id))
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(ctx.currentTimeMillis())).totalSeconds
        ctx.setOutput("zoneOffset", Value.of(offset))
        return Port.OK
    }
}
