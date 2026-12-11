package app.flowpilot.blocks

import kotlinx.coroutines.flow.Flow

/** Battery state from Android's sticky battery broadcast. Null = unknown. */
data class BatteryState(
    val present: Boolean = true,
    /** Charge level in percent. */
    val level: Int? = null,
    val charging: Boolean = false,
    /** Plugged power sources as Android's bit mask (AC 1, USB 2, wireless 4, dock 8); 0 = on battery. */
    val plugged: Int = 0,
    /** Estimated time until full in milliseconds (Android 9+), null if discharging or unknown. */
    val chargeTimeMillis: Long? = null,
    val voltageMillivolts: Int? = null,
    val temperatureCelsius: Double? = null,
    val technology: String? = null,
)

/** Battery properties of BatteryManager in Automate's units; null = unavailable. */
data class BatteryProperties(
    val capacityMah: Double? = null,
    val remainingPercent: Int? = null,
    val remainingChargeMah: Double? = null,
    val remainingEnergyMwh: Double? = null,
    val currentMa: Double? = null,
    val currentAverageMa: Double? = null,
)

/** Power sources of Power source plugged? (Android's BATTERY_PLUGGED_* bits). */
enum class PowerSource(val id: String, val label: String, val bit: Int) {
    AC("ac", "AC charger", 1),
    USB("usb", "USB port", 2),
    WIRELESS("wireless", "Wireless charger", 4),
    DOCK("dock", "Dock", 8),
}

/** Display power modes of Display power mode? (Android's Display.STATE_* values). */
enum class DisplayPower(val id: String, val label: String, val state: Int) {
    OFF("off", "Off", 1),
    ON("on", "On", 2),
    DOZE("doze", "Doze", 3),
    DOZE_SUSPEND("doze_suspend", "Doze suspend", 4),
    VR("vr", "VR", 5),
    ON_SUSPEND("on_suspend", "On suspend", 6),
    ;

    companion object {
        fun of(state: Int?): DisplayPower? = entries.firstOrNull { it.state == state }
    }
}

/** Processor argument of Device keep awake (⚠ labels are FlowPilot's own, RESEARCH §23). */
enum class CpuAwake(val id: String, val label: String) {
    ALLOW_SLEEP("allow_sleep", "Allow sleep"),
    CPU("cpu", "Keep CPU awake"),
    SCREEN_DIM("screen_dim", "Keep CPU and dim screen awake"),
    SCREEN_BRIGHT("screen_bright", "Keep CPU and bright screen awake"),
    FULL("full", "Keep CPU, screen and keyboard awake"),
}

/** Wi-Fi hardware argument of Device keep awake. */
enum class WifiAwake(val id: String, val label: String) {
    ALLOW_SLEEP("allow_sleep", "Allow sleep"),
    HIGH_PERFORMANCE("high_performance", "Keep awake, high performance"),
    LOW_LATENCY("low_latency", "Keep awake, low latency"),
}

/** Battery, display and power state of the device, and per-fiber wake locks. */
interface PowerHost {
    fun battery(): BatteryState
    fun batteryChanges(): Flow<Unit>
    fun properties(): BatteryProperties

    /** Awake and ready for the user (PowerManager.isInteractive). */
    fun interactive(): Boolean
    fun interactiveChanges(): Flow<Unit>

    /** In idle "doze" mode (PowerManager.isDeviceIdleMode). */
    fun dozing(): Boolean
    fun dozeChanges(): Flow<Unit>

    /** Display.STATE_* of the display (null = primary); null if there is no such display. */
    fun displayState(displayId: Int?): Int?
    fun displayChanges(): Flow<Unit>

    /** Number of boots of the device (Settings.Global.BOOT_COUNT). */
    fun bootCount(): Int

    /** Replaces the wake locks held under [key]; ALLOW_SLEEP for both releases them. */
    fun keepAwake(key: String, cpu: CpuAwake, wifi: WifiAwake, illuminate: Boolean)
}

/** Battery level? check: the level within the optional minimum and maximum (RESEARCH §23). */
object BatteryRange {
    fun matches(level: Int?, min: Double?, max: Double?): Boolean {
        if (min == null && max == null) return true
        if (level == null) return false
        return (min == null || level >= min) && (max == null || level <= max)
    }
}

/** Shell commands of the power blocks, run by the privileged service (RESEARCH §23.2). */
object PowerCommands {
    /** Alternatives: the first one accepted is used. */
    fun reboot(mode: String?): List<List<String>> = listOf(
        listOf("svc", "power", "reboot") + listOfNotNull(mode),
        listOf("reboot") + listOfNotNull(mode),
    )

    fun restart(): List<List<String>> = listOf(listOf("svc", "power", "reboot", "userspace"))

    fun shutdown(): List<List<String>> = listOf(listOf("svc", "power", "shutdown"), listOf("reboot", "-p"))

    /** Steps run one after the other to enter or leave doze mode. */
    fun doze(active: Boolean): List<List<String>> =
        if (active) {
            listOf(listOf("dumpsys", "deviceidle", "enable"), listOf("dumpsys", "deviceidle", "force-idle"))
        } else {
            listOf(listOf("dumpsys", "deviceidle", "unforce"), listOf("dumpsys", "battery", "reset"))
        }
}
