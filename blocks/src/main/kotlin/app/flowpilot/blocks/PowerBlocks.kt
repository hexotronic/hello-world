package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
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
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

/** Caution of the blocks that take the device down (Automate: "an improper flow could repeatedly reboot"). */
private const val REBOOT_CAUTION =
    "Caution: a faulty flow could do this again and again. Keep \"Run on system startup\" off in the settings " +
        "while testing; the fiber only proceeds after the start-up when it is on. Needs the privileged service " +
        "(Shizuku, Settings → Privileges); Shizuku must be started again after a reboot unless the device is rooted."

/** Live values that follow [changes]. */
private fun live(changes: Flow<Unit>, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> = flow {
    emit(read())
    changes.collect { emit(read()) }
}.catch { }

/** Checks [test]; with When changed it first waits until the result differs from the current one. */
private suspend fun BlockContext.check(changes: Flow<Unit>, test: () -> Boolean): Port {
    if (proceed == WHEN_CHANGED.id) {
        val initial = test()
        waitFor { changes.first { test() != initial } }
    }
    return if (test()) Port.YES else Port.NO
}

private fun onOff(on: Boolean) = if (on) "Yes" else "No"

/** Battery charging?: checks whether the battery charges. */
class BatteryChargingBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.charging"
    override val displayName = "Battery charging?"
    override val description = "Checks whether the battery is charging. With When changed the fiber pauses until " +
        "the battery begins charging or discharging. Some devices report charging late or not at all; Battery " +
        "level? and Power source plugged? are alternatives."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val outputs = listOf(
        OutputSpec("timeToFull", "Time until fully charged",
            "Approximate seconds until the battery is full, null if discharging or unknown (Android 9+)."),
    )

    override fun liveValues(block: Block) = live(power.batteryChanges()) {
        listOf(CurrentValue("Charging", onOff(power.battery().charging)))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val port = ctx.check(power.batteryChanges()) { power.battery().charging }
        val battery = power.battery()
        ctx.setOutput("timeToFull", battery.chargeTimeMillis?.takeIf { battery.charging && it >= 0 }
            ?.let { Value.of(it / 1000.0) } ?: Value.Null)
        return port
    }
}

/** Battery level?: checks the charge level against an optional range. */
class BatteryLevelBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.level"
    override val displayName = "Battery level?"
    override val description = "Checks the battery charge level. With a minimum and a maximum the level must be " +
        "within the range; with only one of them at least the minimum or at most the maximum. Without both the " +
        "level is only assigned. With When changed the fiber pauses until the level entered or left the range " +
        "(without a range: until the level changed)."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("min", "Minimum level", ParamType.NUMBER, help = "Minimum battery level in percent.", unit = "%"),
        ParamSpec("max", "Maximum level", ParamType.NUMBER, help = "Maximum battery level in percent.", unit = "%"),
    )
    override val outputs = listOf(OutputSpec("level", "Current level", "Battery level in percent."))

    override fun summary(block: Block): String {
        val min = block.paramText("min")
        val max = block.paramText("max")
        return when {
            min != null && max != null -> "Battery $min–$max %"
            min != null -> "Battery ≥ $min %"
            max != null -> "Battery ≤ $max %"
            else -> displayName
        }
    }

    override fun liveValues(block: Block) = live(power.batteryChanges()) {
        listOf(CurrentValue("Battery level", power.battery().level?.toString(), "%"))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("min", "Minimum level")
        val max = ctx.number("max", "Maximum level")
        if (ctx.proceed == WHEN_CHANGED.id) {
            if (min == null && max == null) {
                val initial = power.battery().level
                ctx.waitFor { power.batteryChanges().first { power.battery().level != initial } }
            } else {
                val initial = BatteryRange.matches(power.battery().level, min, max)
                ctx.waitFor { power.batteryChanges().first { BatteryRange.matches(power.battery().level, min, max) != initial } }
            }
        }
        val level = power.battery().level
        ctx.setOutput("level", level?.let { Value.of(it) } ?: Value.Null)
        return if (BatteryRange.matches(level, min, max)) Port.YES else Port.NO
    }
}

/** Battery properties: capacity, charge, current, voltage, temperature, technology. */
class BatteryPropertiesBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.properties"
    override val displayName = "Battery properties"
    override val description = "Gets battery properties. YES if the device has a battery, otherwise NO. Some " +
        "devices return wrong values, e.g. negated or in another unit than Android documents."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val outputs = listOf(
        OutputSpec("capacity", "Capacity", "Battery capacity in milliampere hours, null if unavailable."),
        OutputSpec("remainingPercent", "Remaining percent", "Remaining charge in percent, null if unavailable."),
        OutputSpec("remainingCharge", "Remaining charge", "Remaining charge in milliampere hours, null if unavailable."),
        OutputSpec("remainingEnergy", "Remaining energy", "Remaining energy in milliwatt hours, null if unavailable."),
        OutputSpec("current", "Usage current", "Current in milliampere, positive when charging, negative when discharging."),
        OutputSpec("currentAverage", "Usage current average", "Average current in milliampere, positive when charging."),
        OutputSpec("voltage", "Voltage", "Battery voltage in millivolts (as Android reports it), null if unavailable."),
        OutputSpec("temperature", "Temperature", "Battery temperature in Celsius, null if unavailable."),
        OutputSpec("technology", "Technology", "Description of the battery technology, e.g. Li-ion."),
    )

    override fun liveValues(block: Block) = live(power.batteryChanges()) {
        val b = power.battery()
        val p = power.properties()
        listOf(
            CurrentValue("Temperature", b.temperatureCelsius?.toString(), "°C"),
            CurrentValue("Voltage", b.voltageMillivolts?.toString(), "mV"),
            CurrentValue("Usage current", p.currentMa?.let { "%.0f".format(java.util.Locale.ROOT, it) }, "mA"),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val b = power.battery()
        val p = power.properties()
        fun num(v: Number?) = v?.let { Value.of(it.toDouble()) } ?: Value.Null
        ctx.setOutput("capacity", num(p.capacityMah))
        ctx.setOutput("remainingPercent", num(p.remainingPercent))
        ctx.setOutput("remainingCharge", num(p.remainingChargeMah))
        ctx.setOutput("remainingEnergy", num(p.remainingEnergyMwh))
        ctx.setOutput("current", num(p.currentMa))
        ctx.setOutput("currentAverage", num(p.currentAverageMa))
        ctx.setOutput("voltage", num(b.voltageMillivolts))
        ctx.setOutput("temperature", num(b.temperatureCelsius))
        ctx.setOutput("technology", Value.of(b.technology))
        return if (b.present) Port.YES else Port.NO
    }
}

/** Power source plugged?: checks whether an external power source is connected. */
class PowerSourcePluggedBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.power_source_plugged"
    override val displayName = "Power source plugged?"
    override val description = "Checks whether the device is plugged to an external power source. With When " +
        "changed the fiber pauses until a power source was plugged in or unplugged."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("sources", "Power source", ParamType.CHOICES,
            choices = PowerSource.entries.map { Choice(it.id, it.label) },
            help = "Power sources to check for; none = any."),
    )
    override val outputs = listOf(
        OutputSpec("source", "Current power source",
            "Plugged sources as bits: AC 1, USB 2, wireless 4, dock 8; 0 when running on battery."),
    )

    override fun liveValues(block: Block) = live(power.batteryChanges()) {
        val plugged = power.battery().plugged
        val names = PowerSource.entries.filter { plugged and it.bit != 0 }.joinToString { it.label }
        listOf(CurrentValue("Power source", names.ifEmpty { "Battery" }))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val ids = ctx.choiceIds("sources")
        val mask = if (ids.isEmpty()) PowerSource.entries.sumOf { it.bit } else ids.sumOf { id ->
            (PowerSource.entries.firstOrNull { it.id == id } ?: invalidArgument("Power source", "unknown source '$id'")).bit
        }
        val port = ctx.check(power.batteryChanges()) { power.battery().plugged and mask != 0 }
        ctx.setOutput("source", Value.of(power.battery().plugged))
        return port
    }
}

/** Device interactive?: checks whether the device is awake and ready for the user. */
class DeviceInteractiveBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.device_interactive"
    override val displayName = "Device interactive?"
    override val description = "Checks whether the device is \"interactive\": awake and ready for the user, the " +
        "screen usually on. A non-interactive device is dozing or asleep. With When changed the fiber pauses " +
        "until that changed."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block) = live(power.interactiveChanges()) {
        listOf(CurrentValue("Interactive", onOff(power.interactive())))
    }

    override suspend fun execute(ctx: BlockContext): Port = ctx.check(power.interactiveChanges()) { power.interactive() }
}

/** Device doze mode active?: checks whether the device is in idle "doze" mode. */
class DeviceDozeActiveBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.device_doze_mode_active"
    override val displayName = "Device doze mode active?"
    override val description = "Checks whether the device is in idle \"doze\" mode. With When changed the fiber " +
        "pauses until the device entered or left doze mode."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block) = live(power.dozeChanges()) {
        listOf(CurrentValue("Doze mode", onOff(power.dozing())))
    }

    override suspend fun execute(ctx: BlockContext): Port = ctx.check(power.dozeChanges()) { power.dozing() }
}

/** Device doze mode set state: makes the device enter or leave doze mode (privileged service). */
class DeviceDozeSetStateBlock(private val power: PowerHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "battery.device_doze_mode_set_state"
    override val displayName = "Device doze mode set state"
    override val description = "Makes the device enter or leave idle \"doze\" mode. It doesn't switch the doze " +
        "feature itself on or off."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val notice = "Android doesn't let apps do this: it needs the privileged service (Shizuku, Settings → " +
        "Privileges). The device may refuse doze mode while it charges."
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("active", "Device doze mode", ParamType.BOOLEAN, Value.FALSE,
            help = "Whether to enter (checked) or leave doze mode; default is leave."),
    )

    override fun summary(block: Block) = if (block.paramText("active") == "true") "Enter doze mode" else "Leave doze mode"

    override suspend fun execute(ctx: BlockContext): Port {
        val active = ctx.param("active").let { it != Value.Null && it.truthy }
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        if (power.dozing() == active) return Port.OK
        ctx.waitFor {
            for (command in PowerCommands.doze(active)) {
                val result = privileged.exec(command)
                if (result.exitCode != 0) {
                    throw BlockFailure("Doze mode wasn't ${if (active) "entered" else "left"}: ${result.error.ifBlank { result.output }.trim()}")
                }
            }
            val reached = withTimeoutOrNull(SETTLE_MILLIS) {
                while (power.dozing() != active) delay(POLL_MILLIS)
                true
            }
            if (reached == null) {
                throw BlockFailure("Doze mode wasn't ${if (active) "entered" else "left"}; the device refused it" +
                    if (active) " (it may be charging)" else "")
            }
        }
        return Port.OK
    }

    private companion object {
        const val SETTLE_MILLIS = 5_000L
        const val POLL_MILLIS = 250L
    }
}

/** Device keep awake: holds per-fiber wake locks for the CPU (and screen) and the Wi-Fi hardware. */
class DeviceKeepAwakeBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.device_keep_awake"
    override val displayName = "Device keep awake"
    override val description = "Keeps the CPU and/or the Wi-Fi hardware awake while the fiber runs, or until it " +
        "allows sleep again. Each fiber has its own lock. Allowing sleep without keeping awake first does nothing."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val notice = "Allow sleep again after the blocks that need the device awake, otherwise the battery " +
        "drains needlessly."
    override val params = listOf(
        ParamSpec("cpu", "Processor", ParamType.CHOICE, Value.Text(CpuAwake.ALLOW_SLEEP.id),
            choices = CpuAwake.entries.map { Choice(it.id, it.label) },
            help = "Whether to keep the CPU awake, optionally also screen and keyboard; default is Allow sleep."),
        ParamSpec("wifi", "Wi-Fi hardware", ParamType.CHOICE, Value.Text(WifiAwake.ALLOW_SLEEP.id),
            choices = WifiAwake.entries.map { Choice(it.id, it.label) },
            help = "Whether to keep the Wi-Fi hardware awake, and in which mode; default is Allow sleep."),
        ParamSpec("illuminate", "Illumination", ParamType.BOOLEAN, Value.TRUE,
            help = "Turn on the screen (and keyboard) when the CPU is woken; only with a screen option."),
    )

    override fun summary(block: Block): String {
        val cpu = CpuAwake.entries.firstOrNull { it.id == block.paramText("cpu") } ?: CpuAwake.ALLOW_SLEEP
        val wifi = WifiAwake.entries.firstOrNull { it.id == block.paramText("wifi") } ?: WifiAwake.ALLOW_SLEEP
        return if (cpu == CpuAwake.ALLOW_SLEEP && wifi == WifiAwake.ALLOW_SLEEP) "Allow sleep" else "Keep awake"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val cpuId = ctx.param("cpu").let { if (it == Value.Null) CpuAwake.ALLOW_SLEEP.id else it.toText() }
        val wifiId = ctx.param("wifi").let { if (it == Value.Null) WifiAwake.ALLOW_SLEEP.id else it.toText() }
        val cpu = CpuAwake.entries.firstOrNull { it.id == cpuId } ?: invalidArgument("Processor", "unknown option '$cpuId'")
        val wifi = WifiAwake.entries.firstOrNull { it.id == wifiId } ?: invalidArgument("Wi-Fi hardware", "unknown option '$wifiId'")
        val illuminate = ctx.param("illuminate").let { it == Value.Null || it.truthy }
        val key = "keep_awake:${ctx.fiberUri}"
        power.keepAwake(key, cpu, wifi, illuminate)
        if (cpu == CpuAwake.ALLOW_SLEEP && wifi == WifiAwake.ALLOW_SLEEP) {
            ctx.removeOnFiberStop(KEY)
        } else {
            ctx.onFiberStop(KEY) { power.keepAwake(key, CpuAwake.ALLOW_SLEEP, WifiAwake.ALLOW_SLEEP, false) }
        }
        return Port.OK
    }

    private companion object {
        const val KEY = "device_keep_awake"
    }
}

/**
 * Device reboot / restart / shutdown: runs the command through the privileged service and waits
 * until the device goes down. The block state marks the request (with the boot count), so the
 * fiber that is resumed after the start-up proceeds instead of rebooting again.
 */
class DevicePowerOffBlock private constructor(
    override val typeId: String,
    override val displayName: String,
    override val description: String,
    private val power: PowerHost,
    private val privileged: PrivilegedHost,
    private val commands: (BlockContext) -> List<List<String>>,
    /** A soft restart may not count as a boot: then any resume proceeds. */
    private val countsAsBoot: Boolean,
    override val params: List<ParamSpec> = emptyList(),
) : BlockDefinition {
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.ACTION
    override val notice = REBOOT_CAUTION
    override val permissions = listOf(PrivilegedPermissions.privileged)

    override suspend fun execute(ctx: BlockContext): Port {
        val marker = ctx.state
        if (marker != Value.Null) {
            ctx.state = Value.Null
            val requestedAt = (marker as? Value.Num)?.value?.toInt()
            if (!countsAsBoot || requestedAt == null || power.bootCount() != requestedAt) {
                ctx.log("Device started up again")
                return Port.OK
            }
            throw BlockFailure("The device didn't go down")
        }
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        val candidates = commands(ctx)
        ctx.state = Value.of(power.bootCount())
        try {
            ctx.waitFor {
                // the waiting fiber (and its marker) is saved shortly after it starts waiting
                delay(SAVE_MILLIS)
                val accepted = candidates.any { command ->
                    val result = try {
                        privileged.exec(command)
                    } catch (_: BlockFailure) {
                        null
                    }
                    result != null && SwitchCommands.accepted(result)
                }
                if (!accepted) throw BlockFailure("The device refused the command of the privileged service")
                delay(GO_DOWN_MILLIS)
                throw BlockFailure("The device didn't go down")
            }
        } catch (e: BlockFailure) {
            ctx.state = Value.Null
            throw e
        }
    }

    companion object {
        private const val SAVE_MILLIS = 2_000L
        private const val GO_DOWN_MILLIS = 60_000L

        fun reboot(power: PowerHost, privileged: PrivilegedHost) = DevicePowerOffBlock(
            "battery.device_reboot", "Device reboot",
            "Reboots the device. The fiber proceeds when the device has started up again.",
            power, privileged,
            { ctx -> PowerCommands.reboot(ctx.text("mode")?.trim()?.takeIf { it.isNotEmpty() }) },
            countsAsBoot = true,
            params = listOf(
                ParamSpec("mode", "Mode", ParamType.TEXT, help = "Mode or \"reason\" of the reboot, e.g. recovery; empty = normal.",
                    suggestions = listOf("recovery", "bootloader", "safemode")),
            ),
        )

        fun restart(power: PowerHost, privileged: PrivilegedHost) = DevicePowerOffBlock(
            "battery.device_restart", "Device restart",
            "Restarts (soft reboots) the system. The fiber proceeds when the system has started up again. Other " +
                "apps may not get time to shut down cleanly; Device reboot is preferable. Devices without soft " +
                "restart (and Android 15+) do a normal reboot instead.",
            power, privileged, { PowerCommands.restart() }, countsAsBoot = false,
        )

        fun shutdown(power: PowerHost, privileged: PrivilegedHost) = DevicePowerOffBlock(
            "battery.device_shutdown", "Device shutdown",
            "Shuts down (powers off) the device. The fiber proceeds when the device has started up again.",
            power, privileged, { PowerCommands.shutdown() }, countsAsBoot = true,
        )
    }
}

/** Display power mode?: checks the power mode of a physical display. */
class DisplayPowerModeBlock(private val power: PowerHost) : BlockDefinition {
    override val typeId = "battery.display_power_mode"
    override val displayName = "Display power mode?"
    override val description = "Checks the power mode of a display. YES if the current mode is one of the chosen " +
        "modes. With When changed the fiber pauses until the mode changed."
    override val category = BlockCategory.BATTERY_POWER
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("modes", "Power modes", ParamType.CHOICES,
            choices = DisplayPower.entries.map { Choice(it.id, it.label) },
            help = "Modes to check for; none = any."),
        ParamSpec("displayId", "Display id", ParamType.NUMBER, help = "Id of the display; default is the primary display."),
    )
    override val outputs = listOf(
        OutputSpec("mode", "Current power mode",
            "Current mode as Android's number (off 1, on 2, doze 3, doze suspend 4, VR 5, on suspend 6), null if unknown."),
    )

    override fun liveValues(block: Block) = live(power.displayChanges()) {
        listOf(CurrentValue("Display", DisplayPower.of(power.displayState(null))?.label))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val ids = ctx.choiceIds("modes")
        val wanted = if (ids.isEmpty()) DisplayPower.entries.toSet() else ids.mapTo(HashSet()) { id ->
            DisplayPower.entries.firstOrNull { it.id == id } ?: invalidArgument("Power modes", "unknown mode '$id'")
        }
        val displayId = ctx.number("displayId", "Display id")?.toInt()
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = power.displayState(displayId)
            ctx.waitFor { power.displayChanges().first { power.displayState(displayId) != initial } }
        }
        val current = power.displayState(displayId)
        ctx.setOutput("mode", current?.let { Value.of(it) } ?: Value.Null)
        return if (DisplayPower.of(current) in wanted) Port.YES else Port.NO
    }
}
