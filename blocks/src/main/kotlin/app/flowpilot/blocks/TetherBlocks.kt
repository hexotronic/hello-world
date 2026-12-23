package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.LogLevel
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

// Connectivity 0.31.0: Wi-Fi network connect, hotspot, tethering and USB configuration (RESEARCH §39).

private val TETHER_WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the clients have changed.")
private val WHEN_CONNECTED = ProceedMode("when_connected", "When connected", "Pause until connected, or connecting failed.")
private const val TETHER_NOTICE = "Needs the privileged service and Android 11+. Not officially supported by " +
    "Android; may not work on all devices, or where the manufacturer or carrier disabled tethering."

private fun BlockContext.trimmed(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun tetherLive(net: NetHost, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> = flow {
    emit(read())
    net.tetherChanges().collect { emit(read()) }
}.catch { }

/** Fails with the privileged service's state unless it is ready. */
private fun requireReady(privileged: PrivilegedHost) {
    val state = privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
}

/** Base of the three tethering set state blocks: one switch, started or stopped through TetheringManager. */
abstract class TetherSetStateBlock(
    private val privileged: PrivilegedHost,
    private val type: Int,
    private val label: String,
) : BlockDefinition {
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val notice = TETHER_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("state", label, ParamType.BOOLEAN, Value.FALSE, help = "Turn on (checked) or off; default is off."),
    )

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "$label on"
        "false" -> "$label off"
        else -> displayName
    }

    /** True if the switch already has the wanted state, so nothing needs to be done. */
    protected open fun already(on: Boolean): Boolean = false

    override suspend fun execute(ctx: BlockContext): Port {
        val on = ctx.param("state").truthy
        if (already(on)) return Port.OK
        requireReady(privileged)
        ctx.waitFor { privileged.system(PrivilegedSysOp.TETHERING, type.toString(), if (on) 1 else 0) }
        return Port.OK
    }
}

/** Wi-Fi hotspot set state: turns the Wi-Fi hotspot on or off. */
class WifiHotspotSetStateBlock(private val net: NetHost, privileged: PrivilegedHost) :
    TetherSetStateBlock(privileged, TetherTypes.WIFI, "Wi-Fi hotspot") {
    override val typeId = "connectivity.wifi_hotspot_set_state"
    override val displayName = "Wi-Fi hotspot set state"
    override val description = "Turns the Wi-Fi hotspot on or off. The fiber proceeds once Android started or stopped " +
        "it. Some devices need Wi-Fi off before the hotspot can start."

    override fun already(on: Boolean) = net.hotspotEnabled() == on
}

/** USB tethering set state: turns USB tethering on or off. */
class UsbTetheringSetStateBlock(private val net: NetHost, privileged: PrivilegedHost) :
    TetherSetStateBlock(privileged, TetherTypes.USB, "USB tethering") {
    override val typeId = "connectivity.usb_tethering_set_state"
    override val displayName = "USB tethering set state"
    override val description = "Turns USB tethering on or off. A computer must be connected by USB to turn it on."

    override fun already(on: Boolean) = net.tetheredInterfaces()?.any(TetherInterfaces::isUsb) == on
}

/** Ethernet tethering set state: turns Ethernet tethering on or off. */
class EthernetTetheringSetStateBlock(privileged: PrivilegedHost) :
    TetherSetStateBlock(privileged, TetherTypes.ETHERNET, "Ethernet tethering") {
    override val typeId = "connectivity.ethernet_tethering_set_state"
    override val displayName = "Ethernet tethering set state"
    override val description = "Turns Ethernet tethering on or off; needs an Ethernet adapter (USB) on the device."
}

/** USB tethering enabled?: whether USB tethering is on. */
class UsbTetheringEnabledBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.usb_tethering_enabled"
    override val displayName = "USB tethering enabled?"
    override val description = "Checks whether USB tethering is on. Not officially supported by Android; may not work " +
        "on all devices."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION

    override fun liveValues(block: Block) = tetherLive(net) {
        listOf(CurrentValue("USB tethering", net.tetheredInterfaces()?.let { if (it.any(TetherInterfaces::isUsb)) "On" else "Off" }))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val interfaces = net.tetheredInterfaces() ?: throw BlockFailure("The tethering state is unknown on this device")
        return if (interfaces.any(TetherInterfaces::isUsb)) Port.YES else Port.NO
    }
}

/** Wi-Fi hotspot clients connected: count and MAC addresses of the hotspot's clients. */
class WifiHotspotClientsConnectedBlock(private val net: NetHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_hotspot_clients_connected"
    override val displayName = "Wi-Fi hotspot clients connected"
    override val description = "Gets the clients connected to the Wi-Fi hotspot. With When changed the fiber pauses until " +
        "they have changed (checked every 5 seconds). Clients are read from the neighbor table of the hotspot, so a " +
        "client that left may still count for a few minutes."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, TETHER_WHEN_CHANGED)
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = "Needs the privileged service. Not officially supported by Android; may not work on all devices."
    override val outputs = listOf(
        OutputSpec("count", "Client count", "Number of connected clients."),
        OutputSpec("macs", "Clients MAC addresses", "Array with the MAC address of each client."),
    )

    private suspend fun clients(): List<String> {
        val tethered = net.tetheredInterfaces() ?: throw BlockFailure("The tethering state is unknown on this device")
        val wifi = tethered.filterTo(HashSet(), TetherInterfaces::isWifi)
        if (wifi.isEmpty()) return emptyList()
        val result = privileged.exec(listOf("ip", "neigh", "show"))
        if (result.exitCode != 0) throw BlockFailure("Couldn't read the hotspot clients: ${result.error.ifBlank { result.output }.trim()}")
        return HotspotClients.parse(result.output, wifi)
    }

    override suspend fun execute(ctx: BlockContext): Port {
        requireReady(privileged)
        var current = ctx.waitFor { clients() }
        if (ctx.proceed == TETHER_WHEN_CHANGED.id) {
            val before = current.toSet()
            current = ctx.waitFor {
                var now = clients()
                while (now.toSet() == before) {
                    withTimeoutOrNull(POLL_MILLIS) { net.tetherChanges().first() }
                    now = clients()
                }
                now
            }
        }
        ctx.setOutput("count", Value.of(current.size))
        ctx.setOutput("macs", Value.Arr(current.mapTo(ArrayList()) { Value.of(it) }))
        return Port.OK
    }

    private companion object {
        const val POLL_MILLIS = 5_000L
    }
}

/** USB configuration set: sets how USB presents the device to a computer. */
class UsbConfigurationSetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "connectivity.usb_configuration_set"
    override val displayName = "USB configuration set"
    override val description = "Sets the USB configuration towards a connected computer, e.g. file transfer (MTP) or " +
        "photo transfer (PTP). Runs `svc usb setFunctions` through the privileged service."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val notice = "Needs the privileged service. Not officially supported by Android; may not work on all devices."
    override val params = listOf(
        ParamSpec("configuration", "Configuration", ParamType.CHOICE, Value.Text(UsbFunction.NONE.id),
            choices = UsbFunction.entries.map { Choice(it.id, it.label) }, help = "Configuration to set; default is No data transfer."),
    )

    override fun summary(block: Block) =
        block.paramText("configuration")?.let { id -> UsbFunction.entries.firstOrNull { it.id == id }?.let { "USB: ${it.label}" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.trimmed("configuration") ?: UsbFunction.NONE.id
        val function = UsbFunction.entries.firstOrNull { it.id == id } ?: invalidArgument("Configuration", "unknown '$id'")
        requireReady(privileged)
        val command = listOfNotNull("svc", "usb", "setFunctions", function.function)
        val result = ctx.waitFor { privileged.exec(command) }
        if (!SwitchCommands.accepted(result)) {
            throw BlockFailure("The device refused the USB configuration: ${result.error.ifBlank { result.output }.trim()}")
        }
        return Port.OK
    }
}

/** Wi-Fi network connect?: connects to a (saved or new) Wi-Fi network. */
class WifiNetworkConnectBlock(private val net: NetHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_network_connect"
    override val displayName = "Wi-Fi network connect?"
    override val description = "Connects to a Wi-Fi network. With When connected the fiber pauses until the connection " +
        "was established (at most 30 seconds). NO if the network couldn't be configured or connected. With neither name " +
        "nor address Wi-Fi is turned on and Android reconnects to the best saved network. Exclusive disables all other " +
        "saved networks."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CONNECTED)
    override val notice = "Android 10+ needs the privileged service. Not officially supported by Android; may " +
        "not work on all devices."
    override val params = listOf(
        ParamSpec("name", "Network name", ParamType.TEXT, help = "Name (SSID) of the network.", picker = ParamPicker.WIFI),
        ParamSpec("address", "Network address", ParamType.TEXT, help = "Address (BSSID) of the network."),
        ParamSpec("password", "Password", ParamType.TEXT,
            help = "Password (WPA/WPA2) used when adding the network; default is an open network."),
        ParamSpec("add", "Add network", ParamType.BOOLEAN, Value.FALSE, help = "Add the network if it isn't saved yet."),
        ParamSpec("exclusive", "Exclusive", ParamType.BOOLEAN, Value.FALSE,
            help = "Disable all other saved networks, forcing this one to be used."),
    )

    override fun summary(block: Block) = block.paramText("name")?.let { "Connect Wi-Fi $it?" } ?: displayName

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        emit(read())
        net.wifiChanges().collect { emit(read()) }
    }.catch { }

    private fun read() = listOf(CurrentValue("Connected to", net.wifiConnection()?.let { it.ssid ?: "(name hidden)" } ?: "not connected"))

    override suspend fun execute(ctx: BlockContext): Port {
        val request = WifiConnectRequest(
            ssid = ctx.trimmed("name"),
            bssid = ctx.trimmed("address"),
            password = ctx.text("password")?.ifEmpty { null },
            add = ctx.param("add").truthy,
            exclusive = ctx.param("exclusive").truthy,
        )
        val legacy = net.connectWifiLegacy(request)
        val started = if (legacy != null) {
            legacy
        } else {
            requireReady(privileged)
            try {
                ctx.waitFor { privileged.system(PrivilegedSysOp.WIFI_CONNECT, request.encode(), request.flags) }
                true
            } catch (e: BlockFailure) {
                ctx.log("Wi-Fi network connect: ${e.message}", LogLevel.WARNING)
                false
            }
        }
        if (!started) return Port.NO
        if (ctx.proceed != WHEN_CONNECTED.id) return Port.YES
        fun connected() = net.wifiConnection()?.let { c ->
            (request.ssid == null || c.ssid == null || c.ssid == request.ssid) &&
                (request.bssid == null || request.bssid.equals(c.bssid, ignoreCase = true))
        } == true
        val reached = ctx.waitFor {
            withTimeoutOrNull(CONNECT_MILLIS) {
                while (!connected()) {
                    withTimeoutOrNull(RECHECK_MILLIS) { net.wifiChanges().first() }
                }
                true
            } ?: false
        }
        return if (reached) Port.YES else Port.NO
    }

    private companion object {
        const val CONNECT_MILLIS = 30_000L
        const val RECHECK_MILLIS = 1_000L
    }
}

/** The Connectivity blocks of 0.31.0, for the registry. */
internal fun tetherBlocks(net: NetHost, privileged: PrivilegedHost): List<BlockDefinition> = listOf(
    EthernetTetheringSetStateBlock(privileged),
    UsbConfigurationSetBlock(privileged),
    UsbTetheringEnabledBlock(net),
    UsbTetheringSetStateBlock(net, privileged),
    WifiHotspotClientsConnectedBlock(net, privileged),
    WifiHotspotSetStateBlock(net, privileged),
    WifiNetworkConnectBlock(net, privileged),
)
