package app.flowpilot.settings

import android.content.Context
import android.content.SharedPreferences
import app.flowpilot.engine.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Choices of the safety limits. Automate's default "Max 10 in 12 hours" is from video V2; the other
 * values are FlowPilot's own (⚠ the full Automate list is unknown).
 */
enum class SafetyLimit(val max: Int, val hours: Int) {
    MAX_5_IN_1(5, 1),
    MAX_10_IN_12(10, 12),
    MAX_30_IN_24(30, 24),
    MAX_100_IN_24(100, 24),
    NONE(0, 0),
}

/** User settings (Settings screen). */
data class SettingsState(
    /** Resume flows that were running when the device shut down (Automate: "Run on system startup"). */
    val runOnStartup: Boolean = false,
    /** Lowest level written to the flow log. */
    val logLevel: LogLevel = LogLevel.INFO,
    /** One log line per block entry, as Automate writes. */
    val logBlockEntries: Boolean = true,
    /** Settings → Safety: outgoing calls of Call number. */
    val callLimit: SafetyLimit = SafetyLimit.MAX_10_IN_12,
    /** Settings → Safety: SMS of SMS send (each part counts). */
    val smsLimit: SafetyLimit = SafetyLimit.MAX_10_IN_12,
    /** Settings → Interface: first day of the week in date dialogs; null = from the device language. */
    val firstDayOfWeek: java.time.DayOfWeek? = null,
    /** Settings → Interface: tapping a flow opens the flowchart instead of the details (⚠ RESEARCH §21). */
    val alwaysEditFlowchart: Boolean = false,
    /** Settings → Interface: the flowchart editor opens locked. */
    val lockByDefault: Boolean = false,
    /** Ids of the flows whose log is switched off (switch above the log). */
    val logOffFlows: Set<String> = emptySet(),
)

/**
 * Settings stored in SharedPreferences: they must be readable synchronously when the engine is
 * created and in the boot receiver, and they are tiny.
 */
class AppSettings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    fun update(change: (SettingsState) -> SettingsState) {
        val next = change(_state.value)
        prefs.edit()
            .putBoolean(KEY_STARTUP, next.runOnStartup)
            .putString(KEY_LOG_LEVEL, next.logLevel.name)
            .putBoolean(KEY_BLOCK_ENTRIES, next.logBlockEntries)
            .putString(KEY_CALL_LIMIT, next.callLimit.name)
            .putString(KEY_SMS_LIMIT, next.smsLimit.name)
            .putString(KEY_FIRST_DAY, next.firstDayOfWeek?.name)
            .putBoolean(KEY_ALWAYS_EDIT, next.alwaysEditFlowchart)
            .putBoolean(KEY_LOCK_DEFAULT, next.lockByDefault)
            .putStringSet(KEY_LOG_OFF, next.logOffFlows)
            .apply()
        _state.value = next
    }

    /** Switches the log of one flow on or off. */
    fun setFlowLog(flowId: String, on: Boolean) =
        update { it.copy(logOffFlows = if (on) it.logOffFlows - flowId else it.logOffFlows + flowId) }

    private fun read() = SettingsState(
        runOnStartup = prefs.getBoolean(KEY_STARTUP, false),
        logLevel = prefs.getString(KEY_LOG_LEVEL, null)
            ?.let { name -> LogLevel.entries.firstOrNull { it.name == name } } ?: LogLevel.INFO,
        logBlockEntries = prefs.getBoolean(KEY_BLOCK_ENTRIES, true),
        callLimit = limit(KEY_CALL_LIMIT),
        smsLimit = limit(KEY_SMS_LIMIT),
        firstDayOfWeek = prefs.getString(KEY_FIRST_DAY, null)
            ?.let { name -> java.time.DayOfWeek.entries.firstOrNull { it.name == name } },
        alwaysEditFlowchart = prefs.getBoolean(KEY_ALWAYS_EDIT, false),
        lockByDefault = prefs.getBoolean(KEY_LOCK_DEFAULT, false),
        logOffFlows = prefs.getStringSet(KEY_LOG_OFF, null).orEmpty().toSet(),
    )

    private fun limit(key: String) =
        prefs.getString(key, null)?.let { name -> SafetyLimit.entries.firstOrNull { it.name == name } } ?: SafetyLimit.MAX_10_IN_12

    private companion object {
        const val FILE = "settings"
        const val KEY_STARTUP = "run_on_startup"
        const val KEY_LOG_LEVEL = "log_level"
        const val KEY_BLOCK_ENTRIES = "log_block_entries"
        const val KEY_CALL_LIMIT = "call_limit"
        const val KEY_SMS_LIMIT = "sms_limit"
        const val KEY_FIRST_DAY = "first_day_of_week"
        const val KEY_ALWAYS_EDIT = "always_edit_flowchart"
        const val KEY_LOCK_DEFAULT = "lock_by_default"
        const val KEY_LOG_OFF = "log_off_flows"
    }
}
