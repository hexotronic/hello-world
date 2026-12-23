package app.flowpilot.blocks

import app.flowpilot.engine.ArgumentPicker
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
import app.flowpilot.engine.PickOption
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull

/** Common actions of activities (Android's Intent constants), offered while typing. */
internal val ACTIVITY_ACTIONS = listOf(
    "android.intent.action.VIEW", "android.intent.action.EDIT", "android.intent.action.SEND",
    "android.intent.action.SENDTO", "android.intent.action.SEND_MULTIPLE", "android.intent.action.MAIN",
    "android.intent.action.SEARCH", "android.intent.action.WEB_SEARCH", "android.intent.action.DIAL",
    "android.intent.action.DELETE", "android.intent.action.INSERT", "android.intent.action.INSERT_OR_EDIT",
    "android.intent.action.CREATE_DOCUMENT", "android.intent.action.OPEN_DOCUMENT", "android.intent.action.OPEN_DOCUMENT_TREE",
    "android.intent.action.GET_CONTENT", "android.intent.action.PICK", "android.intent.action.TRANSLATE",
    "android.intent.action.VOICE_COMMAND", "android.settings.SETTINGS", "android.settings.APPLICATION_DETAILS_SETTINGS",
)

/** Common categories. */
internal val INTENT_CATEGORIES = listOf(
    "android.intent.category.DEFAULT", "android.intent.category.LAUNCHER", "android.intent.category.BROWSABLE",
    "android.intent.category.HOME", "android.intent.category.OPENABLE", "android.intent.category.APP_BROWSER",
    "android.intent.category.APP_CALCULATOR", "android.intent.category.APP_CALENDAR", "android.intent.category.APP_CONTACTS",
    "android.intent.category.APP_EMAIL", "android.intent.category.APP_GALLERY", "android.intent.category.APP_MAPS",
    "android.intent.category.APP_MESSAGING", "android.intent.category.APP_MUSIC",
)

/** Common system broadcasts for Broadcast receive. */
internal val BROADCAST_ACTIONS = listOf(
    "android.intent.action.BOOT_COMPLETED", "android.intent.action.SCREEN_ON", "android.intent.action.SCREEN_OFF",
    "android.intent.action.USER_PRESENT", "android.intent.action.ACTION_POWER_CONNECTED",
    "android.intent.action.ACTION_POWER_DISCONNECTED", "android.intent.action.BATTERY_LOW", "android.intent.action.BATTERY_OKAY",
    "android.intent.action.AIRPLANE_MODE", "android.intent.action.HEADSET_PLUG", "android.intent.action.TIME_TICK",
    "android.intent.action.TIMEZONE_CHANGED", "android.intent.action.LOCALE_CHANGED", "android.intent.action.PACKAGE_ADDED",
    "android.intent.action.PACKAGE_REMOVED", "android.intent.action.DOCK_EVENT", "android.app.action.NEXT_ALARM_CLOCK_CHANGED",
    "android.bluetooth.adapter.action.STATE_CHANGED", "android.media.RINGER_MODE_CHANGED",
)

private val BOOT_ACTIONS = setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.LOCKED_BOOT_COMPLETED")

internal val APP_PACKAGE = ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of the app, e.g. com.example.app.")

/** Parameters describing an intent: package, class, action, data URI, MIME type, category, extras, flags. */
private fun intentParams(classLabel: String, actions: List<String>, flags: List<Choice>, flagHelp: String) = listOf(
    ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of the component."),
    ParamSpec("class", classLabel, ParamType.TEXT,
        help = "Class name of the component; a name starting with \".\" is relative to the package."),
    ParamSpec("action", "Action", ParamType.TEXT, suggestions = actions, help = "Action to perform."),
    ParamSpec("dataUri", "Data URI", ParamType.TEXT,
        help = "URI of the data to handle; a file path is shared through FlowPilot with read access."),
    ParamSpec("mimeType", "MIME type", ParamType.TEXT, help = "Type of the data, e.g. text/plain or image/*.", picker = ParamPicker.MIME_TYPE),
    ParamSpec("category", "Category", ParamType.TEXT, suggestions = INTENT_CATEGORIES,
        help = "Category of the action; an array (or comma-separated list) for several."),
    ParamSpec("extras", "Extras", ParamType.ANY,
        help = "Dictionary with extended data. Give conversion types for values other apps expect in a certain type, " +
            "e.g. {\"android.intent.extra.TEXT\" as CharSequence: \"Hi\", \"count\" as Int: 3}."),
    ParamSpec("flags", "Flags", ParamType.CHOICES, choices = flags, help = flagHelp),
)

/** The intent the block's arguments describe. */
internal fun BlockContext.intentSpec(withExtras: Boolean = true): IntentSpec {
    val extras = if (!withExtras) null else when (val v = param("extras")) {
        Value.Null -> null
        is Value.Dict -> v
        else -> invalidArgument("Extras", "must be a dictionary")
    }
    return IntentSpec(
        packageName = text("package")?.trim()?.ifEmpty { null },
        className = text("class")?.trim()?.ifEmpty { null },
        action = text("action")?.trim()?.ifEmpty { null },
        dataUri = text("dataUri")?.ifEmpty { null },
        mimeType = text("mimeType")?.trim()?.ifEmpty { null },
        categories = textList(param("category")),
        extras = extras,
        flags = if (withExtras) choiceIds("flags") else emptySet(),
    )
}

private fun requireTarget(spec: IntentSpec, what: String) {
    if (spec.packageName == null && spec.className == null && spec.action == null && spec.dataUri == null) {
        throw BlockFailure("Give at least a package, a class, an action or a data URI of the $what", "IllegalArgumentException")
    }
    if (spec.className != null && spec.packageName == null) invalidArgument("Package", "must be set with a class")
}

private fun intentSummary(block: Block, fallback: String): String {
    val cls = block.paramText("class")?.substringAfterLast('.')
    val target = block.paramText("action")?.substringAfterLast('.') ?: cls ?: block.paramText("package")
    return if (target != null) "$fallback $target" else fallback
}

/** "Pick activity": fills package and class from the launcher's activities. */
internal class ActivityPicker(private val apps: AppHost) : ArgumentPicker {
    override val label = "Pick activity"

    override fun options(): List<PickOption> {
        val activities = apps.launcherActivities().sortedBy { it.label.lowercase() }
        if (activities.isEmpty()) throw BlockFailure("No apps found")
        return activities.map {
            PickOption(it.label, "${it.packageName}/${it.className}",
                mapOf("package" to Value.Text(it.packageName), "class" to Value.Text(it.className)))
        }
    }
}

/** App start: starts an activity and proceeds at once. */
class AppStartBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_start"
    override val displayName = "App start"
    override val description = "Starts an app activity. The fiber proceeds immediately; use App decision? to wait for " +
        "the activity to finish. Name the activity by its package and class (Pick activity), or by action and data URI. " +
        "With only the package the app starts like from the launcher. Failures usually mean the activity isn't exported, " +
        "is disabled or protected by a permission."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.overlay)
    override val params = intentParams("Activity class", ACTIVITY_ACTIONS, IntentFlags.ACTIVITY, "Launch flags.") + listOf(
        ParamSpec("launchOptions", "Launch options", ParamType.ANY,
            help = "Dictionary with activity launch options, e.g. {\"android.activity.launchDisplayId\" as Int: 1} or " +
                "{\"android:activity.launchBounds\" as Rect: [0, 0, 800, 600]}."),
        ParamSpec("chooser", "Chooser", ParamType.BOOLEAN, Value.FALSE,
            help = "Let the user choose the app when several can handle the intent."),
    )
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)

    override fun summary(block: Block) = intentSummary(block, "Start")

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec()
        requireTarget(spec, "activity")
        val options = when (val v = ctx.param("launchOptions")) {
            Value.Null -> null
            is Value.Dict -> v
            else -> invalidArgument("Launch options", "must be a dictionary")
        }
        apps.startActivity(spec, options, ctx.param("chooser").truthy)
        return Port.OK
    }
}

/** App decision?: starts an activity for a result and waits until it has finished. */
class AppDecisionBlock(ui: UiHosts, apps: AppHost) : DialogBlock(ui) {
    override val typeId = "apps.app_decision"
    override val displayName = "App decision?"
    override val description = "Starts an app activity and waits until it has finished or the timeout expired. YES if " +
        "the activity replied with an OK result, otherwise NO. Only some activities return a meaningful result, mostly " +
        "those that pick, insert or delete content. Like a dialog it is opened from a notification unless Show window is on."
    override val category = BlockCategory.APPS
    override val params = intentParams("Activity class", ACTIVITY_ACTIONS, IntentFlags.ACTIVITY, "Launch flags.") +
        ParamSpec("launchOptions", "Launch options", ParamType.ANY, help = "Dictionary with activity launch options.") +
        DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("resultUri", "Result URI", "URI the activity returned, e.g. of the picked item."),
        OutputSpec("resultExtras", "Result extras", "Dictionary with the extended result data."),
    )
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)

    override fun summary(block: Block) = intentSummary(block, "Start")

    override fun request(ctx: BlockContext): DialogRequest {
        val spec = ctx.intentSpec()
        requireTarget(spec, "activity")
        val options = ctx.param("launchOptions") as? Value.Dict
        return DialogRequest.ActivityStart("Start ${spec.action ?: spec.packageName ?: "app"}", spec, options)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val r = result as? DialogResult.ActivityResult ?: return Port.NO
        ctx.setOutput("resultUri", Value.of(r.uri))
        ctx.setOutput("resultExtras", r.extras ?: Value.Null)
        return if (r.code == RESULT_OK) Port.YES else Port.NO
    }

    private companion object {
        /** Android's Activity.RESULT_OK. */
        const val RESULT_OK = -1
    }
}

/** Service start: starts an app service. */
class ServiceStartBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.service_start"
    override val displayName = "Service start"
    override val description = "Starts an app service. The fiber proceeds immediately. With package and/or class a " +
        "specific service is started. Failures usually mean the service isn't exported, is disabled or protected by a " +
        "permission; Android 8+ also refuses to start background services of apps that aren't running."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = intentParams("Service class", emptyList(), IntentFlags.SERVICE, "Intent flags.") +
        ParamSpec("foreground", "Foreground", ParamType.BOOLEAN, Value.FALSE,
            help = "Start the service in the foreground state (Android 8+); the service must then show a notification.")

    override fun summary(block: Block) = intentSummary(block, "Start service")

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec()
        requireTarget(spec, "service")
        apps.startService(spec, ctx.param("foreground").truthy)
        return Port.OK
    }
}

/** Broadcast send: sends a broadcast. */
class BroadcastSendBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.broadcast_send"
    override val displayName = "Broadcast send"
    override val description = "Sends an app broadcast. The fiber proceeds immediately. With package and/or class only " +
        "that receiver gets it. Since Android 8 apps receive most implicit broadcasts only while running; give the " +
        "package to reach a receiver declared in an app's manifest."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = intentParams("Receiver class", emptyList(), IntentFlags.BROADCAST, "Broadcast flags.")

    override fun summary(block: Block) = intentSummary(block, "Broadcast")

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec()
        if (spec.action == null && spec.packageName == null) invalidArgument("Action", "must be set")
        apps.sendBroadcast(spec)
        return Port.OK
    }
}

/** Broadcast decision?: sends an ordered broadcast and waits for the result. */
class BroadcastDecisionBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.broadcast_decision"
    override val displayName = "Broadcast decision?"
    override val description = "Sends an ordered app broadcast and waits until all receivers had it. YES if the result " +
        "code is OK (-1), otherwise NO; the result starts as cancelled (0), so a receiver has to answer OK."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val params = intentParams("Receiver class", emptyList(), IntentFlags.BROADCAST, "Broadcast flags.")
    override val outputs = listOf(
        OutputSpec("resultCode", "Result code", "Result code the receivers left; -1 on the YES path."),
        OutputSpec("resultData", "Result data", "Text result data."),
        OutputSpec("resultExtras", "Result extras", "Dictionary with the extended result data."),
    )

    override fun summary(block: Block) = intentSummary(block, "Broadcast")

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec()
        if (spec.action == null && spec.packageName == null) invalidArgument("Action", "must be set")
        val result = ctx.waitFor { apps.sendOrderedBroadcast(spec) }
        ctx.setOutput("resultCode", Value.of(result.code))
        ctx.setOutput("resultData", Value.of(result.data))
        ctx.setOutput("resultExtras", result.extras ?: Value.Null)
        return if (result.code == -1) Port.YES else Port.NO
    }
}

/** Broadcast receive: waits for a broadcast. */
class BroadcastReceiveBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.broadcast_receive"
    override val displayName = "Broadcast receive"
    override val description = "Waits for an app broadcast. The fiber pauses until a matching broadcast has been " +
        "received. \"Boot completed\" proceeds after the next start of the device when the fiber goes on there " +
        "(\"Run on system startup\" in the settings)."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("action", "Action", ParamType.TEXT, suggestions = BROADCAST_ACTIONS, help = "Action to wait for."),
        ParamSpec("scheme", "URI scheme", ParamType.TEXT, help = "Scheme of the data URI to wait for, e.g. package or file."),
        ParamSpec("authority", "URI authority", ParamType.TEXT, help = "Authority (host, optionally :port) of the data URI."),
        ParamSpec("path", "URI path", ParamType.TEXT, help = "Path of the data URI; * matches any characters."),
        ParamSpec("mimeType", "MIME type", ParamType.TEXT, help = "Type of the data to wait for.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("category", "Category", ParamType.TEXT, suggestions = INTENT_CATEGORIES,
            help = "Category the broadcast must have; an array for several."),
        ParamSpec("sticky", "Use sticky", ParamType.BOOLEAN, Value.FALSE,
            help = "Proceed at once with the current sticky broadcast if there is one (e.g. battery changed)."),
    )
    override val outputs = listOf(
        OutputSpec("broadcastAction", "Broadcast action", "Action of the received broadcast."),
        OutputSpec("broadcastUri", "Broadcast URI", "Data URI of the received broadcast."),
        OutputSpec("broadcastMimeType", "Broadcast MIME type", "Type of the data."),
        OutputSpec("broadcastCategories", "Broadcast categories", "Array of the categories."),
        OutputSpec("broadcastExtras", "Broadcast extras", "Dictionary with the extended data."),
    )

    override fun summary(block: Block) = block.paramText("action")?.let { "Await ${it.substringAfterLast('.')}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val action = ctx.text("action")?.trim()?.ifEmpty { null } ?: invalidArgument("Action", "must be set")
        if (action in BOOT_ACTIONS) {
            // Android sends it before flows resume: count a new boot since the fiber began waiting
            val since = ctx.state
            if (since is Value.Num && since.value.toInt() != apps.bootCount()) {
                ctx.state = Value.Null
                assign(ctx, ReceivedBroadcast(action, null, null, emptyList(), null))
                return Port.OK
            }
            ctx.state = Value.of(apps.bootCount())
            ctx.waitFor { awaitCancellation() }
        }
        val filter = BroadcastFilter(
            action = action,
            scheme = ctx.text("scheme")?.ifEmpty { null },
            authority = ctx.text("authority")?.ifEmpty { null },
            path = ctx.text("path")?.ifEmpty { null },
            mimeType = ctx.text("mimeType")?.ifEmpty { null },
            categories = textList(ctx.param("category")),
        )
        val received = ctx.waitFor { apps.awaitBroadcast(filter, ctx.param("sticky").truthy) }
        assign(ctx, received)
        return Port.OK
    }

    private fun assign(ctx: BlockContext, b: ReceivedBroadcast) {
        ctx.setOutput("broadcastAction", Value.of(b.action))
        ctx.setOutput("broadcastUri", Value.of(b.uri))
        ctx.setOutput("broadcastMimeType", Value.of(b.mimeType))
        ctx.setOutput("broadcastCategories", Value.Arr(b.categories.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("broadcastExtras", b.extras ?: Value.Null)
    }
}

private val MAYBE_IMMEDIATELY = ProceedMode("maybe_immediately", "Maybe immediately",
    "Proceed at once with one or no match; with several, let the user choose.")
private val WHEN_PICKED = ProceedMode("when_picked", "When user picked", "Always let the user choose.")

/** Resolve activity?/receiver?/service?: finds the component that handles an intent. */
class ResolveBlock private constructor(
    private val ui: UiHosts,
    private val apps: AppHost,
    private val componentKind: ComponentKind,
    override val typeId: String,
    override val displayName: String,
    private val noun: String,
    classLabel: String,
) : DialogBlock(ui) {
    override val description = "Resolves the app $noun that handles an intent. Immediately takes the best match; " +
        "Maybe immediately asks the user only if several match; When user picked always asks. YES with a match, NO " +
        "if none matched or the user cancelled."
    override val category = BlockCategory.APPS
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, MAYBE_IMMEDIATELY, WHEN_PICKED)
    override val params = intentParams(classLabel, if (componentKind == ComponentKind.ACTIVITY) ACTIVITY_ACTIONS else emptyList(),
        emptyList(), "").filter { it.id != "extras" && it.id != "flags" } + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("resolvedPackage", "Resolved package", "Package name of the resolved $noun."),
        OutputSpec("resolvedClass", "Resolved ${noun} class", "Class name of the resolved $noun."),
        OutputSpec("displayName", "Display name", "Title of the resolved $noun."),
    )

    override fun summary(block: Block) = intentSummary(block, "Resolve")

    override fun request(ctx: BlockContext): DialogRequest = error("not used")

    override fun answer(ctx: BlockContext, result: DialogResult): Port = Port.NO

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec(withExtras = false)
        val found = apps.resolve(componentKind, spec)
        val chosen = when {
            found.isEmpty() -> null
            ctx.proceed == ProceedMode.IMMEDIATELY.id || (ctx.proceed == MAYBE_IMMEDIATELY.id && found.size == 1) -> found.first()
            else -> pick(ctx, found)
        }
        ctx.setOutput("resolvedPackage", Value.of(chosen?.packageName))
        ctx.setOutput("resolvedClass", Value.of(chosen?.className))
        ctx.setOutput("displayName", Value.of(chosen?.label))
        return if (chosen != null) Port.YES else Port.NO
    }

    private suspend fun pick(ctx: BlockContext, found: List<ComponentEntry>): ComponentEntry? {
        val items = found.mapIndexed { i, c -> ChoiceItem(Value.of(i), c.label, c.packageName) }
        val request = DialogRequest.Choice("Choose $noun", items, emptyList(), multiSelect = false, allowNone = false, sort = false)
        val timeout = ctx.number("timeout", "Timeout")
        val channel = ctx.text("channel")
        val showWindow = ctx.param("showWindow").truthy
        val origin = ctx.origin()
        val result = ctx.waitFor {
            if (timeout == null) {
                ui.dialogs.show(origin, request, channel, showWindow)
            } else {
                withTimeoutOrNull((timeout * 1000).toLong()) { ui.dialogs.show(origin, request, channel, showWindow) }
                    ?: DialogResult.Cancelled
            }
        }
        val index = (result as? DialogResult.Chosen)?.keys?.firstOrNull()?.toNumber()?.toInt() ?: return null
        return found.getOrNull(index)
    }

    companion object {
        fun activity(ui: UiHosts, apps: AppHost) =
            ResolveBlock(ui, apps, ComponentKind.ACTIVITY, "apps.resolve_activity", "Resolve activity?", "activity", "Activity class")

        fun receiver(ui: UiHosts, apps: AppHost) =
            ResolveBlock(ui, apps, ComponentKind.RECEIVER, "apps.resolve_receiver", "Resolve receiver?", "receiver", "Receiver class")

        fun service(ui: UiHosts, apps: AppHost) =
            ResolveBlock(ui, apps, ComponentKind.SERVICE, "apps.resolve_service", "Resolve service?", "service", "Service class")
    }
}

/** Preferred activity?: the default app the user chose for an intent. */
class PreferredActivityBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.preferred_activity"
    override val displayName = "Preferred activity?"
    override val description = "Gets the default app activity the user has chosen for an intent. YES if there is a " +
        "default, otherwise NO. Starting an activity doesn't need this; Android resolves the default itself. May be " +
        "wrong on Android 10+ because the system call behind it is deprecated."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val params = intentParams("Activity class", ACTIVITY_ACTIONS, emptyList(), "")
        .filter { it.id != "extras" && it.id != "flags" }
    override val outputs = listOf(
        OutputSpec("resolvedPackage", "Resolved package", "Package name of the preferred activity."),
        OutputSpec("resolvedClass", "Resolved activity class", "Class name of the preferred activity."),
        OutputSpec("displayName", "Display name", "Title of the preferred activity."),
    )

    override fun summary(block: Block) = intentSummary(block, "Default for")

    override suspend fun execute(ctx: BlockContext): Port {
        val preferred = apps.preferredActivity(ctx.intentSpec(withExtras = false))
        ctx.setOutput("resolvedPackage", Value.of(preferred?.packageName))
        ctx.setOutput("resolvedClass", Value.of(preferred?.className))
        ctx.setOutput("displayName", Value.of(preferred?.label))
        return if (preferred != null) Port.YES else Port.NO
    }
}

/** App start voice: starts an activity for voice interaction (category VOICE). */
class AppStartVoiceBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_start_voice"
    override val displayName = "App start voice"
    override val description = "Starts an app activity for \"voice interaction\", possibly without a visible UI. Like " +
        "App start, but the category Voice is always included. Android 6+. Fails if the activity isn't exported, is " +
        "disabled, protected by a permission or doesn't support voice interaction."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.overlay)
    override val params = intentParams("Activity class", ACTIVITY_ACTIONS, IntentFlags.ACTIVITY, "Launch flags.")
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)

    override fun summary(block: Block) = intentSummary(block, "Start voice")

    override suspend fun execute(ctx: BlockContext): Port {
        val base = ctx.intentSpec()
        requireTarget(base, "activity")
        val spec = base.copy(categories = (base.categories + VOICE_CATEGORY).distinct())
        apps.startActivity(spec, null, false)
        return Port.OK
    }

    companion object {
        const val VOICE_CATEGORY = "android.intent.category.VOICE"
    }
}

private val SHORTCUT_LOOKS = listOf(
    ParamSpec("label", "Label", ParamType.TEXT, help = "Caption of the shortcut; default is the name of the activity."),
    ParamSpec("icon", "Icon URI", ParamType.TEXT, help = "URI or file of an image for the shortcut; default is the activity's icon.", picker = ParamPicker.FILE),
)

private const val SHORTCUT_PRIVACY = "The launcher can read everything in a shortcut, so don't put sensitive data in it."

/** App shortcut install: pins a shortcut to an activity on the home screen. */
class AppShortcutInstallBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_shortcut_install"
    override val displayName = "App shortcut install?"
    override val description = "Asks the default launcher to pin a shortcut to an app activity on the home screen; the " +
        "user confirms it. NO if the launcher can't pin shortcuts or the device is locked, otherwise YES. With only a " +
        "package the shortcut starts the app like the launcher. $SHORTCUT_PRIVACY"
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val params = SHORTCUT_LOOKS + intentParams("Activity class", ACTIVITY_ACTIONS, IntentFlags.ACTIVITY, "Launch flags.")
    override val outputs = listOf(OutputSpec("id", "Shortcut id", "Id of the installed shortcut, for App shortcut update."))
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)

    override fun summary(block: Block) = block.paramText("label")?.let { "Install shortcut $it" } ?: intentSummary(block, "Install shortcut")

    override suspend fun execute(ctx: BlockContext): Port {
        val spec = ctx.intentSpec()
        requireTarget(spec, "activity")
        val id = apps.pinShortcut(ctx.text("label")?.ifBlank { null }, ctx.text("icon")?.trim()?.ifEmpty { null }, spec) ?: return Port.NO
        ctx.setOutput("id", Value.Text(id))
        return Port.YES
    }
}

/** App shortcut update: changes a shortcut FlowPilot pinned. */
class AppShortcutUpdateBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_shortcut_update"
    override val displayName = "App shortcut update?"
    override val description = "Changes a shortcut installed with App shortcut install?. NO if the shortcut doesn't exist, " +
        "can't be changed or Android limited the calls, otherwise YES. Android 8+. $SHORTCUT_PRIVACY"
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val params = listOf(ParamSpec("id", "Shortcut id", ParamType.TEXT, help = "Id from App shortcut install?.")) +
        SHORTCUT_LOOKS + intentParams("Activity class", ACTIVITY_ACTIONS, IntentFlags.ACTIVITY, "Launch flags.")
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)

    override fun summary(block: Block) = block.paramText("label")?.let { "Update shortcut $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("id")?.trim()?.ifEmpty { null } ?: invalidArgument("Shortcut id", "is required")
        val spec = ctx.intentSpec()
        requireTarget(spec, "activity")
        return if (apps.updateShortcut(id, ctx.text("label")?.ifBlank { null }, ctx.text("icon")?.trim()?.ifEmpty { null }, spec)) Port.YES else Port.NO
    }
}

/** App shortcut start: starts an app from a shortcut. */
class AppShortcutStartBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_shortcut_start"
    override val displayName = "App shortcut start"
    override val description = "Starts an app from a shortcut: an intent URI (intent:…#Intent;…;end, as other apps and " +
        "adb show it) or the id of a shortcut installed with App shortcut install?. A shortcut is stored in the flow " +
        "and may contain private data of the app; be careful when sharing the flow."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.overlay)
    override val params = listOf(ParamSpec("shortcut", "Shortcut", ParamType.TEXT, help = "Intent URI or shortcut id."))

    override fun summary(block: Block) = block.paramText("shortcut")?.let { "Start shortcut ${it.take(40)}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val shortcut = ctx.text("shortcut")?.trim()?.ifEmpty { null } ?: invalidArgument("Shortcut", "is required")
        apps.startShortcut(shortcut)
        return Port.OK
    }
}
