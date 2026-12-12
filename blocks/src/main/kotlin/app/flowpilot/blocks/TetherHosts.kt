package app.flowpilot.blocks

/** Tethering types of TetheringManager (TETHERING_*), as the privileged service takes them (RESEARCH §39). */
object TetherTypes {
    const val WIFI = 0
    const val USB = 1
    const val BLUETOOTH = 2
    const val ETHERNET = 5
}

/** Classifies tethered network interfaces by name ⚠ (names differ between devices). */
object TetherInterfaces {
    private val USB = Regex("^(rndis|usb|ncm)\\d*$")
    private val WIFI = Regex("^(wlan|swlan|ap|softap|wifi)[\\w-]*$")

    fun isUsb(name: String) = USB.matches(name)

    fun isWifi(name: String) = WIFI.matches(name)
}

/** Clients of the Wi-Fi hotspot from the neighbor table (`ip neigh show`) ⚠. */
object HotspotClients {
    private val MAC = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
    private val GONE = setOf("FAILED", "INCOMPLETE", "NOARP")

    /** MAC addresses of reachable neighbors on [interfaces], each once, in table order. */
    fun parse(neighbors: String, interfaces: Set<String>): List<String> {
        val result = LinkedHashSet<String>()
        for (line in neighbors.lineSequence()) {
            val words = line.trim().split(Regex("\\s+"))
            val device = words.indexOf("dev").takeIf { it >= 0 }?.let { words.getOrNull(it + 1) } ?: continue
            if (device !in interfaces) continue
            val mac = words.indexOf("lladdr").takeIf { it >= 0 }?.let { words.getOrNull(it + 1)?.lowercase() } ?: continue
            if (!MAC.matches(mac) || words.last() in GONE) continue
            result += mac
        }
        return result.toList()
    }
}

/** USB configurations of USB configuration set: `svc usb setFunctions` values. */
enum class UsbFunction(val id: String, val label: String, val function: String?) {
    NONE("none", "No data transfer", null),
    MTP("mtp", "File transfer (MTP)", "mtp"),
    PTP("ptp", "Photo transfer (PTP)", "ptp"),
    MIDI("midi", "MIDI", "midi"),
    RNDIS("rndis", "USB tethering", "rndis"),
}

/** What Wi-Fi network connect hands the privileged service. */
data class WifiConnectRequest(val ssid: String?, val bssid: String?, val password: String?, val add: Boolean, val exclusive: Boolean) {
    fun encode(): String = listOf(ssid.orEmpty(), bssid.orEmpty(), password.orEmpty()).joinToString(SEPARATOR)

    val flags: Int get() = (if (add) ADD else 0) or (if (exclusive) EXCLUSIVE else 0)

    companion object {
        const val ADD = 1
        const val EXCLUSIVE = 2
        private const val SEPARATOR = "\u0000"

        fun decode(arg: String, flags: Int): WifiConnectRequest {
            val parts = arg.split(SEPARATOR)
            fun part(i: Int) = parts.getOrNull(i)?.ifEmpty { null }
            return WifiConnectRequest(part(0), part(1), part(2), flags and ADD != 0, flags and EXCLUSIVE != 0)
        }

        /** "\"ssid\"" as WifiConfiguration stores it → ssid. */
        fun unquote(ssid: String?): String? = ssid?.removeSurrounding("\"")
    }
}
