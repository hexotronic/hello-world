package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.first

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun seconds(millis: Long?) = millis?.let { Value.of(it / 1000.0) } ?: Value.Null

/** Feature usage: system feature statistics (screen on/off, lock screen shown/hidden). */
class FeatureUsageBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.feature_usage"
    override val displayName = "Feature usage"
    override val description = "Gets the usage statistics Android recorded for a system feature, e.g. screen on/off or " +
        "lock screen shown/hidden, within a time window. Android aggregates them into days, weeks, months and years " +
        "and keeps only a few past periods. Needs the \"usage access\" privilege; Android 9+."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.usage)
    override val params = listOf(
        ParamSpec("minTimestamp", "Minimum timestamp", ParamType.NUMBER,
            help = "Unix time (seconds) of the earliest statistics; default is the first recorded."),
        ParamSpec("maxTimestamp", "Maximum timestamp", ParamType.NUMBER,
            help = "Unix time (seconds) of the latest statistics; default is now."),
        ParamSpec("interval", "Interval", ParamType.CHOICE, Value.Text(UsageInterval.BEST.id),
            choices = UsageInterval.entries.map { Choice(it.id, it.label) }, help = "Aggregation interval; default is Best fit."),
        ParamSpec("statistic", "Statistic", ParamType.CHOICE, Value.Text(FeatureStatistic.SCREEN_INTERACTIVE.id),
            choices = FeatureStatistic.entries.map { Choice(it.id, it.label) }, help = "Which feature; default is Screen interactive."),
    )
    override val outputs = listOf(
        OutputSpec("count", "Usage count", "How often the statistic triggered."),
        OutputSpec("duration", "Usage duration", "Total time in the statistic state, in seconds."),
        OutputSpec("lastUsed", "Last used", "Unix time the statistic last triggered; may be outside the window (Android bug)."),
        OutputSpec("statsStart", "Stats start", "Unix time of the first reported statistic."),
        OutputSpec("statsEnd", "Stats end", "Unix time of the last reported statistic."),
    )

    override fun summary(block: Block) = block.paramText("statistic")
        ?.let { id -> FeatureStatistic.entries.firstOrNull { it.id == id }?.let { "Usage of ${it.label.lowercase()}" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("minTimestamp", "Minimum timestamp")
        val max = ctx.number("maxTimestamp", "Maximum timestamp")
        val interval = ctx.text("interval")?.let { id -> UsageInterval.entries.firstOrNull { it.id == id } ?: invalidArgument("Interval", "unknown interval '$id'") }
            ?: UsageInterval.BEST
        val statistic = ctx.text("statistic")
            ?.let { id -> FeatureStatistic.entries.firstOrNull { it.id == id } ?: invalidArgument("Statistic", "unknown statistic '$id'") }
            ?: FeatureStatistic.SCREEN_INTERACTIVE
        val begin = ((min ?: 0.0) * 1000).toLong()
        val end = max?.let { (it * 1000).toLong() } ?: hosts.host.nowMillis()
        if (end < begin) invalidArgument("Maximum timestamp", "is before the minimum")
        val summary = FeatureSummary.of(hosts.host.featureUsage(begin, end, interval, statistic))
        ctx.setOutput("count", Value.of(summary.count))
        ctx.setOutput("duration", Value.of(summary.seconds))
        ctx.setOutput("lastUsed", seconds(summary.lastUsed))
        ctx.setOutput("statsStart", seconds(summary.start))
        ctx.setOutput("statsEnd", seconds(summary.end))
        return Port.OK
    }
}

/** Login failed?: awaits a wrong screen lock attempt (YES) or the unlock after one (NO). */
class LoginFailedBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.login_failed"
    override val displayName = "Login failed?"
    override val description = "Waits for a failed or successful screen unlock: YES when an attempt to unlock the device " +
        "failed, NO when the device was unlocked after failed attempts. Only PIN, password and pattern count, not " +
        "fingerprint or face unlock. Needs FlowPilot as device administrator."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = "May be unreliable on some devices, especially the count of failed attempts; other device " +
        "administrators can interfere."
    override val permissions = listOf(AccessibilityPermissions.admin)
    override val outputs = listOf(OutputSpec("attempts", "Failed attempts", "Number of failed attempts."))

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.host.checkLoginWatch()
        val event = ctx.waitFor { hosts.host.loginEvents().first() }
        ctx.setOutput("attempts", Value.of(event.attempts))
        return if (event.failed) Port.YES else Port.NO
    }
}

/** Notification channel pick?: lets the user choose one of FlowPilot's notification channels. */
class NotificationChannelPickBlock(ui: UiHosts, private val hosts: ExtraUiHosts) : DialogBlock(ui) {
    override val typeId = "interface.notification_channel_pick"
    override val displayName = "Notification channel pick?"
    override val description = "Lets the user choose one of FlowPilot's notification channels. YES when chosen, NO when " +
        "the dialog was cancelled or the timeout expired."
    override val params = DIALOG_TAIL
    override val outputs = listOf(OutputSpec("channel", "Picked channel", "Id of the chosen channel."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val channels = hosts.host.channels()
        if (channels.isEmpty()) throw BlockFailure("FlowPilot has no notification channels yet", "IllegalStateException")
        return DialogRequest.Choice(
            null,
            channels.map { ChoiceItem(Value.Text(it.id), it.name, it.description) },
            emptyList(), multiSelect = false, allowNone = false, sort = false,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val key = (result as? DialogResult.Chosen)?.keys?.firstOrNull() ?: return Port.NO
        ctx.setOutput("channel", key)
        return Port.YES
    }
}

/** Media button: awaits a press of a media button (headset, Bluetooth, lock screen). */
class MediaButtonBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.media_button"
    override val displayName = "Media button"
    override val description = "Waits until a media button was pressed, e.g. on a headset or Bluetooth device. A media " +
        "player started afterwards takes the buttons unless Override is on."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("buttons", "Buttons", ParamType.CHOICES, choices = MediaKey.entries.map { Choice(it.id, it.label) },
            help = "Buttons to wait for; default is all."),
        ParamSpec("override", "Override", ParamType.BOOLEAN, Value.FALSE,
            help = "Try to take the buttons from other apps by briefly playing silence; may not work on all devices."),
    )
    override val outputs = listOf(OutputSpec("button", "Button pressed", "Key code of the button, e.g. 85 = play/pause."))

    override suspend fun execute(ctx: BlockContext): Port {
        val keys = ctx.choiceIds("buttons").mapTo(HashSet()) { id ->
            (MediaKey.of(id) ?: invalidArgument("Buttons", "unknown button '$id'")).keyCode
        }
        val override = ctx.param("override").truthy
        val code = ctx.waitFor { hosts.host.awaitMediaButton(keys, override) }
        ctx.setOutput("button", Value.of(code))
        return Port.OK
    }
}

/** Attention light: switches the notification/attention LED through the privileged service. */
class AttentionLightBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.attention_light"
    override val displayName = "Attention light"
    override val description = "Turns the attention LED on or off. The fiber proceeds immediately. Most current devices " +
        "have no such LED."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = "Needs the privileged service. This feature isn't officially supported by Android " +
        "and may not work on all devices."
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("light", "Light", ParamType.BOOLEAN, Value.FALSE, help = "On or off; default is off."),
        ParamSpec("color", "Color", ParamType.NUMBER, help = "ARGB color of the light; default is white."),
    )

    override fun summary(block: Block) = if (block.paramText("light") == "true") "Attention light on" else displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val on = ctx.param("light").truthy
        val color = ctx.number("color", "Color")?.toLong()?.toInt() ?: WHITE
        val shells = hosts.shells
        val state = shells.privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        ctx.waitFor { shells.privileged.system(PrivilegedSysOp.ATTENTION_LIGHT, color.toString(), if (on) 1 else 0) }
        return Port.OK
    }

    private companion object {
        const val WHITE = -1 // 0xFFFFFFFF
    }
}

/** Floating button show: shows a button in a floating toolbar until it's clicked. */
class FloatingButtonShowBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.floating_button_show"
    override val displayName = "Floating button show"
    override val description = "Shows a button in a floating toolbar above other apps until it was clicked. The fiber " +
        "waits for the click. Drag the toolbar to move it. Needs the \"appear on top\" privilege."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.overlay)
    override val params = listOf(
        ParamSpec("icon", "Icon URI", ParamType.TEXT, help = "URI or file path of the button image, shown in one color; default is a dot.", picker = ParamPicker.FILE),
        ParamSpec("color", "Color", ParamType.NUMBER, help = "RGB color of the button background; default is blue."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val color = (ctx.number("color", "Color")?.toLong()?.toInt() ?: BLUE) or OPAQUE
        ctx.waitFor { hosts.host.floatingButton(ctx.argText("icon"), color) }
        return Port.OK
    }

    private companion object {
        const val BLUE = 0x3F7FBF
        const val OPAQUE = -0x1000000 // alpha ignored
    }
}

/** Quick Settings tile show?: shows one of FlowPilot's Quick Settings tiles until it's clicked. */
class QuickSettingsTileShowBlock(private val hosts: ExtraUiHosts) : BlockDefinition {
    override val typeId = "interface.quick_settings_tile_show"
    override val displayName = "Quick Settings tile show?"
    override val description = "Shows a Quick Settings tile until it was clicked (YES). NO when no FlowPilot tile was " +
        "added, all are busy, or the user removed the tile. Add the tiles first: open Quick Settings, tap the pen and " +
        "drag the \"FlowPilot\" tiles into place. At most 9 tiles show at the same time."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("label", "Label", ParamType.TEXT, help = "Tile caption."),
        ParamSpec("icon", "Icon URI", ParamType.TEXT, help = "URI or file path of the tile image, shown in one color.", picker = ParamPicker.FILE),
        ParamSpec("subtitle", "Subtitle", ParamType.TEXT, help = "Shown below the label if supported (Android 10+)."),
        ParamSpec("active", "State", ParamType.BOOLEAN, Value.FALSE, help = "Draw the tile as active (bright); default is inactive."),
        ParamSpec("flags", "Flags", ParamType.CHOICES, choices = listOf(Choice("unlock", "Unlock first")),
            help = "Unlock first: on the lock screen, ask to unlock before the click counts. Ignored for a long click."),
    )
    override val outputs = listOf(OutputSpec("flags", "Flags",
        "Bits of the click: 0x80 long pressed (Android 8+), 0x400000 lock screen showing, 0x800000 device secure."))

    override fun summary(block: Block) = block.paramText("label")?.let { "Tile $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val flags = ctx.choiceIds("flags").toSet()
        flags.firstOrNull { it != "unlock" }?.let { invalidArgument("Flags", "unknown flag '$it'") }
        val spec = TileSpec(ctx.argText("label") ?: "FlowPilot", ctx.argText("icon"), ctx.argText("subtitle"),
            ctx.param("active").truthy, "unlock" in flags)
        val clicked = ctx.waitFor { hosts.host.tile(spec) } ?: return Port.NO
        ctx.setOutput("flags", Value.of(clicked))
        return Port.YES
    }
}

private val WEB_ALLOW_DEFAULT = setOf(WebAllow.JAVASCRIPT.id, WebAllow.DOM_STORAGE.id)

/** Dialog web?: shows a web page or HTML in a dialog. */
class DialogWebBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "interface.dialog_web"
    override val displayName = "Dialog web?"
    override val description = "Shows a web or HTML page in a dialog. YES when OK was pressed or the page went to " +
        "http://localhost/ok, NO when it was dismissed, went to http://localhost/cancel or the timeout expired. " +
        "The HTML page is shown at http://localhost. Scripts can call flowpilot.setOkButtonEnabled(true) and cancel " +
        "the \"flowpilot.ok\" event to keep the dialog open."
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Dialog title; default is none."),
        ParamSpec("url", "Page URL", ParamType.TEXT, help = "URL to show: http(s), file or content; default is http://localhost, the HTML page."),
        ParamSpec("html", "HTML page", ParamType.TEXT, multiline = true, help = "Full page source (UTF-8) shown at http://localhost."),
        ParamSpec("okPattern", "Regular expression", ParamType.TEXT,
            help = "Enable the OK button while the page URL matches, e.g. .* for always; default is disabled."),
        ParamSpec("userAgent", "User agent", ParamType.TEXT, help = "User-Agent header; default is the system's."),
        ParamSpec("viewport", "Viewport", ParamType.BOOLEAN, Value.FALSE,
            help = "Confine the page width to the dialog; default uses the page's viewport tag or a wide viewport."),
        ParamSpec("allowed", "Allowed", ParamType.CHOICES, choices = WebAllow.entries.map { Choice(it.id, it.label) },
            help = "What the page may use; default is JavaScript and DOM storage. Content URIs need Content access, files File access."),
    ) + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("url", "Result page URL", "URL of the page that closed the dialog, with any query; null if unavailable."),
        OutputSpec("pageTitle", "Result page title", "Title of that page; null if unavailable."),
    )

    override fun summary(block: Block) = block.paramText("url")?.let { "Web $it" } ?: block.paramText("title")?.let { "Web $it" } ?: displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val url = ctx.argText("url") ?: WebPages.HOME
        if (!WEB_SCHEMES.containsMatchIn(url)) invalidArgument("Page URL", "'$url' isn't an http(s), file or content URL")
        val pattern = ctx.argText("okPattern")
        if (pattern != null) runCatching { Regex(pattern) }.getOrElse { invalidArgument("Regular expression", it.message ?: "invalid") }
        val allowed = if (ctx.isParamSet("allowed") && ctx.param("allowed") != Value.Null) {
            ctx.choiceIds("allowed").toSet().onEach { id ->
                if (WebAllow.entries.none { it.id == id }) invalidArgument("Allowed", "unknown feature '$id'")
            }
        } else {
            WEB_ALLOW_DEFAULT
        }
        return DialogRequest.Web(ctx.argText("title"), url, ctx.text("html"), pattern, ctx.argText("userAgent"),
            ctx.param("viewport").truthy, allowed)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val web = result as? DialogResult.Web ?: return Port.NO
        ctx.setOutput("url", Value.of(web.url))
        ctx.setOutput("pageTitle", Value.of(web.pageTitle))
        return if (web.ok) Port.YES else Port.NO
    }

    private companion object {
        val WEB_SCHEMES = Regex("^(https?|file|content):", RegexOption.IGNORE_CASE)
    }
}

/**
 * Icon pick? (RESEARCH §36): the user chooses an icon of FlowPilot's own set; the URI is a content URI
 * that Floating button show, Quick Settings tile show and notifications can draw.
 */
class IconPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "interface.icon_pick"
    override val displayName = "Icon pick?"
    override val description = "Lets the user choose an icon. The fiber pauses until an icon was chosen (YES), or the " +
        "dialog was cancelled or the timeout expired (NO)."
    override val params = listOf(
        ParamSpec("initial", "Initial icon", ParamType.TEXT, help = "URI of the icon selected at first; default is none."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("uri", "Icon URI", "Content URI of the chosen icon, a text."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest = DialogRequest.IconPick(null, ctx.argText("initial"))

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val uri = (result as? DialogResult.Text)?.text ?: return Port.NO
        ctx.setOutput("uri", Value.of(uri))
        return Port.YES
    }
}
