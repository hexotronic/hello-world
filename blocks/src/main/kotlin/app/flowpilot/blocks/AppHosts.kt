package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import kotlinx.coroutines.flow.Flow

/**
 * An intent as the App start, Service start and Broadcast blocks describe it (RESEARCH §24).
 * [flags] are ids of [IntentFlags]; [extras] keeps the conversion types of its entries.
 */
data class IntentSpec(
    val packageName: String? = null,
    val className: String? = null,
    val action: String? = null,
    val dataUri: String? = null,
    val mimeType: String? = null,
    val categories: List<String> = emptyList(),
    val extras: Value.Dict? = null,
    val flags: Set<String> = emptySet(),
) {
    /** Only a package: start its launcher activity, as Automate does. */
    val launcherOnly: Boolean
        get() = packageName != null && className == null && action == null && dataUri == null && mimeType == null &&
            categories.isEmpty()
}

/** Conversion types of dictionary entries (Automate's list, value.html). */
enum class ExtraType(val id: String) {
    BOOLEAN("Boolean"), BOOLEAN_ARRAY("BooleanArray"),
    BUNDLE("Bundle"), BUNDLE_ARRAY("BundleArray"), BUNDLE_LIST("BundleList"),
    BYTE("Byte"), BYTE_ARRAY("ByteArray"),
    CHAR("Char"), CHAR_ARRAY("CharArray"),
    CHAR_SEQUENCE("CharSequence"), CHAR_SEQUENCE_ARRAY("CharSequenceArray"), CHAR_SEQUENCE_LIST("CharSequenceList"),
    COMPONENT_NAME("ComponentName"), COMPONENT_NAME_ARRAY("ComponentNameArray"), COMPONENT_NAME_LIST("ComponentNameList"),
    DOUBLE("Double"), DOUBLE_ARRAY("DoubleArray"),
    FLOAT("Float"), FLOAT_ARRAY("FloatArray"),
    INT("Int"), INT_ARRAY("IntArray"), INT_LIST("IntList"),
    INTENT("Intent"), INTENT_ARRAY("IntentArray"), INTENT_LIST("IntentList"),
    LONG("Long"), LONG_ARRAY("LongArray"),
    RECT("Rect"),
    SHORT("Short"), SHORT_ARRAY("ShortArray"),
    STRING("String"), STRING_ARRAY("StringArray"), STRING_LIST("StringList"),
    URI("Uri"), URI_ARRAY("UriArray"), URI_LIST("UriList"),
    UUID("Uuid"),
    ;

    /** Array and list types hold several values of [element]. */
    val element: ExtraType
        get() = when (this) {
            BOOLEAN_ARRAY -> BOOLEAN
            BUNDLE_ARRAY, BUNDLE_LIST -> BUNDLE
            BYTE_ARRAY -> BYTE
            CHAR_ARRAY -> CHAR
            CHAR_SEQUENCE_ARRAY, CHAR_SEQUENCE_LIST -> CHAR_SEQUENCE
            COMPONENT_NAME_ARRAY, COMPONENT_NAME_LIST -> COMPONENT_NAME
            DOUBLE_ARRAY -> DOUBLE
            FLOAT_ARRAY -> FLOAT
            INT_ARRAY, INT_LIST -> INT
            INTENT_ARRAY, INTENT_LIST -> INTENT
            LONG_ARRAY -> LONG
            SHORT_ARRAY -> SHORT
            STRING_ARRAY, STRING_LIST -> STRING
            URI_ARRAY, URI_LIST -> URI
            else -> this
        }

    val multiple: Boolean get() = element != this

    companion object {
        fun of(id: String): ExtraType? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/**
 * One entry of an extras bundle with its value normalised for Android: [value] is a Boolean,
 * Long (Byte/Short/Int/Long), Char, Double (Float/Double), String (texts, URIs, UUIDs),
 * `Pair<String, String>` (component name), IntArray (rect), `Map<String, Extra>` (bundle),
 * [IntentSpec] (intent), a List of those for array and list types, or null.
 */
data class Extra(val type: ExtraType, val value: Any?)

/**
 * Converts dictionaries to typed extras and back (pure, so it can be tested without Android).
 * Entries without conversion type: integral numbers become Int (Long if too big), other numbers
 * Double, texts String, arrays String/Int/Double arrays by their items, dictionaries Bundle
 * (⚠ own choice; Automate only says such entries may be left out).
 */
object ExtrasCodec {
    fun encode(dict: Value.Dict): Map<String, Extra> {
        val out = LinkedHashMap<String, Extra>()
        for ((key, value) in dict.entries) {
            val typeName = dict.convTypes[key]
            val type = if (typeName != null) {
                ExtraType.of(typeName) ?: throw BlockFailure("Unknown conversion type '$typeName' of extra \"$key\"", "IllegalArgumentException")
            } else {
                guess(value) ?: continue
            }
            out[key] = Extra(type, if (value == Value.Null) null else convert(key, type, value))
        }
        return out
    }

    /** Type of an entry without conversion type; null = left out. */
    fun guess(value: Value): ExtraType? = when (value) {
        Value.Null -> ExtraType.STRING
        is Value.Num -> when {
            value.value % 1.0 != 0.0 || value.value.isInfinite() -> ExtraType.DOUBLE
            value.value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() -> ExtraType.INT
            else -> ExtraType.LONG
        }
        is Value.Big -> ExtraType.LONG
        is Value.Text -> ExtraType.STRING
        is Value.Dict -> ExtraType.BUNDLE
        is Value.Arr -> when {
            value.items.isEmpty() || value.items.all { it is Value.Text } -> ExtraType.STRING_ARRAY
            value.items.all { it is Value.Num && it.value % 1.0 == 0.0 && it.value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() } ->
                ExtraType.INT_ARRAY
            value.items.all { it is Value.Num || it is Value.Big } -> ExtraType.DOUBLE_ARRAY
            else -> null
        }
    }

    private fun convert(key: String, type: ExtraType, value: Value): Any? {
        if (type.multiple) {
            val items = when (value) {
                is Value.Arr -> value.items
                Value.Null -> emptyList()
                else -> listOf(value)
            }
            return items.map { if (it == Value.Null) null else single(key, type.element, it) }
        }
        return single(key, type, value)
    }

    private fun single(key: String, type: ExtraType, value: Value): Any? = when (type) {
        ExtraType.BOOLEAN -> value.truthy
        ExtraType.BYTE, ExtraType.SHORT, ExtraType.INT, ExtraType.LONG -> integral(key, value)
        ExtraType.CHAR -> when (value) {
            is Value.Num -> value.value.toInt().toChar()
            else -> value.toText().firstOrNull() ?: bad(key, type, value)
        }
        ExtraType.FLOAT, ExtraType.DOUBLE -> value.toNumber().also { if (it.isNaN() && value !is Value.Num) bad(key, type, value) }
        ExtraType.CHAR_SEQUENCE, ExtraType.STRING, ExtraType.URI -> value.toText()
        ExtraType.UUID -> value.toText().also { runCatching { java.util.UUID.fromString(it) }.getOrElse { bad(key, type, value) } }
        ExtraType.COMPONENT_NAME -> component(value) ?: bad(key, type, value)
        ExtraType.RECT -> (value as? Value.Arr)?.items?.takeIf { it.size == 4 }
            ?.map { it.toNumber().toInt() }?.toIntArray() ?: bad(key, type, value)
        ExtraType.BUNDLE -> (value as? Value.Dict)?.let(::encode) ?: bad(key, type, value)
        ExtraType.INTENT -> (value as? Value.Dict)?.let(::intent) ?: bad(key, type, value)
        else -> bad(key, type, value)
    }

    private fun integral(key: String, value: Value): Long = when (value) {
        is Value.Big -> value.value.toLong()
        else -> value.toNumber().takeIf { !it.isNaN() }?.toLong() ?: bad(key, ExtraType.LONG, value)
    }

    /** "package/class" (".Class" relative to the package) or [package, class]. */
    fun component(value: Value): Pair<String, String>? {
        val (pkg, cls) = when (value) {
            is Value.Arr -> if (value.items.size == 2) value.items[0].toText() to value.items[1].toText() else return null
            else -> value.toText().split('/', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } ?: return null
        }
        if (pkg.isBlank() || cls.isBlank()) return null
        return pkg to if (cls.startsWith(".")) pkg + cls else cls
    }

    /**
     * An intent given as dictionary (⚠ own keys): "package", "class", "action", "uri", "type",
     * "categories" (array), "extras" (dictionary), "flags" (array of flag ids).
     */
    fun intent(dict: Value.Dict): IntentSpec {
        fun text(key: String) = dict.entries[key]?.takeIf { it != Value.Null }?.toText()
        fun texts(key: String) = when (val v = dict.entries[key]) {
            null, Value.Null -> emptyList()
            is Value.Arr -> v.items.map { it.toText() }
            else -> listOf(v.toText())
        }
        return IntentSpec(
            packageName = text("package"),
            className = text("class"),
            action = text("action"),
            dataUri = text("uri"),
            mimeType = text("type"),
            categories = texts("categories"),
            extras = dict.entries["extras"] as? Value.Dict,
            flags = texts("flags").toSet(),
        )
    }

    private fun bad(key: String, type: ExtraType, value: Value): Nothing =
        throw BlockFailure("Extra \"$key\": can't convert '${value.toText()}' to ${type.id}", "IllegalArgumentException")
}

/** Flags of intents; Android's constant names are looked up by the host. */
object IntentFlags {
    val GRANT = listOf(
        Choice("grant_read_uri", "Grant read URI permission", "Let the app read the data URI and STREAM extras."),
        Choice("grant_write_uri", "Grant write URI permission", "Let the app write the data URI and STREAM extras."),
        Choice("grant_persistable_uri", "Grant persistable URI permission", "The app may keep the access after a reboot."),
        Choice("grant_prefix_uri", "Grant prefix URI permission", "The grant also covers URIs below the data URI."),
    )

    val ACTIVITY = listOf(
        Choice("clear_task", "Clear task", "Clear the app's task before the activity starts (with New task)."),
        Choice("clear_top", "Clear top", "Close the activities on top of an already running instance."),
        Choice("exclude_from_recents", "Exclude from recents"),
        Choice("launch_adjacent", "Launch adjacent", "Split screen next to the current app; may need a second App start."),
        Choice("multiple_task", "Multiple task", "Always start a new task (with New task or New document)."),
        Choice("new_document", "New document", "Open the activity as its own entry in recents."),
        Choice("no_animation", "No animation"),
        Choice("no_history", "No history", "The activity isn't kept once the user leaves it."),
        Choice("reorder_to_front", "Reorder to front", "Bring an already running instance to the front."),
        Choice("reset_task_if_needed", "Reset task if needed"),
        Choice("single_top", "Single top", "Don't start the activity again if it is already on top."),
        Choice("require_default", "Require default", "Only start if there is a default app for it (Android 11+)."),
        Choice("require_non_browser", "Require non-browser", "Only start a non-browser app for web links (Android 11+)."),
    ) + GRANT

    val BROADCAST = listOf(
        Choice("include_stopped_packages", "Include stopped packages", "Also deliver to apps that were never started or force stopped."),
        Choice("receiver_foreground", "Receiver foreground", "Receivers run at foreground priority."),
        Choice("receiver_registered_only", "Registered receivers only", "Only receivers registered at runtime, not in manifests."),
    ) + GRANT

    val SERVICE = GRANT
}

/** An activity, receiver or service. */
data class ComponentEntry(val packageName: String, val className: String, val label: String)

/** Which kind of component a Resolve block looks for. */
enum class ComponentKind { ACTIVITY, RECEIVER, SERVICE }

/** Flags of an app (ApplicationInfo), selectable in App list and App pick?. */
enum class AppFlag(val id: String, val label: String) {
    SYSTEM("system", "Is system app"),
    UPDATED_SYSTEM("updated_system", "Is updated system app"),
    DATA_ONLY("data_only", "Is data only (uninstalled, data kept)"),
    DEBUGGABLE("debuggable", "Is debuggable"),
    STOPPED("stopped", "Is stopped"),
    SUSPENDED("suspended", "Is suspended"),
    PERSISTENT("persistent", "Is persistent"),
    EXTERNAL_STORAGE("external_storage", "Is on external storage"),
    LAUNCHABLE("launchable", "Has launcher activity"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }
    }
}

/** Enabled state of an app (PackageManager COMPONENT_ENABLED_STATE_*). */
enum class AppState(val id: String, val label: String) {
    DEFAULT("default", "Default"),
    ENABLED("enabled", "Enabled"),
    DISABLED("disabled", "Disabled"),
    DISABLED_USER("disabled_user", "Disabled by user"),
    DISABLED_UNTIL_USED("disabled_until_used", "Disabled until used"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }
    }
}

/** App category (ApplicationInfo.category, Android 8+). */
enum class AppCategory(val id: String, val label: String) {
    ACCESSIBILITY("accessibility", "Accessibility"),
    AUDIO("audio", "Audio"),
    GAME("game", "Game"),
    IMAGE("image", "Image"),
    MAPS("maps", "Maps"),
    NEWS("news", "News"),
    PRODUCTIVITY("productivity", "Productivity"),
    SOCIAL("social", "Social"),
    VIDEO("video", "Video"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }
    }
}

/** An app as App list and App pick? see it. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val flags: Set<AppFlag>,
    val state: AppState,
    val category: AppCategory?,
)

/** Filter of App list and App pick?: all [include] flags, none of [exclude], one of [states] (empty = any). */
data class AppFilter(
    val include: Set<AppFlag> = emptySet(),
    val exclude: Set<AppFlag> = emptySet(),
    val states: Set<AppState> = emptySet(),
    val categories: Set<AppCategory> = emptySet(),
) {
    fun matches(app: AppEntry): Boolean =
        app.flags.containsAll(include) && app.flags.none { it in exclude } &&
            (states.isEmpty() || app.state in states) &&
            (categories.isEmpty() || app.category in categories)
}

/** Details of an installed app (App installed?). Sizes are null without usage access. */
data class AppInfo(
    val packageName: String,
    val label: String,
    val versionCode: Long,
    val versionName: String?,
    val cacheSize: Long?,
    val dataSize: Long?,
    val codeSize: Long?,
    val apkPaths: List<String>,
)

/** Result of an ordered broadcast. */
data class BroadcastResult(val code: Int, val data: String?, val extras: Value?)

/** Which broadcasts Broadcast receive waits for. */
data class BroadcastFilter(
    val action: String?,
    val scheme: String?,
    val authority: String?,
    /** Glob pattern ("*" and "."). */
    val path: String?,
    val mimeType: String?,
    val categories: List<String>,
)

/** A received broadcast; [extras] is a dictionary (or null). */
data class ReceivedBroadcast(
    val action: String?,
    val uri: String?,
    val mimeType: String?,
    val categories: List<String>,
    val extras: Value?,
)

/** The activity in the foreground. */
data class ForegroundApp(val packageName: String, val className: String?)

/** Aggregation interval of App usage (UsageStatsManager.INTERVAL_*). */
enum class UsageInterval(val id: String, val label: String) {
    BEST("best", "Best fit"),
    DAILY("daily", "Daily"),
    WEEKLY("weekly", "Weekly"),
    MONTHLY("monthly", "Monthly"),
    YEARLY("yearly", "Yearly"),
}

/** Which statistic App usage outputs (UsageStats). Visible and Foreground service need Android 10+. */
enum class UsageStatistic(val id: String, val label: String) {
    FOREGROUND("foreground", "Foreground"),
    VISIBLE("visible", "Visible"),
    FOREGROUND_SERVICE("foreground_service", "Foreground service"),
}

/** Usage statistic of one app for one interval period (times in epoch milliseconds). */
data class UsageRecord(
    val packageName: String,
    val totalMillis: Long,
    val lastUsedMillis: Long,
    val firstStamp: Long,
    val lastStamp: Long,
)

/** Sum of the usage records of the requested apps (App usage outputs). */
data class UsageSummary(val seconds: Double, val lastUsed: Long?, val start: Long?, val end: Long?) {
    companion object {
        fun of(records: List<UsageRecord>, packageName: String?): UsageSummary {
            val chosen = records.filter { packageName == null || it.packageName == packageName }
            if (chosen.isEmpty()) return UsageSummary(0.0, null, null, null)
            return UsageSummary(
                seconds = chosen.sumOf { it.totalMillis } / 1000.0,
                lastUsed = chosen.maxOf { it.lastUsedMillis }.takeIf { it > 0 },
                start = chosen.minOf { it.firstStamp },
                end = chosen.maxOf { it.lastStamp },
            )
        }
    }
}

object AppPermissions {
    /** Special access "Usage access" (App foreground?, App usage, sizes of App installed?). */
    const val USAGE_STATS = "android.permission.PACKAGE_USAGE_STATS"

    /** "Appear on top": lets activities start while FlowPilot is in the background (Android 10+). */
    const val OVERLAY = "android.permission.SYSTEM_ALERT_WINDOW"

    internal val usage = PermissionSpec(USAGE_STATS, "usage access")
    internal val overlay = PermissionSpec(OVERLAY, "appear on top")
}

/** Package manager, activity manager, broadcasts and usage statistics (RESEARCH §24). */
interface AppHost {
    fun bootCount(): Int

    /** Details of an installed app, null if it isn't installed. */
    fun appInfo(packageName: String): AppInfo?

    /** Emits the package name whenever an app is installed, replaced or removed. */
    fun packageChanges(): Flow<String>

    /** All apps, including uninstalled ones whose data was kept. */
    fun apps(): List<AppEntry>

    /** Activities of the launcher (for "Pick activity"). */
    fun launcherActivities(): List<ComponentEntry>

    fun startActivity(spec: IntentSpec, options: Value.Dict?, chooser: Boolean)

    fun startService(spec: IntentSpec, foreground: Boolean)

    fun sendBroadcast(spec: IntentSpec)

    /** Sends an ordered broadcast and returns the result the receivers left. */
    suspend fun sendOrderedBroadcast(spec: IntentSpec): BroadcastResult

    /** Waits for a matching broadcast; with [sticky] a current sticky broadcast counts at once. */
    suspend fun awaitBroadcast(filter: BroadcastFilter, sticky: Boolean): ReceivedBroadcast

    /** Components matching [spec], best match first. */
    fun resolve(kind: ComponentKind, spec: IntentSpec): List<ComponentEntry>

    /** The default activity the user chose for [spec], null if there is none. */
    fun preferredActivity(spec: IntentSpec): ComponentEntry?

    fun hasUsageAccess(): Boolean

    /** The app in the foreground, null if unknown. Needs usage access. */
    fun foreground(): ForegroundApp?

    /** Emits when the foreground app may have changed. */
    fun foregroundChanges(): Flow<Unit>

    fun usage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: UsageStatistic): List<UsageRecord>

    /** Kills the app's background processes without the privileged service; false if Android refused. */
    fun killBackground(packageName: String): Boolean

    fun nowMillis(): Long = System.currentTimeMillis()

    /**
     * App shortcut install: asks the default launcher to pin a shortcut (RESEARCH §50). Null if
     * the launcher can't or the device is locked; otherwise the shortcut id.
     */
    fun pinShortcut(label: String?, icon: String?, spec: IntentSpec): String? =
        throw app.flowpilot.engine.BlockFailure("Shortcuts aren't supported here", "UnsupportedOperationException")

    /** App shortcut update: false if the shortcut doesn't exist, is immutable or the call was rate-limited. */
    fun updateShortcut(id: String, label: String?, icon: String?, spec: IntentSpec): Boolean =
        throw app.flowpilot.engine.BlockFailure("Shortcuts aren't supported here", "UnsupportedOperationException")

    /** App shortcut start: an intent URI ("intent:…") or the id of a shortcut FlowPilot pinned. */
    fun startShortcut(shortcut: String): Unit =
        throw app.flowpilot.engine.BlockFailure("Shortcuts aren't supported here", "UnsupportedOperationException")
}
