package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

private const val NEEDS_SERVICE = "Needs the privileged service (Shizuku, Settings → Privileges) on this Android version."

private val SUBSCRIPTION = subscriptionParam("Id of the subscription (SIM); default is the default data subscription.")

/** Network and NFC permissions are normal permissions: granted at install, nothing to ask. */
object SwitchPermissions {
    const val ACCESS_WIFI_STATE = "android.permission.ACCESS_WIFI_STATE"
    const val CHANGE_WIFI_STATE = "android.permission.CHANGE_WIFI_STATE"
    const val ACCESS_NETWORK_STATE = "android.permission.ACCESS_NETWORK_STATE"
    const val NFC = "android.permission.NFC"
}

/** Static description of one switch: names and texts of its two blocks. */
data class SwitchInfo(
    val switch: SystemSwitch,
    val typePrefix: String,
    val category: BlockCategory,
    val checkDescription: String,
    val setDescription: String,
    val setNotice: String,
    /** Default of the set state argument (Automate documents "off" for airplane and power save mode). */
    val setDefault: Boolean = false,
    val subscription: Boolean = false,
    val checkPermissions: List<PermissionSpec> = emptyList(),
) {
    companion object {
        val ALL = listOf(
            SwitchInfo(
                SystemSwitch.WIFI, "connectivity.wifi", BlockCategory.CONNECTIVITY,
                "Checks whether Wi-Fi is enabled. With When changed the fiber pauses until Wi-Fi was switched on or off.",
                "Enables or disables Wi-Fi. Wi-Fi can't be switched on on its own while airplane mode is active.",
                "Since Android 10 apps can't switch Wi-Fi themselves: this block uses the privileged service " +
                    "(Shizuku, Settings → Privileges). Some manufacturers block it.",
            ),
            SwitchInfo(
                SystemSwitch.AIRPLANE_MODE, "connectivity.airplane_mode", BlockCategory.CONNECTIVITY,
                "Checks whether airplane mode is enabled (the mobile radio is off). With When changed the fiber " +
                    "pauses until airplane mode was switched on or off.",
                "Enables or disables airplane mode.",
                "Android doesn't let apps switch airplane mode. $NEEDS_SERVICE",
            ),
            SwitchInfo(
                SystemSwitch.MOBILE_DATA, "connectivity.mobile_data", BlockCategory.CONNECTIVITY,
                "Checks whether mobile data is enabled. With When changed the fiber pauses until mobile data was " +
                    "switched on or off.",
                "Enables or disables mobile data. Only the default data SIM can be switched.",
                "Android doesn't let apps switch mobile data. $NEEDS_SERVICE",
                subscription = true,
                checkPermissions = listOf(PhonePermissions.phoneState),
            ),
            SwitchInfo(
                SystemSwitch.NFC, "connectivity.nfc", BlockCategory.CONNECTIVITY,
                "Checks whether NFC is enabled. With When changed the fiber pauses until NFC was switched on or off.",
                "Enables or disables NFC.",
                "Android doesn't let apps switch NFC. $NEEDS_SERVICE",
            ),
            SwitchInfo(
                SystemSwitch.POWER_SAVE, "battery.power_save_mode", BlockCategory.BATTERY_POWER,
                "Checks whether power save mode is enabled. With When changed the fiber pauses until power save " +
                    "mode was switched on or off. Android ends power save mode when a power source is connected.",
                "Enables or disables power save mode. It may not be possible to enable it while the device charges.",
                "Android doesn't let apps switch power save mode. $NEEDS_SERVICE",
            ),
        )
    }
}

/** "<Switch> enabled?": checks a system switch, optionally waiting for a change. */
class SwitchEnabledBlock(private val info: SwitchInfo, private val host: SwitchHost) : BlockDefinition {
    private val label = info.switch.label
    override val typeId = "${info.typePrefix}_enabled"
    override val displayName = "$label enabled?"
    override val description = info.checkDescription
    override val category = info.category
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = info.checkPermissions
    override val params = if (info.subscription) listOf(SUBSCRIPTION) else emptyList()

    override fun liveValues(block: Block): Flow<List<CurrentValue>> {
        val empty = listOf(CurrentValue(label, null))
        if (!host.available(info.switch)) return flowOf(empty)
        return flow {
            fun current() = runCatching { listOf(CurrentValue(label, if (host.isEnabled(info.switch)) "On" else "Off")) }
                .getOrDefault(empty)
            emit(current())
            host.changes(info.switch).collect { emit(current()) }
        }.catch { emit(empty) }
    }

    override suspend fun execute(ctx: BlockContext): Port {
        if (!host.available(info.switch)) return Port.NO
        val sub = if (info.subscription) ctx.subscriptionId() else null
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = host.isEnabled(info.switch, sub)
            ctx.waitFor { host.changes(info.switch).first { host.isEnabled(info.switch, sub) != initial } }
        }
        return if (host.isEnabled(info.switch, sub)) Port.YES else Port.NO
    }
}

/** "<Switch> set state": switches a system switch on or off. */
class SwitchSetStateBlock(private val info: SwitchInfo, private val control: SwitchControl) : BlockDefinition {
    private val label = info.switch.label
    override val typeId = "${info.typePrefix}_set_state"
    override val displayName = "$label set state"
    override val description = info.setDescription
    override val category = info.category
    override val kind = BlockKind.ACTION
    override val notice = info.setNotice
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOfNotNull(
        ParamSpec("enabled", label, ParamType.BOOLEAN, Value.of(info.setDefault),
            help = "Whether to enable (checked) or disable $label."),
        if (info.subscription) SUBSCRIPTION else null,
    )

    override fun summary(block: Block) = when (block.paramText("enabled")) {
        "true" -> "$label on"
        "false" -> "$label off"
        null -> if (info.setDefault) "$label on" else "$label off"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val enabled = ctx.param("enabled").let { if (it == Value.Null) info.setDefault else it.truthy }
        val sub = if (info.subscription) ctx.subscriptionId() else null
        ctx.waitFor { control.set(info.switch, enabled, sub) }
        return Port.OK
    }
}

/** Night mode enabled?: checks whether the user interface is in night (dark) mode. */
class NightModeEnabledBlock(private val host: SwitchHost) : BlockDefinition {
    override val typeId = "interface.night_mode_enabled"
    override val displayName = "Night mode enabled?"
    override val description = "Checks whether the user interface is in night mode. With When changed the fiber " +
        "pauses until the user interface entered or left night mode."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        fun current() = listOf(CurrentValue("Night mode", if (host.nightActive()) "On" else "Off"))
        emit(current())
        host.nightChanges().collect { emit(current()) }
    }.catch { emit(listOf(CurrentValue("Night mode", null))) }

    override suspend fun execute(ctx: BlockContext): Port {
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = host.nightActive()
            ctx.waitFor { host.nightChanges().first { host.nightActive() != initial } }
        }
        return if (host.nightActive()) Port.YES else Port.NO
    }
}

/** Night mode set state: sets the night user interface mode (off, on, auto). */
class NightModeSetStateBlock(private val control: SwitchControl) : BlockDefinition {
    override val typeId = "interface.night_mode_set_state"
    override val displayName = "Night mode set state"
    override val description = "Sets the night user interface mode: off, on or automatic."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = "Without the privileged service (Shizuku, Settings → Privileges) Android allows this only " +
        "in car or desk mode, and some manufacturers block it."
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("mode", "Night mode", ParamType.CHOICE, Value.Text(NightMode.AUTO.id),
            choices = NightMode.entries.map { Choice(it.id, it.label) },
            help = "Turn the night user interface mode off, on or automatic; default is Auto."),
    )

    override fun summary(block: Block) =
        "Night mode " + (NightMode.entries.firstOrNull { it.id == block.paramText("mode") } ?: NightMode.AUTO).label.lowercase()

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.param("mode").let { if (it == Value.Null) NightMode.AUTO.id else it.toText() }
        val mode = NightMode.entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.label.equals(id, ignoreCase = true) }
            ?: invalidArgument("Night mode", "unknown mode '$id'")
        ctx.waitFor { control.setNight(mode) }
        return Port.OK
    }
}
