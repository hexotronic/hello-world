package app.flowpilot.settings

import android.content.Context
import android.content.SharedPreferences
import app.flowpilot.engine.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User settings (Settings screen). */
data class SettingsState(
    /** Resume flows that were running when the device shut down (Automate: "Run on system startup"). */
    val runOnStartup: Boolean = false,
    /** Lowest level written to the flow log. */
    val logLevel: LogLevel = LogLevel.INFO,
    /** One log line per block entry, as Automate writes. */
    val logBlockEntries: Boolean = true,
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
            .apply()
        _state.value = next
    }

    private fun read() = SettingsState(
        runOnStartup = prefs.getBoolean(KEY_STARTUP, false),
        logLevel = prefs.getString(KEY_LOG_LEVEL, null)
            ?.let { name -> LogLevel.entries.firstOrNull { it.name == name } } ?: LogLevel.INFO,
        logBlockEntries = prefs.getBoolean(KEY_BLOCK_ENTRIES, true),
    )

    private companion object {
        const val FILE = "settings"
        const val KEY_STARTUP = "run_on_startup"
        const val KEY_LOG_LEVEL = "log_level"
        const val KEY_BLOCK_ENTRIES = "log_block_entries"
    }
}
