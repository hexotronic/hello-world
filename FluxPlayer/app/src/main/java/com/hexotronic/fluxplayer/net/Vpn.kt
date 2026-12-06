package com.hexotronic.fluxplayer.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.URI

/** Ein verbundener VPN-Tunnel */
data class VpnLink(val iface: String, val addresses: List<String>) {
    /** 100.64.0.0/10: Tailscale, NordVPN Meshnet – Geräte im eigenen Netz direkt erreichbar */
    val mesh: Boolean get() = addresses.any { WebGuard.isMeshAddress(it) }
    val label: String get() = when {
        iface.startsWith("tailscale", true) -> "Tailscale"
        iface.startsWith("nordlynx", true) -> "NordVPN"
        iface.startsWith("wg", true) -> "WireGuard"
        mesh -> "Mesh-VPN"
        else -> "VPN"
    }
}

/** VPN-Zustand; [since] = Zeitpunkt der letzten Änderung an/aus (0 = noch nicht geprüft) */
data class VpnState(val on: Boolean = false, val links: List<VpnLink> = emptyList(), val since: Long = 0L) {
    val label: String get() = links.map { it.label }.distinct().joinToString(", ").ifEmpty { "VPN" }
    val address: String? get() = links.firstNotNullOfOrNull { it.addresses.firstOrNull() }
}

/**
 * VPN-Status, solange die App offen ist: Android meldet VPN-Netze (TRANSPORT_VPN) über einen Netzwerk-Rückruf.
 * Welche App das VPN betreibt, verrät Android nicht – angezeigt werden Tunnel-Name und Adresse.
 */
object VpnMonitor {
    private val _state = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = _state.asStateFlow()
    private val nets = LinkedHashMap<Network, VpnLink>()
    private var cm: ConnectivityManager? = null
    private var users = 0
    private var registered = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = put(network, cm?.getLinkProperties(network))
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = put(network, lp)
        override fun onLost(network: Network) = remove(network)
    }

    /** Beobachten beginnen (Activity onStart/onCreate); mehrfach aufrufbar, [stop] entsprechend oft */
    @Synchronized
    fun start(context: Context) {
        users++
        val c = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        if (c === cm && registered) { refresh(); return }
        if (registered) runCatching { cm?.unregisterNetworkCallback(callback) }
        cm = c
        refresh()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        registered = runCatching { c.registerNetworkCallback(req, callback) }.isSuccess
    }

    @Synchronized
    fun stop() {
        if (users == 0) return
        users--
        if (users > 0) return
        if (registered) runCatching { cm?.unregisterNetworkCallback(callback) }
        registered = false
    }

    /** Sofort nachsehen (z. B. bevor ein Web-Video eine Verbindung öffnet) – Android-Stand, nicht der letzte Rückruf */
    @Synchronized
    fun refresh(context: Context? = null): VpnState {
        val c = cm ?: context?.applicationContext?.getSystemService(ConnectivityManager::class.java)?.also { cm = it } ?: return _state.value
        val seen = HashSet<Network>()
        @Suppress("DEPRECATION")
        for (n in runCatching { c.allNetworks }.getOrDefault(emptyArray())) {
            val caps = runCatching { c.getNetworkCapabilities(n) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { nets[n] = link(c.getLinkProperties(n)); seen += n }
        }
        // per Rückruf gemeldete Netze behalten, solange Android sie noch als VPN kennt
        nets.keys.filter { it !in seen }.forEach { n ->
            val caps = runCatching { c.getNetworkCapabilities(n) }.getOrNull()
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) nets.remove(n)
        }
        publish()
        return _state.value
    }

    /** „Web-Videos nur mit VPN“: darf jetzt eine Verbindung zu [src] aufgebaut werden? */
    fun allowsConnection(context: Context, src: String?): Boolean {
        if (!WebGuard.isWebSource(src)) return true
        if (!com.hexotronic.fluxplayer.data.Prefs(context).vpnOnlyWeb) return true
        return refresh(context).on
    }

    @Synchronized
    private fun put(n: Network, lp: LinkProperties?) {
        nets[n] = link(lp)
        publish()
    }

    @Synchronized
    private fun remove(n: Network) {
        nets.remove(n)
        publish()
    }

    private fun link(lp: LinkProperties?): VpnLink = VpnLink(
        lp?.interfaceName ?: "tun",
        lp?.linkAddresses.orEmpty().map { it.address }.sortedBy { if (it is Inet4Address) 0 else 1 }.mapNotNull { it.hostAddress?.substringBefore('%') }
    )

    private fun publish() {
        val links = nets.values.toList()
        val prev = _state.value
        val on = links.isNotEmpty()
        val since = if (prev.since != 0L && prev.on == on) prev.since else System.currentTimeMillis()
        _state.value = VpnState(on, links, since)
    }

    /** Für Tests: Zustand setzen */
    fun setForTest(s: VpnState) { _state.value = s }
}

/** Verbindung verweigert: „Web-Videos nur mit VPN“ ist an und kein VPN verbunden */
class VpnBlockedException(val url: String) : java.io.IOException("Kein VPN verbunden – keine Verbindung zu ${WebGuard.hostOf(url)}")

/** Steckt in [t] (oder seinen Ursachen) eine VPN-Sperre? */
fun Throwable.isVpnBlocked(): Boolean = generateSequence(this) { it.cause }.take(10).any { it is VpnBlockedException }

/** „Web-Videos nur mit VPN“: kommt die Quelle aus dem Internet? (gleiche Regeln wie FluxPlayer für Windows) */
object WebGuard {
    private val WEB_SCHEMES = setOf("http", "https", "rtmp", "rtmps", "rtsp", "rtsps", "mms", "mmsh", "srt", "ftp")
    private val LAN_SUFFIX = Regex("\\.(local|lan|home|internal|intranet|localdomain|fritz\\.box|box|nord|ts\\.net|home\\.arpa)$")

    fun isMeshAddress(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        return p.size == 4 && p[0] == 100 && (p[1] and 0xc0) == 64
    }

    fun isPrivateHost(host: String?): Boolean {
        val h = host.orEmpty().lowercase().removePrefix("[").removeSuffix("]").removeSuffix(".")
        if (h.isEmpty()) return true
        Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").find(h)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toInt()
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) ||
                (a == 100 && (b and 0xc0) == 64) || a == 0
        }
        if (':' in h) return h == "::1" || Regex("^f[cd][0-9a-f]{2}:").containsMatchIn(h) || Regex("^fe[89ab][0-9a-f]:").containsMatchIn(h) ||
            Regex("^::ffff:(10|127|192\\.168)\\.").containsMatchIn(h)
        if ('.' !in h) return true
        return LAN_SUFFIX.containsMatchIn(h)
    }

    fun isWebSource(src: String?): Boolean {
        val s = src.orEmpty().trim()
        val m = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://([^/?#]*)").find(s) ?: return false
        val scheme = m.groupValues[1].lowercase()
        if (scheme !in WEB_SCHEMES) return false
        val host = m.groupValues[2].substringAfterLast('@').let { h ->
            if (h.startsWith("[")) h.substringBefore(']').removePrefix("[") else h.substringBefore(':')
        }
        return !isPrivateHost(host)
    }

    /** Host für Anzeigen („videos.example.com“) */
    fun hostOf(src: String): String = runCatching { URI(src).host }.getOrNull() ?: src
}
