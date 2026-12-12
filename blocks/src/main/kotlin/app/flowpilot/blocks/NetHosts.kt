package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.flow.Flow
import java.io.File

/** Transports of Data network default ("Network interfaces"), Android's NetworkCapabilities.TRANSPORT_*. */
enum class NetTransport(val id: String, val label: String, val code: Int) {
    CELLULAR("cellular", "Mobile", 0),
    WIFI("wifi", "Wi-Fi", 1),
    BLUETOOTH("bluetooth", "Bluetooth", 2),
    ETHERNET("ethernet", "Ethernet", 3),
    VPN("vpn", "VPN", 4),
    WIFI_AWARE("wifi_aware", "Wi-Fi Aware", 5),
    LOWPAN("lowpan", "LoWPAN", 6),
    USB("usb", "USB", 8),
    THREAD("thread", "Thread", 9),
    SATELLITE("satellite", "Satellite", 10),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byCode(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** Capabilities of Data network default, Android's NetworkCapabilities.NET_CAPABILITY_*. */
enum class NetCapability(val id: String, val label: String, val code: Int) {
    INTERNET("internet", "Internet", 12),
    VALIDATED("validated", "Validated (internet works)", 16),
    NOT_METERED("not_metered", "Not metered", 11),
    TEMPORARILY_NOT_METERED("temporarily_not_metered", "Temporarily not metered", 25),
    NOT_ROAMING("not_roaming", "Not roaming", 18),
    NOT_VPN("not_vpn", "Not VPN", 15),
    NOT_CONGESTED("not_congested", "Not congested", 20),
    NOT_SUSPENDED("not_suspended", "Not suspended", 21),
    CAPTIVE_PORTAL("captive_portal", "Captive portal", 17),
    TRUSTED("trusted", "Trusted", 14),
    NOT_RESTRICTED("not_restricted", "Not restricted", 13),
    MMS("mms", "MMS", 0),
    IMS("ims", "IMS", 4),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byCode(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** The default data network as Android reports it. Link speeds in bit/s. */
data class DefaultNetwork(
    val transports: Set<NetTransport>,
    val capabilities: Set<NetCapability>,
    val addresses: List<String>,
    val interfaceName: String?,
    val downBps: Long?,
    val upBps: Long?,
)

/** Mobile network types of Mobile data network type: Android's TelephonyManager.NETWORK_TYPE_* numbers. */
object MobileNetworkTypes {
    data class Type(val code: Int, val id: String, val label: String)

    val ALL = listOf(
        Type(0, "unknown", "Unknown"), Type(1, "gprs", "GPRS (2G)"), Type(2, "edge", "EDGE (2G)"), Type(3, "umts", "UMTS (3G)"),
        Type(4, "cdma", "CDMA (2G)"), Type(5, "evdo_0", "EVDO rev. 0 (3G)"), Type(6, "evdo_a", "EVDO rev. A (3G)"),
        Type(7, "1xrtt", "1xRTT (2G)"), Type(8, "hsdpa", "HSDPA (3G)"), Type(9, "hsupa", "HSUPA (3G)"), Type(10, "hspa", "HSPA (3G)"),
        Type(11, "iden", "iDEN (2G)"), Type(12, "evdo_b", "EVDO rev. B (3G)"), Type(13, "lte", "LTE (4G)"), Type(14, "ehrpd", "eHRPD (3G)"),
        Type(15, "hspap", "HSPA+ (3G)"), Type(16, "gsm", "GSM (2G)"), Type(17, "td_scdma", "TD-SCDMA (3G)"), Type(18, "iwlan", "IWLAN"),
        Type(20, "nr", "NR (5G)"),
    )

    val CHOICES = ALL.map { Choice(it.id, it.label) }

    fun byId(id: String) = ALL.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    fun byCode(code: Int) = ALL.firstOrNull { it.code == code }
}

/** Security flags (bitwise) of the Wi-Fi blocks. */
object WifiSecurity {
    const val WPA = 0x01
    const val WPA2 = 0x02
    const val WEP = 0x04

    /** Choices of the Security filter; "open" matches networks without any flag. */
    val CHOICES = listOf(Choice("open", "Open"), Choice("wpa", "WPA"), Choice("wpa2", "WPA2/WPA3"), Choice("wep", "WEP"))

    /** Flags from a scan result's capabilities, e.g. "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]". */
    fun fromCapabilities(capabilities: String): Int {
        var flags = 0
        if (Regex("\\[WPA-").containsMatchIn(capabilities)) flags = flags or WPA
        if (capabilities.contains("WPA2") || capabilities.contains("RSN") || capabilities.contains("SAE")) flags = flags or WPA2
        if (capabilities.contains("WEP")) flags = flags or WEP
        return flags
    }

    /** True if [flags] match one of the chosen security ids; no choice matches all. */
    fun matches(flags: Int, chosen: Collection<String>): Boolean = chosen.isEmpty() || chosen.any { id ->
        when (id) {
            "open" -> flags == 0
            "wpa" -> flags and WPA != 0
            "wpa2" -> flags and WPA2 != 0
            "wep" -> flags and WEP != 0
            else -> false
        }
    }
}

/** The connected Wi-Fi network. [ssid]/[bssid] are null without location access. */
data class WifiConnection(
    val ssid: String?,
    val bssid: String?,
    val linkSpeedBps: Long?,
    val frequencyHz: Long?,
    val security: Int?,
    val ip: String?,
    val rssi: Int?,
)

/** A scanned access point; [level] in dBm. */
data class WifiNetwork(val ssid: String?, val bssid: String, val security: Int, val level: Int)

object WifiSignal {
    private const val MIN_RSSI = -100
    private const val MAX_RSSI = -55

    /** Percent of the RSSI between -100 and -55 dBm, as Android's old calculateSignalLevel(rssi, 101). */
    fun percent(rssi: Int): Int = when {
        rssi <= MIN_RSSI -> 0
        rssi >= MAX_RSSI -> 100
        else -> (rssi - MIN_RSSI) * 100 / (MAX_RSSI - MIN_RSSI)
    }
}

/** An attached USB device (host mode). */
data class UsbDeviceInfo(
    val productId: Int,
    val productName: String?,
    val vendorId: Int,
    val manufacturer: String?,
    val deviceClass: Int,
    val deviceSubclass: Int,
    val name: String,
)

/** USB functions with Android's UsbManager.FUNCTION_* bits. */
object UsbFunctions {
    data class Function(val id: String, val label: String, val bit: Long)

    val ALL = listOf(
        Function("adb", "ADB", 1L), Function("accessory", "Accessory", 1L shl 1), Function("mtp", "MTP (file transfer)", 1L shl 2),
        Function("midi", "MIDI", 1L shl 3), Function("ptp", "PTP (photo transfer)", 1L shl 4), Function("rndis", "RNDIS (USB tethering)", 1L shl 5),
        Function("audio_source", "Audio source", 1L shl 6), Function("uvc", "UVC (webcam)", 1L shl 7), Function("ncm", "NCM (USB tethering)", 1L shl 10),
    )

    val CHOICES = ALL.map { Choice(it.id, it.label) }

    fun bits(ids: Collection<String>): Long = ALL.filter { it.id in ids }.fold(0L) { acc, f -> acc or f.bit }
}

/** USB state from the sticky USB_STATE broadcast; [functions] as [UsbFunctions] bits. */
data class UsbStatus(val connected: Boolean, val configured: Boolean, val functions: Long)

/** A discovered network service (DNS-SD). */
data class NsdService(val name: String, val host: String?, val port: Int?, val attributes: Map<String, String?>)

/** Interfaces of Data usage: Android's ConnectivityManager.TYPE_* used by NetworkStatsManager. */
enum class DataInterface(val id: String, val label: String, val code: Int) {
    MOBILE("mobile", "Mobile", 0),
    WIFI("wifi", "Wi-Fi", 1),
    BLUETOOTH("bluetooth", "Bluetooth", 7),
    ETHERNET("ethernet", "Ethernet", 9),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Bytes received and sent. */
data class ByteCounts(val received: Long, val sent: Long)

/** Network state and network access for the Connectivity blocks (RESEARCH §27). */
interface NetHost {
    fun defaultNetwork(): DefaultNetwork?

    /** Emits when the default network or its capabilities changed. */
    fun networkChanges(): Flow<Unit>

    /** TelephonyManager network type number of the data connection, of [subscriptionId] or the default. */
    fun mobileNetworkType(subscriptionId: Int?): Int

    fun mobileNetworkTypeChanges(subscriptionId: Int?): Flow<Unit>

    /** The connected Wi-Fi network, null if none. */
    fun wifiConnection(): WifiConnection?

    /** Emits when Wi-Fi connected, disconnected or the signal changed. */
    fun wifiChanges(): Flow<Unit>

    fun wifiScanResults(): List<WifiNetwork>

    /** Requests a scan; false if Android refused it (throttling, Wi-Fi off). */
    fun startWifiScan(): Boolean

    /** Emits when new scan results are available. */
    fun wifiScanUpdates(): Flow<Unit>

    /** Wi-Fi hotspot state; null if unknown on this device. */
    fun hotspotEnabled(): Boolean?

    fun hotspotChanges(): Flow<Unit>

    /** Names of the network interfaces tethering currently uses; null if unknown on this device ⚠. */
    fun tetheredInterfaces(): List<String>? = null

    /** Emits when tethering started or stopped on an interface. */
    fun tetherChanges(): Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()

    /**
     * Connects to a Wi-Fi network without the privileged service, where Android still allows apps
     * to (before Android 10); null if this device needs the privileged service. True if connecting started.
     */
    fun connectWifiLegacy(request: WifiConnectRequest): Boolean? = null

    fun usbDevices(): List<UsbDeviceInfo>

    fun usbDeviceChanges(): Flow<Unit>

    fun usbStatus(): UsbStatus

    fun usbStatusChanges(): Flow<Unit>

    /** Data Saver ("restrict background data") on. */
    fun dataSaver(): Boolean

    /** Bytes received and sent by all interfaces since boot. */
    fun totalBytes(): ByteCounts

    /** Data usage recorded by Android for [iface] between the timestamps (ms), of [packageName] or all apps. */
    suspend fun dataUsage(iface: DataInterface, startMillis: Long, endMillis: Long, packageName: String?): ByteCounts

    /** Discovers DNS-SD services of [type] for at most [maxMillis] or until [maxResults] were found. */
    suspend fun discoverServices(type: String, maxResults: Int?, maxMillis: Long): List<NsdService>

    /** True if [host] answered; fails if the device can't ping at all. */
    suspend fun ping(host: String, ipv6: Boolean, maxHops: Int?, timeoutSeconds: Double): Boolean

    /** Sends a UDP datagram; null host = broadcast on the default network. */
    suspend fun sendUdp(host: String?, port: Int, payload: ByteArray)

    fun hasInfrared(): Boolean

    suspend fun transmitInfrared(frequency: Int, pattern: IntArray)

    suspend fun http(spec: HttpSpec): HttpResult

    fun nowMillis(): Long
}

/** Permissions of the Connectivity blocks. */
object NetPermissions {
    /** Wi-Fi names and scans need the precise location (and location on). */
    internal val location = PermissionSpec(SensorPermissions.FINE_LOCATION, "precise location (Wi-Fi names and scans)")
}

/** Wake-on-LAN magic packets. */
object WakeOnLan {
    /** The 6 bytes of a MAC address "01:23:45:67:89:ab" (also with - or without separators). */
    fun mac(text: String, label: String = "MAC address"): ByteArray {
        val hex = text.trim().replace(":", "").replace("-", "")
        if (!Regex("[0-9a-fA-F]{12}").matches(hex)) {
            throw BlockFailure("Invalid argument $label: '$text' isn't 6 hexadecimal bytes")
        }
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** 6 × 0xFF, 16 × the MAC, then the optional SecureOn password (6 bytes). */
    fun packet(mac: ByteArray, secureOn: ByteArray? = null): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        repeat(6) { out.write(0xFF) }
        repeat(16) { out.write(mac) }
        if (secureOn != null) out.write(secureOn)
        return out.toByteArray()
    }
}

/** A part of an HTTP body: text bytes or a file streamed when sent. */
sealed interface BodyPart {
    val length: Long

    class Bytes(val bytes: ByteArray) : BodyPart {
        override val length get() = bytes.size.toLong()
    }

    class FilePart(val file: File) : BodyPart {
        override val length get() = file.length()
    }
}

/** An HTTP request of HTTP request. [saveTo] null keeps the response in memory; [save] false discards it. */
data class HttpSpec(
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val body: List<BodyPart>,
    val contentType: String?,
    val timeoutMillis: Int,
    val trustAll: Boolean,
    val followRedirects: Boolean,
    val save: Boolean,
    val saveTo: File?,
)

/** The response: status, headers (several values joined with ", "), content bytes or the saved file. */
data class HttpResult(val status: Int, val headers: Map<String, String>, val body: ByteArray?, val file: File?)
