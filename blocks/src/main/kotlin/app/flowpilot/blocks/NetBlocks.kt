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
import app.flowpilot.expression.toNumber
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")
private val WHEN_COMPLETE = ProceedMode("when_complete", "When complete", "Pause until a new scan has completed.")

private fun live(changes: Flow<Unit>, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> = flow {
    emit(read())
    changes.collect { emit(read()) }
}.catch { }

/** Waits with When changed until [key] differs from its current value. */
private suspend fun <T> BlockContext.awaitChange(changes: Flow<Unit>, key: () -> T) {
    if (proceed != WHEN_CHANGED.id) return
    val initial = key()
    waitFor { changes.first { key() != initial } }
}

private fun texts(values: List<String?>) = Value.Arr(values.mapTo(ArrayList()) { Value.of(it) })

private fun numbers(values: List<Number>) = Value.Arr(values.mapTo(ArrayList()) { Value.of(it.toDouble()) })

private fun BlockContext.textOrNull(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun stamp(now: Long) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now))

internal val SAVE_CHOICES = listOf(
    Choice("none", "Don't save"),
    Choice("variable", "Save to variable"),
    Choice("file", "Save to file"),
)

/** Files of a path argument: one path or an array of paths (null elements kept for interleaving). */
private fun BlockContext.files(storage: StorageHost, id: String, label: String): List<File?> {
    val paths = when (val v = param(id)) {
        Value.Null -> return emptyList()
        is Value.Arr -> v.items.map { if (it == Value.Null) null else it.toText() }
        else -> listOf(v.toText())
    }
    if (paths.all { it == null }) return paths.map { null }
    storage.checkAccess()
    return paths.map { p ->
        p?.let { storage.resolve(it) }?.also { if (!it.isFile) throw BlockFailure("Invalid argument $label: no such file ${it.path}", "FileNotFoundException") }
    }
}

private fun BlockContext.headers(id: String, label: String): Map<String, String> = when (val v = param(id)) {
    Value.Null -> emptyMap()
    is Value.Dict -> v.entries.mapValues { it.value.toText() }
    else -> invalidArgument(label, "must be a dictionary")
}

/** Where a received body goes: a path (file or directory) or the Download directory with [fallbackName]. */
internal fun receiveTarget(storage: StorageHost, path: String?, fallbackName: String): File {
    if (path == null) return File(File(storage.root, "Download"), fallbackName)
    val file = storage.resolve(path)
    return if (path.endsWith("/") || file.isDirectory) File(file, fallbackName) else file
}

private fun headersValue(headers: Map<String, String>) = Value.Dict(LinkedHashMap(headers.mapValues { Value.Text(it.value) }))

/** Data network default?: transports and capabilities of the default network. */
class DataNetworkDefaultBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.data_network_default"
    override val displayName = "Data network default?"
    override val description = "Checks the default data network: YES if it uses any of the network interfaces and has " +
        "all of the capabilities, otherwise NO (also without a network). With When changed the fiber pauses until " +
        "the default network gained or lost the capabilities, or changed to another network."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("interfaces", "Network interfaces", ParamType.CHOICES, choices = NetTransport.CHOICES,
            help = "Interfaces the default network should use; default is any."),
        ParamSpec("capabilities", "Network capabilities", ParamType.CHOICES, choices = NetCapability.CHOICES,
            help = "Capabilities the default network must all have; default is none."),
    )
    override val outputs = listOf(
        OutputSpec("addresses", "IP addresses", "Array of the IPv4 and IPv6 addresses of the device on the network, or null."),
        OutputSpec("interfaceName", "Interface name", "Name of the network interface, or null."),
        OutputSpec("downSpeed", "Download link speed", "Estimated first hop download bandwidth in bit/s, or null."),
        OutputSpec("upSpeed", "Upload link speed", "Estimated first hop upload bandwidth in bit/s, or null."),
    )

    override fun liveValues(block: Block) = live(net.networkChanges()) {
        val n = net.defaultNetwork()
        listOf(
            CurrentValue("Interfaces", n?.transports?.joinToString { it.label } ?: "no network"),
            CurrentValue("Capabilities", n?.capabilities?.joinToString { it.label }?.ifEmpty { "–" }),
            CurrentValue("Interface name", n?.interfaceName),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val interfaces = ctx.choiceIds("interfaces").map { id -> NetTransport.entries.firstOrNull { it.id == id } ?: invalidArgument("Network interfaces", "unknown '$id'") }
        val capabilities = ctx.choiceIds("capabilities").map { id -> NetCapability.entries.firstOrNull { it.id == id } ?: invalidArgument("Network capabilities", "unknown '$id'") }
        fun matches(n: DefaultNetwork?) = n != null && (interfaces.isEmpty() || n.transports.any { it in interfaces }) && n.capabilities.containsAll(capabilities)
        ctx.awaitChange(net.networkChanges()) { net.defaultNetwork().let { Triple(matches(it), it?.interfaceName, it?.transports) } }
        val n = net.defaultNetwork()
        ctx.setOutput("addresses", n?.let { texts(it.addresses) } ?: Value.Null)
        ctx.setOutput("interfaceName", Value.of(n?.interfaceName))
        ctx.setOutput("downSpeed", n?.downBps?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("upSpeed", n?.upBps?.let { Value.of(it) } ?: Value.Null)
        return if (matches(n)) Port.YES else Port.NO
    }
}

/** Mobile data network type?: the radio technology of the data connection. */
class MobileDataNetworkTypeBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.mobile_data_network_type"
    override val displayName = "Mobile data network type?"
    override val description = "Checks the network type of the mobile data connection: YES if it is one of the network " +
        "types; without network types the type is only assigned (YES). With When changed the fiber pauses until the " +
        "type has changed."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(
        ParamSpec("types", "Network types", ParamType.CHOICES, choices = MobileNetworkTypes.CHOICES, help = "Types considered YES."),
        ParamSpec("subscription", "Subscription id", ParamType.NUMBER, help = "Subscription (SIM) id; default is the default data SIM."),
    )
    override val outputs = listOf(OutputSpec("type", "Network type", "Network type number (Android's TelephonyManager.NETWORK_TYPE_*), e.g. 13 LTE, 20 NR."))

    override fun liveValues(block: Block) = live(net.mobileNetworkTypeChanges(null)) {
        listOf(CurrentValue("Network type", MobileNetworkTypes.byCode(net.mobileNetworkType(null))?.label))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val types = ctx.choiceIds("types").map { MobileNetworkTypes.byId(it) ?: invalidArgument("Network types", "unknown type '$it'") }
        val sub = ctx.number("subscription", "Subscription id")?.toInt()
        ctx.awaitChange(net.mobileNetworkTypeChanges(sub)) { net.mobileNetworkType(sub) }
        val type = net.mobileNetworkType(sub)
        ctx.setOutput("type", Value.of(type))
        return if (types.isEmpty() || types.any { it.code == type }) Port.YES else Port.NO
    }
}

/** Wi-Fi network connected?: whether Wi-Fi is connected (to a given network). */
class WifiNetworkConnectedBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_network_connected"
    override val displayName = "Wi-Fi network connected?"
    override val description = "Checks whether Wi-Fi is connected to a network; with Network name and/or address to " +
        "that network. With When changed the fiber pauses until a connection was established or disconnected. Network " +
        "security flags: 0x01 WPA, 0x02 WPA2/WPA3, 0x04 WEP."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(NetPermissions.location)
    override val params = listOf(
        ParamSpec("name", "Network name", ParamType.TEXT, help = "Name (SSID) of the network to check; default is any.", picker = ParamPicker.WIFI),
        ParamSpec("address", "Network address", ParamType.TEXT, help = "Address (BSSID) of the network to check; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("name", "Network name", "Name (SSID) of the connected network."),
        OutputSpec("address", "Network address", "Address (BSSID) of the connected network."),
        OutputSpec("linkSpeed", "Network link speed", "Maximum speed of the connection in bit/s."),
        OutputSpec("frequency", "Network frequency", "Frequency in Hz."),
        OutputSpec("security", "Network security", "Security flags of the network (Android 12+), or null."),
        OutputSpec("ip", "IP address", "IP address of the device on the network."),
    )
    override val notice = "Network names need the location privilege and the system location setting on."

    override fun summary(block: Block) = block.paramText("name")?.let { "Wi-Fi $it connected?" } ?: displayName

    override fun liveValues(block: Block) = live(net.wifiChanges()) {
        val c = net.wifiConnection()
        listOf(CurrentValue("Connected to", c?.let { it.ssid ?: "(name hidden)" } ?: "not connected"))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.textOrNull("name")
        val address = ctx.textOrNull("address")
        fun connected(c: WifiConnection?) = c != null && (name == null || name == c.ssid) &&
            (address == null || address.equals(c.bssid, ignoreCase = true))
        ctx.awaitChange(net.wifiChanges()) { connected(net.wifiConnection()) }
        val c = net.wifiConnection()
        ctx.setOutput("name", Value.of(c?.ssid))
        ctx.setOutput("address", Value.of(c?.bssid))
        ctx.setOutput("linkSpeed", c?.linkSpeedBps?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("frequency", c?.frequencyHz?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("security", c?.security?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("ip", Value.of(c?.ip))
        return if (connected(c)) Port.YES else Port.NO
    }
}

/** Wi-Fi signal strength?: the signal of the connected network in percent. */
class WifiSignalStrengthBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_signal_strength"
    override val displayName = "Wi-Fi signal strength?"
    override val description = "Checks the Wi-Fi signal strength in percent (0 % without connection). With minimum and " +
        "maximum it must be within the range, with one of them at least/at most; with neither it is only assigned " +
        "(YES). With When changed the fiber pauses until it entered or left the range (without a range: changed)."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("minimum", "Minimum signal strength", ParamType.NUMBER, help = "Minimum signal strength in percent.", unit = "%"),
        ParamSpec("maximum", "Maximum signal strength", ParamType.NUMBER, help = "Maximum signal strength in percent.", unit = "%"),
    )
    override val outputs = listOf(OutputSpec("level", "Current signal strength", "Signal strength in percent, 0 without Wi-Fi."))

    private fun level() = net.wifiConnection()?.rssi?.let { WifiSignal.percent(it) } ?: 0

    override fun liveValues(block: Block) = live(net.wifiChanges()) { listOf(CurrentValue("Signal strength", level().toString(), "%")) }

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("minimum", "Minimum signal strength")
        val max = ctx.number("maximum", "Maximum signal strength")
        if (min == null && max == null) ctx.awaitChange(net.wifiChanges()) { level() }
        else ctx.awaitChange(net.wifiChanges()) { BatteryRange.matches(level(), min, max) }
        val level = level()
        ctx.setOutput("level", Value.of(level))
        return if (BatteryRange.matches(level, min, max)) Port.YES else Port.NO
    }
}

/** Wi-Fi network scan: nearby access points. */
class WifiNetworkScanBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_network_scan"
    override val displayName = "Wi-Fi network scan"
    override val description = "Scans for nearby Wi-Fi networks. Immediately uses the last scan result, When complete " +
        "pauses until a new scan has completed. The arrays have equal length, strongest signal first; hidden networks " +
        "have a null name. Android allows only 4 scans per 2 minutes in the foreground (30 minutes in the background); " +
        "a refused scan waits for the next results. Network security flags: 0x01 WPA, 0x02 WPA2/WPA3, 0x04 WEP."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val permissions = listOf(NetPermissions.location)
    override val params = listOf(
        ParamSpec("security", "Security", ParamType.CHOICES, choices = WifiSecurity.CHOICES,
            help = "Only networks with one of these security types; default is all."),
        ParamSpec("passive", "Passive", ParamType.BOOLEAN, Value.FALSE,
            help = "Await results of scans by others without starting one; ignored with Immediately."),
    )
    override val outputs = listOf(
        OutputSpec("names", "Network names", "Array of network names (SSID)."),
        OutputSpec("addresses", "Network addresses", "Array of network addresses (BSSID)."),
        OutputSpec("security", "Network security", "Array of security flags."),
        OutputSpec("levels", "Signal strengths", "Array of signal strengths in dBm."),
    )
    override val notice = "Needs the location privilege and the system location setting on."

    /** How long When complete waits for results. */
    private val scanTimeoutMillis = 30_000L

    override suspend fun execute(ctx: BlockContext): Port {
        val security = ctx.choiceIds("security")
        if (ctx.proceed == WHEN_COMPLETE.id) {
            if (!ctx.param("passive").truthy && !net.startWifiScan()) {
                ctx.log("Wi-Fi scan refused (throttled or Wi-Fi off); waiting for the next results", LogLevel.WARNING)
            }
            val arrived = ctx.waitFor { withTimeoutOrNull(scanTimeoutMillis) { net.wifiScanUpdates().first() } }
            if (arrived == null) ctx.log("No new scan results within 30 s; using the last ones", LogLevel.WARNING)
        }
        val results = net.wifiScanResults().filter { WifiSecurity.matches(it.security, security) }.sortedByDescending { it.level }
        ctx.setOutput("names", texts(results.map { it.ssid }))
        ctx.setOutput("addresses", texts(results.map { it.bssid }))
        ctx.setOutput("security", numbers(results.map { it.security }))
        ctx.setOutput("levels", numbers(results.map { it.level }))
        return Port.OK
    }
}

/** Wi-Fi network pick?: the user picks a nearby network. */
class WifiNetworkPickBlock(ui: UiHosts, private val net: NetHost) : DialogBlock(ui) {
    override val typeId = "connectivity.wifi_network_pick"
    override val displayName = "Wi-Fi network pick?"
    override val description = "Lets the user choose a nearby Wi-Fi network from the last scan. The fiber pauses until " +
        "the user has chosen one (YES), cancelled the dialog or the timeout expired (NO)."
    override val category = BlockCategory.CONNECTIVITY
    override val permissions = listOf(NetPermissions.location)
    override val params = listOf(
        ParamSpec("security", "Security", ParamType.CHOICES, choices = WifiSecurity.CHOICES,
            help = "Only networks with one of these security types; default is all."),
    ) + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("name", "Network name", "Name (SSID) of the picked network."),
        OutputSpec("address", "Network address", "Address (BSSID) of the picked network."),
    )

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val security = ctx.choiceIds("security")
        net.startWifiScan()
        val items = net.wifiScanResults().filter { WifiSecurity.matches(it.security, security) }
            .sortedByDescending { it.level }
            .map { n ->
                ChoiceItem(Value.Text(n.bssid), n.ssid ?: "(hidden network)", "${n.bssid} · ${n.level} dBm" + if (n.security == 0) " · open" else "")
            }
        if (items.isEmpty()) throw BlockFailure("No Wi-Fi networks found; is location on?")
        return DialogRequest.Choice("Choose a Wi-Fi network", items, emptyList(), multiSelect = false, allowNone = false, sort = false)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val bssid = (result as? DialogResult.Chosen)?.keys?.firstOrNull()?.toText() ?: return Port.NO
        val network = net.wifiScanResults().firstOrNull { it.bssid == bssid }
        ctx.setOutput("name", Value.of(network?.ssid))
        ctx.setOutput("address", Value.Text(bssid))
        return Port.YES
    }
}

/** HTTP request: downloads (and uploads) content. */
class HttpRequestBlock(private val net: NetHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "connectivity.http_request"
    override val displayName = "HTTP request"
    override val description = "Performs an HTTP request. The fiber pauses until it has completed. Body and content path " +
        "may be arrays; their elements are interleaved, body first. A dictionary body is sent form-URL-encoded, or as " +
        "JSON if the content type says JSON. Save response decides where the response content goes; Save to file " +
        "accepts a file or a directory. Always check the status code (usually 200); use Failure catch for connection " +
        "problems. If an EACCES SocketException occurs, try disabling Data Saver."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("url", "Request URL", ParamType.TEXT, help = "URL of the content."),
        ParamSpec("method", "Request method", ParamType.CHOICE, choices = METHODS.map { Choice(it, it) },
            help = "Request method; default is GET, or POST with a body."),
        ParamSpec("contentType", "Request content type", ParamType.TEXT, help = "MIME type of the request content, e.g. application/json.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("body", "Request content body", ParamType.ANY, help = "Body: text, array or dictionary; default is none."),
        ParamSpec("bodyPath", "Request content path", ParamType.ANY, help = "File path, or array of paths, to upload; default is none.", picker = ParamPicker.FILE),
        ParamSpec("headers", "Request headers", ParamType.ANY, help = "Dictionary of additional request headers, e.g. {\"Authorization\": \"Bearer …\"}."),
        ParamSpec("timeout", "Timeout", ParamType.DURATION, Value.of(15), help = "Connect and read timeout, 0 for none; default 15 s."),
        ParamSpec("certificate", "Certificate", ParamType.BOOLEAN, Value.FALSE, help = "Trust insecure, self-signed certificates."),
        ParamSpec("redirect", "Redirect", ParamType.BOOLEAN, Value.FALSE, help = "Check to NOT follow redirects; default follows them."),
        ParamSpec("save", "Save response", ParamType.CHOICE, Value.Text("none"), choices = SAVE_CHOICES,
            help = "Where the response content goes; default is Don't save."),
        ParamSpec("path", "Response path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for Save to file; default is the Download directory."),
    )
    override val outputs = listOf(
        OutputSpec("status", "Response status code", "HTTP status code, e.g. 200."),
        OutputSpec("content", "Response content", "Response as text, or the path of the saved file."),
        OutputSpec("headers", "Response headers", "Dictionary of the response headers."),
    )
    override val notice = "Basic authorization accounts and client certificates aren't supported yet; add an " +
        "Authorization header instead."

    override fun summary(block: Block) = block.paramText("url")?.let { "${block.paramText("method") ?: "Request"} $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val url = ctx.textOrNull("url") ?: invalidArgument("Request URL", "is required")
        val body = ctx.param("body")
        val files = ctx.files(storage, "bodyPath", "Request content path")
        val contentType = HttpBodies.contentType(ctx.textOrNull("contentType"), body)
        val parts = HttpBodies.parts(body, files, contentType)
        val method = ctx.textOrNull("method")?.uppercase() ?: if (parts.isEmpty()) "GET" else "POST"
        if (method !in METHODS) invalidArgument("Request method", "unknown method '$method'")
        val timeout = ctx.number("timeout", "Timeout") ?: 15.0
        if (timeout < 0) invalidArgument("Timeout", "must not be negative")
        val save = ctx.textOrNull("save") ?: "none"
        if (SAVE_CHOICES.none { it.id == save }) invalidArgument("Save response", "unknown '$save'")
        val file = if (save == "file") {
            storage.checkAccess()
            val name = url.substringBefore('?').substringAfterLast('/').ifEmpty { "download_${stamp(ctx.currentTimeMillis())}" }
            receiveTarget(storage, ctx.textOrNull("path"), name)
        } else {
            null
        }
        val spec = HttpSpec(
            url = url,
            method = method,
            headers = ctx.headers("headers", "Request headers"),
            body = parts,
            contentType = if (parts.isEmpty()) null else contentType,
            timeoutMillis = (timeout * 1000).toInt(),
            trustAll = ctx.param("certificate").truthy,
            followRedirects = !ctx.param("redirect").truthy,
            save = save != "none",
            saveTo = file,
        )
        val result = ctx.waitFor { net.http(spec) }
        ctx.setOutput("status", Value.of(result.status))
        ctx.setOutput(
            "content",
            when {
                result.file != null -> Value.Text(result.file.path)
                result.body != null -> {
                    val type = result.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
                    Value.Text(String(result.body, HttpBodies.charset(type)))
                }
                else -> Value.Null
            },
        )
        ctx.setOutput("headers", headersValue(result.headers))
        return Port.OK
    }

    internal companion object {
        val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
    }
}

/** HTTP accept: waits for an incoming HTTP request. */
class HttpAcceptBlock(private val server: HttpServerHub, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "connectivity.http_accept"
    override val displayName = "HTTP accept"
    override val description = "Accepts an incoming HTTP request. The fiber pauses until a matching request has been " +
        "received. Within 5 seconds an HTTP response block of the same fiber must answer it, otherwise 500 is sent. " +
        "Requests nobody waits for get 404 (or 405 for another method); a few seconds after the last waiting block the " +
        "server stops. Request URI is a regular expression matching the whole request target, e.g. /search\\?(.*). " +
        "Only for simple message exchanges with a few clients."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("interface", "Network interface", ParamType.CHOICE, Value.Text("loopback"),
            choices = listOf(Choice("loopback", "Loopback (localhost)"), Choice("all", "All interfaces")),
            help = "Interfaces to listen on; default is Loopback, i.e. only this device."),
        ParamSpec("port", "Port", ParamType.NUMBER, Value.of(8080), help = "Port to listen on, 1024 to 65535; default 8080."),
        ParamSpec("uri", "Request URI", ParamType.TEXT, Value.Text("/"), help = "Regular expression matching the request URI; default is /."),
        ParamSpec("method", "Request method", ParamType.CHOICE, Value.Text("GET"), choices = HttpRequestBlock.METHODS.map { Choice(it, it) },
            help = "Request method; default is GET."),
        ParamSpec("contentType", "Request content type", ParamType.TEXT,
            help = "MIME type of requests to accept, e.g. application/json or text/*; default is any.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("save", "Save request", ParamType.CHOICE, Value.Text("none"), choices = SAVE_CHOICES,
            help = "Where the request content goes; default is Don't save."),
        ParamSpec("path", "Request content path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for Save to file; default is the Download directory."),
    )
    override val outputs = listOf(
        OutputSpec("uri", "Request URI", "Array of the whole request URI and the capture groups."),
        OutputSpec("headers", "Request headers", "Dictionary of the request headers."),
        OutputSpec("content", "Request content", "Request content as text, or the path of the saved file."),
    )
    override val notice = "Carriers usually block incoming connections over mobile data. HTTPS (Keychain alias) isn't supported yet."

    override fun summary(block: Block) = "Accept ${block.paramText("method") ?: "GET"} ${block.paramText("uri") ?: "/"}"

    override suspend fun execute(ctx: BlockContext): Port {
        val port = ctx.number("port", "Port")?.toInt() ?: 8080
        if (port !in 1024..65535) invalidArgument("Port", "must be 1024 to 65535")
        val uri = try {
            Regex(ctx.textOrNull("uri") ?: "/")
        } catch (e: java.util.regex.PatternSyntaxException) {
            invalidArgument("Request URI", e.description ?: "invalid regular expression")
        }
        val method = ctx.textOrNull("method")?.uppercase() ?: "GET"
        val save = ctx.textOrNull("save") ?: "none"
        if (SAVE_CHOICES.none { it.id == save }) invalidArgument("Save request", "unknown '$save'")
        if (save == "file") storage.checkAccess()
        val spec = HttpServerHub.AcceptSpec(port, ctx.textOrNull("interface") == "all", uri, method, ctx.textOrNull("contentType"))
        val request = ctx.waitFor { server.accept(ctx.fiberUri, spec) }
        ctx.setOutput("uri", texts(request.uri))
        ctx.setOutput("headers", headersValue(request.headers))
        val type = request.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
        ctx.setOutput(
            "content",
            when (save) {
                "variable" -> Value.Text(String(request.body, HttpBodies.charset(type)))
                "file" -> {
                    val file = receiveTarget(storage, ctx.textOrNull("path"), "request_${stamp(ctx.currentTimeMillis())}")
                    file.parentFile?.mkdirs()
                    file.writeBytes(request.body)
                    Value.Text(file.path)
                }
                else -> Value.Null
            },
        )
        return Port.OK
    }
}

/** HTTP response: answers the request accepted by HTTP accept. */
class HttpResponseBlock(private val server: HttpServerHub, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "connectivity.http_response"
    override val displayName = "HTTP response"
    override val description = "Sends the response to the request accepted by a preceding HTTP accept block of the same " +
        "fiber, within 5 seconds. The fiber pauses until the response has been sent. Body and content path may be " +
        "arrays; their elements are interleaved, body first."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("status", "Response status code", ParamType.NUMBER, Value.of(200), help = "Status code; default is 200 OK."),
        ParamSpec("contentType", "Response content type", ParamType.TEXT, help = "MIME type of the response content, e.g. text/html.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("body", "Response content body", ParamType.ANY, help = "Body: text, array or dictionary; default is none."),
        ParamSpec("bodyPath", "Response content path", ParamType.ANY, help = "File path, or array of paths, to send; default is none.", picker = ParamPicker.FILE),
        ParamSpec("headers", "Response headers", ParamType.ANY, help = "Dictionary of additional response headers."),
    )

    override fun summary(block: Block) = "Respond ${block.paramText("status") ?: "200"}"

    override suspend fun execute(ctx: BlockContext): Port {
        val status = ctx.number("status", "Response status code")?.toInt() ?: 200
        if (status !in 100..599) invalidArgument("Response status code", "must be 100 to 599")
        val body = ctx.param("body")
        val contentType = HttpBodies.contentType(ctx.textOrNull("contentType"), body)
        val parts = HttpBodies.parts(body, ctx.files(storage, "bodyPath", "Response content path"), contentType)
        val headers = ctx.headers("headers", "Response headers")
        ctx.waitFor { server.respond(ctx.fiberUri, status, headers, contentType, parts) }
        return Port.OK
    }
}

/** Ping?: whether a host answers ICMP echo requests. */
class PingBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.ping"
    override val displayName = "Ping?"
    override val description = "Checks whether a host is reachable. The fiber pauses until it answered (YES) or the " +
        "timeout expired (NO). If the device itself can't ping (no network, ping blocked), the block fails instead, as " +
        "that says nothing about the host; use Failure catch."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("host", "Host or IP address", ParamType.TEXT, help = "Host name or IP address to ping."),
        ParamSpec("protocol", "Protocol", ParamType.CHOICE, Value.Text("ipv4"),
            choices = listOf(Choice("ipv4", "IPv4"), Choice("ipv6", "IPv6")), help = "IP version; default is IPv4."),
        ParamSpec("hops", "Maximum hops", ParamType.NUMBER, help = "Maximum hops (TTL); default depends on the system."),
        ParamSpec("timeout", "Timeout", ParamType.DURATION, Value.of(3), help = "Time to wait for an answer; default 3 s."),
    )

    override fun summary(block: Block) = block.paramText("host")?.let { "Ping $it?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = ctx.textOrNull("host") ?: invalidArgument("Host or IP address", "is required")
        if (!Regex("[A-Za-z0-9.:%_-]+").matches(host)) invalidArgument("Host or IP address", "invalid host '$host'")
        val hops = ctx.number("hops", "Maximum hops")?.toInt()
        if (hops != null && hops !in 1..255) invalidArgument("Maximum hops", "must be 1 to 255")
        val timeout = ctx.number("timeout", "Timeout") ?: 3.0
        if (timeout <= 0) invalidArgument("Timeout", "must be greater than 0")
        val reached = ctx.waitFor { net.ping(host, ctx.textOrNull("protocol") == "ipv6", hops, timeout) }
        return if (reached) Port.YES else Port.NO
    }
}

/** Wake-on-LAN send: a magic packet to wake a computer. */
class WakeOnLanSendBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.wake_on_lan_send"
    override val displayName = "Wake-on-LAN send"
    override val description = "Sends a Wake-on-LAN packet (UDP) to wake a remote device. Usually works only within the " +
        "local network."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("mac", "MAC address", ParamType.TEXT, help = "MAC address of the device, 6 hexadecimal bytes separated by colons."),
        ParamSpec("secureOn", "SecureOn password", ParamType.TEXT,
            help = "SecureOn password as 6 hexadecimal bytes (like a MAC address), appended to the packet; default is none."),
        ParamSpec("host", "Host or IP address", ParamType.TEXT, help = "Host or IP address of the device; default is a broadcast."),
        ParamSpec("port", "Port", ParamType.NUMBER, Value.of(9), help = "Remote port; default is 9."),
    )

    override fun summary(block: Block) = block.paramText("mac")?.let { "Wake $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val mac = WakeOnLan.mac(ctx.textOrNull("mac") ?: invalidArgument("MAC address", "is required"))
        val secureOn = ctx.textOrNull("secureOn")?.let { WakeOnLan.mac(it, "SecureOn password") }
        val port = ctx.number("port", "Port")?.toInt() ?: 9
        if (port !in 1..65535) invalidArgument("Port", "must be 1 to 65535")
        net.sendUdp(ctx.textOrNull("host"), port, WakeOnLan.packet(mac, secureOn))
        return Port.OK
    }
}

/** Network service discover: DNS-SD services on the local network. */
class NetworkServiceDiscoverBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.network_service_discover"
    override val displayName = "Network service discover"
    override val description = "Discovers services on the local network with DNS-SD over multicast DNS. The fiber pauses " +
        "until the maximum results were found or the maximum duration expired. Service type is \"_<protocol>._<transport>\", " +
        "e.g. _ipp._tcp (printers), _http._tcp, _googlecast._tcp, _smb._tcp. The arrays have equal length, sorted by name."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("type", "Service type", ParamType.TEXT, help = "Type of services, e.g. _http._tcp."),
        ParamSpec("name", "Service name", ParamType.TEXT, help = "Name of services, may contain * and ?; default is any."),
        ParamSpec("maxResults", "Maximum results", ParamType.NUMBER, help = "Stop after this many results; default is no limit."),
        ParamSpec("duration", "Maximum duration", ParamType.DURATION, Value.of(3), help = "Maximum scan duration; default 3 s."),
    )
    override val outputs = listOf(
        OutputSpec("names", "Service names", "Array of service names."),
        OutputSpec("hosts", "Service hosts", "Array of IP addresses."),
        OutputSpec("ports", "Service ports", "Array of ports."),
        OutputSpec("attributes", "Service attributes", "Array of dictionaries with the TXT attributes."),
    )

    override fun summary(block: Block) = block.paramText("type")?.let { "Discover $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val raw = ctx.textOrNull("type") ?: invalidArgument("Service type", "is required")
        val type = raw.trimEnd('.').removeSuffix(".local")
        if (!Regex("_[A-Za-z0-9-]+\\._(tcp|udp)").matches(type)) invalidArgument("Service type", "must look like _http._tcp")
        val name = ctx.textOrNull("name")
        val max = ctx.number("maxResults", "Maximum results")?.toInt()
        if (max != null && max < 1) invalidArgument("Maximum results", "must be at least 1")
        val duration = ctx.number("duration", "Maximum duration") ?: 3.0
        if (duration <= 0) invalidArgument("Maximum duration", "must be greater than 0")
        val found = ctx.waitFor { net.discoverServices(type, if (name == null) max else null, (duration * 1000).toLong()) }
            .filter { name == null || globMatches(name, it.name) }
            .let { if (max != null) it.take(max) else it }
            .sortedBy { it.name.lowercase() }
        ctx.setOutput("names", texts(found.map { it.name }))
        ctx.setOutput("hosts", texts(found.map { it.host }))
        ctx.setOutput("ports", Value.Arr(found.mapTo(ArrayList()) { s -> s.port?.let { Value.of(it) } ?: Value.Null }))
        ctx.setOutput(
            "attributes",
            Value.Arr(found.mapTo(ArrayList()) { s -> Value.Dict(LinkedHashMap(s.attributes.mapValues { Value.of(it.value) })) }),
        )
        return Port.OK
    }
}

/** Network throughput?: bytes per second over all interfaces. */
class NetworkThroughputBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.network_throughput"
    override val displayName = "Network throughput?"
    override val description = "Checks the current network throughput of the device in bytes per second, measured over " +
        "one second. With minimum and maximum it must be within the range, with one of them at least/at most; with " +
        "neither it is only assigned (YES). With When changed the fiber pauses until it entered or left the range " +
        "(without a range: until it changed)."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("direction", "Data direction", ParamType.CHOICE, Value.Text("both"),
            choices = listOf(Choice("both", "Both"), Choice("upload", "Upload"), Choice("download", "Download")),
            help = "Direction of data; default is Both."),
        ParamSpec("minimum", "Minimum throughput", ParamType.NUMBER, help = "Minimum throughput in bytes per second.", unit = "B/s"),
        ParamSpec("maximum", "Maximum throughput", ParamType.NUMBER, help = "Maximum throughput in bytes per second.", unit = "B/s"),
    )
    override val outputs = listOf(OutputSpec("throughput", "Current throughput", "Throughput in bytes per second."))

    private suspend fun BlockContext.measure(direction: String): Long {
        val before = net.totalBytes()
        waitFor { delay(SAMPLE_MILLIS) }
        val after = net.totalBytes()
        val down = (after.received - before.received).coerceAtLeast(0)
        val up = (after.sent - before.sent).coerceAtLeast(0)
        return when (direction) {
            "upload" -> up
            "download" -> down
            else -> up + down
        } * 1000 / SAMPLE_MILLIS
    }

    private fun inRange(value: Long, min: Double?, max: Double?) = (min == null || value >= min) && (max == null || value <= max)

    override suspend fun execute(ctx: BlockContext): Port {
        val direction = ctx.textOrNull("direction") ?: "both"
        if (direction !in listOf("both", "upload", "download")) invalidArgument("Data direction", "unknown '$direction'")
        val min = ctx.number("minimum", "Minimum throughput")
        val max = ctx.number("maximum", "Maximum throughput")
        var value = ctx.measure(direction)
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = if (min == null && max == null) value else null
            val initialIn = inRange(value, min, max)
            while (true) {
                value = ctx.measure(direction)
                if (initial != null && value != initial) break
                if (initial == null && inRange(value, min, max) != initialIn) break
            }
        }
        ctx.setOutput("throughput", Value.of(value))
        return if (inRange(value, min, max)) Port.YES else Port.NO
    }

    private companion object {
        const val SAMPLE_MILLIS = 1_000L
    }
}

/** Data usage: bytes recorded by Android's data usage statistics. */
class DataUsageBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.data_usage"
    override val displayName = "Data usage"
    override val description = "Gets the data usage Android recorded (see the system Data usage settings) for a network " +
        "interface, optionally of one app and between two timestamps."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(AppPermissions.usage)
    override val params = listOf(
        ParamSpec("interface", "Network interface", ParamType.CHOICE, Value.Text(DataInterface.MOBILE.id), choices = DataInterface.CHOICES,
            help = "Network interface; default is Mobile."),
        ParamSpec("minTimestamp", "Minimum timestamp", ParamType.NUMBER, help = "Unix timestamp of the earliest usage; default is the first recorded."),
        ParamSpec("maxTimestamp", "Maximum timestamp", ParamType.NUMBER, help = "Unix timestamp of the latest usage; default is now."),
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package name of an app; default is all apps."),
    )
    override val outputs = listOf(
        OutputSpec("total", "Bytes transferred", "Sum of downloaded and uploaded bytes."),
        OutputSpec("downloaded", "Bytes downloaded", "Bytes downloaded."),
        OutputSpec("uploaded", "Bytes uploaded", "Bytes uploaded."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.textOrNull("interface")
        val iface = if (text == null) DataInterface.MOBILE else DataInterface.byId(text) ?: invalidArgument("Network interface", "unknown '$text'")
        val start = ctx.number("minTimestamp", "Minimum timestamp")?.let { (it * 1000).toLong() } ?: 0L
        val end = ctx.number("maxTimestamp", "Maximum timestamp")?.let { (it * 1000).toLong() } ?: net.nowMillis()
        if (end < start) invalidArgument("Maximum timestamp", "must not be before the minimum")
        val usage = ctx.waitFor { net.dataUsage(iface, start, end, ctx.textOrNull("package")) }
        ctx.setOutput("total", Value.of(usage.received + usage.sent))
        ctx.setOutput("downloaded", Value.of(usage.received))
        ctx.setOutput("uploaded", Value.of(usage.sent))
        return Port.OK
    }
}

/** Wi-Fi hotspot enabled?: whether the Wi-Fi hotspot is on. */
class WifiHotspotEnabledBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.wifi_hotspot_enabled"
    override val displayName = "Wi-Fi hotspot enabled?"
    override val description = "Checks whether the Wi-Fi hotspot is on. With When changed the fiber pauses until it has " +
        "been turned on or off. Not officially supported by Android; may not work on all devices."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)

    override fun liveValues(block: Block) = live(net.hotspotChanges()) {
        listOf(CurrentValue("Hotspot", net.hotspotEnabled()?.let { if (it) "On" else "Off" }))
    }

    private fun enabled() = net.hotspotEnabled() ?: throw BlockFailure("The hotspot state is unknown on this device")

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.awaitChange(net.hotspotChanges()) { enabled() }
        return if (enabled()) Port.YES else Port.NO
    }
}

/** USB device attached?: whether a matching USB device is attached (host mode). */
class UsbDeviceAttachedBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.usb_device_attached"
    override val displayName = "USB device attached?"
    override val description = "Checks whether a USB device is attached to this device (USB host/OTG). With When changed " +
        "the fiber pauses until a matching device was attached (YES) or detached (NO). Unset filters match any device."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("productId", "Device product id", ParamType.NUMBER, help = "Product id; default is any."),
        ParamSpec("productName", "Device product name", ParamType.TEXT, help = "Product name, may contain * and ?; default is any."),
        ParamSpec("vendorId", "Device vendor id", ParamType.NUMBER, help = "Vendor id; default is any."),
        ParamSpec("manufacturer", "Device manufacturer name", ParamType.TEXT, help = "Manufacturer name, may contain * and ?; default is any."),
        ParamSpec("type", "Device type", ParamType.NUMBER, help = "USB device class, e.g. 8 mass storage; default is any."),
        ParamSpec("subtype", "Device subtype", ParamType.NUMBER, help = "USB device subclass; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("productId", "Attached device product id", "Product id."),
        OutputSpec("productName", "Attached device product name", "Product name."),
        OutputSpec("vendorId", "Attached device vendor id", "Vendor id."),
        OutputSpec("manufacturer", "Attached device manufacturer name", "Manufacturer name."),
        OutputSpec("type", "Attached device type", "USB device class."),
        OutputSpec("subtype", "Attached device subtype", "USB device subclass."),
    )

    override fun liveValues(block: Block) = live(net.usbDeviceChanges()) {
        listOf(CurrentValue("Attached devices", net.usbDevices().joinToString { it.productName ?: it.name }.ifEmpty { "none" }))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val productId = ctx.number("productId", "Device product id")?.toInt()
        val productName = ctx.textOrNull("productName")
        val vendorId = ctx.number("vendorId", "Device vendor id")?.toInt()
        val manufacturer = ctx.textOrNull("manufacturer")
        val type = ctx.number("type", "Device type")?.toInt()
        val subtype = ctx.number("subtype", "Device subtype")?.toInt()
        fun matches(d: UsbDeviceInfo) = (productId == null || d.productId == productId) &&
            (productName == null || globMatches(productName, d.productName)) &&
            (vendorId == null || d.vendorId == vendorId) &&
            (manufacturer == null || globMatches(manufacturer, d.manufacturer)) &&
            (type == null || d.deviceClass == type) && (subtype == null || d.deviceSubclass == subtype)
        val initial = net.usbDevices().filter(::matches)
        if (ctx.proceed != WHEN_CHANGED.id) {
            assign(ctx, initial.firstOrNull())
            return if (initial.isEmpty()) Port.NO else Port.YES
        }
        val before = initial.mapTo(HashSet()) { it.name }
        val now = ctx.waitFor {
            net.usbDeviceChanges().first { net.usbDevices().filter(::matches).mapTo(HashSet()) { it.name } != before }
            net.usbDevices().filter(::matches)
        }
        now.firstOrNull { it.name !in before }?.let {
            assign(ctx, it)
            return Port.YES
        }
        val names = now.mapTo(HashSet()) { it.name }
        assign(ctx, initial.firstOrNull { it.name !in names })
        return Port.NO
    }

    private fun assign(ctx: BlockContext, d: UsbDeviceInfo?) {
        ctx.setOutput("productId", d?.let { Value.of(it.productId) } ?: Value.Null)
        ctx.setOutput("productName", Value.of(d?.productName))
        ctx.setOutput("vendorId", d?.let { Value.of(it.vendorId) } ?: Value.Null)
        ctx.setOutput("manufacturer", Value.of(d?.manufacturer))
        ctx.setOutput("type", d?.let { Value.of(it.deviceClass) } ?: Value.Null)
        ctx.setOutput("subtype", d?.let { Value.of(it.deviceSubclass) } ?: Value.Null)
    }
}

/** USB configured?: how USB is configured towards a computer (MTP, PTP …). */
class UsbConfiguredBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.usb_configured"
    override val displayName = "USB configured?"
    override val description = "Checks whether USB is configured (connected to a computer) and, with configurations, " +
        "configured with all of them. With When changed the fiber pauses until the configuration has changed. Not " +
        "officially supported by Android; may not work on all devices. Current configurations are bits: 1 ADB, 2 " +
        "accessory, 4 MTP, 8 MIDI, 16 PTP, 32 RNDIS, 64 audio source, 128 UVC, 1024 NCM."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("configurations", "Configurations", ParamType.CHOICES, choices = UsbFunctions.CHOICES,
            help = "Configurations to check for; default is any."),
    )
    override val outputs = listOf(OutputSpec("current", "Current configurations", "Current configurations (bitwise)."))

    override fun liveValues(block: Block) = live(net.usbStatusChanges()) {
        val s = net.usbStatus()
        listOf(
            CurrentValue("Configured", if (s.configured) "Yes" else "No"),
            CurrentValue("Functions", UsbFunctions.ALL.filter { s.functions and it.bit != 0L }.joinToString { it.label }.ifEmpty { "none" }),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val bits = UsbFunctions.bits(ctx.choiceIds("configurations"))
        ctx.awaitChange(net.usbStatusChanges()) { net.usbStatus().let { it.configured to it.functions } }
        val s = net.usbStatus()
        ctx.setOutput("current", Value.of(s.functions))
        return if (s.configured && s.functions and bits == bits) Port.YES else Port.NO
    }
}

/** Restrict background data enabled?: Data Saver. */
class RestrictBackgroundDataEnabledBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.restrict_background_data_enabled"
    override val displayName = "Restrict background data enabled?"
    override val description = "Checks whether restrict background data (Data Saver) is on."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.DECISION

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        emit(listOf(CurrentValue("Data Saver", if (net.dataSaver()) "On" else "Off")))
    }.catch { }

    override suspend fun execute(ctx: BlockContext) = if (net.dataSaver()) Port.YES else Port.NO
}

/** Restrict background data set state: Data Saver on or off through the privileged service. */
class RestrictBackgroundDataSetStateBlock(private val net: NetHost, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "connectivity.restrict_background_data_set_state"
    override val displayName = "Restrict background data set state"
    override val description = "Turns restrict background data (Data Saver) on or off. Not officially supported by " +
        "Android; may not work on all devices."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("state", "Restrict background data", ParamType.BOOLEAN, Value.FALSE, help = "Turn on (checked) or off; default is off."),
    )
    override val notice = "Needs the privileged service."

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Data Saver on"
        "false" -> "Data Saver off"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val on = ctx.param("state").truthy
        if (net.dataSaver() == on) return Port.OK
        val state = privileged.state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        val result = ctx.waitFor { privileged.exec(listOf("cmd", "netpolicy", "set", "restrict-background", on.toString())) }
        if (!SwitchCommands.accepted(result)) throw BlockFailure("The device refused to change Data Saver: ${result.error.ifBlank { result.output }.trim()}")
        val reached = ctx.waitFor {
            withTimeoutOrNull(SETTLE_MILLIS) {
                while (net.dataSaver() != on) delay(200)
                true
            } ?: false
        }
        if (!reached) throw BlockFailure("Data Saver wasn't switched ${if (on) "on" else "off"}")
        return Port.OK
    }

    private companion object {
        const val SETTLE_MILLIS = 3_000L
    }
}

/** Infrared transmit: sends an IR command. */
class InfraredTransmitBlock(private val net: NetHost) : BlockDefinition {
    override val typeId = "connectivity.infrared_transmit"
    override val displayName = "Infrared transmit"
    override val description = "Transmits an infrared command. The fiber pauses until it has been sent. The command " +
        "pattern is an array of microsecond durations alternating on and off: [on, off, on, …]; together at most " +
        "2 seconds (2 000 000 µs)."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("frequency", "Carrier frequency", ParamType.NUMBER, Value.of(38_000), help = "Carrier frequency in Hz; default 38 000.", unit = "Hz"),
        ParamSpec("pattern", "Command pattern", ParamType.ANY, help = "Array of microsecond durations [on, off, on, …]."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        if (!net.hasInfrared()) throw BlockFailure("This device has no infrared transmitter")
        val frequency = ctx.number("frequency", "Carrier frequency")?.toInt() ?: 38_000
        if (frequency <= 0) invalidArgument("Carrier frequency", "must be greater than 0")
        val items = (ctx.param("pattern") as? Value.Arr)?.items ?: invalidArgument("Command pattern", "must be an array")
        if (items.isEmpty()) invalidArgument("Command pattern", "must not be empty")
        val pattern = items.map {
            val n = it.toNumber()
            if (n.isNaN() || n <= 0) invalidArgument("Command pattern", "durations must be greater than 0")
            n.toInt()
        }
        if (pattern.sumOf { it.toLong() } > MAX_TOTAL_MICROS) invalidArgument("Command pattern", "longer than 2 seconds")
        ctx.waitFor { net.transmitInfrared(frequency, pattern.toIntArray()) }
        return Port.OK
    }

    private companion object {
        const val MAX_TOTAL_MICROS = 2_000_000L
    }
}
