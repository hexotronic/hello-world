package com.hexotronic.fluxplayer.lan

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * FluxLink-Gerätesuche per UDP (gleiches Format wie desktop/src/main/lan/discovery.js).
 * [hello] liefert die eigenen Angaben, [onChange] meldet die aktuelle Geräteliste.
 * [unicast] liefert bekannte Adressen (gekoppelte Geräte), die zusätzlich direkt angefragt werden – so werden
 * Geräte auch dort gefunden, wo kein Broadcast ankommt (NordVPN Meshnet, Tailscale, WLAN mit Broadcast-Sperre).
 */
class Discovery(
    private val id: String,
    private val hello: () -> Hello,
    private val listenPort: Int = LanProtocol.DISCOVERY_PORT,
    private val sendPort: Int = LanProtocol.DISCOVERY_PORT,
    private val targets: (() -> List<InetAddress>)? = null,
    private val intervalMs: Long = LanProtocol.BEACON_MS,
    private val unicast: () -> List<String> = { emptyList() },
    private val onChange: (List<LanPeer>) -> Unit = {}
) {
    data class Hello(val name: String, val platform: String, val version: String, val port: Int)

    /** Eigene IPv4-Adresse mit Präfixlänge und Schnittstelle (z. B. „wlan0“, „tun0“). */
    data class Local(val address: String, val prefix: Int, val iface: String = "")

    /** Eigene Adressen (für die Wahl WLAN- vs. Meshnet-Adresse eines Geräts); in Tests austauschbar. */
    internal var locals: () -> List<Local> = { localAddresses() }

    private val peers = ConcurrentHashMap<String, LanPeer>()
    @Volatile private var socket: DatagramSocket? = null
    private var timer: ScheduledExecutorService? = null

    fun start() {
        val s = DatagramSocket(null)
        s.reuseAddress = true
        s.broadcast = true
        s.bind(InetSocketAddress(listenPort))
        socket = s
        Thread({ receive(s) }, "FluxLink-Discovery").apply { isDaemon = true }.start()
        val t = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "FluxLink-Beacon").apply { isDaemon = true } }
        timer = t
        t.execute { announce("query") }
        t.scheduleWithFixedDelay({
            announce("hello")
            expire()
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        timer?.shutdownNow()
        timer = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    fun list(): List<LanPeer> = peers.values.sortedBy { it.name.lowercase() }

    /** Sofort nachfragen (z. B. beim Öffnen der Geräteliste). */
    fun refresh() {
        timer?.execute { announce("query") }
    }

    fun addManual(peer: LanPeer) {
        peers[peer.id] = peer.copy(manual = true, lastSeen = System.currentTimeMillis())
        onChange(list())
    }

    fun message(type: String): ByteArray {
        val h = hello()
        return JSONObject().put("flux", LanProtocol.VERSION).put("type", type).put("id", id).put("name", h.name)
            .put("platform", h.platform).put("version", h.version).put("port", h.port).toString().toByteArray()
    }

    private fun announce(type: String) {
        val s = socket ?: return
        val msg = message(type)
        for (t in targets?.invoke() ?: broadcastAddresses()) {
            try {
                s.send(DatagramPacket(msg, msg.size, t, sendPort))
            } catch (_: Exception) {
                // Netz gerade weg
            }
        }
        // bekannte Geräte direkt fragen (Antwort kommt als „hello“ zurück)
        val query = message("query")
        for (h in unicastTargets()) {
            try {
                s.send(DatagramPacket(query, query.size, InetAddress.getByName(h), sendPort))
            } catch (_: Exception) {
                // Name nicht auflösbar / Netz weg
            }
        }
    }

    /** Adressen für direkte Anfragen: gekoppelte und von Hand hinzugefügte Geräte. */
    fun unicastTargets(): List<String> {
        val known = try {
            unicast()
        } catch (_: Exception) {
            emptyList()
        }
        return (known + peers.values.filter { it.manual }.map { it.host }).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    private fun receive(s: DatagramSocket) {
        val buf = ByteArray(2048)
        while (!s.isClosed) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                s.receive(packet)
            } catch (_: Exception) {
                if (s.isClosed) return else continue
            }
            handle(String(packet.data, 0, packet.length, Charsets.UTF_8), packet.address, packet.port)
        }
    }

    internal fun handle(text: String, from: InetAddress, fromPort: Int) {
        val m = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        if (m.optInt("flux") != LanProtocol.VERSION) return
        val pid = m.optString("id", "")
        if (pid.isEmpty() || pid == id) return
        val type = m.optString("type")
        if (type == "query") {
            try {
                val reply = message("hello")
                socket?.send(DatagramPacket(reply, reply.size, from, fromPort))
            } catch (_: Exception) {
            }
        }
        if (type != "hello" && type != "query") return
        val port = m.optInt("port", -1)
        if (port !in 1..65535) return
        var host = from.hostAddress ?: return
        val old = peers[pid]
        // dasselbe Gerät im WLAN und über Meshnet: die direkte WLAN-Adresse behalten (schneller, kein Tunnel)
        if (old != null && old.host != host && System.currentTimeMillis() - old.lastSeen < LanProtocol.EXPIRE_MS) {
            val local = locals()
            if (isDirectLan(old.host, local) && !isDirectLan(host, local)) host = old.host
        }
        val peer = LanPeer(
            pid, m.optString("name", "Gerät").take(80), m.optString("platform", ""), m.optString("version", ""),
            host, port, System.currentTimeMillis()
        )
        val prev = peers.put(pid, peer)
        if (prev == null || prev.host != peer.host || prev.port != peer.port || prev.name != peer.name) onChange(list())
    }

    private fun expire() {
        val now = System.currentTimeMillis()
        val gone = peers.values.filter { !it.manual && now - it.lastSeen > LanProtocol.EXPIRE_MS }
        if (gone.isNotEmpty()) {
            gone.forEach { peers.remove(it.id) }
            onChange(list())
        }
    }

    companion object {
        /** 255.255.255.255 plus Broadcast-Adresse jedes aktiven IPv4-Netzes. */
        fun broadcastAddresses(): List<InetAddress> {
            val out = LinkedHashSet<InetAddress>()
            out += InetAddress.getByName("255.255.255.255")
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.interfaceAddresses) a.broadcast?.let { out += it }
                }
            } catch (_: Exception) {
            }
            return out.toList()
        }

        /** Eigene IPv4-Adressen aller aktiven Schnittstellen (ohne Loopback). */
        fun localAddresses(): List<Local> {
            val out = ArrayList<Local>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.interfaceAddresses) {
                        val ip = a.address as? Inet4Address ?: continue
                        out += Local(ip.hostAddress ?: continue, a.networkPrefixLength.toInt(), ni.name ?: "")
                    }
                }
            } catch (_: Exception) {
            }
            return out
        }

        /** 100.64.0.0/10: Adressbereich von NordVPN Meshnet (und Tailscale) – unicast erreichbar, aber kein Broadcast. */
        fun isMeshAddress(host: String): Boolean {
            val p = ipv4(host) ?: return false
            return p[0] == 100 && (p[1] and 0xc0) == 64
        }

        fun isMeshHost(host: String): Boolean = isMeshAddress(host) || host.trim().trimEnd('.').endsWith(".nord", ignoreCase = true)

        /** Eigene Meshnet-Adressen (leer, wenn kein Meshnet/Tailscale aktiv ist). */
        fun meshAddresses(list: List<Local> = localAddresses()): List<String> = list.map { it.address }.filter { isMeshAddress(it) }.distinct()

        /** Liegt [host] direkt im lokalen Netz (WLAN/LAN, nicht Meshnet/VPN-Tunnel)? */
        fun isDirectLan(host: String, list: List<Local> = localAddresses()): Boolean =
            !isMeshAddress(host) && list.any { !isMeshAddress(it.address) && it.prefix < 32 && inNet(it, host) }

        /**
         * Eigene Adresse, unter der [peerHost] dieses Gerät erreicht (für Links, die die Gegenstelle abruft):
         * passendes Netz (längstes Präfix), bei Meshnet-Geräten (100.64.0.0/10 oder *.nord) die eigene Meshnet-Adresse.
         */
        fun addressFor(peerHost: String, list: List<Local> = localAddresses()): String {
            val raw = peerHost.trim()
            val host = if (ipv4(raw) != null || isMeshHost(raw) || raw.isEmpty()) raw else try {
                InetAddress.getByName(raw).hostAddress ?: raw
            } catch (_: Exception) {
                raw
            }
            list.filter { inNet(it, host) }.maxByOrNull { it.prefix }?.let { return it.address }
            if (isMeshHost(raw) || isMeshAddress(host)) list.firstOrNull { isMeshAddress(it.address) }?.let { return it.address }
            return (list.firstOrNull { !isMeshAddress(it.address) } ?: list.firstOrNull())?.address ?: "127.0.0.1"
        }

        private fun ipv4(s: String): IntArray? {
            val p = s.trim().split('.')
            if (p.size != 4) return null
            return IntArray(4) { i ->
                val n = p[i].takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt() ?: return null
                if (n > 255) return null
                n
            }
        }

        private fun inNet(a: Local, host: String): Boolean {
            val x = ipv4(a.address) ?: return false
            val y = ipv4(host) ?: return false
            var bits = a.prefix
            for (i in 0 until 4) {
                val m = if (bits >= 8) 0xff else if (bits <= 0) 0 else (0xff shl (8 - bits)) and 0xff
                if ((x[i] and m) != (y[i] and m)) return false
                bits -= 8
            }
            return true
        }
    }
}
