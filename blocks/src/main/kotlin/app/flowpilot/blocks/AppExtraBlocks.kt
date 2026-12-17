package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import java.util.regex.PatternSyntaxException

private fun BlockContext.extraText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun BlockContext.appPackage(): String = extraText("package") ?: invalidArgument("Package", "must be set")

private const val APP_NOTIFICATION_NOTICE = "Needs the privileged service (Shizuku). This feature isn't officially " +
    "supported by Android and may not work on all devices."
private const val OLD_ANDROID_NOTICE = "Needs the privileged service (Shizuku) and Android 5 to 7.1. This feature isn't " +
    "officially supported by Android."

/** Calls the privileged service for an app notification setting; null result for setters. */
private suspend fun BlockContext.notificationCall(privileged: PrivilegedHost, op: PrivilegedSysOp, arg: String, flag: Int = 0): String? {
    val state = privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
    return waitFor { privileged.systemResult(op, arg, flag) }
}

/** App notifications enabled?: whether an app may show notifications. */
class AppNotificationsEnabledBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_enabled"
    override val displayName = "App notifications enabled?"
    override val description = "Checks if an app is allowed to show notifications: YES if it is, otherwise NO."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = APP_NOTIFICATION_NOTICE
    override val params = listOf(APP_PACKAGE)

    override fun summary(block: Block) = block.paramText("package")?.let { "Notifications of $it?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port =
        if (ctx.notificationCall(privileged, PrivilegedSysOp.APP_NOTIFICATIONS_GET, ctx.appPackage()) == "1") Port.YES else Port.NO
}

/** App notifications set state: allows or blocks an app's notifications. */
class AppNotificationsSetStateBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_set_state"
    override val displayName = "App notifications set state"
    override val description = "Enables or disables notifications of an app."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = APP_NOTIFICATION_NOTICE
    override val params = listOf(
        APP_PACKAGE,
        ParamSpec("enabled", "Notifications", ParamType.BOOLEAN, Value.TRUE, help = "Enable (on) or disable (off) notifications."),
    )

    override fun summary(block: Block) = block.paramText("package")?.let { "Notifications of $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val enable = ctx.param("enabled").let { if (it == Value.Null) true else it.truthy }
        ctx.notificationCall(privileged, PrivilegedSysOp.APP_NOTIFICATIONS_SET, ctx.appPackage(), if (enable) 1 else 0)
        return Port.OK
    }
}

/** Notification priorities (Notification.PRIORITY_*) ⚠ labels. */
private val PRIORITIES = listOf(
    Triple("max", "Maximum", 2), Triple("high", "High", 1), Triple("default", "Default", 0),
    Triple("low", "Low", -1), Triple("min", "Minimum", -2),
)

/** Visibility overrides (Notification.VISIBILITY_*, -1000 = none). */
private val VISIBILITIES = listOf(
    Triple("none", "No override", -1000), Triple("public", "Public", 1), Triple("private", "Private", 0), Triple("secret", "Secret", -1),
)

/** App notifications priority get: the maximum priority an app's notifications may have. */
class AppNotificationsPriorityGetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_priority_get"
    override val displayName = "App notifications priority get"
    override val description = "Gets the maximum priority allowed for notifications of an app: 2 maximum, 1 high, " +
        "0 default, -1 low, -2 minimum. Android 5 to 7.1 only."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = OLD_ANDROID_NOTICE
    override val params = listOf(APP_PACKAGE)
    override val outputs = listOf(OutputSpec("priority", "Priority", "Maximum notification priority allowed for the app."))

    override suspend fun execute(ctx: BlockContext): Port {
        val result = ctx.notificationCall(privileged, PrivilegedSysOp.NOTIFICATION_PRIORITY_GET, ctx.appPackage())
        ctx.setOutput("priority", result?.toIntOrNull()?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** App notifications priority set: sets the maximum priority of an app's notifications. */
class AppNotificationsPrioritySetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_priority_set"
    override val displayName = "App notifications priority set"
    override val description = "Sets the maximum priority allowed for notifications of an app. Android 5 to 7.1 only."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = OLD_ANDROID_NOTICE
    override val params = listOf(
        APP_PACKAGE,
        ParamSpec("priority", "Priority", ParamType.CHOICE, Value.Text("max"), choices = PRIORITIES.map { Choice(it.first, it.second) },
            help = "Maximum notification priority allowed for the app; default is Maximum."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.extraText("priority") ?: "max"
        val value = PRIORITIES.firstOrNull { it.first == id }?.third ?: invalidArgument("Priority", "unknown '$id'")
        ctx.notificationCall(privileged, PrivilegedSysOp.NOTIFICATION_PRIORITY_SET, ctx.appPackage(), value)
        return Port.OK
    }
}

/** App notifications visibility get: an app's notification visibility override. */
class AppNotificationsVisibilityGetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_visibility_get"
    override val displayName = "App notifications visibility get"
    override val description = "Gets the visibility override for notifications of an app: -1000 no override, 1 public, " +
        "0 private, -1 secret. Android 5 to 7.1 only."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = OLD_ANDROID_NOTICE
    override val params = listOf(APP_PACKAGE)
    override val outputs = listOf(OutputSpec("visibility", "Visibility", "Notification visibility override of the app."))

    override suspend fun execute(ctx: BlockContext): Port {
        val result = ctx.notificationCall(privileged, PrivilegedSysOp.NOTIFICATION_VISIBILITY_GET, ctx.appPackage())
        ctx.setOutput("visibility", result?.toIntOrNull()?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** App notifications visibility set: overrides the visibility of an app's notifications. */
class AppNotificationsVisibilitySetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_notifications_visibility_set"
    override val displayName = "App notifications visibility set"
    override val description = "Overrides the visibility of notifications of an app on the lock screen. Android 5 to 7.1 only."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = OLD_ANDROID_NOTICE
    override val params = listOf(
        APP_PACKAGE,
        ParamSpec("visibility", "Visibility", ParamType.CHOICE, Value.Text("none"), choices = VISIBILITIES.map { Choice(it.first, it.second) },
            help = "Visibility override for the app's notifications; default is No override."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.extraText("visibility") ?: "none"
        val value = VISIBILITIES.firstOrNull { it.first == id }?.third ?: invalidArgument("Visibility", "unknown '$id'")
        ctx.notificationCall(privileged, PrivilegedSysOp.NOTIFICATION_VISIBILITY_SET, ctx.appPackage(), value)
        return Port.OK
    }
}

private fun ProfileHost.requireWorkProfile(): WorkProfile {
    if (runsInWorkProfile()) throw BlockFailure("FlowPilot runs in the work profile and can't pause it", "IllegalStateException")
    return workProfile() ?: throw BlockFailure("No work profile", "IllegalStateException")
}

/** Profile quiet mode enabled?: whether the work profile is paused. */
class ProfileQuietModeEnabledBlock(private val profiles: ProfileHost) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until work apps were paused or resumed.")

    override val typeId = "apps.profile_quiet_mode_enabled"
    override val displayName = "Profile quiet mode enabled?"
    override val description = "Checks if the work profile is in quiet mode, i.e. its apps are paused: YES if so, " +
        "otherwise NO. Fails when FlowPilot itself runs in the work profile."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)

    override suspend fun execute(ctx: BlockContext): Port {
        var quiet = profiles.requireWorkProfile().quietMode
        if (ctx.proceed == whenChanged.id) {
            val initial = quiet
            ctx.waitFor {
                while (quiet == initial) {
                    profiles.awaitQuietModeChange()
                    quiet = profiles.workProfile()?.quietMode ?: !initial
                }
            }
        }
        return if (quiet) Port.YES else Port.NO
    }
}

/** Profile quiet mode request: pauses or resumes the work profile. */
class ProfileQuietModeRequestBlock(private val profiles: ProfileHost) : BlockDefinition {
    override val typeId = "apps.profile_quiet_mode_request"
    override val displayName = "Profile quiet mode request?"
    override val description = "Requests that the work profile pauses (quiet mode on) or resumes its apps: YES if done; " +
        "NO if resuming needs the user's credentials, then a confirm screen is shown unless No credentials is set. Use " +
        "Profile quiet mode enabled? to await the change."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("quiet", "Quiet mode", ParamType.BOOLEAN, Value.TRUE, help = "Enable (pause work apps) or disable quiet mode."),
        ParamSpec("noCredentials", "No credentials", ParamType.BOOLEAN, Value.FALSE,
            help = "Skip the request if resuming needs the user's credentials; ignored when pausing. Android 11+."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        profiles.requireWorkProfile()
        val enable = ctx.param("quiet").let { if (it == Value.Null) true else it.truthy }
        val done = ctx.waitFor { profiles.requestQuietMode(enable, ctx.param("noCredentials").truthy) }
        return if (done) Port.YES else Port.NO
    }
}

/** Log await: waits for a message logged by an app or system component. */
class LogAwaitBlock(private val shells: ShellHosts, private val profiles: ProfileHost) : BlockDefinition {
    override val typeId = "apps.log_await"
    override val displayName = "Log await"
    override val description = "Waits for a message logged by an app or system component (logcat). The message is a " +
        "regular expression the whole message must match, as with matches(); a message may span lines, prefix the " +
        "pattern with (?s) then. Uses the privileged service if available, otherwise FlowPilot's own \"read logs\" " +
        "permission (grant it with adb: pm grant app.flowpilot android.permission.READ_LOGS)."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val notice = "This feature isn't officially supported by Android and may not work on all devices."
    override val params = listOf(
        ParamSpec("log", "Log", ParamType.CHOICE, Value.Text("main"), choices = Logcat.BUFFERS.map { Choice(it.first, it.second) },
            help = "Log the message must be logged in; default is Main."),
        ParamSpec("tag", "Tag", ParamType.TEXT, help = "Tag of the logged message; default is any."),
        ParamSpec("message", "Message", ParamType.TEXT, help = "Regular expression the message must match; default is any."),
        ParamSpec("priority", "Priority", ParamType.CHOICE, choices = Logcat.PRIORITIES.map { Choice(it.first, it.second) },
            help = "Lowest priority (log level) of the message; default is any."),
        APP_PACKAGE.copy(help = "Package name of the app logging the message (Android 10+); default is any."),
    )
    override val outputs = listOf(
        OutputSpec("message", "Logged message", "Array of the whole matching message and its capture groups."),
        OutputSpec("time", "Logged time", "Time the message was logged (Unix seconds)."),
        OutputSpec("uidName", "Logging UID name", "UID name of the logging component, e.g. an app's user name (Android 10+)."),
    )

    override fun summary(block: Block) = block.paramText("tag")?.let { "Log await $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val buffer = ctx.extraText("log") ?: "main"
        if (Logcat.BUFFERS.none { it.first == buffer }) invalidArgument("Log", "unknown '$buffer'")
        val priority = ctx.extraText("priority")
        if (priority != null && Logcat.PRIORITIES.none { it.first == priority }) invalidArgument("Priority", "unknown '$priority'")
        val tag = ctx.extraText("tag")
        val source = ctx.text("message")?.ifEmpty { null }
        val pattern = try {
            source?.let { Regex(it) }
        } catch (e: PatternSyntaxException) {
            invalidArgument("Message", e.description ?: "invalid regular expression")
        }
        val uid = ctx.extraText("package")?.let { pkg ->
            profiles.packageUid(pkg) ?: throw BlockFailure("App not installed: $pkg", "IllegalArgumentException")
        }
        // logcat's own filter only for patterns without Java-only syntax; FlowPilot checks every line itself
        val prefilter = source?.takeIf { "(?" !in it && "\\p" !in it && "\\Q" !in it }
        var since = ctx.currentTimeMillis()
        val privileged = shells.privileged.state() == PrivilegedState.READY
        while (true) {
            val command = listOf("timeout", "600") + Logcat.command(buffer, tag, priority, uid, since) +
                listOf("-m", "1") + (prefilter?.let { listOf("-e", it) } ?: emptyList())
            val result = ctx.waitFor { if (privileged) shells.privileged.exec(command) else shells.shell.exec(command, null) }
            val lines = result.output.lines().mapNotNull(Logcat::parse)
            if (lines.isEmpty() && result.exitCode != 0 && result.exitCode != 124) {
                throw BlockFailure("logcat failed: ${(result.error.ifBlank { result.output }).trim().take(300)}", "IllegalStateException")
            }
            for (line in lines) {
                since = maxOf(since, line.epochMillis + 1)
                val match = if (pattern == null) null else pattern.matchEntire(line.message) ?: continue
                ctx.setOutput("message", Value.Arr((match?.groupValues ?: listOf(line.message)).mapTo(ArrayList()) { Value.of(it) }))
                ctx.setOutput("time", Value.of(line.epochMillis / 1000.0))
                ctx.setOutput("uidName", Value.of(line.uidName))
                return Port.OK
            }
        }
    }
}

/** Alternative launch: waits until the alternative "FlowPilot flow" activity is started. */
class AlternativeLaunchBlock(private val hub: LaunchHub) : BlockDefinition {
    override val typeId = "apps.alternative_launch"
    override val displayName = "Alternative launch"
    override val description = "Waits until the alternative \"FlowPilot flow\" activity is started, e.g. by apps with " +
        "simple automation like Bixby routines. The activity appears among the apps while a fiber waits here."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Title shown when choosing a target flow; default is the flow's title."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val title = ctx.extraText("title") ?: ctx.flow.title
        ctx.waitFor { hub.await(title) }
        return Port.OK
    }
}

internal fun appExtraBlocks(shells: ShellHosts, profiles: ProfileHost, launch: LaunchHub): List<BlockDefinition> = listOf(
    AppNotificationsEnabledBlock(shells.privileged),
    AppNotificationsSetStateBlock(shells.privileged),
    AppNotificationsPriorityGetBlock(shells.privileged),
    AppNotificationsPrioritySetBlock(shells.privileged),
    AppNotificationsVisibilityGetBlock(shells.privileged),
    AppNotificationsVisibilitySetBlock(shells.privileged),
    ProfileQuietModeEnabledBlock(profiles),
    ProfileQuietModeRequestBlock(profiles),
    LogAwaitBlock(shells, profiles),
    AlternativeLaunchBlock(launch),
)
