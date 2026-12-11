package app.flowpilot.blocks

import app.flowpilot.engine.ArgumentPicker
import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.PickOption
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

private fun texts(items: List<String>) = Value.Arr(items.mapTo(ArrayList()) { Value.Text(it) })

private fun BlockContext.packageName(): String? = text("package")?.trim()?.ifEmpty { null }

private fun BlockContext.requiredPackage(): String = packageName() ?: invalidArgument("Package", "must be set")

/** "Pick app": fills the package from the installed apps. */
private class AppPicker(private val apps: AppHost) : ArgumentPicker {
    override val label = "Pick app"

    override fun options(): List<PickOption> {
        val installed = apps.apps().filter { AppFlag.DATA_ONLY !in it.flags }.sortedBy { it.label.lowercase() }
        if (installed.isEmpty()) throw BlockFailure("No apps found")
        return installed.map { PickOption(it.label, it.packageName, mapOf("package" to Value.Text(it.packageName))) }
    }
}

private suspend fun BlockContext.privileged(privileged: PrivilegedHost, command: List<String>): ShellResult {
    val state = privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
    return waitFor { privileged.exec(command) }
}

private const val PRIVILEGED_NOTICE = "Needs the privileged service (Shizuku). This feature isn't officially supported by Android."

/** App installed?: checks whether an app is installed. */
class AppInstalledBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_installed"
    override val displayName = "App installed?"
    override val description = "Checks whether an app is installed. With When changed the fiber pauses until the app " +
        "is installed or uninstalled; without a package until any app is installed or uninstalled. The sizes need " +
        "the \"usage access\" privilege for other apps."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(APP_PACKAGE)
    override val outputs = listOf(
        OutputSpec("packageName", "Package", "Package name of the installed or uninstalled app."),
        OutputSpec("displayName", "Display name", "Name of the installed app."),
        OutputSpec("versionCode", "Version code", "Numeric version code of the installed app."),
        OutputSpec("versionName", "Version name", "Version name as the Apps settings show it."),
        OutputSpec("cacheSize", "Cache size", "Bytes of cache the app uses."),
        OutputSpec("dataSize", "Data size", "Bytes of data the app uses (without cache)."),
        OutputSpec("codeSize", "Code size", "Bytes of the app's APKs."),
        OutputSpec("apkPaths", "APK paths", "Array of the APK paths: the base APK, then split APKs."),
    )
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("package")?.let { "Installed $it?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        var pkg = ctx.packageName()
        if (ctx.proceed == WHEN_CHANGED.id) {
            if (pkg == null) {
                pkg = ctx.waitFor { apps.packageChanges().first() }
            } else {
                val wanted = pkg
                val initial = apps.appInfo(wanted) != null
                ctx.waitFor { apps.packageChanges().first { it == wanted && (apps.appInfo(wanted) != null) != initial } }
            }
        } else if (pkg == null) {
            invalidArgument("Package", "must be set")
        }
        val info = apps.appInfo(pkg)
        ctx.setOutput("packageName", Value.Text(pkg))
        ctx.setOutput("displayName", Value.of(info?.label))
        ctx.setOutput("versionCode", info?.let { Value.of(it.versionCode) } ?: Value.Null)
        ctx.setOutput("versionName", Value.of(info?.versionName))
        ctx.setOutput("cacheSize", info?.cacheSize?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("dataSize", info?.dataSize?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("codeSize", info?.codeSize?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("apkPaths", info?.let { texts(it.apkPaths) } ?: Value.Null)
        return if (info != null) Port.YES else Port.NO
    }
}

/** App in foreground?: checks which activity is shown. */
class AppForegroundBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_foreground"
    override val displayName = "App in foreground?"
    override val description = "Checks which app activity is shown in the foreground. With When changed the fiber " +
        "pauses until the app comes to the foreground or goes to the background. Without package and class it only " +
        "assigns the current foreground app (YES if known). Needs the \"usage access\" privilege."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(AppPermissions.usage)
    override val params = listOf(
        APP_PACKAGE,
        ParamSpec("class", "Activity class", ParamType.TEXT, help = "Class name of the activity; default is any activity of the app."),
    )
    override val outputs = listOf(
        OutputSpec("foregroundPackage", "Foreground package", "Package name of the foreground app."),
        OutputSpec("foregroundClass", "Foreground activity class", "Class name of the foreground activity."),
    )
    override val argumentPicker: ArgumentPicker = ActivityPicker(apps)
    override val notice = "Android reports the foreground app only through usage statistics; FlowPilot checks them " +
        "every second while waiting."

    override fun summary(block: Block) = block.paramText("package")?.let { "Foreground $it?" } ?: displayName

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        while (true) {
            val app = runCatching { apps.foreground() }.getOrNull()
            emit(listOf(CurrentValue("Foreground app", app?.packageName), CurrentValue("Activity", app?.className)))
            apps.foregroundChanges().first()
        }
    }.catch { }

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = ctx.packageName()
        val cls = ctx.text("class")?.trim()?.ifEmpty { null }?.let { if (it.startsWith(".") && pkg != null) pkg + it else it }
        fun test(app: ForegroundApp?): Boolean = when {
            pkg == null && cls == null -> app != null
            app == null -> false
            else -> (pkg == null || app.packageName == pkg) && (cls == null || app.className == cls)
        }
        var current = apps.foreground()
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = current
            val initialMatch = test(initial)
            current = ctx.waitFor {
                var now: ForegroundApp? = initial
                apps.foregroundChanges().first {
                    now = apps.foreground()
                    if (pkg == null && cls == null) now != initial else test(now) != initialMatch
                }
                now
            }
        }
        ctx.setOutput("foregroundPackage", Value.of(current?.packageName))
        ctx.setOutput("foregroundClass", Value.of(current?.className))
        return if (test(current)) Port.YES else Port.NO
    }
}

/** App kill: force-stops an app through the privileged service. */
class AppKillBlock(private val apps: AppHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_kill"
    override val displayName = "App kill"
    override val description = "Terminates all processes of a running app (am force-stop). The app may still be listed " +
        "under recent apps, as processes and tasks aren't the same."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(APP_PACKAGE)
    override val notice = PRIVILEGED_NOTICE
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("package")?.let { "Kill $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val result = ctx.privileged(privileged, listOf("am", "force-stop", ctx.requiredPackage()))
        if (!SwitchCommands.accepted(result)) throw BlockFailure("App kill failed: ${(result.error + result.output).trim()}")
        return Port.OK
    }
}

/** App kill background: terminates an app's background processes. */
class AppKillBackgroundBlock(private val apps: AppHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_kill_background"
    override val displayName = "App kill background"
    override val description = "Terminates the background processes (services) of an app that are safe to kill. With " +
        "the privileged service it runs am kill; without, Android 14+ only lets an app end its own processes."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = listOf(APP_PACKAGE)
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("package")?.let { "Kill background $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = ctx.requiredPackage()
        if (privileged.state() == PrivilegedState.READY) {
            val result = ctx.waitFor { privileged.exec(listOf("am", "kill", pkg)) }
            if (!SwitchCommands.accepted(result)) throw BlockFailure("App kill background failed: ${(result.error + result.output).trim()}")
        } else if (!apps.killBackground(pkg)) {
            throw BlockFailure("Android refused to kill the background processes of $pkg", "SecurityException")
        }
        return Port.OK
    }
}

private val FLAGS_INCLUDE = ParamSpec("flagsInclude", "Flags include", ParamType.CHOICES, choices = AppFlag.CHOICES,
    help = "Flags an app must all have; default is all apps, also uninstalled ones whose data was kept.")
private val FLAGS_EXCLUDE = ParamSpec("flagsExclude", "Flags exclude", ParamType.CHOICES, choices = AppFlag.CHOICES,
    help = "Flags that exclude an app; e.g. \"Is data only\" leaves out uninstalled apps. Default is none.")
private val STATES = ParamSpec("states", "States", ParamType.CHOICES, choices = AppState.CHOICES,
    help = "Enabled states of the apps to include; default is any.")

private fun BlockContext.appFilter(withCategory: Boolean): AppFilter = AppFilter(
    include = choiceIds("flagsInclude").mapNotNullTo(HashSet()) { id -> AppFlag.entries.firstOrNull { it.id == id } },
    exclude = choiceIds("flagsExclude").mapNotNullTo(HashSet()) { id -> AppFlag.entries.firstOrNull { it.id == id } },
    states = choiceIds("states").mapNotNullTo(HashSet()) { id -> AppState.entries.firstOrNull { it.id == id } },
    categories = if (!withCategory) emptySet() else choiceIds("appCategory").mapNotNullTo(HashSet()) { id -> AppCategory.entries.firstOrNull { it.id == id } },
)

/** App list: the apps on the device. */
class AppListBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_list"
    override val displayName = "App list"
    override val description = "Gets a list of the apps on the device. Uninstalled apps that kept their data are " +
        "included unless excluded with \"Is data only\". Both arrays have the same length, in no particular order."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val params = listOf(
        FLAGS_INCLUDE, FLAGS_EXCLUDE, STATES,
        ParamSpec("appCategory", "Category", ParamType.CHOICES, choices = AppCategory.CHOICES,
            help = "Categories of apps to include, as the developer set them (Android 8+); default is any."),
    )
    override val outputs = listOf(
        OutputSpec("packages", "Packages", "Array of the package names."),
        OutputSpec("displayNames", "Display names", "Array of the app names."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val filter = ctx.appFilter(withCategory = true)
        val found = apps.apps().filter(filter::matches)
        ctx.setOutput("packages", texts(found.map { it.packageName }))
        ctx.setOutput("displayNames", texts(found.map { it.label }))
        return Port.OK
    }
}

/** App pick?: lets the user choose an app. */
class AppPickBlock(ui: UiHosts, private val apps: AppHost) : DialogBlock(ui) {
    override val typeId = "apps.app_pick"
    override val displayName = "App pick?"
    override val description = "Lets the user choose an app. The fiber pauses until the user has chosen one (YES), " +
        "cancelled the dialog or the timeout expired (NO). For the apps of the launcher use Resolve activity? with " +
        "action MAIN and category LAUNCHER."
    override val category = BlockCategory.APPS
    override val params = listOf(FLAGS_INCLUDE, FLAGS_EXCLUDE, STATES) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("packageName", "Package", "Package name of the chosen app."))

    override fun summary(block: Block) = "Pick app"

    override fun request(ctx: BlockContext): DialogRequest {
        val filter = ctx.appFilter(withCategory = false)
        val items = apps.apps().filter(filter::matches).map { ChoiceItem(Value.Text(it.packageName), it.label, it.packageName) }
        if (items.isEmpty()) throw BlockFailure("No apps match the flags and states")
        return DialogRequest.Choice("Choose app", items, emptyList(), multiSelect = false, allowNone = false, sort = true)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val key = (result as? DialogResult.Chosen)?.keys?.firstOrNull() ?: return Port.NO
        ctx.setOutput("packageName", key)
        return Port.YES
    }
}

/** App usage: usage statistics of an app or all apps. */
class AppUsageBlock(private val apps: AppHost) : BlockDefinition {
    override val typeId = "apps.app_usage"
    override val displayName = "App usage"
    override val description = "Gets the usage statistics Android recorded for an app, or the sum of all apps, " +
        "within a time window. Android aggregates them into days, weeks, months and years and keeps only a few past " +
        "periods. Needs the \"usage access\" privilege."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.usage)
    override val params = listOf(
        ParamSpec("minTimestamp", "Minimum timestamp", ParamType.NUMBER,
            help = "Unix time (seconds) of the earliest statistics; default is the first recorded."),
        ParamSpec("maxTimestamp", "Maximum timestamp", ParamType.NUMBER,
            help = "Unix time (seconds) of the latest statistics; default is now."),
        ParamSpec("interval", "Interval", ParamType.CHOICE, Value.Text(UsageInterval.BEST.id),
            choices = UsageInterval.entries.map { Choice(it.id, it.label) }, help = "Aggregation interval; default is Best fit."),
        ParamSpec("package", "Package", ParamType.TEXT, help = "Package name of the app; default is all apps."),
        ParamSpec("statistic", "Statistic", ParamType.CHOICE, Value.Text(UsageStatistic.FOREGROUND.id),
            choices = UsageStatistic.entries.map { Choice(it.id, it.label) },
            help = "Which time to output; Visible and Foreground service need Android 10+."),
    )
    override val outputs = listOf(
        OutputSpec("duration", "Usage duration", "Total time in the statistic state, in seconds."),
        OutputSpec("lastUsed", "Last used", "Unix time of the last use; may be outside the window (Android bug)."),
        OutputSpec("statsStart", "Stats start", "Unix time of the first reported statistic."),
        OutputSpec("statsEnd", "Stats end", "Unix time of the last reported statistic."),
    )
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("package")?.let { "Usage of $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("minTimestamp", "Minimum timestamp")
        val max = ctx.number("maxTimestamp", "Maximum timestamp")
        val interval = UsageInterval.entries.firstOrNull { it.id == ctx.text("interval") } ?: UsageInterval.BEST
        val statistic = UsageStatistic.entries.firstOrNull { it.id == ctx.text("statistic") } ?: UsageStatistic.FOREGROUND
        val begin = ((min ?: 0.0) * 1000).toLong()
        val end = max?.let { (it * 1000).toLong() } ?: apps.nowMillis()
        if (end < begin) invalidArgument("Maximum timestamp", "is before the minimum")
        val summary = UsageSummary.of(apps.usage(begin, end, interval, statistic), ctx.packageName())
        ctx.setOutput("duration", Value.of(summary.seconds))
        ctx.setOutput("lastUsed", summary.lastUsed?.let { Value.of(it / 1000.0) } ?: Value.Null)
        ctx.setOutput("statsStart", summary.start?.let { Value.of(it / 1000.0) } ?: Value.Null)
        ctx.setOutput("statsEnd", summary.end?.let { Value.of(it / 1000.0) } ?: Value.Null)
        return Port.OK
    }
}

/** App clear cache: deletes an app's cache files through the privileged service. */
class AppClearCacheBlock(private val apps: AppHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_clear_cache"
    override val displayName = "App clear cache"
    override val description = "Deletes all temporary files of an app, clearing its cache (pm clear --cache-only). " +
        "The fiber proceeds at once, deleting may take a while."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(APP_PACKAGE)
    override val notice = "$PRIVILEGED_NOTICE May not work on all devices."
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("package")?.let { "Clear cache $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val result = ctx.privileged(privileged, listOf("pm", "clear", "--cache-only", ctx.requiredPackage()))
        val text = (result.output + result.error).trim()
        if (result.exitCode != 0 || text.contains("fail", ignoreCase = true) || text.contains("unknown", ignoreCase = true)) {
            throw BlockFailure("App clear cache failed${if (text.isEmpty()) "" else ": $text"}")
        }
        return Port.OK
    }
}

/** Modes of an app operation as `appops` names them. */
enum class AppOpMode(val id: String, val label: String, val word: String) {
    ALLOWED("allowed", "Allowed", "allow"),
    IGNORED("ignored", "Ignored", "ignore"),
    ERRORED("errored", "Errored", "deny"),
    DEFAULT("default", "Default", "default"),
    FOREGROUND("foreground", "Foreground", "foreground"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun ofWord(word: String): AppOpMode? = entries.firstOrNull { it.word == word.lowercase() || it.id == word.lowercase() }
    }
}

/** Parsing and naming of `appops` operations (RESEARCH §24). */
object AppOps {
    /** Common operation names, offered while typing. */
    val SUGGESTIONS = listOf(
        "CAMERA", "RECORD_AUDIO", "COARSE_LOCATION", "FINE_LOCATION", "READ_CONTACTS", "READ_CALENDAR", "READ_SMS",
        "READ_CLIPBOARD", "SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS", "GET_USAGE_STATS", "RUN_IN_BACKGROUND",
        "RUN_ANY_IN_BACKGROUND", "REQUEST_INSTALL_PACKAGES", "MANAGE_EXTERNAL_STORAGE", "POST_NOTIFICATION",
        "SCHEDULE_EXACT_ALARM", "PICTURE_IN_PICTURE", "WAKE_LOCK", "VIBRATE", "TOAST_WINDOW", "ACCESS_RESTRICTED_SETTINGS",
    )

    /** "android:camera" and "camera" become CAMERA, as appops expects. */
    fun normalize(op: String): String = op.trim().removePrefix("android:").uppercase()

    /** Mode of [op] in the output of `appops get <package> <op>`; no line means default. */
    fun parse(output: String, op: String): AppOpMode? {
        val line = output.lines().map { it.trim() }.firstOrNull { it.startsWith("$op:", ignoreCase = true) }
            ?: return if (output.contains("No operations", ignoreCase = true) || output.isBlank()) AppOpMode.DEFAULT else null
        val word = line.substringAfter(':').substringBefore(';').trim()
        return AppOpMode.ofWord(word)
    }
}

private val OPERATION = ParamSpec("operation", "Operation", ParamType.TEXT, suggestions = AppOps.SUGGESTIONS,
    help = "Name of the app operation, e.g. CAMERA or RUN_ANY_IN_BACKGROUND (without android: prefix).")

private fun BlockContext.operation(): String =
    text("operation")?.let(AppOps::normalize)?.ifEmpty { null } ?: invalidArgument("Operation", "must be set")

private suspend fun BlockContext.readMode(privileged: PrivilegedHost, pkg: String, op: String): AppOpMode {
    val result = privileged(privileged, listOf("appops", "get", pkg, op))
    if (result.exitCode != 0) throw BlockFailure("appops failed: ${(result.error + result.output).trim()}")
    return AppOps.parse(result.output, op) ?: throw BlockFailure("Unexpected appops output: ${result.output.trim()}")
}

/** AppOp mode?: checks the mode of an app operation. */
class AppOpModeBlock(private val apps: AppHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_op_mode"
    override val displayName = "AppOp mode?"
    override val description = "Checks the mode of an app operation (a run-time permission) of an app. YES if it is " +
        "one of the chosen modes, otherwise NO."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.DECISION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        APP_PACKAGE, OPERATION,
        ParamSpec("modes", "Mode", ParamType.CHOICES, choices = AppOpMode.CHOICES, help = "Modes to check for; default is Allowed."),
    )
    override val notice = PRIVILEGED_NOTICE
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("operation")?.let { "AppOp $it?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val modes = ctx.choiceIds("modes").mapNotNull { id -> AppOpMode.entries.firstOrNull { it.id == id } }
            .ifEmpty { listOf(AppOpMode.ALLOWED) }
        val mode = ctx.readMode(privileged, ctx.requiredPackage(), ctx.operation())
        return if (mode in modes) Port.YES else Port.NO
    }
}

/** AppOp mode set: sets the mode of an app operation. */
class AppOpModeSetBlock(private val apps: AppHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "apps.app_op_mode_set"
    override val displayName = "AppOp mode set"
    override val description = "Sets the mode of an app operation (a run-time permission) of an app with " +
        "appops set and reads it back."
    override val category = BlockCategory.APPS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        APP_PACKAGE, OPERATION,
        ParamSpec("mode", "Mode", ParamType.CHOICE, Value.Text(AppOpMode.DEFAULT.id), choices = AppOpMode.CHOICES,
            section = ParamSection.INPUT, help = "Mode to set; default is Default."),
    )
    override val notice = PRIVILEGED_NOTICE
    override val argumentPicker: ArgumentPicker = AppPicker(apps)

    override fun summary(block: Block) = block.paramText("operation")?.let { "AppOp $it set" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = ctx.requiredPackage()
        val op = ctx.operation()
        val mode = AppOpMode.entries.firstOrNull { it.id == ctx.text("mode") } ?: AppOpMode.DEFAULT
        val result = ctx.privileged(privileged, listOf("appops", "set", pkg, op, mode.word))
        if (!SwitchCommands.accepted(result)) throw BlockFailure("appops set failed: ${(result.error + result.output).trim()}")
        val now = ctx.readMode(privileged, pkg, op)
        if (now != mode) throw BlockFailure("The mode of $op is ${now.label} instead of ${mode.label}")
        return Port.OK
    }
}
