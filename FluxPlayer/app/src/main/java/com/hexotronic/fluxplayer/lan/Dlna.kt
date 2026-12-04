package com.hexotronic.fluxplayer.lan

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Medienserver im Heimnetz (DLNA/UPnP): Fritz!Box, NAS, Windows-Medienstreaming, Jellyfin, Plex, Kodi, MiniDLNA …
 * Suche per SSDP, Gerätebeschreibung per HTTP, Ordner per ContentDirectory „Browse“. Gleiches Verhalten wie
 * desktop/src/main/dlna.js (Kreuztest in DlnaTest gegen den Node-Testserver).
 */
object Dlna {
    const val SSDP_ADDR = "239.255.255.250"
    const val SSDP_PORT = 1900
    const val MEDIA_SERVER = "urn:schemas-upnp-org:device:MediaServer:1"
    const val CONTENT_DIRECTORY = "urn:schemas-upnp-org:service:ContentDirectory:1"
    private const val MAX_BODY = 8 * 1024 * 1024

    data class Server(
        val id: String, val name: String, val model: String, val manufacturer: String, val icon: String,
        val location: String, val controlUrl: String, val serviceType: String = CONTENT_DIRECTORY
    ) {
        val host: String get() = runCatching { URL(location).let { if (it.port > 0) "${it.host}:${it.port}" else it.host } }.getOrDefault("")

        fun toJson(manual: Boolean = false): org.json.JSONObject = org.json.JSONObject()
            .put("id", id).put("name", name).put("model", model).put("manufacturer", manufacturer).put("icon", icon)
            .put("location", location).put("controlUrl", controlUrl).put("serviceType", serviceType).put("manual", manual)

        companion object {
            fun fromJson(o: org.json.JSONObject): Server? {
                val ctl = o.optString("controlUrl")
                if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(ctl)) return null
                return Server(
                    o.optString("id"), o.optString("name"), o.optString("model"), o.optString("manufacturer"), o.optString("icon"),
                    o.optString("location"), ctl, o.optString("serviceType").ifBlank { CONTENT_DIRECTORY }
                )
            }
        }
    }

    data class Folder(val id: String, val title: String, val count: Int)

    data class Item(
        val id: String, val title: String, val kind: String, val url: String, val mime: String, val size: Long,
        val durationSec: Double, val resolution: String, val thumb: String, val subtitle: String, val date: String, val episode: Int
    ) {
        val height: Int get() = resolution.substringAfter('x', "").toIntOrNull() ?: 0
    }

    data class Listing(val folders: List<Folder>, val items: List<Item>, val total: Int, val truncated: Boolean)

    // ------------------------------------------------------------------ XML
    class Node(val name: String, val attrs: Map<String, String>) {
        val children = ArrayList<Node>()
        val text = StringBuilder()
        fun child(n: String): Node? = children.firstOrNull { it.name == n }
        fun all(n: String): List<Node> = children.filter { it.name == n }
        fun textOf(n: String): String = child(n)?.text?.toString()?.trim() ?: ""
        fun find(n: String): Node? {
            if (name == n) return this
            for (c in children) c.find(n)?.let { return it }
            return null
        }
        fun findAll(n: String, out: MutableList<Node> = ArrayList()): List<Node> {
            if (name == n) out += this
            for (c in children) c.findAll(n, out)
            return out
        }
    }

    private fun local(n: String) = n.substringAfter(':')

    /** Fehlertolerant: unbekannte Entitäten/kaputte Stellen beenden nur das Lesen, liefern aber das Bisherige. */
    fun parseXml(xml: String): Node {
        val root = Node("#root", emptyMap())
        val stack = ArrayList<Node>().apply { add(root) }
        val p = Xml.newPullParser()
        try { p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) } catch (_: Exception) {}
        try {
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(java.io.StringReader(xml.replace("&nbsp;", "&#160;")))
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val attrs = HashMap<String, String>()
                        for (i in 0 until p.attributeCount) attrs[local(p.getAttributeName(i))] = p.getAttributeValue(i)
                        val n = Node(local(p.name), attrs)
                        stack.last().children += n
                        stack += n
                    }
                    XmlPullParser.END_TAG -> if (stack.size > 1) stack.removeAt(stack.size - 1)
                    XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> stack.last().text.append(p.text ?: "")
                }
                ev = p.nextToken()
            }
        } catch (_: Exception) {
            // bis hierher gelesen reicht
        }
        return root
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    // ------------------------------------------------------------------ SSDP
    fun mSearch(st: String, mx: Int = 2) =
        "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_ADDR:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: $mx\r\nST: $st\r\nUSER-AGENT: FluxPlayer UPnP/1.1\r\n\r\n"

    /** Antwort/Ankündigung → Beschreibungs-Adresse (nur Medienserver) oder null */
    fun parseSsdp(msg: String): String? {
        val lines = msg.split(Regex("\r?\n"))
        if (!Regex("^(HTTP/1\\.[01] 200|NOTIFY \\* HTTP)", RegexOption.IGNORE_CASE).containsMatchIn(lines.firstOrNull() ?: "")) return null
        val h = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val k = l.indexOf(':')
            if (k > 0) h[l.substring(0, k).trim().lowercase()] = l.substring(k + 1).trim()
        }
        if ((h["nts"] ?: "").contains("byebye", true)) return null
        val st = h["st"] ?: h["nt"] ?: ""
        if (!st.contains("MediaServer", true) && !st.contains("ContentDirectory", true)) return null
        val loc = h["location"] ?: return null
        return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(loc)) loc else null
    }

    data class Target(val host: String, val port: Int = SSDP_PORT)

    /**
     * Medienserver suchen (blockiert bis [timeoutMs]). [onServer] wird für jeden neu gefundenen Server aufgerufen
     * (Hintergrund-Thread). [targets]: zusätzliche Unicast-Ziele; [multicast] = false: nur diese.
     */
    fun discover(timeoutMs: Int = 3000, targets: List<Target> = emptyList(), multicast: Boolean = true, onServer: (Server) -> Unit = {}): List<Server> {
        val found = ArrayList<Server>()
        val seen = ConcurrentHashMap.newKeySet<String>()
        val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "FluxPlayer-DLNA").apply { isDaemon = true } }
        val pending = ArrayList<java.util.concurrent.Future<*>>()
        val sock = DatagramSocket(null as java.net.SocketAddress?).apply {
            reuseAddress = true
            bind(InetSocketAddress(0))
            soTimeout = 200
        }
        try {
            fun send(host: String, port: Int) {
                val addr = InetAddress.getByName(host)
                for (st in listOf(MEDIA_SERVER, CONTENT_DIRECTORY)) {
                    val b = mSearch(st).toByteArray()
                    try { sock.send(DatagramPacket(b, b.size, addr, port)) } catch (_: Exception) {}
                }
            }
            if (multicast) send(SSDP_ADDR, SSDP_PORT)
            for (t in targets) send(t.host, t.port)
            val until = System.currentTimeMillis() + timeoutMs
            var resent = false
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < until) {
                if (multicast && !resent && System.currentTimeMillis() > until - timeoutMs + 600) { send(SSDP_ADDR, SSDP_PORT); resent = true }
                val pk = DatagramPacket(buf, buf.size)
                try { sock.receive(pk) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
                val loc = parseSsdp(String(pk.data, 0, pk.length, Charsets.UTF_8)) ?: continue
                if (!seen.add(loc)) continue
                pending += pool.submit {
                    val srv = runCatching { describe(loc, (timeoutMs - 300).coerceAtLeast(1500)) }.getOrNull() ?: return@submit
                    synchronized(found) {
                        if (found.any { it.id == srv.id }) return@submit
                        found += srv
                    }
                    onServer(srv)
                }
            }
            for (f in pending) runCatching { f.get(3, TimeUnit.SECONDS) }
        } finally {
            sock.close()
            pool.shutdownNow()
        }
        return synchronized(found) { found.toList() }
    }

    // ------------------------------------------------------------------ HTTP
    class Response(val status: Int, val body: String)

    fun request(url: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 8000): Response {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "FluxPlayer/3 UPnP/1.1 DLNADOC/1.50")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                val b = body.toByteArray(Charsets.UTF_8)
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val out = ByteArrayOutputStream()
            stream?.use { s ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BODY) throw IllegalStateException("Antwort zu groß")
                }
            }
            return Response(code, out.toString("UTF-8"))
        } finally {
            c.disconnect()
        }
    }

    private fun resolve(base: String, rel: String): String {
        if (rel.isBlank()) return ""
        return runCatching { URL(URL(base), rel.trim()).toString() }.getOrDefault("")
    }

    fun describe(location: String, timeoutMs: Int = 5000): Server {
        val r = request(location, timeoutMs = timeoutMs)
        if (r.status != 200) throw IllegalStateException("Gerätebeschreibung: HTTP ${r.status}")
        return parseDescription(r.body, location)
    }

    fun parseDescription(xml: String, location: String): Server {
        val doc = parseXml(xml)
        val base = doc.find("root")?.textOf("URLBase")?.takeIf { it.isNotBlank() } ?: location
        var dev: Node? = null
        var svc: Node? = null
        loop@ for (d in doc.findAll("device")) {
            for (s in d.child("serviceList")?.all("service") ?: emptyList()) {
                if (s.textOf("serviceType").contains("ContentDirectory", true)) { dev = d; svc = s; break@loop }
            }
        }
        if (dev == null || svc == null) throw IllegalStateException("Kein Medienserver (ContentDirectory fehlt)")
        data class Icon(val url: String, val w: Int, val png: Boolean)
        val icons = (dev.child("iconList")?.all("icon") ?: emptyList()).map {
            Icon(resolve(base, it.textOf("url")), it.textOf("width").toIntOrNull() ?: 0, it.textOf("mimetype").contains("png", true))
        }.filter { it.url.isNotEmpty() }
        fun score(i: Icon) = (if (i.w <= 256) i.w.toDouble() else 256 - (i.w - 256) / 10.0) + if (i.png) 1 else 0
        val udn = dev.textOf("UDN").ifBlank { location }
        return Server(
            id = udn.removePrefix("uuid:").removePrefix("UUID:"),
            name = dev.textOf("friendlyName").ifBlank { URL(location).host },
            model = listOf(dev.textOf("modelName"), dev.textOf("modelNumber")).filter { it.isNotBlank() }.joinToString(" "),
            manufacturer = dev.textOf("manufacturer"),
            icon = icons.maxByOrNull { score(it) }?.url ?: "",
            location = location,
            controlUrl = resolve(base, svc.textOf("controlURL")),
            serviceType = svc.textOf("serviceType").ifBlank { CONTENT_DIRECTORY }
        )
    }

    // ------------------------------------------------------------------ ContentDirectory
    fun soapEnvelope(serviceType: String, action: String, args: List<Pair<String, String>>): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$serviceType\">" + args.joinToString("") { (k, v) -> "<$k>${esc(v)}</$k>" } +
            "</u:$action></s:Body></s:Envelope>"

    data class Page(val folders: List<Folder>, val items: List<Item>, val total: Int, val returned: Int)

    fun browse(server: Server, objectId: String = "0", start: Int = 0, count: Int = 200, timeoutMs: Int = 10000): Page {
        val body = soapEnvelope(
            server.serviceType, "Browse",
            listOf("ObjectID" to objectId, "BrowseFlag" to "BrowseDirectChildren", "Filter" to "*", "StartingIndex" to "$start", "RequestedCount" to "$count", "SortCriteria" to "")
        )
        val r = request(
            server.controlUrl, "POST", body,
            mapOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"${server.serviceType}#Browse\""), timeoutMs
        )
        val doc = parseXml(r.body)
        if (r.status != 200) {
            val desc = doc.find("UPnPError")?.textOf("errorDescription").orEmpty().ifBlank { doc.find("Fault")?.textOf("faultstring").orEmpty() }
            throw IllegalStateException("Server antwortet mit Fehler ${r.status}" + if (desc.isNotBlank()) ": $desc" else "")
        }
        val resp = doc.find("BrowseResponse")
        val (folders, items) = parseDidl(resp?.textOf("Result") ?: "", server.controlUrl)
        val total = resp?.textOf("TotalMatches")?.toIntOrNull() ?: 0
        val returned = resp?.textOf("NumberReturned")?.toIntOrNull() ?: (folders.size + items.size)
        return Page(folders, items, total, returned)
    }

    fun browseAll(server: Server, objectId: String = "0", max: Int = 3000, page: Int = 200): Listing {
        val folders = ArrayList<Folder>()
        val items = ArrayList<Item>()
        var start = 0
        var total = 0
        for (guard in 0 until 100) {
            val r = browse(server, objectId, start, page)
            folders += r.folders
            items += r.items
            total = maxOf(total, r.total)
            start += r.returned
            if (r.returned <= 0 || start >= total || folders.size + items.size >= max) break
        }
        return Listing(folders, items, total, start < total)
    }

    /** „H:MM:SS.mmm“ → Sekunden */
    fun parseDuration(s: String?): Double {
        val m = Regex("^(\\d+):(\\d{1,2}):(\\d{1,2}(?:\\.\\d+)?)").find((s ?: "").trim()) ?: return 0.0
        return m.groupValues[1].toDouble() * 3600 + m.groupValues[2].toDouble() * 60 + m.groupValues[3].toDouble()
    }

    data class Res(val url: String, val proto: String, val mime: String, val converted: Boolean, val size: Long, val duration: Double, val resolution: String)

    fun parseProtocolInfo(p: String?): Triple<String, String, Boolean> {
        val parts = (p ?: "").split(':')
        return Triple(parts.getOrElse(0) { "" }.lowercase(), parts.getOrElse(2) { "" }.lowercase(), parts.drop(3).joinToString(":").contains("DLNA.ORG_CI=1", true))
    }

    /** Unverändertes Original vor umgewandelter Fassung, dann höchste Auflösung, dann größte Datei */
    fun pickResource(list: List<Res>, kind: String = "video"): Res? {
        val c = list.filter { it.url.isNotEmpty() && it.proto != "rtsp-rtp-udp" && (it.mime.startsWith("$kind/") || (it.mime.isEmpty() && kind == "video")) }
        fun px(r: Res): Long { val m = Regex("^(\\d+)x(\\d+)$").find(r.resolution) ?: return 0; return m.groupValues[1].toLong() * m.groupValues[2].toLong() }
        return c.sortedWith(compareBy<Res> { it.converted }.thenByDescending { px(it) }.thenByDescending { it.size }).firstOrNull()
    }

    private val SUB_MIME = Regex("^(text/(srt|vtt|plain|x-subrip|x-ssa|x-ass)|application/x-subrip|smi/caption|text/smi)", RegexOption.IGNORE_CASE)

    fun parseDidl(xml: String, base: String): Pair<List<Folder>, List<Item>> {
        val doc = parseXml(xml)
        val root = doc.find("DIDL-Lite") ?: doc
        val folders = ArrayList<Folder>()
        val items = ArrayList<Item>()
        for (n in root.children) {
            val title = n.textOf("title").ifBlank { "(ohne Titel)" }
            val cls = n.textOf("class")
            if (n.name == "container") {
                folders += Folder(n.attrs["id"] ?: "", title, n.attrs["childCount"]?.toIntOrNull() ?: -1)
            } else if (n.name == "item") {
                val res = n.all("res").map {
                    val (proto, mime, conv) = parseProtocolInfo(it.attrs["protocolInfo"])
                    Res(resolve(base, it.text.toString()), proto, mime, conv, it.attrs["size"]?.toLongOrNull() ?: 0, parseDuration(it.attrs["duration"]), it.attrs["resolution"] ?: "")
                }
                val kind = when {
                    cls.contains("audioItem", true) -> "audio"
                    cls.contains("imageItem", true) -> "image"
                    cls.contains("videoItem", true) -> "video"
                    res.any { it.mime.startsWith("video/") } -> "video"
                    res.any { it.mime.startsWith("audio/") } -> "audio"
                    else -> "other"
                }
                if (kind != "video" && kind != "audio") continue
                val best = pickResource(res, kind) ?: continue
                val art = n.textOf("albumArtURI").ifBlank { n.textOf("icon") }
                val subRes = res.firstOrNull { SUB_MIME.containsMatchIn(it.mime) }
                val cap = n.child("CaptionInfoEx") ?: n.child("CaptionInfo")
                items += Item(
                    id = n.attrs["id"] ?: "", title = title, kind = kind, url = best.url, mime = best.mime, size = best.size,
                    durationSec = best.duration, resolution = best.resolution, thumb = resolve(base, art),
                    subtitle = subRes?.url ?: cap?.let { resolve(base, it.text.toString()) } ?: "",
                    date = n.textOf("date"), episode = n.textOf("episodeNumber").toIntOrNull() ?: 0
                )
            }
        }
        return folders to items
    }

    // ------------------------------------------------------------------ Adresse von Hand
    // MiniDLNA 8200, Fritz!Box 49000, Jellyfin 8096, Plex 32469, Serviio 8895, Universal Media Server 5001, Gerbera 49152
    private val COMMON_PORTS = listOf(8200, 49000, 8096, 32469, 8895, 5001, 49152, 9000, 50001)
    private val COMMON_PATHS = listOf("/rootDesc.xml", "/description.xml", "/dms/description.xml", "/dlna/description.xml", "/DeviceDescription.xml", "/")

    fun manualCandidates(input: String): List<String> {
        val raw = input.trim()
        if (raw.isEmpty()) return emptyList()
        if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
            val u = URL(raw)
            if (u.path.isNotEmpty() && u.path != "/") return listOf(u.toString())
            return COMMON_PATHS.map { URL(u, it).toString() }
        }
        val host = raw.substringBefore('/')
        val hasPort = Regex("^[^:]+:\\d+$").matches(host) || Regex("^\\[[^]]+]:\\d+$").matches(host)
        val ports: List<Int?> = if (hasPort) listOf(null) else COMMON_PORTS
        return ports.flatMap { port -> COMMON_PATHS.map { p -> "http://" + (if (port != null) "$host:$port" else host) + p } }
    }

    fun describeManual(input: String, timeoutMs: Int = 2500): Server {
        val c = manualCandidates(input)
        if (c.isEmpty()) throw IllegalArgumentException("Bitte eine Adresse eingeben")
        val pool = Executors.newFixedThreadPool(6) { r -> Thread(r, "FluxPlayer-DLNA").apply { isDaemon = true } }
        var last: Throwable? = null
        try {
            for (batch in c.chunked(6)) {
                val fs = batch.map { url -> pool.submit(Callable { describe(url, timeoutMs) }) }
                for (f in fs) {
                    try { return f.get((timeoutMs + 1000).toLong(), TimeUnit.MILLISECONDS) } catch (e: Exception) { last = e.cause ?: e }
                }
            }
        } finally {
            pool.shutdownNow()
        }
        throw IllegalStateException("Unter dieser Adresse wurde kein Medienserver gefunden" + (last?.message?.let { " ($it)" } ?: ""))
    }

    // ------------------------------------------------------------------ Abspielen
    private val MIME_EXT = mapOf(
        "video/x-msvideo" to "avi", "video/avi" to "avi", "video/msvideo" to "avi", "video/divx" to "avi", "video/x-ms-wmv" to "wmv",
        "video/x-ms-asf" to "asf", "video/x-flv" to "flv", "video/x-matroska" to "mkv", "video/mpeg" to "mpg", "video/mp2t" to "ts",
        "video/vnd.dlna.mpeg-tts" to "ts", "audio/x-ms-wma" to "wma", "video/x-pn-realvideo" to "rm"
    )

    /** Endung für die Wahl der Abspiel-Methode (Server-Adressen haben oft keine) */
    fun extensionFor(mime: String, url: String): String =
        MIME_EXT[mime.lowercase().substringBefore(';').trim()] ?: com.hexotronic.fluxplayer.net.StreamResolver.extensionOf(url)
}
