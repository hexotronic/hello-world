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
 */
class Discovery(
    private val id: String,
    private val hello: () -> Hello,
    private val listenPort: Int = LanProtocol.DISCOVERY_PORT,
    private val sendPort: Int = LanProtocol.DISCOVERY_PORT,
    private val targets: (() -> List<InetAddress>)? = null,
    private val intervalMs: Long = LanProtocol.BEACON_MS,
    private val onChange: (List<LanPeer>) -> Unit = {}
) {
    data class Hello(val name: String, val platform: String, val version: String, val port: Int)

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
        val peer = LanPeer(
            pid, m.optString("name", "Gerät").take(80), m.optString("platform", ""), m.optString("version", ""),
            from.hostAddress ?: return, port, System.currentTimeMillis()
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

        /** Eigene IPv4-Adresse im Netz von [peerHost] (für Links, die die Gegenstelle abruft). */
        fun addressFor(peerHost: String): String {
            val peer = try {
                InetAddress.getByName(peerHost)
            } catch (_: Exception) {
                null
            }
            var first: String? = null
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.interfaceAddresses) {
                        val ip = a.address as? Inet4Address ?: continue
                        if (first == null) first = ip.hostAddress
                        if (peer is Inet4Address && sameNet(ip, peer, a.networkPrefixLength.toInt())) return ip.hostAddress!!
                    }
                }
            } catch (_: Exception) {
            }
            return first ?: "127.0.0.1"
        }

        private fun sameNet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
            val x = a.address
            val y = b.address
            var bits = prefix
            for (i in 0 until 4) {
                val m = if (bits >= 8) 0xff else if (bits <= 0) 0 else (0xff shl (8 - bits)) and 0xff
                if ((x[i].toInt() and m) != (y[i].toInt() and m)) return false
                bits -= 8
            }
            return true
        }
    }
}
