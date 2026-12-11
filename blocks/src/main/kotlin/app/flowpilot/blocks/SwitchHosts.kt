package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

/** System switches with an "enabled?" and a "set state" block (RESEARCH §22). */
enum class SystemSwitch(val label: String) {
    WIFI("Wi-Fi"),
    AIRPLANE_MODE("Airplane mode"),
    MOBILE_DATA("Mobile data"),
    NFC("NFC"),
    POWER_SAVE("Power save mode"),
}

/** Night mode argument of Night mode set state (Automate: off, on, default Auto). */
enum class NightMode(val id: String, val label: String, val shellWord: String) {
    OFF("off", "Off", "no"),
    ON("on", "On", "yes"),
    AUTO("auto", "Auto", "auto"),
}

/**
 * Reads the system switches and switches them the app's own way. Switching through the
 * privileged service is done by [SwitchControl], so it can be tested without Android.
 */
interface SwitchHost {
    /** Android version (Build.VERSION.SDK_INT); picks the shell commands. */
    val sdk: Int

    /** False if the device lacks the hardware (no NFC, no Wi-Fi, no mobile radio). */
    fun available(switch: SystemSwitch): Boolean

    /** Current state; [subscriptionId] only matters for mobile data (null = default data SIM). */
    fun isEnabled(switch: SystemSwitch, subscriptionId: Int? = null): Boolean

    /** Emits when the switch may have changed. */
    fun changes(switch: SystemSwitch): Flow<Unit>

    /** Subscription of the default data SIM, null if unknown. */
    fun defaultDataSubscription(): Int?

    /** Switches without privileges where Android allows it; false if there is no such way. */
    suspend fun setDirect(switch: SystemSwitch, enabled: Boolean): Boolean

    /** True while the user interface is in night (dark) mode. */
    fun nightActive(): Boolean

    /** Emits when the night mode may have changed. */
    fun nightChanges(): Flow<Unit>

    /** Sets the night mode without privileges (Android allows it only in car or desk mode); false if refused. */
    suspend fun setNightDirect(mode: NightMode): Boolean
}

/** Shell commands that switch a [SystemSwitch], tried in order (RESEARCH §22.2). */
object SwitchCommands {
    fun candidates(switch: SystemSwitch, enabled: Boolean, sdk: Int): List<List<String>> {
        val word = if (enabled) "enable" else "disable"
        val flag = if (enabled) "1" else "0"
        return when (switch) {
            SystemSwitch.WIFI -> listOf(
                listOf("cmd", "wifi", "set-wifi-enabled", if (enabled) "enabled" else "disabled"),
                listOf("svc", "wifi", word),
            )
            SystemSwitch.AIRPLANE_MODE -> listOfNotNull(
                listOf("cmd", "connectivity", "airplane-mode", word),
                // older versions: write the setting and announce it, as Android's own toggle does
                if (sdk < 30) {
                    listOf("sh", "-c", "settings put global airplane_mode_on $flag && " +
                        "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $enabled")
                } else {
                    null
                },
            )
            SystemSwitch.MOBILE_DATA -> listOf(listOf("svc", "data", word))
            SystemSwitch.NFC -> listOf(listOf("svc", "nfc", word))
            SystemSwitch.POWER_SAVE -> listOf(
                listOf("cmd", "power", "set-mode", flag),
                listOf("settings", "put", "global", "low_power", flag),
            )
        }
    }

    fun night(mode: NightMode): List<String> = listOf("cmd", "uimode", "night", mode.shellWord)

    /** True if a command ran: exit code 0 and no usage or error text. */
    fun accepted(result: ShellResult): Boolean {
        if (result.exitCode != 0) return false
        val text = (result.output + "\n" + result.error).lowercase()
        return listOf("unknown", "invalid", "usage:", "exception", "not found", "error").none { it in text }
    }
}

/**
 * Switches system settings: through the privileged service when it is ready (each command is
 * checked by reading the state back), otherwise the app's own way, otherwise a failure that
 * says how to set up the service.
 */
class SwitchControl(
    private val host: SwitchHost,
    private val privileged: PrivilegedHost,
    private val settleMillis: Long = 5_000,
) {
    suspend fun set(switch: SystemSwitch, enabled: Boolean, subscriptionId: Int? = null) {
        if (!host.available(switch)) throw BlockFailure("${switch.label} not available", "UnsupportedOperationException")
        if (switch == SystemSwitch.MOBILE_DATA && subscriptionId != null && subscriptionId != host.defaultDataSubscription()) {
            throw BlockFailure("Only the default data SIM can be switched (subscription $subscriptionId isn't it)",
                "UnsupportedOperationException")
        }
        if (host.isEnabled(switch, subscriptionId) == enabled) return
        val target = "${switch.label} wasn't switched ${if (enabled) "on" else "off"}"
        if (privileged.state() == PrivilegedState.READY) {
            for (command in SwitchCommands.candidates(switch, enabled, host.sdk)) {
                val result = try {
                    privileged.exec(command)
                } catch (_: BlockFailure) {
                    continue
                }
                if (SwitchCommands.accepted(result) && reached(switch, enabled, subscriptionId)) return
            }
            throw BlockFailure("$target; the device refused the commands of the privileged service")
        }
        if (host.setDirect(switch, enabled)) {
            if (reached(switch, enabled, subscriptionId)) return
            throw BlockFailure(target)
        }
        throw PrivilegedPermissions.unavailable(privileged.state())
    }

    suspend fun setNight(mode: NightMode) {
        if (privileged.state() == PrivilegedState.READY) {
            val result = privileged.exec(SwitchCommands.night(mode))
            if (SwitchCommands.accepted(result)) return
            throw BlockFailure("Night mode wasn't set; the device refused the command: ${result.error.ifBlank { result.output }.trim()}")
        }
        if (host.setNightDirect(mode)) return
        throw PrivilegedPermissions.unavailable(privileged.state())
    }

    /** Polls until the switch has the wanted state, so a missed broadcast can't hang the block. */
    private suspend fun reached(switch: SystemSwitch, enabled: Boolean, subscriptionId: Int?): Boolean =
        withTimeoutOrNull(settleMillis) {
            while (host.isEnabled(switch, subscriptionId) != enabled) delay(POLL_MILLIS)
            true
        } ?: false

    private companion object {
        const val POLL_MILLIS = 250L
    }
}
