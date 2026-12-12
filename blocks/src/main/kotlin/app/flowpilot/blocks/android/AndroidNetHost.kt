package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.ByteCounts
import app.flowpilot.blocks.DataInterface
import app.flowpilot.blocks.DefaultNetwork
import app.flowpilot.blocks.HttpResult
import app.flowpilot.blocks.HttpSpec
import app.flowpilot.blocks.JvmHttp
import app.flowpilot.blocks.NetCapability
import app.flowpilot.blocks.NetHost
import app.flowpilot.blocks.NetTransport
import app.flowpilot.blocks.NsdService
import app.flowpilot.blocks.PhonePermissions
import app.flowpilot.blocks.UsbDeviceInfo
import app.flowpilot.blocks.UsbFunctions
import app.flowpilot.blocks.UsbStatus
import app.flowpilot.blocks.WifiConnectRequest
import app.flowpilot.blocks.WifiConnection
import app.flowpilot.blocks.WifiNetwork
import app.flowpilot.blocks.WifiSecurity
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.ceil

/**
 * Network state through ConnectivityManager, WifiManager, TelephonyManager, UsbManager,
 * NetworkStatsManager, NsdManager and ConsumerIrManager (RESEARCH §27). Ping runs the
 * system's ping program; HTTP uses [JvmHttp].
 */
@SuppressLint("MissingPermission") // permission-guarded calls check the privilege or catch SecurityException
class AndroidNetHost(context: Context) : NetHost {
    private val context = context.applicationContext
    private val connectivity: ConnectivityManager = this.context.getSystemService(ConnectivityManager::class.java)
    private val wifi: WifiManager? get() = context.getSystemService(WifiManager::class.java)
    private val telephony: TelephonyManager? get() = context.getSystemService(TelephonyManager::class.java)
    private val usb: UsbManager? get() = context.getSystemService(UsbManager::class.java)
    private val infrared: ConsumerIrManager? get() = context.getSystemService(ConsumerIrManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    // ---- default network ----

    override fun defaultNetwork(): DefaultNetwork? {
        val network = connectivity.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(network) ?: return null
        val link = connectivity.getLinkProperties(network)
        return DefaultNetwork(
            transports = NetTransport.entries.filterTo(LinkedHashSet()) { caps.hasTransport(it.code) },
            capabilities = NetCapability.entries.filterTo(LinkedHashSet()) { caps.hasCapability(it.code) },
            addresses = link?.linkAddresses.orEmpty().mapNotNull { it.address?.hostAddress },
            interfaceName = link?.interfaceName,
            downBps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 }?.let { it * 1000L },
            upBps = caps.linkUpstreamBandwidthKbps.takeIf { it > 0 }?.let { it * 1000L },
        )
    }

    override fun networkChanges(): Flow<Unit> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }

            override fun onLost(network: Network) {
                trySend(Unit)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(Unit)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trySend(Unit)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback, main)
        awaitClose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }

    // ---- mobile network type ----

    private fun telephonyFor(subscriptionId: Int?): TelephonyManager {
        val base = telephony ?: throw BlockFailure("Telephony not available on this device", "UnsupportedOperationException")
        return if (subscriptionId != null) base.createForSubscriptionId(subscriptionId) else base
    }

    override fun mobileNetworkType(subscriptionId: Int?): Int {
        context.requirePermission(PhonePermissions.READ_PHONE_STATE, "read phone status and identity")
        return try {
            telephonyFor(subscriptionId).dataNetworkType
        } catch (e: SecurityException) {
            throw BlockFailure("Missing privilege \"read phone status and identity\"", "SecurityException", e)
        }
    }

    override fun mobileNetworkTypeChanges(subscriptionId: Int?): Flow<Unit> = callbackFlow {
        val manager = telephonyFor(subscriptionId)
        // the network type changes together with the data connection; the default network covers handovers
        val network = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(Unit)
            }
        }
        connectivity.registerDefaultNetworkCallback(network, main)
        val unregister: () -> Unit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.DataConnectionStateListener {
                override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                    trySend(Unit)
                }
            }
            try {
                manager.registerTelephonyCallback(ContextCompat.getMainExecutor(context), callback)
                ({ manager.unregisterTelephonyCallback(callback) })
            } catch (_: SecurityException) {
                ({})
            }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                    trySend(Unit)
                }
            }
            main.post {
                @Suppress("DEPRECATION")
                runCatching { manager.listen(listener, PhoneStateListener.LISTEN_DATA_CONNECTION_STATE) }
            }
            ({
                @Suppress("DEPRECATION")
                runCatching { manager.listen(listener, PhoneStateListener.LISTEN_NONE) }
            })
        }
        awaitClose {
            unregister()
            runCatching { connectivity.unregisterNetworkCallback(network) }
        }
    }

    // ---- Wi-Fi ----

    @Suppress("DEPRECATION") // allNetworks: the only way to find a Wi-Fi network that isn't the default
    private fun wifiNetwork(): Network? = connectivity.allNetworks.firstOrNull { n ->
        connectivity.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    @Suppress("DEPRECATION") // connectionInfo: NetworkCapabilities.transportInfo only carries it for callbacks
    override fun wifiConnection(): WifiConnection? {
        val network = wifiNetwork() ?: return null
        val info: WifiInfo? = wifi?.connectionInfo
        val ssid = info?.ssid?.takeUnless { it == WifiManager.UNKNOWN_SSID || it.isBlank() }?.removeSurrounding("\"")
        val bssid = info?.bssid?.takeUnless { it == REDACTED_BSSID }
        val link = connectivity.getLinkProperties(network)
        val ip = link?.linkAddresses.orEmpty().map { it.address }.let { addresses ->
            (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress
        }
        return WifiConnection(
            ssid = ssid,
            bssid = bssid,
            linkSpeedBps = info?.linkSpeed?.takeIf { it > 0 }?.let { it * 1_000_000L },
            frequencyHz = info?.frequency?.takeIf { it > 0 }?.let { it * 1_000_000L },
            security = security(info, bssid),
            ip = ip,
            rssi = info?.rssi?.takeIf { it > INVALID_RSSI },
        )
    }

    private fun security(info: WifiInfo?, bssid: String?): Int? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info != null) {
            when (info.currentSecurityType) {
                WifiInfo.SECURITY_TYPE_OPEN, WifiInfo.SECURITY_TYPE_OWE -> return 0
                WifiInfo.SECURITY_TYPE_WEP -> return WifiSecurity.WEP
                WifiInfo.SECURITY_TYPE_UNKNOWN -> Unit
                else -> return WifiSecurity.WPA2
            }
        }
        // before Android 12: the flags of the matching scan result
        if (bssid == null) return null
        return runCatching { wifiScanResults().firstOrNull { it.bssid.equals(bssid, ignoreCase = true) }?.security }.getOrNull()
    }

    override fun wifiChanges(): Flow<Unit> = broadcasts(
        WifiManager.NETWORK_STATE_CHANGED_ACTION,
        WifiManager.RSSI_CHANGED_ACTION,
        WifiManager.WIFI_STATE_CHANGED_ACTION,
    )

    @Suppress("DEPRECATION") // SSID field: wifiSsid is API 33
    override fun wifiScanResults(): List<WifiNetwork> {
        val manager = wifi ?: throw BlockFailure("Wi-Fi not available on this device", "UnsupportedOperationException")
        val results = try {
            manager.scanResults.orEmpty()
        } catch (e: SecurityException) {
            throw BlockFailure("Missing privilege \"precise location\"", "SecurityException", e)
        }
        return results.map { r ->
            WifiNetwork(
                ssid = r.SSID?.takeIf { it.isNotEmpty() },
                bssid = r.BSSID.orEmpty(),
                security = WifiSecurity.fromCapabilities(r.capabilities.orEmpty()),
                level = r.level,
            )
        }
    }

    @Suppress("DEPRECATION") // startScan: still works, throttled to 4 scans in 2 minutes per app
    override fun startWifiScan(): Boolean = try {
        wifi?.startScan() == true
    } catch (_: SecurityException) {
        false
    }

    override fun wifiScanUpdates(): Flow<Unit> = broadcasts(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)

    // ---- hotspot ----

    override fun hotspotEnabled(): Boolean? {
        val manager = wifi ?: return null
        // hidden WifiManager.isWifiApEnabled(); fall back to the sticky broadcast's state
        val reflected = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                HiddenApiBypass.invoke(WifiManager::class.java, manager, "isWifiApEnabled") as? Boolean
            } else {
                WifiManager::class.java.getMethod("isWifiApEnabled").invoke(manager) as? Boolean
            }
        } catch (_: Throwable) {
            null
        }
        if (reflected != null) return reflected
        val sticky = try {
            ContextCompat.registerReceiver(context, null, IntentFilter(WIFI_AP_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        } catch (_: Exception) {
            null
        } ?: return null
        return when (sticky.getIntExtra(EXTRA_WIFI_AP_STATE, -1)) {
            WIFI_AP_STATE_ENABLED -> true
            -1 -> null
            else -> false
        }
    }

    override fun hotspotChanges(): Flow<Unit> = broadcasts(WIFI_AP_STATE_CHANGED)

    // ---- tethering ----

    override fun tetheredInterfaces(): List<String>? {
        // sticky TetheringManager.ACTION_TETHER_STATE_CHANGED with EXTRA_ACTIVE_TETHER ⚠
        val sticky = try {
            ContextCompat.registerReceiver(context, null, IntentFilter(TETHER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        } catch (_: Exception) {
            null
        } ?: return null
        return sticky.getStringArrayListExtra(EXTRA_ACTIVE_TETHER)?.toList()
    }

    override fun tetherChanges(): Flow<Unit> = broadcasts(TETHER_STATE_CHANGED)

    @Suppress("DEPRECATION")
    override fun connectWifiLegacy(request: WifiConnectRequest): Boolean? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return null
        val manager = wifi ?: return false
        if (!manager.isWifiEnabled) manager.isWifiEnabled = true
        if (request.ssid == null && request.bssid == null) return manager.reconnect()
        val saved = try {
            manager.configuredNetworks.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }
        val match = saved.firstOrNull { config ->
            (request.ssid == null || WifiConnectRequest.unquote(config.SSID) == request.ssid) &&
                (request.bssid == null || config.BSSID == null || config.BSSID.equals(request.bssid, ignoreCase = true))
        }
        val id = if (match != null && request.password == null) {
            match.networkId
        } else {
            if (match == null && !request.add && request.password == null) return false
            val ssid = request.ssid ?: return false
            val config = android.net.wifi.WifiConfiguration().apply {
                SSID = "\"$ssid\""
                request.bssid?.let { BSSID = it }
                if (request.password != null) {
                    preSharedKey = "\"${request.password}\""
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.WPA_PSK)
                } else {
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
                }
            }
            manager.addNetwork(config).takeIf { it >= 0 } ?: return false
        }
        val enabled = manager.enableNetwork(id, request.exclusive)
        return enabled && manager.reconnect()
    }

    // ---- USB ----

    override fun usbDevices(): List<UsbDeviceInfo> = usb?.deviceList.orEmpty().values.map { d ->
        UsbDeviceInfo(
            productId = d.productId,
            productName = runCatching { d.productName }.getOrNull(),
            vendorId = d.vendorId,
            manufacturer = runCatching { d.manufacturerName }.getOrNull(),
            deviceClass = d.deviceClass,
            deviceSubclass = d.deviceSubclass,
            name = d.deviceName,
        )
    }

    override fun usbDeviceChanges(): Flow<Unit> =
        broadcasts(UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED)

    override fun usbStatus(): UsbStatus {
        val sticky = try {
            ContextCompat.registerReceiver(context, null, IntentFilter(USB_STATE), ContextCompat.RECEIVER_EXPORTED)
        } catch (_: Exception) {
            null
        } ?: return UsbStatus(connected = false, configured = false, functions = 0L)
        // the broadcast carries every enabled function as a boolean extra named like the function
        val functions = UsbFunctions.ALL.filter { sticky.getBooleanExtra(it.id, false) }.fold(0L) { acc, f -> acc or f.bit }
        return UsbStatus(
            connected = sticky.getBooleanExtra("connected", false),
            configured = sticky.getBooleanExtra("configured", false),
            functions = functions,
        )
    }

    override fun usbStatusChanges(): Flow<Unit> = broadcasts(USB_STATE)

    // ---- data ----

    override fun dataSaver(): Boolean =
        connectivity.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED

    override fun totalBytes(): ByteCounts {
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            throw BlockFailure("This device doesn't report network traffic", "UnsupportedOperationException")
        }
        return ByteCounts(rx, tx)
    }

    override suspend fun dataUsage(iface: DataInterface, startMillis: Long, endMillis: Long, packageName: String?): ByteCounts =
        withContext(Dispatchers.IO) {
            val stats = context.getSystemService(NetworkStatsManager::class.java)
                ?: throw BlockFailure("Data usage not available on this device", "UnsupportedOperationException")
            try {
                if (packageName == null) {
                    // null subscriber: all subscriptions (Android 10+ hides the subscriber id from apps)
                    val bucket = stats.querySummaryForDevice(iface.code, null, startMillis, endMillis)
                    ByteCounts(bucket.rxBytes, bucket.txBytes)
                } else {
                    val uid = try {
                        context.packageManager.getApplicationInfo(packageName, 0).uid
                    } catch (e: PackageManager.NameNotFoundException) {
                        throw BlockFailure("App not installed: $packageName", "NameNotFoundException", e)
                    }
                    var rx = 0L
                    var tx = 0L
                    stats.queryDetailsForUid(iface.code, null, startMillis, endMillis, uid).use { buckets ->
                        val bucket = NetworkStats.Bucket()
                        while (buckets.hasNextBucket()) {
                            buckets.getNextBucket(bucket)
                            rx += bucket.rxBytes
                            tx += bucket.txBytes
                        }
                    }
                    ByteCounts(rx, tx)
                }
            } catch (e: SecurityException) {
                throw BlockFailure("Missing privilege \"usage access\"", "SecurityException", e)
            }
        }

    // ---- service discovery ----

    override suspend fun discoverServices(type: String, maxResults: Int?, maxMillis: Long): List<NsdService> {
        val nsd = context.getSystemService(NsdManager::class.java)
            ?: throw BlockFailure("Network service discovery not available", "UnsupportedOperationException")
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                found.trySend(serviceInfo)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                found.close(BlockFailure("Service discovery failed (error $errorCode)"))
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        val results = ArrayList<NsdService>()
        val seen = HashSet<String>()
        try {
            withTimeoutOrNull(maxMillis) {
                for (info in found) {
                    if (!seen.add(info.serviceName)) continue
                    // one resolve at a time: older Android versions refuse parallel ones
                    results += withTimeoutOrNull(RESOLVE_MILLIS) { resolve(nsd, info) }
                        ?: NsdService(info.serviceName, null, null, emptyMap())
                    if (maxResults != null && results.size >= maxResults) break
                }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return results
    }

    @Suppress("DEPRECATION") // resolveService / host: the replacements are API 34
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdService? = suspendCancellableCoroutine { cont ->
        nsd.resolveService(
            info,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val service = NsdService(
                        name = serviceInfo.serviceName,
                        host = serviceInfo.host?.hostAddress,
                        port = serviceInfo.port.takeIf { it > 0 },
                        attributes = serviceInfo.attributes.orEmpty().mapValues { (_, v) -> v?.toString(Charsets.UTF_8) },
                    )
                    if (cont.isActive) cont.resume(service)
                }
            },
        )
    }

    // ---- ping, UDP ----

    override suspend fun ping(host: String, ipv6: Boolean, maxHops: Int?, timeoutSeconds: Double): Boolean {
        val target = host.trim()
        if (target.isEmpty() || target.startsWith("-") || target.any { it.isWhitespace() }) {
            throw BlockFailure("Invalid argument Host: '$host'")
        }
        val program = if (ipv6 && java.io.File("/system/bin/ping6").exists()) "/system/bin/ping6" else "/system/bin/ping"
        val command = buildList {
            add(program)
            if (ipv6 && program.endsWith("/ping")) add("-6")
            addAll(listOf("-c", "1", "-W", ceil(timeoutSeconds).toInt().coerceAtLeast(1).toString()))
            if (maxHops != null) addAll(listOf("-t", maxHops.toString()))
            add(target)
        }
        return withContext(Dispatchers.IO) {
            val process = try {
                ProcessBuilder(command).redirectErrorStream(true).start()
            } catch (e: java.io.IOException) {
                throw BlockFailure("This device can't ping: ${e.message}", "IOException", e)
            }
            try {
                val deadline = (timeoutSeconds * 1000).toLong() + PING_GRACE_MILLIS
                val exited = runInterruptible { process.waitFor(deadline, TimeUnit.MILLISECONDS) }
                if (!exited) return@withContext false
                val output = process.inputStream.bufferedReader().readText()
                when (process.exitValue()) {
                    0 -> true
                    1 -> false
                    else -> throw BlockFailure("Ping failed: ${output.trim().lines().lastOrNull().orEmpty()}")
                }
            } finally {
                process.destroy()
            }
        }
    }

    override suspend fun sendUdp(host: String?, port: Int, payload: ByteArray) = withContext(Dispatchers.IO) {
        val address = try {
            if (host.isNullOrBlank()) broadcastAddress() else InetAddress.getByName(host.trim())
        } catch (e: java.net.UnknownHostException) {
            throw BlockFailure("Unknown host: $host", "UnknownHostException", e)
        }
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.send(DatagramPacket(payload, payload.size, address, port))
        }
    }

    /** The IPv4 broadcast address of the default network, else 255.255.255.255. */
    private fun broadcastAddress(): InetAddress {
        val link = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it) }
        val v4 = link?.linkAddresses.orEmpty().firstOrNull { it.address is Inet4Address }
            ?: return InetAddress.getByName("255.255.255.255")
        val bytes = v4.address.address
        val prefix = v4.prefixLength
        val ip = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val broadcast = ip or (mask.inv() and 0xFFFFFFFFL)
        return InetAddress.getByAddress(ByteArray(4) { ((broadcast shr (24 - it * 8)) and 0xFF).toByte() })
    }

    // ---- infrared ----

    override fun hasInfrared(): Boolean = infrared?.hasIrEmitter() == true

    override suspend fun transmitInfrared(frequency: Int, pattern: IntArray) {
        val ir = infrared?.takeIf { it.hasIrEmitter() }
            ?: throw BlockFailure("This device has no infrared transmitter", "UnsupportedOperationException")
        withContext(Dispatchers.IO) {
            try {
                ir.transmit(frequency, pattern)
            } catch (e: IllegalArgumentException) {
                throw BlockFailure("The infrared transmitter refused the pattern: ${e.message}", "IllegalArgumentException", e)
            }
        }
    }

    // ---- HTTP ----

    override suspend fun http(spec: HttpSpec): HttpResult = JvmHttp.execute(spec)

    override fun nowMillis(): Long = System.currentTimeMillis()

    private fun broadcasts(vararg actions: String): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }

    private companion object {
        const val REDACTED_BSSID = "02:00:00:00:00:00"
        const val INVALID_RSSI = -127
        const val RESOLVE_MILLIS = 3_000L
        const val PING_GRACE_MILLIS = 2_000L

        // hidden WifiManager / UsbManager constants (AOSP)
        const val WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        const val TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
        const val EXTRA_ACTIVE_TETHER = "tetherArray"
        const val EXTRA_WIFI_AP_STATE = "wifi_state"
        const val WIFI_AP_STATE_ENABLED = 13
        const val USB_STATE = "android.hardware.usb.action.USB_STATE"
    }
}
