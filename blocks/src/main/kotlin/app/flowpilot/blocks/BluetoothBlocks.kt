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
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import java.util.UUID

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")

/** Shown by blocks that use calls Android reserves for system apps (Automate: yellow banner, video V6). */
private const val NOT_SUPPORTED =
    "This feature isn't officially supported by Android; it may not work on every device or Android version. " +
        "It is most reliable with the privileged service (Shizuku, Settings → Privileges)."

private val ADDRESS = ParamSpec("address", "Device address", ParamType.TEXT,
    help = "Hardware address of the device, like 00:11:22:AA:BB:CC.")

private fun nameParam(help: String) = ParamSpec("name", "Device name", ParamType.TEXT, help = help)

private val DEVICE_TYPE = ParamSpec("deviceType", "Device type", ParamType.CHOICE,
    choices = BtDeviceClass.CHOICES,
    help = "Kind of device; a main class (e.g. Audiovisual) includes all its sub classes. Default is any.")

private val PAIRED = ParamSpec("paired", "Paired devices", ParamType.BOOLEAN, Value.Null,
    help = "Checked: only paired devices. Unchecked: only unpaired devices. Indeterminate (default): both.")

private val PROFILE = ParamSpec("profile", "Device profile", ParamType.CHOICE, Value.Text(BtProfile.HEADSET.id),
    choices = BtProfile.entries.map { Choice(it.id, it.label) },
    help = "Bluetooth profile to use; default is Headset.")

/** Device of the address/name arguments, see [BtDevices.resolve]. */
private fun BlockContext.device(bt: BluetoothHost): BtDevice? = BtDevices.resolve(bt, text("address"), text("name"))

private fun BlockContext.profile(): BtProfile {
    val id = text("profile") ?: return BtProfile.HEADSET
    return BtProfile.entries.firstOrNull { it.id == id || it.code.toString() == id }
        ?: invalidArgument("Device profile", "unknown profile '$id'")
}

private fun BlockContext.deviceType(): BtDeviceClass.Type? {
    val value = param("deviceType")
    if (value == Value.Null) return null
    val id = value.toText()
    return BtDeviceClass.byId(id)
        ?: id.toDoubleOrNull()?.toInt()?.let { n -> BtDeviceClass.ALL.firstOrNull { it.value == n } }
        ?: invalidArgument("Device type", "unknown device type '$id'")
}

/** Tri-state Paired devices argument: true, false or null (both). */
private fun BlockContext.pairedFilter(): Boolean? = param("paired").let { if (it == Value.Null) null else it.truthy }

/** Fails as Automate does when Bluetooth is off (video V6: "IllegalStateException: Bluetooth disabled"). */
private fun BluetoothHost.requireEnabled() {
    if (!available()) throw BlockFailure("Bluetooth not available", "UnsupportedOperationException")
    if (!isEnabled()) throw BlockFailure("Bluetooth disabled", "IllegalStateException")
}

private fun deviceOutputs(ctx: BlockContext, device: BtDevice?) {
    ctx.setOutput("deviceAddress", Value.of(device?.address))
    ctx.setOutput("deviceName", Value.of(device?.name))
    ctx.setOutput("deviceType", device?.let { Value.of(it.deviceClass) } ?: Value.Null)
}

private fun deviceOutputSpecs(prefix: String) = listOf(
    OutputSpec("deviceAddress", "$prefix device address"),
    OutputSpec("deviceName", "$prefix device name"),
    OutputSpec("deviceType", "$prefix device type", "Device class number, e.g. 1048 (0x418) for headphones."),
)

/** "Pick device" of the block editor: fills Device address and Device name from the paired devices (video V6). */
private class PairedDevicePicker(private val bt: BluetoothHost) : ArgumentPicker {
    override val label = "Pick device"

    override fun options(): List<PickOption> {
        if (!bt.available()) throw BlockFailure("Bluetooth not available")
        val paired = bt.paired()
        if (paired.isEmpty()) throw BlockFailure("No paired Bluetooth devices")
        return paired.map { d ->
            PickOption(
                d.name ?: d.address,
                listOfNotNull(d.address, BtDeviceClass.ALL.lastOrNull { BtDeviceClass.matches(it, d.deviceClass) }?.label)
                    .joinToString(" · "),
                mapOf("address" to Value.Text(d.address), "name" to Value.of(d.name)),
            )
        }
    }
}

/** Live "Current values" of the Bluetooth state; unreadable (no privilege) shows as empty. */
private fun liveBluetooth(bt: BluetoothHost, empty: List<CurrentValue>, read: suspend () -> List<CurrentValue>): Flow<List<CurrentValue>> {
    if (!bt.available()) return flowOf(empty)
    return flow {
        suspend fun current() = runCatching { read() }.getOrDefault(empty)
        emit(current())
        merge(bt.enabledChanges(), bt.connectionEvents()).collect { emit(current()) }
    }.catch { emit(empty) }
}

/** Bluetooth enabled?: checks whether Bluetooth is on. */
class BluetoothEnabledBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.enabled"
    override val displayName = "Bluetooth enabled?"
    override val description = "Checks whether Bluetooth is enabled. With When changed the fiber pauses until " +
        "Bluetooth was switched on or off."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block): Flow<List<CurrentValue>> =
        liveBluetooth(bt, listOf(CurrentValue("Bluetooth", null))) {
            listOf(CurrentValue("Bluetooth", if (bt.isEnabled()) "On" else "Off"))
        }

    override suspend fun execute(ctx: BlockContext): Port {
        if (!bt.available()) return Port.NO
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = bt.isEnabled()
            ctx.waitFor { bt.enabledChanges().first { it != initial } }
        }
        return if (bt.isEnabled()) Port.YES else Port.NO
    }
}

/** Bluetooth set state: switches Bluetooth on or off. */
class BluetoothSetStateBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.set_state"
    override val displayName = "Bluetooth set state"
    override val description = "Enables or disables Bluetooth. Since Android 13 Android asks the user first; " +
        "switching off may not be possible there without privileged access."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("enabled", "Enabled", ParamType.BOOLEAN, Value.TRUE, help = "Switch Bluetooth on (checked) or off."),
    )

    override fun summary(block: Block) = when (block.paramText("enabled")) {
        "false" -> "Bluetooth off"
        null, "true" -> "Bluetooth on"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        if (!bt.available()) throw BlockFailure("Bluetooth not available", "UnsupportedOperationException")
        val enabled = ctx.param("enabled").let { it == Value.Null || it.truthy }
        if (bt.isEnabled() != enabled) ctx.waitFor { bt.setEnabled(enabled) }
        return Port.OK
    }
}

/** True if [device] fits the address, name, type and paired arguments (unset = any). */
internal fun btMatches(device: BtDevice, address: String?, name: String?, type: BtDeviceClass.Type?, paired: Boolean?): Boolean =
    (address.isNullOrBlank() || device.address.equals(address.trim(), ignoreCase = true)) &&
        (name.isNullOrEmpty() || device.name == name) &&
        BtDeviceClass.matches(type, device.deviceClass) &&
        (paired == null || device.paired == paired)

/** Bluetooth device connected?: checks whether a (certain) device is connected. */
class BluetoothDeviceConnectedBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_connected"
    override val displayName = "Bluetooth device connected?"
    override val description = "Checks whether a Bluetooth device is connected. With When changed the fiber pauses " +
        "until such a device connected or disconnected. Android has no direct way to ask, so the result may be unreliable."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(BluetoothPermissions.connect)
    override val params = listOf(
        ADDRESS.copy(help = "Hardware address of the device; default is any device."),
        nameParam("Name of the device; default is any device."),
        DEVICE_TYPE,
        PAIRED,
    )
    override val outputs = deviceOutputSpecs("Connected")
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block): String {
        val name = block.paramText("name") ?: block.paramText("address")
        val verb = if (block.proceed == WHEN_CHANGED.id) "When Bluetooth device connected" else "Bluetooth device connected?"
        return if (name != null) "$verb $name" else verb
    }

    override fun liveValues(block: Block): Flow<List<CurrentValue>> =
        liveBluetooth(bt, listOf(CurrentValue("Connected devices", null))) {
            val connected = if (bt.isEnabled()) bt.connected() else emptyList()
            listOf(CurrentValue("Connected devices", connected.joinToString(", ") { it.name ?: it.address }.ifEmpty { "None" }))
        }

    override suspend fun execute(ctx: BlockContext): Port {
        val address = ctx.text("address")
        val name = ctx.text("name")
        val type = ctx.deviceType()
        val paired = ctx.pairedFilter()
        if (!bt.available()) {
            deviceOutputs(ctx, null)
            return Port.NO
        }
        fun fits(d: BtDevice) = btMatches(d, address, name, type, paired)
        val now = if (bt.isEnabled()) bt.connected().firstOrNull(::fits) else null
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = now != null
            val event = ctx.waitFor {
                merge(
                    bt.connectionEvents(),
                    // Bluetooth off disconnects everything
                    flow { bt.enabledChanges().collect { on -> if (!on) emit(BtConnectionEvent(now, false)) } },
                ).first { e -> e.connected != initial && (e.device == null || fits(e.device)) }
            }
            deviceOutputs(ctx, event.device)
            return if (event.connected) Port.YES else Port.NO
        }
        deviceOutputs(ctx, now)
        return if (now != null) Port.YES else Port.NO
    }
}

/** Bluetooth device connect: connects a paired device (not officially supported). */
class BluetoothDeviceConnectBlock(private val bt: BluetoothHost) : BlockDefinition {
    private val whenConnected = ProceedMode("when_connected", "When connected", "Pause until the device is connected.")

    override val typeId = "bluetooth.device_connect"
    override val displayName = "Bluetooth device connect"
    override val description = "Connects a Bluetooth device for a profile. YES when Android accepted the request " +
        "(or the device is connected, with When connected), NO if the device is missing or connecting failed."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenConnected)
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(ADDRESS, nameParam("Name of the device; default is the first paired device."), PROFILE)
    override val notice = NOT_SUPPORTED
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block): String {
        val verb = if (block.proceed == whenConnected.id) "When Bluetooth connected" else "Bluetooth connect"
        return (block.paramText("name") ?: block.paramText("address"))?.let { "$verb $it" } ?: verb
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val profile = ctx.profile()
        bt.requireEnabled()
        val device = ctx.device(bt) ?: return Port.NO
        val wait = ctx.proceed == whenConnected.id
        val ok = ctx.waitFor { bt.connect(device, profile, wait) }
        return if (ok) Port.YES else Port.NO
    }
}

/** Bluetooth device disconnect: disconnects a device (not officially supported). */
class BluetoothDeviceDisconnectBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_disconnect"
    override val displayName = "Bluetooth device disconnect"
    override val description = "Disconnects a profile of a Bluetooth device."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(ADDRESS, nameParam("Name of the device; default is the first paired device."), PROFILE)
    override val notice = NOT_SUPPORTED
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block) = (block.paramText("name") ?: block.paramText("address"))
        ?.let { "Bluetooth disconnect $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val profile = ctx.profile()
        bt.requireEnabled()
        val device = ctx.device(bt) ?: throw BlockFailure("No such Bluetooth device", "IllegalArgumentException")
        if (!ctx.waitFor { bt.disconnect(device, profile) }) {
            throw BlockFailure("Android refused to disconnect ${device.name ?: device.address}", "UnsupportedOperationException")
        }
        return Port.OK
    }
}

/** Bluetooth device pair: pairs (bonds) with a device. */
class BluetoothDevicePairBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_pair"
    override val displayName = "Bluetooth device pair"
    override val description = "Pairs with a Bluetooth device; Android may ask the user to confirm. YES if the device " +
        "is paired, NO if it is missing or pairing failed or was cancelled."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val permissions = listOf(BluetoothPermissions.connect)
    override val params = listOf(ADDRESS, nameParam("Name of the device; only paired devices are found by name."))

    override fun summary(block: Block) = (block.paramText("name") ?: block.paramText("address"))
        ?.let { "Bluetooth pair $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        bt.requireEnabled()
        val device = ctx.device(bt) ?: return Port.NO
        if (device.paired) return Port.YES
        return if (ctx.waitFor { bt.pair(device) }) Port.YES else Port.NO
    }
}

/** Bluetooth device unpair: removes a pairing (not officially supported). */
class BluetoothDeviceUnpairBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_unpair"
    override val displayName = "Bluetooth device unpair"
    override val description = "Removes the pairing with a Bluetooth device. YES if the device is not (or no longer) " +
        "paired, NO if Android refused."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(ADDRESS, nameParam("Name of the device; default is the first paired device."))
    override val notice = NOT_SUPPORTED
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block) = (block.paramText("name") ?: block.paramText("address"))
        ?.let { "Bluetooth unpair $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        bt.requireEnabled()
        val device = ctx.device(bt)
        if (device == null || !device.paired) return Port.YES
        return if (ctx.waitFor { bt.unpair(device) }) Port.YES else Port.NO
    }
}

/** Bluetooth device pick?: lets the user choose a device. */
class BluetoothDevicePickBlock(ui: UiHosts, private val bt: BluetoothHost) : DialogBlock(ui) {
    override val typeId = "bluetooth.device_pick"
    override val displayName = "Bluetooth device pick?"
    override val description = "Lets the user choose a Bluetooth device. The fiber pauses until the user has chosen " +
        "one (YES), cancelled the dialog or the timeout expired (NO)."
    override val category = BlockCategory.CONNECTIVITY
    override val permissions = listOf(BluetoothPermissions.connect, BluetoothPermissions.scan)
    override val params = listOf(DEVICE_TYPE, PAIRED) + DIALOG_TAIL
    override val outputs = deviceOutputSpecs("Picked")

    override fun summary(block: Block) = "Pick Bluetooth device"

    override fun request(ctx: BlockContext): DialogRequest {
        val type = ctx.deviceType()
        val paired = ctx.pairedFilter()
        bt.requireEnabled()
        return DialogRequest.BluetoothPick("Choose Bluetooth device", type?.id, paired)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val values = (result as? DialogResult.Picked)?.values ?: return Port.NO
        val address = values.getOrNull(0) ?: return Port.NO
        ctx.setOutput("deviceAddress", Value.Text(address))
        ctx.setOutput("deviceName", Value.of(values.getOrNull(1)))
        ctx.setOutput("deviceType", values.getOrNull(2)?.toIntOrNull()?.let { Value.of(it) } ?: Value.Null)
        return Port.YES
    }
}

/** Bluetooth device scan: searches for nearby devices once. */
class BluetoothDeviceScanBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_scan"
    override val displayName = "Bluetooth device scan"
    override val description = "Searches for nearby Bluetooth devices and waits until the scan is done (about 12 s, " +
        "10 s for low energy). The outputs are arrays of equal length, sorted by signal strength, strongest first."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(BluetoothPermissions.scan, BluetoothPermissions.connect)
    override val params = listOf(
        ParamSpec("scanMode", "Scan mode", ParamType.CHOICE, Value.Text(BtScanMode.ACTIVE_DISCOVERY.id),
            choices = BtScanMode.entries.map { Choice(it.id, it.label) }, section = ParamSection.OPTIONS,
            help = "Discovery finds classic devices (and some LE ones); low energy finds LE devices with their " +
                "advertisements. Passive scans only listen to other apps' scans and use almost no power. Default is Active discovery."),
        DEVICE_TYPE,
        ParamSpec("filters", "Filters", ParamType.ANY,
            help = "Array of dictionaries; a device is found if it matches every key of one of them. Keys: address, " +
                "name, advertising {type}, eddystone {uid, url}, iBeacon {uuid, major, minor}, manufacturerSpecific " +
                "{companyId}, service, serviceData {uuid}, serviceSolicitation, uri. Default is no filter."),
        PAIRED,
        ParamSpec("connectableOnly", "Connectable only", ParamType.BOOLEAN, Value.FALSE,
            help = "Only devices that accept connections (low energy only)."),
    )
    override val outputs = listOf(
        OutputSpec("deviceAddresses", "Device addresses"),
        OutputSpec("deviceNames", "Device names", "Often null: many devices don't tell their name."),
        OutputSpec("deviceAdvertisements", "Device advertisements",
            "Dictionaries with eddystone, iBeacon, uri and txPower for low energy devices, else null."),
        OutputSpec("signalStrengths", "Signal strengths", "In dBm; -Infinity if unknown."),
    )

    override fun summary(block: Block) = block.paramText("scanMode")?.let { id ->
        BtScanMode.entries.firstOrNull { it.id == id }?.let { "Bluetooth scan (${it.label.lowercase()})" }
    } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val modeId = ctx.text("scanMode") ?: BtScanMode.ACTIVE_DISCOVERY.id
        val mode = BtScanMode.entries.firstOrNull { it.id == modeId } ?: invalidArgument("Scan mode", "unknown mode '$modeId'")
        val type = ctx.deviceType()
        val filters = BtScanFilter.parse(ctx.param("filters"))
        val paired = ctx.pairedFilter()
        val connectable = ctx.param("connectableOnly").truthy
        bt.requireEnabled()
        val found = ctx.waitFor { bt.scan(mode, filters, connectable) }
        val result = scanResult(found, type, filters, paired, connectable)
        ctx.setOutput("deviceAddresses", Value.Arr(result.mapTo(ArrayList()) { Value.Text(it.address) }))
        ctx.setOutput("deviceNames", Value.Arr(result.mapTo(ArrayList()) { Value.of(it.name) }))
        ctx.setOutput("deviceAdvertisements", Value.Arr(result.mapTo(ArrayList()) { advertisementOutput(it.advertisement) }))
        ctx.setOutput("signalStrengths", Value.Arr(result.mapTo(ArrayList()) { Value.of(it.rssi ?: Double.NEGATIVE_INFINITY) }))
        return Port.OK
    }

    companion object {
        /** Filters, de-duplicates (strongest wins) and sorts the devices of a scan. */
        internal fun scanResult(
            found: List<BtDevice>,
            type: BtDeviceClass.Type?,
            filters: List<BtScanFilter>,
            paired: Boolean?,
            connectableOnly: Boolean,
        ): List<BtDevice> = found
            .filter { d ->
                btMatches(d, null, null, type, paired) &&
                    (!connectableOnly || d.connectable) &&
                    (filters.isEmpty() || filters.any { it.matches(d) })
            }
            .groupBy { it.address.uppercase() }
            .map { (_, same) -> same.maxBy { it.rssi ?: Double.NEGATIVE_INFINITY }.let { best -> best.copy(name = best.name ?: same.firstNotNullOfOrNull { it.name }) } }
            .sortedByDescending { it.rssi ?: Double.NEGATIVE_INFINITY }

        /** The advertisement keys Automate documents; the filter lists stay internal. */
        internal fun advertisementOutput(ad: Map<String, Value>?): Value {
            if (ad == null) return Value.Null
            val out = LinkedHashMap<String, Value>()
            for (key in listOf("eddystone", "iBeacon", "uri", "txPower")) ad[key]?.let { out[key] = it }
            return Value.Dict(out)
        }
    }
}

/** Bluetooth GATT read: reads a characteristic value of a Bluetooth LE device. */
class BluetoothGattReadBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.gatt_read"
    override val displayName = "Bluetooth GATT read"
    override val description = "Reads a characteristic value of a Bluetooth low energy device, e.g. the battery level " +
        "(Battery service 0x180F, Battery level 0x2A19, uint8). With When changed the fiber pauses until the device " +
        "notifies a new value. NO if the device, service or characteristic wasn't found."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(BluetoothPermissions.connect)
    override val params = listOf(
        ADDRESS,
        nameParam("Name of the device; default is the first paired device."),
        ParamSpec("serviceUuid", "Service UUID", ParamType.TEXT,
            help = "UUID of the GATT service, or its short number (e.g. 0x180F) for standard services."),
        ParamSpec("serviceInstance", "Service instance ID", ParamType.NUMBER,
            help = "Instance of the service if the device has it more than once; default is the first."),
        ParamSpec("characteristicUuid", "Characteristic UUID", ParamType.TEXT,
            help = "UUID of the characteristic, or its short number (e.g. 0x2A19)."),
        ParamSpec("characteristicInstance", "Characteristic instance ID", ParamType.NUMBER,
            help = "Instance of the characteristic if the service has it more than once; default is the first."),
        ParamSpec("valueFormat", "Value format", ParamType.CHOICE,
            choices = GattFormat.entries.map { Choice(it.id, it.label) },
            help = "How to decode the value; default is the format the device describes, else hexadecimal bytes."),
        ParamSpec("valueOffset", "Value offset", ParamType.NUMBER, unit = "bits",
            help = "Position of the value in bits from the start; default is 0."),
    )
    override val outputs = listOf(OutputSpec("value", "Value"))
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block) = (block.paramText("name") ?: block.paramText("address"))
        ?.let { "GATT read $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val service = gattUuid(ctx.param("serviceUuid"), "Service UUID")
        val characteristic = gattUuid(ctx.param("characteristicUuid"), "Characteristic UUID")
        val target = GattTarget(
            service, ctx.number("serviceInstance", "Service instance ID")?.toInt(),
            characteristic, ctx.number("characteristicInstance", "Characteristic instance ID")?.toInt(),
        )
        val formatId = ctx.text("valueFormat")
        val format = formatId?.let { id -> GattFormat.entries.firstOrNull { it.id == id } ?: invalidArgument("Value format", "unknown format '$id'") }
        val offset = ctx.number("valueOffset", "Value offset")?.toInt() ?: 0
        if (offset < 0) invalidArgument("Value offset", "must not be negative")
        bt.requireEnabled()
        val device = ctx.device(bt) ?: return Port.NO
        val read = ctx.waitFor { bt.gattRead(device, target, notify = ctx.proceed == WHEN_CHANGED.id) } ?: return Port.NO
        ctx.setOutput("value", decode(read, format, offset))
        return Port.YES
    }

    companion object {
        /** Decodes with [format], else the presentation format the device sent, else as hex text. */
        internal fun decode(read: GattValue, format: GattFormat?, offset: Int): Value {
            if (format != null) return GattFormat.decode(read.bytes, format, offset)
            val described = read.formatCode?.let { GattFormat.byCode(it) } ?: return GattFormat.decode(read.bytes, GattFormat.BYTES, offset)
            return GattFormat.decode(read.bytes, described, offset, read.exponent)
        }

        private val SHORT = Regex("(?i)(0x)?[0-9a-f]{1,8}")

        /** A full UUID, or a 16/32-bit number on the Bluetooth base UUID. */
        internal fun gattUuid(value: Value, label: String): UUID {
            if (value == Value.Null) invalidArgument(label, "missing")
            if (value is Value.Num) return base(value.toNumber().toLong())
            val text = value.toText().trim()
            try {
                return UUID.fromString(text)
            } catch (_: IllegalArgumentException) {
                // not a full UUID: a short number below
            }
            if (SHORT.matches(text)) return base(text.removePrefix("0x").removePrefix("0X").toLong(16))
            invalidArgument(label, "'$text' is no UUID")
        }

        private fun base(short: Long): UUID = UUID((short and 0xFFFFFFFFL shl 32) or 0x1000L, -0x7fffff7fa064cb05L)
    }
}

/** Bluetooth tethering enabled?: checks whether the device shares its internet over Bluetooth. */
class BluetoothTetheringEnabledBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.tethering_enabled"
    override val displayName = "Bluetooth tethering enabled?"
    override val description = "Checks whether Bluetooth tethering is on. Waits while Bluetooth is off."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val permissions = listOf(BluetoothPermissions.connect)
    override val notice = NOT_SUPPORTED

    override suspend fun execute(ctx: BlockContext): Port {
        if (!bt.available()) return Port.NO
        if (!bt.isEnabled()) ctx.waitFor { bt.enabledChanges().first { it } }
        return if (ctx.waitFor { bt.tetheringOn() }) Port.YES else Port.NO
    }
}

/** Bluetooth tethering set state: switches Bluetooth tethering. */
class BluetoothTetheringSetStateBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.tethering_set_state"
    override val displayName = "Bluetooth tethering set state"
    override val description = "Enables or disables sharing the internet connection over Bluetooth. Fails with a " +
        "SecurityException on most devices, as Android reserves it for system apps."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("enabled", "Enabled", ParamType.BOOLEAN, Value.TRUE, help = "Switch tethering on (checked) or off."),
    )
    override val notice = NOT_SUPPORTED

    override fun summary(block: Block) = when (block.paramText("enabled")) {
        "false" -> "Bluetooth tethering off"
        null, "true" -> "Bluetooth tethering on"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val enabled = ctx.param("enabled").let { it == Value.Null || it.truthy }
        bt.requireEnabled()
        ctx.waitFor { bt.setTethering(enabled) }
        return Port.OK
    }
}

/** Bluetooth device active set: chooses the active device of a profile (not officially supported). */
class BluetoothDeviceActiveSetBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.device_active_set"
    override val displayName = "Bluetooth device active set"
    override val description = "Makes a connected Bluetooth device the active one of a profile, e.g. the one that " +
        "plays media audio. Leave address and name empty to clear the active device. Android 9+. " +
        "YES if Android accepted it, NO if not."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val permissions = listOf(BluetoothPermissions.connect, PrivilegedPermissions.privileged)
    override val params = listOf(
        ADDRESS.copy(help = "Hardware address of the device; leave empty with the name to clear the active device."),
        nameParam("Name of the device; leave empty with the address to clear the active device."),
        PROFILE.copy(default = Value.Text(BtProfile.A2DP.id), help = "Bluetooth profile; default is A2DP (media audio)."),
    )
    override val notice = NOT_SUPPORTED
    override val argumentPicker: ArgumentPicker = PairedDevicePicker(bt)

    override fun summary(block: Block) = (block.paramText("name") ?: block.paramText("address"))
        ?.let { "Bluetooth active $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val profile = ctx.text("profile")?.let { ctx.profile() } ?: BtProfile.A2DP
        bt.requireEnabled()
        val clear = ctx.text("address").isNullOrBlank() && ctx.text("name").isNullOrEmpty()
        val device = if (clear) null else ctx.device(bt) ?: return Port.NO
        return if (ctx.waitFor { bt.setActive(device, profile) }) Port.YES else Port.NO
    }
}

/** Bluetooth SCO set state: routes call audio (SCO) to the Bluetooth headset while the fiber runs. */
class BluetoothScoSetStateBlock(private val bt: BluetoothHost) : BlockDefinition {
    override val typeId = "bluetooth.sco_set_state"
    override val displayName = "Bluetooth SCO set state"
    override val description = "Starts or stops Bluetooth SCO audio, the phone call channel of a headset, e.g. to " +
        "record with its microphone. Waits until SCO is connected. SCO stays on only while the fiber runs."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(BluetoothPermissions.connect)
    override val params = listOf(
        ParamSpec("enabled", "Enabled", ParamType.BOOLEAN, Value.TRUE, help = "Start (checked) or stop SCO audio."),
        ParamSpec("keepEnabled", "Keep enabled", ParamType.BOOLEAN, Value.FALSE,
            help = "Start SCO again when it stopped, e.g. after a phone call."),
    )

    override fun summary(block: Block) = when (block.paramText("enabled")) {
        "false" -> "Bluetooth SCO off"
        null, "true" -> "Bluetooth SCO on"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val enabled = ctx.param("enabled").let { it == Value.Null || it.truthy }
        val keep = ctx.param("keepEnabled").truthy
        if (enabled) {
            bt.requireEnabled()
            ctx.waitFor { bt.startSco(keep) }
            ctx.onFiberStop(SCO_KEY) { bt.stopSco() }
        } else {
            bt.stopSco()
            ctx.removeOnFiberStop(SCO_KEY)
        }
        return Port.OK
    }

    private companion object {
        const val SCO_KEY = "bluetooth.sco"
    }
}
