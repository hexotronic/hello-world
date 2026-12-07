package com.hexotronic.fluxplayer.lan

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * FluxLink-Server (gleiches Verhalten wie desktop/src/main/lan/server.js).
 */
class FluxServer(
    private val store: PairingStore,
    private val info: () -> Info,
    private val library: LanLibrary?,
    private val callbacks: Callbacks
) {
    data class Info(val name: String, val platform: String, val version: String)

    interface Callbacks {
        /** Abspielen auf diesem Gerät; false = gerade nicht möglich. */
        fun onCast(url: String, title: String, positionMs: Long, from: PairingStore.Client): Boolean
        fun onControl(action: String, positionMs: Long, value: Double, from: PairingStore.Client)
        /** {state, title, position, duration, speed} */
        fun status(): JSONObject
        fun onPaired(client: PairingStore.Client) {}
        /** Live-Spiegelung eines anderen Geräts anzeigen; false = gerade nicht möglich. */
        fun onMirror(invite: MirrorInvite, from: PairingStore.Client): Boolean = false
        /**
         * Gegenstelle möchte diesen Bildschirm sehen und steuern. Blockiert, bis der Nutzer zugestimmt hat
         * (bis 60 s); bei Ablehnung [RemoteRefused].
         */
        fun onRemote(from: PairingStore.Client): RemoteGrant = throw RemoteRefused(501, "Fernsteuerung wird von diesem Gerät nicht unterstützt.")
        /** „Weiterschauen“: hier angefangene (und fertig gesehene) Videos für das andere Gerät */
        fun continueList(from: PairingStore.Client): List<ContinueSync.Item> = emptyList()
    }

    /** Einladung, einen Live-Stream zu zeigen; mit [input] ist Steuerung erlaubt (geteilter Bildschirm). */
    data class MirrorInvite(val url: String, val title: String, val input: String? = null, val kind: String = "mirror", val platform: String = "")
    /** [control] = Steuerung erlaubt (Eingabekanal offen), [ready] = Eingaben werden gerade wirklich ausgeführt. */
    data class RemoteGrant(val key: String, val control: Boolean, val title: String = "", val note: String = "", val ready: Boolean = control)
    class RemoteRefused(val status: Int, message: String) : Exception(message)

    private val http = MiniHttpServer(::handle)
    /** laufende Runde „Gemeinsam schauen“ (Gastgeber), sonst null */
    @Volatile var party: com.hexotronic.fluxplayer.party.PartyHost? = null
    private val shares = ConcurrentHashMap<String, LanFile>()
    private val mirrors = ConcurrentHashMap<String, MirrorHub>()
    private val fails = ConcurrentHashMap<String, LongArray>() // IP -> [Fehlversuche, gesperrt bis]
    private val random = SecureRandom()
    val port: Int get() = http.port

    fun start(bind: InetAddress? = null, ports: IntRange = LanProtocol.HTTP_PORT..LanProtocol.HTTP_PORT_MAX): Int = http.start(bind, ports)

    fun stop() = http.stop()

    /** Einzelne Datei unter /cast/<key> freigeben (für „An Gerät senden“). */
    fun share(file: LanFile): String {
        val key = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        shares[key] = file
        if (shares.size > 100) shares.keys.firstOrNull()?.let { shares.remove(it) }
        return key
    }

    fun shareUrl(key: String, host: String) = "http://$host:$port/cast/$key"

    /** Neue Live-Spiegelung; Empfänger öffnen /mirror/<key>. */
    fun createMirror(onNeedKey: () -> Unit): Pair<String, MirrorHub> {
        val key = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val hub = MirrorHub(onNeedKey)
        mirrors[key] = hub
        return key to hub
    }

    fun endMirror(key: String) {
        mirrors.remove(key)?.end()
    }

    fun mirrorUrl(key: String, host: String) = "http://$host:$port/mirror/$key"

    private fun handle(req: HttpRequest, res: HttpResponder) {
        if (req.method == "OPTIONS") {
            res.send(
                204,
                mapOf(
                    "Access-Control-Allow-Methods" to "GET, HEAD, POST, OPTIONS",
                    "Access-Control-Allow-Headers" to "Authorization, Content-Type, Range",
                    "Access-Control-Max-Age" to "600"
                ),
                ByteArray(0)
            )
            return
        }
        val p = req.path
        val get = req.method == "GET" || req.method == "HEAD"
        when {
            p == "/api/info" && req.method == "GET" -> {
                val i = info()
                res.json(
                    200,
                    JSONObject().put("flux", LanProtocol.VERSION).put("id", store.deviceId).put("name", i.name)
                        .put("platform", i.platform).put("version", i.version)
                        .put("features", JSONArray(listOf("library", "cast", "control", "mirror", "screen", "remote", "continue", "party"))).toString()
                )
                return
            }
            p == "/api/pair" && req.method == "POST" -> {
                pair(req, res)
                return
            }
            REMOTE_INPUT.matches(p) && req.method == "POST" -> {
                // Eingaben (Maus/Tastatur/Touch) für einen geteilten Bildschirm: NDJSON, lang laufend (chunked)
                val hub = mirrors[p.removePrefix("/remote/").removeSuffix("/input")]
                val sink = hub?.onInput
                if (hub == null || sink == null) {
                    error(res, 404, "Keine Fernsteuerung aktiv.")
                    return
                }
                var n = 0
                try {
                    val reader = (req.stream ?: req.body.inputStream()).bufferedReader(Charsets.UTF_8)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.length > 64 * 1024) break
                        for (ev in RemoteProtocol.eventsFromLine(line)) {
                            n++
                            try {
                                (hub.onInput ?: break)(ev)
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Gegenstelle hat getrennt
                }
                try {
                    res.json(200, JSONObject().put("ok", true).put("events", n).toString())
                } catch (_: Exception) {
                }
                return
            }
            p.startsWith("/mirror/") && p.endsWith("/key") && req.method == "POST" -> {
                // Empfänger hat Bilder verworfen und braucht ein neues Schlüsselbild (Schlüssel = Berechtigung)
                val hub = mirrors[p.removePrefix("/mirror/").removeSuffix("/key")]
                if (hub == null) {
                    error(res, 404, "Spiegelung beendet.")
                } else {
                    hub.requestKey()
                    res.json(200, JSONObject().put("ok", true).toString())
                }
                return
            }
            p.startsWith("/mirror/") && req.method == "GET" -> {
                val hub = mirrors[p.removePrefix("/mirror/")]
                if (hub == null) {
                    error(res, 404, "Spiegelung beendet.")
                } else {
                    res.open(200, mapOf("Content-Type" to "application/x-fluxmirror", "Cache-Control" to "no-store")) { out -> hub.serve(out) }
                }
                return
            }
            p.startsWith("/cast/") && get -> {
                val f = shares[p.removePrefix("/cast/")]
                if (f == null) error(res, 404, "Freigabe nicht gefunden.") else sendFile(req, res, f)
                return
            }
            p.startsWith("/party/") -> {
                // Gemeinsam schauen: der Schlüssel in der Adresse ist die Berechtigung; Kopplungs-Token = eigenes Gerät
                val bearer = req.headers["authorization"]?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
                val h = party
                if (h == null || !h.handle(req, res, bearer) { f -> sendFile(req, res, f) }) error(res, 404, "Diese Runde gibt es nicht (mehr).")
                return
            }
        }
        val token = req.headers["authorization"]?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
            ?: req.query["t"]
        val client = store.clientForToken(token)
        if (client == null) {
            error(res, 401, "Nicht gekoppelt.")
            return
        }
        when {
            p == "/api/library" && req.method == "GET" -> {
                val arr = JSONArray()
                for (it in library?.list() ?: emptyList()) {
                    arr.put(
                        JSONObject().put("id", it.id).put("title", it.title).put("size", it.size).put("mime", it.mime)
                            .put("folder", it.folder).put("modified", it.modified)
                    )
                }
                res.json(200, JSONObject().put("items", arr).toString())
            }
            p.startsWith("/media/") && get -> {
                val f = library?.open(p.removePrefix("/media/"))
                if (f == null) error(res, 404, "Datei nicht gefunden.") else sendFile(req, res, f)
            }
            p == "/api/cast" && req.method == "POST" -> {
                val b = body(req)
                val url = b.optString("url", "")
                if (!Regex("^(https?|rtsps?|rtmps?)://.+", RegexOption.IGNORE_CASE).matches(url)) {
                    error(res, 400, "Ungültige Adresse.")
                    return
                }
                val ok = callbacks.onCast(url, b.optString("title", ""), b.optLong("position", 0L), client)
                res.json(if (ok) 200 else 503, JSONObject().put("ok", ok).toString())
            }
            p == "/api/probe" && req.method == "POST" -> {
                // Erreichbarkeit prüfen: dieses Gerät ruft /api/info der Gegenstelle ab
                val url = body(req).optString("url", "")
                if (!Regex("^http://[^/\\s]+/api/info$").matches(url)) {
                    error(res, 400, "Ungültige Adresse.")
                    return
                }
                res.json(200, probe(url).toString())
            }
            p == "/api/mirror" && req.method == "POST" -> {
                val b = body(req)
                val url = b.optString("url", "")
                if (!Regex("^https?://.+", RegexOption.IGNORE_CASE).matches(url)) {
                    error(res, 400, "Ungültige Adresse.")
                    return
                }
                val input = b.optString("input", "").takeIf { it.isNotEmpty() }
                if (input != null && !INPUT_URL.matches(input)) {
                    error(res, 400, "Ungültige Adresse.")
                    return
                }
                val invite = MirrorInvite(url, b.optString("title", ""), input, if (b.optString("kind") == "screen") "screen" else "mirror", b.optString("platform", "").take(20))
                val ok = callbacks.onMirror(invite, client)
                res.json(if (ok) 200 else 503, JSONObject().put("ok", ok).toString())
            }
            p == "/api/remote" && req.method == "POST" -> {
                // Gegenstelle möchte diesen Bildschirm sehen und steuern: hier fragt das Gerät seinen Nutzer
                val g = try {
                    callbacks.onRemote(client)
                } catch (e: RemoteRefused) {
                    error(res, e.status, e.message ?: "Abgelehnt")
                    return
                }
                val host = req.local.ifBlank { "127.0.0.1" }.let { if (it.contains(':')) "[$it]" else it }
                val base = "http://$host:$port"
                res.json(200, JSONObject()
                    .put("url", "$base/mirror/${g.key}")
                    .put("input", if (g.control) "$base/remote/${g.key}/input" else JSONObject.NULL)
                    .put("platform", info().platform).put("title", g.title).put("control", g.control).put("ready", g.ready).put("note", g.note).toString())
            }
            p == "/api/control" && req.method == "POST" -> {
                val b = body(req)
                val action = b.optString("action", "")
                if (action !in ACTIONS) {
                    error(res, 400, "Unbekannte Aktion.")
                    return
                }
                callbacks.onControl(action, b.optLong("position", 0L), b.optDouble("value", Double.NaN), client)
                res.json(200, "{\"ok\":true}")
            }
            p == "/api/status" && req.method == "GET" -> res.json(200, callbacks.status().toString())
            p == "/api/party" && req.method == "GET" -> {
                // eigene Geräte: laufende Runde ohne Einladung finden
                val h = party
                val k = h?.key
                res.json(200, (if (h != null && k != null) JSONObject().put("active", true).put("key", k).put("title", h.title).put("members", h.memberCount)
                else JSONObject().put("active", false)).toString())
            }
            p == "/api/continue" && req.method == "GET" -> {
                val items = try {
                    callbacks.continueList(client)
                } catch (_: Exception) {
                    emptyList()
                }
                res.json(200, JSONObject().put("items", ContinueSync.itemsJson(items)).toString())
            }
            else -> error(res, 404, "Unbekannter Pfad.")
        }
    }

    private fun pair(req: HttpRequest, res: HttpResponder) {
        val now = System.currentTimeMillis()
        val f = fails.getOrPut(req.remote) { longArrayOf(0, 0) }
        if (f[1] > now) {
            error(res, 429, "Zu viele Fehlversuche – bitte kurz warten.")
            return
        }
        val b = body(req)
        if (!store.checkCode(b.optString("code", ""))) {
            f[0]++
            if (f[0] >= MAX_FAILS) {
                f[1] = now + LOCK_MS
                f[0] = 0
            }
            error(res, 403, "Falscher Code.")
            return
        }
        fails.remove(req.remote)
        val id = b.optString("id", "")
        val token = store.addClient(id, b.optString("name", "Gerät"), b.optString("platform", ""))
        // gegenseitig koppeln: der Anfragende schickt ein Token für sich selbst mit
        b.optJSONObject("back")?.let { back ->
            val t = back.optString("token", "")
            val port = back.optInt("port", 0)
            if (id.isNotEmpty() && Regex("^[0-9a-fA-F]{16,128}$").matches(t) && port in 1..65535) {
                val old = store.peer(id)
                val hosts = old?.let { (listOf(req.remote) + it.allHosts()).distinct().take(4) } ?: emptyList()
                store.setPeer(PairingStore.Paired(id, b.optString("name", "Gerät").take(80), b.optString("platform", ""), t, req.remote, port, hosts))
            }
        }
        store.clientForToken(token)?.let { callbacks.onPaired(it) }
        val i = info()
        res.json(200, JSONObject().put("token", token).put("id", store.deviceId).put("name", i.name).put("platform", i.platform).toString())
    }

    private fun probe(url: String): JSONObject = try {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 3000
        val ok = c.responseCode == 200 && JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).optInt("flux") == LanProtocol.VERSION
        c.disconnect()
        JSONObject().put("ok", ok)
    } catch (e: Exception) {
        JSONObject().put("ok", false).put("error", e.javaClass.simpleName)
    }

    private fun body(req: HttpRequest): JSONObject = try {
        if (req.body.isEmpty()) JSONObject() else JSONObject(String(req.body, Charsets.UTF_8))
    } catch (_: Exception) {
        JSONObject()
    }

    private fun error(res: HttpResponder, code: Int, msg: String) = res.json(code, JSONObject().put("error", msg).toString())

    private fun sendFile(req: HttpRequest, res: HttpResponder, f: LanFile) {
        val size = f.length
        val headers = mutableMapOf("Content-Type" to f.mime, "Accept-Ranges" to "bytes", "Cache-Control" to "no-store")
        var start = 0L
        var end = size - 1
        var code = 200
        val range = req.headers["range"]
        if (range != null) {
            val m = Regex("^bytes=(\\d*)-(\\d*)$").find(range.trim())
            if (m == null || (m.groupValues[1].isEmpty() && m.groupValues[2].isEmpty())) {
                res.send(416, mapOf("Content-Range" to "bytes */$size"), ByteArray(0))
                return
            }
            if (m.groupValues[1].isEmpty()) {
                start = (size - m.groupValues[2].toLong()).coerceAtLeast(0)
            } else {
                start = m.groupValues[1].toLong()
                if (m.groupValues[2].isNotEmpty()) end = minOf(size - 1, m.groupValues[2].toLong())
            }
            if (start >= size || start > end) {
                res.send(416, mapOf("Content-Range" to "bytes */$size"), ByteArray(0))
                return
            }
            code = 206
            headers["Content-Range"] = "bytes $start-$end/$size"
        }
        val length = if (size == 0L) 0L else end - start + 1
        res.stream(code, headers, length) { f.open(start) }
    }

    companion object {
        val ACTIONS = setOf("play", "pause", "toggle", "seek", "stop", "volume")
        val REMOTE_INPUT = Regex("^/remote/[0-9a-f]{32}/input$")
        val INPUT_URL = Regex("^http://[^/\\s]+/remote/[0-9a-f]{32}/input$")
        const val MAX_FAILS = 5
        const val LOCK_MS = 30_000L
    }
}
