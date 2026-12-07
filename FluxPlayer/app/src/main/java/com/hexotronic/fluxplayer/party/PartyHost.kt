package com.hexotronic.fluxplayer.party

import com.hexotronic.fluxplayer.lan.HttpRequest
import com.hexotronic.fluxplayer.lan.HttpResponder
import com.hexotronic.fluxplayer.lan.LanFile
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import com.hexotronic.fluxplayer.party.PartyProtocol as P

/**
 * „Gemeinsam schauen“: Gastgeber einer Runde im FluxLink-Server dieses Geräts (gleiches Verhalten wie
 * desktop/src/main/party/index.js, Kreuztest: PartyTest). Gäste verbinden sich direkt (Heimnetz oder Meshnet/Tailscale);
 * wer die Einladung hat, sieht nur dieses eine Video. HTTP unter /party/<Schlüssel>/…: join, events (Server-Sent Events),
 * act, time, media/<Name>, sub/<n>.
 *
 * Der [Listener] wird unter der internen Sperre aufgerufen und darf nicht blockieren (nur weiterreichen).
 */
class PartyHost(
    private val hostName: () -> String,
    private val platform: String,
    /** Kopplungs-Token → Name des eigenen Geräts (null = fremd) */
    private val isPaired: (String) -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis
) {
    interface Listener {
        /** Steuerung von Gästen (oder Warten bei Puffern) für den eigenen Player */
        fun onCommand(c: Command) {}
        /** jedes an Gäste verteilte Ereignis (auch für die eigene Oberfläche: Chat, Reaktionen) */
        fun onEvent(ev: JSONObject) {}
        /** Mitglieder, Rechte oder Zustand geändert */
        fun onChanged() {}
    }

    data class Command(val type: String, val pos: Double, val rate: Double, val byId: String, val byName: String, val auto: Boolean = false, val waiting: List<String> = emptyList())

    /** Geteiltes Video: Inhalt über [open] (Datei, NAS, Drive) oder direkt aus dem Internet ([url]) */
    class Media(val title: String, val name: String, val duration: Double = 0.0, val url: String? = null, val subs: List<Sub> = emptyList(), val open: (() -> LanFile)? = null)
    class Sub(val label: String, val lang: String, val name: String, val open: () -> LanFile)

    private class Stream {
        val queue = LinkedBlockingQueue<String>()
        fun send(s: String) { queue.offer(s) }
        fun end() { queue.offer(END) }
    }

    private class Member(val id: String, val device: String) {
        var token = ""
        var name = ""
        var platform = ""
        var own = false
        var ip = ""
        var lastSeen = 0L
        val streams = LinkedHashSet<Stream>()
        var buffering = false
        var bufSince = 0L
        var skipUntil = 0L
        var control = false
        val chatTimes = ArrayDeque<Long>()
        val reactTimes = ArrayDeque<Long>()
    }

    @Volatile var listener: Listener? = null
    @Volatile var key: String? = null
        private set
    val active: Boolean get() = key != null

    private val lock = Any()
    private val random = SecureRandom()
    private val members = LinkedHashMap<String, Member>()
    private val tokens = HashMap<String, String>()
    private val banned = HashSet<String>()
    private val chat = ArrayList<JSONObject>()
    private var seq = 0
    var allControl = true
        private set
    var autoWait = true
        private set
    private var hostBuffering = false
    private var hostSince = 0L
    private var hostSkipUntil = 0L
    private var autoPaused = false
    private val waiting = LinkedHashSet<String>()
    private var mediaV = 0
    private var media = Media("Video", "video")
    var state = P.State(0, false, 0.0, 1.0, 0L)
        private set
    private var timer: Thread? = null

    private fun hex(n: Int) = ByteArray(n).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- Runde

    /** Runde starten; gibt den Schlüssel zurück */
    fun start(m: Media, playing: Boolean, pos: Double, rate: Double, allControl: Boolean = true, autoWait: Boolean = true): String = synchronized(lock) {
        if (key != null) end("Neue Runde")
        val k = hex(16)
        key = k
        members.clear(); tokens.clear(); banned.clear(); chat.clear(); waiting.clear()
        seq = 0
        this.allControl = allControl
        this.autoWait = autoWait
        hostBuffering = false; hostSince = 0; hostSkipUntil = 0; autoPaused = false
        mediaV = 0
        state = P.State(0, playing, pos.coerceAtLeast(0.0), if (rate > 0) rate else 1.0, now())
        setMediaInternal(m)
        val t = Thread({
            while (key == k) {
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    break
                }
                synchronized(lock) { if (key == k) tick() }
            }
        }, "Party-Takt").apply { isDaemon = true }
        timer = t
        t.start()
        changed()
        k
    }

    fun end(reason: String = "Der Gastgeber hat die Runde beendet") = synchronized(lock) {
        if (key == null) return@synchronized
        broadcast(JSONObject().put("type", "end").put("reason", reason))
        for (m in members.values) for (s in m.streams) s.end()
        timer?.interrupt()
        timer = null
        key = null
        members.clear(); tokens.clear()
        changed()
    }

    private fun setMediaInternal(m: Media) {
        media = Media(m.title.take(200).ifEmpty { "Video" }, P.cleanName(m.name.ifEmpty { m.title }, "video").replace(Regex("[\\\\/]"), "_").take(120),
            m.duration.takeIf { it.isFinite() && it > 0 } ?: 0.0, m.url?.takeIf { Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(it) },
            m.subs.take(20).map { Sub(it.label.take(60).ifEmpty { "Untertitel" }, it.lang.take(20), it.name.ifEmpty { "untertitel.srt" }, it.open) }, m.open)
        mediaV++
    }

    /** anderes Video (z. B. nächste Folge): alle laden neu */
    fun setMedia(m: Media, playing: Boolean, pos: Double, rate: Double) = synchronized(lock) {
        if (key == null) return@synchronized
        setMediaInternal(m)
        autoPaused = false
        waiting.clear()
        state = P.State(state.v + 1, playing, pos.coerceAtLeast(0.0), if (rate > 0) rate else 1.0, now())
        broadcast(JSONObject().put("type", "media").put("media", mediaInfo()).put("state", state.toJson()))
        changed()
    }

    val title: String get() = media.title
    val memberCount: Int get() = synchronized(lock) { members.size + 1 }

    private fun mediaInfo(): JSONObject {
        val subs = JSONArray()
        media.subs.forEachIndexed { i, s -> subs.put(JSONObject().put("i", i).put("label", s.label).put("lang", s.lang).put("name", s.name)) }
        return JSONObject().put("v", mediaV).put("title", media.title).put("name", media.name).put("duration", media.duration)
            .put("url", media.url ?: JSONObject.NULL).put("subs", subs)
    }

    fun predicted(): Double = P.predict(state, now())

    /**
     * Zustand vom eigenen Player. Kleine Abweichungen (Ruckler) werden nicht verteilt ([force]: schon ab 0,05 s, z. B. nach
     * einem Sprung). Gibt true zurück, wenn verteilt wurde.
     */
    fun update(playing: Boolean?, pos: Double?, rate: Double?, force: Boolean = false, byId: String = "host", byName: String? = null): Boolean = synchronized(lock) {
        if (key == null) return@synchronized false
        val pl = playing ?: state.playing
        val r = rate?.takeIf { it > 0 && it.isFinite() } ?: state.rate
        val p = pos?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: predicted()
        val drift = Math.abs(p - predicted())
        if (pl == state.playing && Math.abs(r - state.rate) < 0.001 && drift < (if (force) 0.05 else 0.5)) return@synchronized false
        val action = if (pl != state.playing) (if (pl) "play" else "pause") else if (Math.abs(r - state.rate) >= 0.001) "rate" else "seek"
        if (action == "play" && autoPaused) skipWaiting()
        if (action == "play" || action == "pause") { autoPaused = false; waiting.clear() }
        state = P.State(state.v + 1, pl, p, r, now())
        broadcast(JSONObject().put("type", "state").put("state", state.toJson()).put("action", action)
            .put("by", JSONObject().put("id", byId).put("name", byName ?: name())))
        changed()
        true
    }

    private fun name() = P.cleanName(hostName(), "Gastgeber")

    // ---------------------------------------------------------------- Mitglieder & Rechte

    private fun canControl(m: Member?) = m == null || allControl || m.control

    private fun memberList(): JSONArray {
        val out = JSONArray()
        out.put(JSONObject().put("id", "host").put("name", name()).put("platform", platform).put("host", true).put("own", true)
            .put("control", true).put("online", true).put("buffering", hostBuffering))
        for (m in members.values) {
            out.put(JSONObject().put("id", m.id).put("name", m.name).put("platform", m.platform).put("host", false).put("own", m.own)
                .put("control", canControl(m)).put("allowed", m.control).put("online", m.streams.isNotEmpty()).put("buffering", m.buffering))
        }
        return out
    }

    /** für die eigene Oberfläche */
    fun members(): JSONArray = synchronized(lock) { memberList() }
    fun chatLog(): List<JSONObject> = synchronized(lock) { chat.toList() }
    fun waitingNames(): List<String> = synchronized(lock) { waiting.map { id -> if (id == "host") name() else members[id]?.name ?: "?" } }

    fun setAllControl(on: Boolean) = synchronized(lock) {
        if (key == null) return@synchronized
        allControl = on
        broadcast(JSONObject().put("type", "rights").put("allControl", allControl))
        sendMembers()
    }

    fun setControl(id: String, on: Boolean) = synchronized(lock) {
        val m = members[id] ?: return@synchronized
        m.control = on
        sendMembers()
    }

    fun setAutoWait(on: Boolean) = synchronized(lock) {
        if (key == null) return@synchronized
        autoWait = on
        if (!on && autoPaused) resume()
        broadcast(JSONObject().put("type", "rights").put("allControl", allControl).put("autoWait", autoWait))
        changed()
    }

    fun kick(id: String) = synchronized(lock) {
        val m = members[id] ?: return@synchronized
        if (m.ip.isNotEmpty()) banned.add(m.ip)
        for (s in m.streams) {
            s.send(JSONObject().put("type", "kicked").put("reason", "Du wurdest aus der Runde entfernt.").toString())
            s.end()
        }
        remove(m, "entfernt")
    }

    private fun remove(m: Member, why: String) {
        members.remove(m.id)
        tokens.remove(m.token)
        waiting.remove(m.id)
        system(if (why == "entfernt") "${m.name} wurde entfernt" else "${m.name} ist gegangen")
        sendMembers()
        checkResume()
    }

    private fun sendMembers() {
        broadcast(JSONObject().put("type", "members").put("members", memberList()).put("allControl", allControl))
        changed()
    }

    // ---------------------------------------------------------------- Chat & Reaktionen

    private fun system(text: String) = chat("sys", "", text, true)

    private fun chat(fromId: String, fromName: String, text: String, system: Boolean = false): JSONObject {
        val msg = JSONObject().put("n", ++seq).put("from", fromId).put("name", fromName).put("text", text).put("at", now()).put("system", system)
        chat.add(msg)
        if (chat.size > 100) chat.removeAt(0)
        broadcast(JSONObject().put("type", "chat").put("msg", msg))
        changed()
        return msg
    }

    /** Nachricht vom Gastgeber */
    fun say(text: String): Boolean = synchronized(lock) {
        val t = P.cleanChat(text) ?: return@synchronized false
        if (key == null) return@synchronized false
        chat("host", name(), t)
        true
    }

    fun react(emoji: String): Boolean = synchronized(lock) {
        if (key == null || emoji !in P.REACTIONS) return@synchronized false
        broadcast(JSONObject().put("type", "react").put("from", "host").put("name", name()).put("emoji", emoji).put("at", now()))
        true
    }

    // ---------------------------------------------------------------- Warten auf alle (Puffern)

    fun hostStatus(buffering: Boolean) = synchronized(lock) {
        if (key == null) return@synchronized
        if (buffering != hostBuffering) { hostBuffering = buffering; hostSince = now() }
        if (!buffering) checkResume()
    }

    private fun tick() {
        val t = now()
        for (m in members.values.toList()) if (m.streams.isEmpty() && t - m.lastSeen > GONE_MS) remove(m, "weg")
        if (!autoWait || !state.playing) return
        val slow = members.values.filter { it.buffering && it.streams.isNotEmpty() && t - it.bufSince >= WAIT_MS && t > it.skipUntil }
        val hostSlow = hostBuffering && t - hostSince >= WAIT_MS && t > hostSkipUntil
        if (slow.isEmpty() && !hostSlow) return
        val pos = predicted()
        autoPaused = true
        waiting.clear()
        slow.forEach { waiting.add(it.id) }
        if (hostSlow) waiting.add("host")
        val names = slow.map { it.name } + if (hostSlow) listOf(name()) else emptyList()
        state = P.State(state.v + 1, false, pos, state.rate, t)
        broadcast(JSONObject().put("type", "state").put("state", state.toJson()).put("action", "wait").put("waiting", JSONArray(names))
            .put("by", JSONObject().put("id", "host").put("name", name())))
        listener?.onCommand(Command("pause", pos, state.rate, "host", name(), auto = true, waiting = names))
        changed()
    }

    private fun skipWaiting() {
        for (id in waiting) {
            val w = members[id]
            if (w != null) w.skipUntil = now() + OVERRIDE_MS else if (id == "host") hostSkipUntil = now() + OVERRIDE_MS
        }
    }

    private fun checkResume() {
        if (!autoPaused) return
        for (id in waiting) {
            if (id == "host") {
                if (hostBuffering) return
                continue
            }
            val m = members[id]
            if (m != null && m.buffering && m.streams.isNotEmpty()) return
        }
        resume()
    }

    private fun resume() {
        autoPaused = false
        waiting.clear()
        state = P.State(state.v + 1, true, state.pos, state.rate, now())
        broadcast(JSONObject().put("type", "state").put("state", state.toJson()).put("action", "resume").put("by", JSONObject().put("id", "host").put("name", name())))
        listener?.onCommand(Command("play", state.pos, state.rate, "host", name(), auto = true))
        changed()
    }

    // ---------------------------------------------------------------- Verteilen

    private fun broadcast(ev: JSONObject) {
        val s = ev.toString()
        for (m in members.values) for (st in m.streams) st.send(s)
        listener?.onEvent(ev)
    }

    private fun changed() { listener?.onChanged() }

    /** alles, was ein Gast beim (Wieder-)Verbinden braucht */
    private fun snapshot(m: Member?): JSONObject {
        val you = if (m != null) JSONObject().put("id", m.id).put("name", m.name).put("own", m.own).put("control", canControl(m))
        else JSONObject().put("id", "host").put("name", name()).put("own", true).put("control", true)
        return JSONObject().put("type", "hello").put("proto", P.PROTO).put("title", media.title)
            .put("host", JSONObject().put("name", name()).put("platform", platform)).put("you", you)
            .put("allControl", allControl).put("autoWait", autoWait).put("members", memberList()).put("state", state.toJson())
            .put("media", mediaInfo()).put("chat", JSONArray(chat.takeLast(50))).put("now", now())
    }

    // ---------------------------------------------------------------- HTTP

    /**
     * Anfragen unter /party/… (vom FluxLink-Server). [bearer]: Kopplungs-Token, falls mitgeschickt (eigenes Gerät);
     * [send] schickt eine Datei mit Range-Unterstützung. Rückgabe false = nicht zuständig (falscher Pfad).
     */
    fun handle(req: HttpRequest, res: HttpResponder, bearer: String?, send: (LanFile) -> Unit): Boolean {
        val m = ROUTE.matchEntire(req.path) ?: return false
        val k = key
        if (k == null || m.groupValues[1] != k) {
            json(res, 404, JSONObject().put("error", "Diese Runde gibt es nicht (mehr)."))
            return true
        }
        val what = m.groupValues[2]
        val get = req.method == "GET" || req.method == "HEAD"
        if (what.isEmpty() && req.method == "GET") {
            if (req.headers["accept"]?.contains("text/html") == true) invitePage(req, res)
            else json(res, 200, JSONObject().put("flux", 1).put("party", P.PROTO).put("title", media.title).put("host", name()).put("members", memberCount))
            return true
        }
        if (what == "time") {
            json(res, 200, JSONObject().put("t", now()))
            return true
        }
        if (what == "join" && req.method == "POST") {
            join(req, res, bearer)
            return true
        }
        val mem = synchronized(lock) { tokens[req.query["m"] ?: ""]?.let { members[it] }?.also { it.lastSeen = now() } }
        if (mem == null) {
            json(res, 403, JSONObject().put("error", "Nicht in dieser Runde (Einladung erneut öffnen)."))
            return true
        }
        when {
            what == "events" && req.method == "GET" -> eventStream(res, mem)
            what == "act" && req.method == "POST" -> act(req, res, mem)
            what == "media" && get -> {
                val open = media.open
                if (open == null) json(res, 409, JSONObject().put("error", "Das Video kommt direkt aus dem Internet.").put("url", media.url ?: ""))
                else {
                    val f = try { open() } catch (e: Exception) { null }
                    if (f == null) json(res, 404, JSONObject().put("error", "Video nicht erreichbar.")) else send(f)
                }
            }
            what == "sub" && get -> {
                val s = m.groupValues[3].toIntOrNull()?.let { media.subs.getOrNull(it) }
                val f = s?.let { try { it.open() } catch (_: Exception) { null } }
                if (f == null) json(res, 404, JSONObject().put("error", "Untertitel nicht gefunden.")) else send(f)
            }
            else -> json(res, 405, JSONObject().put("error", "Nicht erlaubt."))
        }
        return true
    }

    private fun body(req: HttpRequest): JSONObject = try {
        if (req.body.isEmpty()) JSONObject() else JSONObject(String(req.body, Charsets.UTF_8))
    } catch (_: Exception) {
        JSONObject()
    }

    private fun join(req: HttpRequest, res: HttpResponder, bearer: String?) {
        val b = body(req)
        val paired = bearer?.let { isPaired(it) }
        val out: Pair<Int, JSONObject> = synchronized(lock) {
            if (req.remote in banned) return@synchronized 403 to JSONObject().put("error", "Du wurdest aus dieser Runde entfernt.")
            if (members.size + 1 >= P.MAX_MEMBERS) return@synchronized 403 to JSONObject().put("error", "Die Runde ist voll.")
            // dasselbe Gerät kommt wieder (z. B. nach Neustart der App): alten Platz übernehmen
            val device = b.optString("device", "").takeIf { Regex("^[\\w-]{8,64}$").matches(it) } ?: ""
            var mem = if (device.isNotEmpty()) members.values.firstOrNull { it.device == device } else null
            if (mem != null) {
                tokens.remove(mem.token)
                for (s in mem.streams) s.end()
                mem.streams.clear()
            } else {
                mem = Member(hex(6), device).also { it.control = paired != null }
                members[mem.id] = mem
            }
            mem.token = hex(16)
            mem.name = P.cleanName(b.optString("name", ""), paired ?: "Gast")
            mem.platform = b.optString("platform", "").take(20)
            mem.own = paired != null
            mem.ip = req.remote
            mem.lastSeen = now()
            tokens[mem.token] = mem.id
            system("${mem.name} ist dabei")
            sendMembers()
            200 to JSONObject().put("member", mem.token).put("id", mem.id).put("hello", snapshot(mem))
        }
        json(res, out.first, out.second)
    }

    private fun eventStream(res: HttpResponder, mem: Member) {
        val st = Stream()
        synchronized(lock) {
            st.send(snapshot(mem).toString())
            mem.streams.add(st)
            if (mem.streams.size == 1) sendMembers()
        }
        try {
            res.open(200, mapOf("Content-Type" to "text/event-stream; charset=utf-8", "Cache-Control" to "no-store", "X-Accel-Buffering" to "no")) { out ->
                out.write(": FluxPlayer\n\n".toByteArray())
                out.flush()
                while (true) {
                    val msg = st.queue.poll(PING_MS, TimeUnit.MILLISECONDS)
                    if (msg === END) break
                    out.write((if (msg == null) ": ping\n\n" else "data: $msg\n\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        } catch (_: Exception) {
            // Gast hat getrennt
        } finally {
            synchronized(lock) {
                mem.streams.remove(st)
                mem.lastSeen = now()
                if (mem.streams.isEmpty() && members.containsKey(mem.id)) {
                    sendMembers()
                    checkResume()
                }
            }
        }
    }

    private fun rateOk(list: ArrayDeque<Long>, n: Int, ms: Long): Boolean {
        val t = now()
        while (list.isNotEmpty() && t - list.first() > ms) list.removeFirst()
        if (list.size >= n) return false
        list.addLast(t)
        return true
    }

    private fun act(req: HttpRequest, res: HttpResponder, mem: Member) {
        val b = body(req)
        var command: Command? = null
        val out: Pair<Int, JSONObject> = synchronized(lock) {
            val by = JSONObject().put("id", mem.id).put("name", mem.name)
            when (val type = b.optString("type", "")) {
                "play", "pause", "seek", "rate" -> {
                    if (!canControl(mem)) return@synchronized 403 to JSONObject().put("error", "Nur der Gastgeber steuert gerade.")
                    val pred = predicted()
                    var pos = if (b.has("pos")) b.optDouble("pos", Double.NaN) else Double.NaN
                    if (type == "seek") {
                        if (!pos.isFinite() || pos < 0) return@synchronized 400 to JSONObject().put("error", "Ungültige Stelle.")
                        if (media.duration > 0) pos = minOf(pos, media.duration)
                    } else if (!pos.isFinite() || Math.abs(pos - pred) > 3) pos = pred
                    var rate = state.rate
                    if (type == "rate") {
                        rate = b.optDouble("rate", Double.NaN)
                        if (!(rate >= 0.25 && rate <= 4)) return@synchronized 400 to JSONObject().put("error", "Ungültiges Tempo.")
                    }
                    val playing = when (type) { "play" -> true; "pause" -> false; else -> state.playing }
                    if (type == "play" && autoPaused) skipWaiting()
                    autoPaused = false
                    waiting.clear()
                    state = P.State(state.v + 1, playing, pos, rate, now())
                    broadcast(JSONObject().put("type", "state").put("state", state.toJson()).put("action", type).put("by", by))
                    command = Command(type, pos, rate, mem.id, mem.name)
                    changed()
                    200 to JSONObject().put("ok", true).put("state", state.toJson())
                }
                "chat" -> {
                    val t = P.cleanChat(b.optString("text", "")) ?: return@synchronized 400 to JSONObject().put("error", "Leere Nachricht.")
                    if (!rateOk(mem.chatTimes, 8, 10_000)) return@synchronized 429 to JSONObject().put("error", "Bitte etwas langsamer schreiben.")
                    val msg = chat(mem.id, mem.name, t)
                    200 to JSONObject().put("ok", true).put("n", msg.getInt("n"))
                }
                "react" -> {
                    val e = b.optString("emoji", "")
                    if (e !in P.REACTIONS) return@synchronized 400 to JSONObject().put("error", "Unbekannte Reaktion.")
                    if (!rateOk(mem.reactTimes, 12, 5_000)) return@synchronized 429 to JSONObject().put("error", "Zu viele Reaktionen.")
                    broadcast(JSONObject().put("type", "react").put("from", mem.id).put("name", mem.name).put("emoji", e).put("at", now()))
                    200 to JSONObject().put("ok", true)
                }
                "status" -> {
                    val buf = b.optBoolean("buffering", false)
                    if (buf != mem.buffering) {
                        mem.buffering = buf
                        mem.bufSince = now()
                        sendMembers()
                        if (!buf) checkResume()
                    }
                    200 to JSONObject().put("ok", true)
                }
                "leave" -> {
                    remove(mem, "weg")
                    for (s in mem.streams) s.end()
                    200 to JSONObject().put("ok", true)
                }
                else -> 400 to JSONObject().put("error", "Unbekannte Aktion.")
            }
        }
        command?.let { listener?.onCommand(it) }
        json(res, out.first, out.second)
    }

    private fun invitePage(req: HttpRequest, res: HttpResponder) {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val host = req.headers["host"]?.takeIf { Regex("^[A-Za-z0-9.:\\[\\]-]{1,300}$").matches(it) } ?: (req.local + ":0")
        val link = "http://$host${req.path}"
        val html = """<!doctype html><html lang="de"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Gemeinsam schauen – FluxPlayer</title>
<body style="font:16px system-ui,sans-serif;background:#111;color:#eee;max-width:560px;margin:40px auto;padding:0 16px;line-height:1.5">
<h2>🎬 Einladung zu „${esc(media.title)}“</h2><p>${esc(name())} lädt dich zum gemeinsamen Schauen ein.</p>
<ol><li>FluxPlayer öffnen (Windows oder Android).</li><li>„Gemeinsam schauen → Einladung einfügen“ wählen.</li><li>Diesen Link einfügen:</li></ol>
<p><input readonly value="${esc(link)}" style="width:100%;padding:10px;border-radius:8px;border:1px solid #444;background:#222;color:#eee" onclick="this.select()"></p>
<p style="color:#aaa;font-size:14px">Die Verbindung läuft direkt zu ${esc(name())} (Heimnetz oder Meshnet/Tailscale), ohne fremden Server.</p></body></html>"""
        res.send(200, mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store"), html.toByteArray(Charsets.UTF_8))
    }

    private fun json(res: HttpResponder, code: Int, o: JSONObject) = res.json(code, o.toString())

    companion object {
        /** so lange darf jemand puffern, bevor alle warten */
        const val WAIT_MS = 2000L
        /** nach „trotzdem weiter“ nicht gleich wieder warten */
        const val OVERRIDE_MS = 20_000L
        /** ohne Verbindung so lange → gilt als gegangen */
        const val GONE_MS = 45_000L
        const val PING_MS = 15_000L
        private val END = String(charArrayOf('\u0000'))
        val ROUTE = Regex("^/party/([0-9a-f]{32})(?:/(join|events|act|time|media|sub)(?:/([^/]*))?(?:/[^/]*)?)?/?$")
    }
}
