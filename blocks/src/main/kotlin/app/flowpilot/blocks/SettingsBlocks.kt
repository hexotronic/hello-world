package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the setting has changed.")

/** Names of System settings for the Name field (Android Settings.System). */
internal val SYSTEM_SETTING_NAMES = listOf(
    "screen_brightness", "screen_brightness_mode", "screen_off_timeout", "accelerometer_rotation",
    "vibrate_when_ringing", "haptic_feedback_enabled", "sound_effects_enabled", "dtmf_tone", "font_scale",
    "airplane_mode_on", "bluetooth_on", "wifi_on", "mobile_data", "adb_enabled", "development_settings_enabled",
    "location_mode", "default_input_method", "enabled_accessibility_services", "android_id", "bluetooth_name", "device_name",
)

internal fun BlockContext.settingCategory(): SettingCategory {
    val id = text("category") ?: SettingCategory.SYSTEM.id
    return SettingCategory.entries.firstOrNull { it.id == id } ?: invalidArgument("Category", "unknown category '$id'")
}

internal val CATEGORY = ParamSpec(
    "category", "Category", ParamType.CHOICE, Value.Text(SettingCategory.SYSTEM.id),
    choices = SettingCategory.entries.map { Choice(it.id, it.label) },
    help = "Settings category; default is System.",
)

/**
 * Live "Current values" that re-read [read] whenever [changes] fires; a setting that can't be read
 * shows as empty.
 */
private fun liveSetting(changes: Flow<*>, empty: List<CurrentValue>, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> =
    CurrentValue.onChange(changes) { runCatching(read).getOrDefault(empty) }.catch { emit(empty) }

internal val SETTING_NAME = ParamSpec("name", "Name", ParamType.TEXT, suggestions = SYSTEM_SETTING_NAMES, help = "Name of the setting.")

/** System setting get: reads (or awaits a change of) an Android system setting as text. */
class SystemSettingGetBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.system_setting_get"
    override val displayName = "System setting get"
    override val description = "Gets the value of a system setting, always as text. With When changed the fiber pauses " +
        "until the value has changed. Since Android 12 some hidden settings fail with a SecurityException."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(CATEGORY, SETTING_NAME)
    override val outputs = listOf(OutputSpec("value", "Current value"))

    override fun summary(block: Block) = block.paramText("name")?.let { "Get $it" } ?: displayName

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val empty = listOf(CurrentValue("Value", null))
        val name = block.paramText("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return flowOf(empty)
        val id = block.paramText("category") ?: SettingCategory.SYSTEM.id
        val category = SettingCategory.entries.firstOrNull { it.id == id } ?: return flowOf(empty)
        val settings = hosts.settings
        return liveSetting(settings.changes(category, name), empty) { listOf(CurrentValue("Value", settings.get(category, name))) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val category = ctx.settingCategory()
        val name = ctx.text("name")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Name", "is required")
        val settings = hosts.settings
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = settings.get(category, name)
            ctx.waitFor { settings.changes(category, name).first { settings.get(category, name) != initial } }
        }
        ctx.setOutput("value", Value.of(settings.get(category, name)))
        return Port.OK
    }
}

/** System setting set: sets an Android system setting without any check. */
class SystemSettingSetBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.system_setting_set"
    override val displayName = "System setting set"
    override val description = "Sets the value of a system setting; the fiber proceeds at once. Caution: there is no " +
        "check, an invalid value may harm the system. System settings need the \"modify system settings\" privilege, " +
        "many are private on Android 6+. Global and Secure need \"modify secure settings\", granted only over ADB."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.writeSettings)
    override val params = listOf(CATEGORY, SETTING_NAME, ParamSpec("value", "Value", ParamType.TEXT, help = "Value to set."))

    override fun summary(block: Block) = block.paramText("name")?.let { "Set $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val category = ctx.settingCategory()
        val name = ctx.text("name")?.trim()?.takeIf { it.isNotEmpty() } ?: invalidArgument("Name", "is required")
        hosts.settings.put(category, name, ctx.text("value"))
        return Port.OK
    }
}

private fun BlockContext.ringerMode(default: RingerMode): RingerMode {
    val id = text("ringerMode") ?: return default
    return RingerMode.entries.firstOrNull { it.id == id } ?: invalidArgument("Ringer mode", "unknown ringer mode '$id'")
}

private val RINGER_MODE = ParamSpec(
    "ringerMode", "Ringer mode", ParamType.CHOICE, Value.Text(RingerMode.NORMAL.id),
    choices = RingerMode.entries.reversed().map { Choice(it.id, it.label) },
    help = "Phone call ringer mode; default is Normal.",
)

/** Ringer mode?: checks (or awaits) the phone ringer mode. */
class RingerModeBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.ringer_mode"
    override val displayName = "Ringer mode?"
    override val description = "Checks the phone call ringer mode. With When changed the fiber pauses until the mode " +
        "changed to or from the given one. Since Android 5 mostly replaced by Do Not Disturb."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(RINGER_MODE.copy(help = "Ringer mode to check for; default is Normal."))
    override val outputs = listOf(OutputSpec("mode", "Current ringer mode", "0 = silent, 1 = vibrate, 2 = normal."))

    override fun summary(block: Block) = block.paramText("ringerMode")?.let { id ->
        RingerMode.entries.firstOrNull { it.id == id }?.let { "Ringer ${it.label.lowercase()}?" }
    } ?: displayName

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val settings = hosts.settings
        return liveSetting(settings.ringerModeChanges(), listOf(CurrentValue("Ringer mode", null))) {
            listOf(CurrentValue("Ringer mode", settings.ringerMode().label))
        }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.ringerMode(RingerMode.NORMAL)
        val settings = hosts.settings
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = settings.ringerMode() == wanted
            ctx.waitFor { settings.ringerModeChanges().first { (settings.ringerMode() == wanted) != initial } }
        }
        val current = settings.ringerMode()
        ctx.setOutput("mode", Value.of(current.value))
        return if (current == wanted) Port.YES else Port.NO
    }
}

/** Ringer mode set: sets the phone ringer mode. */
class RingerModeSetBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.ringer_mode_set"
    override val displayName = "Ringer mode set"
    override val description = "Sets the phone call ringer mode; the fiber proceeds at once. Changing to or from " +
        "Silent needs the \"access Do Not Disturb\" privilege and may change Do Not Disturb."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.notificationPolicy)
    override val params = listOf(RINGER_MODE)

    override fun summary(block: Block) = block.paramText("ringerMode")?.let { id ->
        RingerMode.entries.firstOrNull { it.id == id }?.let { "Ringer ${it.label.lowercase()}" }
    } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.settings.setRingerMode(ctx.ringerMode(RingerMode.NORMAL))
        return Port.OK
    }
}

/**
 * Brightness levels as percent. Logarithmic follows the Android 9+ brightness slider (gamma curve
 * of AOSP BrightnessUtils, RESEARCH §16.2); Linear is the raw level 0–255.
 */
object Brightness {
    const val MAX = 255
    private const val R = 0.5
    private const val A = 0.17883277
    private const val B = 0.28466892
    private const val C = 0.55991073

    /** Raw level 0–255 → percent. */
    fun toPercent(level: Int, logarithmic: Boolean): Double {
        val linear = (level.coerceIn(0, MAX)).toDouble() / MAX
        if (!logarithmic) return linear * 100
        val v = linear * 12
        val gamma = if (v <= 1) sqrt(v) * R else A * ln(v - B) + C
        return (gamma * 100).coerceIn(0.0, 100.0)
    }

    /** Percent → raw level 0–255. */
    fun toLevel(percent: Double, logarithmic: Boolean): Int {
        val p = percent.coerceIn(0.0, 100.0) / 100
        val linear = if (!logarithmic) p else ((if (p <= R) (p / R) * (p / R) else exp((p - C) / A) + B) / 12).coerceIn(0.0, 1.0)
        return (linear * MAX).roundToInt()
    }
}

private const val BRIGHTNESS = "screen_brightness"
private const val BRIGHTNESS_MODE = "screen_brightness_mode"
private const val OFF_TIMEOUT = "screen_off_timeout"

private val SCALE = ParamSpec(
    "scale", "Scale", ParamType.CHOICE, Value.Text("linear"),
    choices = listOf(Choice("linear", "Linear"), Choice("logarithmic", "Logarithmic")),
    help = "Brightness scale; Logarithmic matches the brightness slider of Android 9+. Default is Linear.",
)

/** Screen brightness?: checks (or awaits a change of) the screen brightness settings. */
class ScreenBrightnessBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.screen_brightness"
    override val displayName = "Screen brightness?"
    override val description = "Checks the screen brightness settings: YES if they match the given values; without " +
        "any value only the outputs are set. With When changed the fiber pauses until the settings changed. Some " +
        "devices with Android 15+ report wrong levels; System setting get with screen_brightness gives the raw level."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("automatic", "Automatic", ParamType.BOOLEAN, help = "Whether the brightness should adjust automatically; unset = don't check."),
        ParamSpec("min", "Minimum brightness", ParamType.NUMBER, help = "Minimum brightness in percent."),
        ParamSpec("max", "Maximum brightness", ParamType.NUMBER, help = "Maximum brightness in percent."),
        SCALE,
    )
    override val outputs = listOf(
        OutputSpec("currentAutomatic", "Current automatic", "1 if the brightness adjusts automatically, else 0."),
        OutputSpec("currentBrightness", "Current brightness", "Brightness in percent."),
    )

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val settings = hosts.settings
        val log = block.paramText("scale") == "logarithmic"
        val changes = merge(settings.changes(SettingCategory.SYSTEM, BRIGHTNESS), settings.changes(SettingCategory.SYSTEM, BRIGHTNESS_MODE))
        return liveSetting(changes, listOf(CurrentValue("Automatic", null), CurrentValue("Brightness", null, "%"))) {
            val auto = settings.get(SettingCategory.SYSTEM, BRIGHTNESS_MODE)?.trim() == "1"
            val level = settings.get(SettingCategory.SYSTEM, BRIGHTNESS)?.trim()?.toIntOrNull()
            listOf(
                CurrentValue("Automatic", if (auto) "Yes" else "No"),
                CurrentValue.number("Brightness", level?.let { Brightness.toPercent(it, log) }, "%"),
            )
        }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val settings = hosts.settings
        val automatic = ctx.param("automatic").let { if (it == Value.Null) null else it.truthy }
        val min = ctx.number("min", "Minimum brightness")
        val max = ctx.number("max", "Maximum brightness")
        val log = ctx.text("scale") == "logarithmic"
        if (ctx.proceed == WHEN_CHANGED.id) {
            ctx.waitFor {
                merge(settings.changes(SettingCategory.SYSTEM, BRIGHTNESS), settings.changes(SettingCategory.SYSTEM, BRIGHTNESS_MODE)).first()
            }
        }
        val isAuto = settings.get(SettingCategory.SYSTEM, BRIGHTNESS_MODE)?.trim() == "1"
        val percent = Brightness.toPercent(settings.get(SettingCategory.SYSTEM, BRIGHTNESS)?.trim()?.toIntOrNull() ?: 0, log)
        ctx.setOutput("currentAutomatic", Value.of(isAuto))
        ctx.setOutput("currentBrightness", Value.of(percent))
        val ok = (automatic == null || automatic == isAuto) &&
            (min == null || percent >= min - 0.5) &&
            (max == null || percent <= max + 0.5)
        return if (ok) Port.YES else Port.NO
    }
}

/** Screen brightness set: sets automatic adjustment and/or the level. */
class ScreenBrightnessSetBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.screen_brightness_set"
    override val displayName = "Screen brightness set"
    override val description = "Sets the screen brightness settings; the fiber proceeds at once. Needs the \"modify " +
        "system settings\" privilege. Unset values stay as they are."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.writeSettings)
    override val params = listOf(
        ParamSpec("automatic", "Automatic", ParamType.BOOLEAN, help = "Whether the brightness adjusts automatically; unset = unchanged."),
        ParamSpec("brightness", "Brightness", ParamType.NUMBER, help = "Screen brightness in percent; unset = unchanged."),
        SCALE,
    )

    override fun summary(block: Block) = block.paramText("brightness")?.let { "Brightness $it%" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val automatic = ctx.param("automatic").let { if (it == Value.Null) null else it.truthy }
        val percent = ctx.number("brightness", "Brightness")
        if (percent != null && percent !in 0.0..100.0) invalidArgument("Brightness", "must be between 0 and 100")
        if (automatic != null) hosts.settings.put(SettingCategory.SYSTEM, BRIGHTNESS_MODE, if (automatic) "1" else "0")
        if (percent != null) {
            val level = Brightness.toLevel(percent, ctx.text("scale") == "logarithmic").coerceAtLeast(1)
            hosts.settings.put(SettingCategory.SYSTEM, BRIGHTNESS, level.toString())
        }
        return Port.OK
    }
}

/** Screen off timeout?: checks (or awaits) the screen off timeout. */
class ScreenOffTimeoutBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.screen_off_timeout"
    override val displayName = "Screen off timeout?"
    override val description = "Checks the screen off timeout: YES if it's within the range; without a range only the " +
        "output is set. With When changed the fiber pauses until the timeout moved into or out of the range."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("min", "Minimum timeout", ParamType.DURATION, help = "Minimum timeout in seconds."),
        ParamSpec("max", "Maximum timeout", ParamType.DURATION, help = "Maximum timeout in seconds."),
    )
    override val outputs = listOf(OutputSpec("timeout", "Current timeout", "Timeout in seconds."))

    private fun seconds(): Double = (hosts.settings.get(SettingCategory.SYSTEM, OFF_TIMEOUT)?.trim()?.toDoubleOrNull() ?: 0.0) / 1000

    override fun liveValues(block: Block): Flow<List<CurrentValue>> =
        liveSetting(hosts.settings.changes(SettingCategory.SYSTEM, OFF_TIMEOUT), listOf(CurrentValue("Timeout", null, "s"))) {
            listOf(CurrentValue.number("Timeout", seconds(), "s"))
        }

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("min", "Minimum timeout")
        val max = ctx.number("max", "Maximum timeout")
        fun inRange(s: Double) = (min == null || s >= min) && (max == null || s <= max)
        if (ctx.proceed == WHEN_CHANGED.id) {
            val start = seconds()
            val initial = inRange(start)
            ctx.waitFor {
                hosts.settings.changes(SettingCategory.SYSTEM, OFF_TIMEOUT).first {
                    val now = seconds()
                    if (min == null && max == null) now != start else inRange(now) != initial
                }
            }
        }
        val current = seconds()
        ctx.setOutput("timeout", Value.of(current))
        return if (inRange(current)) Port.YES else Port.NO
    }
}

/** Screen off timeout set: sets the screen off timeout. */
class ScreenOffTimeoutSetBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "settings.screen_off_timeout_set"
    override val displayName = "Screen off timeout set"
    override val description = "Sets the screen off timeout; the fiber proceeds at once. Needs the \"modify system " +
        "settings\" privilege. Android may not allow less than 10 seconds."
    override val category = BlockCategory.SETTINGS
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.writeSettings)
    override val params = listOf(ParamSpec("timeout", "Timeout", ParamType.DURATION, help = "Screen off timeout in seconds."))

    override fun summary(block: Block) = block.paramText("timeout")?.let { "Screen off after ${it}s" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val timeout = ctx.number("timeout", "Timeout") ?: invalidArgument("Timeout", "is required")
        if (timeout <= 0) invalidArgument("Timeout", "must be positive")
        hosts.settings.put(SettingCategory.SYSTEM, OFF_TIMEOUT, (timeout * 1000).toLong().toString())
        return Port.OK
    }
}
