package com.hexotronic.fluxplayer.party

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.MediaSubtitle
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.Discovery
import com.hexotronic.fluxplayer.lan.LanManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import com.hexotronic.fluxplayer.party.PartyProtocol as P

/**
 * „Gemeinsam schauen“ auf Android: eine Runde leiten (Gastgeber, im FluxLink-Server dieses Handys) oder bei jemandem
 * mitschauen (Gast). Hält den Zustand für die Oberfläche (Compose) und verbindet den Player.
 */
object Party {
    enum class Role { HOST, GUEST }

    data class Member(val id: String, val name: String, val platform: String, val host: Boolean, val own: Boolean, val control: Boolean,
                      val allowed: Boolean, val online: Boolean, val buffering: Boolean)
    data class ChatMsg(val n: Int, val from: String, val name: String, val text: String, val system: Boolean)
    data class Bubble(val key: Long, val msg: ChatMsg)
    data class Flying(val key: Long, val emoji: String, val name: String, val from: String, val x: Float)
    data class Nearby(val deviceId: String, val name: String, val title: String, val invite: String)
    data class View(
        val role: Role, val title: String, val hostName: String, val members: List<Member>, val allControl: Boolean, val autoWait: Boolean,
        val youId: String, val youControl: Boolean, val invite: String = "", val addresses: List<Pair<String, Boolean>> = emptyList(),
        val port: Int = 0, val mediaWeb: Boolean = false, val mediaV: Int = 0, val rttMs: Long = 0
    )
    /** Video, das der Gastgeber teilt */
    data class Source(val uri: String, val title: String, val durationSec: Double, val subtitles: List<MediaSubtitle> = emptyList())

    var view by mutableStateOf<View?>(null)
        private set
    val chat = mutableStateListOf<ChatMsg>()
    val bubbles = mutableStateListOf<Bubble>()
    val flying = mutableStateListOf<Flying>()
    var waiting by mutableStateOf<List<String>?>(null)
        private set
    var offline by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var nearby by mutableStateOf<List<Nearby>?>(null)
        private set
    /** kurzer Hinweis im Bild („Anna: Pause“) mit Zeitstempel */
    var notice by mutableStateOf<Pair<String, Long>?>(null)
        private set
    /** Chat und Reaktionen im Bild zeigen (Einstellung) */
    var overlay by mutableStateOf(true)
        private set

    fun loadPrefs(context: Context) { overlay = Prefs(context).partyOverlay }
    fun setOverlay(context: Context, on: Boolean) { Prefs(context).partyOverlay = on; overlay = on }

    /** Gast: letzter Stand des Gastgebers */
    @Volatile var state: P.State? = null
        private set
    val offsetMs: Double get() = client?.offset ?: 0.0

    private var host: PartyHost? = null
    private var client: PartyClient? = null
    /** Gastgeber: gerade geteilte Quelle (mediaId im Player) */
    @Volatile var hostSrc: String? = null
        private set
    /** Gast: Adresse des geladenen Videos */
    @Volatile var guestUrl: String? = null
        private set

    /** Gastgeber: Steuerung von Gästen auf den Player anwenden (Main-Thread) */
    @Volatile var onCommand: ((PartyHost.Command) -> Unit)? = null
    /** Gast: neues Video vom Gastgeber → neu laden (Main-Thread) */
    @Volatile var onGuestMedia: (() -> Unit)? = null
    /** Gast: Runde vorbei (Main-Thread) */
    @Volatile var onGuestEnd: ((String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "Party-IO").apply { isDaemon = true } }
    private var keySeq = 0L
    private var hostRefreshPending = false

    val active: Boolean get() = view != null
    val isHost: Boolean get() = view?.role == Role.HOST
    val isGuest: Boolean get() = view?.role == Role.GUEST

    // ------------------------------------------------------------------ Gastgeber

    /** Kann diese Quelle geteilt werden? null = ja, sonst Begründung */
    fun whyNotShareable(uri: String?): String? = when {
        uri.isNullOrBlank() -> "Öffne zuerst das Video, das ihr zusammen schauen wollt."
        guestUrl != null && uri == guestUrl -> "Du bist gerade Gast in einer Runde."
        Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(uri) ->
            if (Regex("/(cast|media|party)/").containsMatchIn(uri)) "Dieses Video kommt von einem anderen Gerät und lässt sich nicht weiter teilen." else null
        uri.startsWith("content:") || uri.startsWith("file:") || uri.startsWith("/") || uri.startsWith("nas://") || uri.startsWith("gdrive://") -> null
        else -> "Dieses Video lässt sich nicht teilen."
    }

    private fun mediaFor(src: Source): PartyHost.Media {
        val web = Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(src.uri)
        val name = nameOf(src.uri, src.title)
        val subs = src.subtitles.filter { LanManager.partyFile(it.uri, it.label) != null }.mapIndexed { i, s ->
            PartyHost.Sub(s.label, s.lang, nameOf(s.uri, "untertitel$i.srt")) { LanManager.partyFile(s.uri, s.label) ?: throw java.io.IOException("weg") }
        }
        return if (web) PartyHost.Media(src.title, name, src.durationSec, url = src.uri)
        else PartyHost.Media(src.title, name, src.durationSec, subs = subs, open = { LanManager.partyFile(src.uri, src.title) ?: throw java.io.IOException("Datei nicht lesbar") })
    }

    private fun nameOf(uri: String, fallback: String): String {
        val last = uri.substringBefore('?').substringAfterLast('/').substringAfterLast("%2F").substringAfterLast("%2f")
        val dec = P.decodeUriComponent(last) ?: last
        return dec.ifBlank { fallback }
    }

    /** Runde starten (Main-Thread); [done] bekommt die Einladung oder einen Fehler */
    fun startHost(context: Context, src: Source, playing: Boolean, posSec: Double, rate: Double, done: (Result<String>) -> Unit) {
        val why = whyNotShareable(src.uri)
        if (why != null) { done(Result.failure(IllegalStateException(why))); return }
        if (isGuest) { done(Result.failure(IllegalStateException("Du bist gerade Gast in einer Runde – erst verlassen."))); return }
        val prefs = Prefs(context)
        busy = true
        io.execute {
            val r = runCatching {
                val server = LanManager.serverForParty(context) ?: throw IllegalStateException("Netzwerk-Dienst konnte nicht starten.")
                val media = mediaFor(src)
                if (media.open != null) media.open.invoke().length // gleich prüfen, ob die Datei lesbar ist
                val h = host ?: PartyHost({ LanManager.selfName }, "android", { t -> LanManager.store.clientForToken(t)?.name }).also { host = it }
                h.listener = hostListener
                h.start(media, playing, posSec, rate, prefs.partyAllControl, prefs.partyAutoWait)
                server.party = h
                inviteFor(h, server.port)
            }
            main.post {
                busy = false
                r.onSuccess {
                    hostSrc = src.uri
                    chat.clear()
                    refreshHostView()
                }
                done(r)
            }
        }
    }

    private fun addresses(): List<Pair<String, Boolean>> {
        val all = try { Discovery.localAddresses().map { it.address } } catch (_: Exception) { emptyList() }
        val mesh = all.filter { Discovery.isMeshAddress(it) }.distinct()
        val lan = all.filter { it !in mesh && !it.startsWith("169.254.") && !it.contains(':') }.distinct()
        return mesh.map { it to true } + lan.map { it to false }
    }

    private fun inviteFor(h: PartyHost, port: Int): String {
        val list = addresses().map { it.first }.ifEmpty { listOf("127.0.0.1") }
        return P.makeInvite(list, port, h.key ?: throw IllegalStateException("Keine Runde"))
    }

    private val hostListener = object : PartyHost.Listener {
        override fun onCommand(c: PartyHost.Command) {
            main.post {
                if (c.auto && c.type == "pause") waiting = c.waiting
                else if (c.auto && c.type == "play") { waiting = null; showNotice("Alle bereit – weiter") }
                else if (c.byId != "host") showNotice("${c.byName}: ${actionText(c.type, c.pos, c.rate)}")
                onCommand?.invoke(c)
            }
        }

        override fun onEvent(ev: JSONObject) {
            val copy = JSONObject(ev.toString())
            main.post { onAnyEvent(copy) }
        }

        override fun onChanged() {
            main.post {
                if (hostRefreshPending) return@post
                hostRefreshPending = true
                main.postDelayed({ hostRefreshPending = false; refreshHostView() }, 40)
            }
        }
    }

    private fun refreshHostView() {
        val h = host
        val server = LanManager.activeServer
        if (h == null || !h.active || server == null || server.party !== h) {
            if (view?.role == Role.HOST) stopped()
            return
        }
        val invite = try { inviteFor(h, server.port) } catch (_: Exception) { "" }
        view = View(Role.HOST, h.title, LanManager.selfName, parseMembers(h.members()), h.allControl, h.autoWait, "host", true,
            invite, addresses(), server.port)
        if (chat.isEmpty()) h.chatLog().forEach { addChat(it, bubble = false) }
    }

    /** Stand des eigenen Players melden (Main-Thread, schnell) */
    fun hostUpdate(playing: Boolean?, posSec: Double?, rate: Double?, force: Boolean = false) {
        val h = host ?: return
        if (h.active) h.update(playing, posSec, rate, force)
    }

    fun hostBuffering(b: Boolean) { host?.takeIf { it.active }?.hostStatus(b) }

    /** anderes Video geteilt (nächste Folge) */
    fun setMedia(src: Source, playing: Boolean, posSec: Double, rate: Double) {
        val h = host ?: return
        if (whyNotShareable(src.uri) != null) { showNotice("Dieses Video kann nicht geteilt werden – die Gäste sehen weiter das vorige."); return }
        hostSrc = src.uri
        io.execute { runCatching { h.setMedia(mediaFor(src), playing, posSec, rate) } }
    }

    fun setAllControl(context: Context, on: Boolean) { Prefs(context).partyAllControl = on; host?.setAllControl(on) }
    fun setAutoWait(context: Context, on: Boolean) { Prefs(context).partyAutoWait = on; host?.setAutoWait(on) }
    fun setControl(id: String, on: Boolean) { host?.setControl(id, on) }
    fun kick(id: String) { host?.kick(id) }

    fun end() {
        val h = host
        if (h != null) {
            h.end()
            LanManager.activeServer?.let { if (it.party === h) it.party = null }
        }
        stopped()
        LanManager.stopIfUnused()
    }

    // ------------------------------------------------------------------ Gast

    /** Einladung annehmen (Main-Thread); danach [guestEntry] abspielen */
    fun join(context: Context, text: String, done: (Result<Unit>) -> Unit) {
        val inv = P.parseInvite(text)
        if (inv == null) { done(Result.failure(IllegalArgumentException("Das ist keine FluxPlayer-Einladung (sie sieht so aus: http://100.x.y.z:PORT/party/…)."))); return }
        if (isHost) { done(Result.failure(IllegalStateException("Du leitest gerade eine Runde – erst beenden."))); return }
        LanManager.init(context)
        client?.close()
        busy = true
        message = null
        io.execute {
            val c = PartyClient(LanManager.selfName, "android", LanManager.store.deviceId) { h, port -> LanManager.pairedTokenFor(h, port) }
            c.listener = object : PartyClient.Listener {
                override fun onEvent(ev: JSONObject) { main.post { if (client === c) onGuestEvent(c, ev) } }
                override fun onEnd(reason: String, kicked: Boolean) { main.post { if (client === c) guestEnded(if (kicked) "Du wurdest aus der Runde entfernt." else reason) } }
            }
            val r = runCatching { c.join(text) }
            main.post {
                busy = false
                r.onSuccess { hello ->
                    client = c
                    chat.clear()
                    applyHello(c, hello)
                    hello.optJSONArray("chat")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { addChat(it, bubble = false) } }
                    done(Result.success(Unit))
                }.onFailure { e -> c.close(); done(Result.failure(e)) }
            }
        }
    }

    private fun applyHello(c: PartyClient, h: JSONObject) {
        state = P.State.from(h.optJSONObject("state"))
        val media = h.optJSONObject("media") ?: JSONObject()
        val you = h.optJSONObject("you") ?: JSONObject()
        val webUrl = media.optString("url", "").takeIf { !media.isNull("url") && it.isNotEmpty() }
        view = View(Role.GUEST, media.optString("title", h.optString("title")), h.optJSONObject("host")?.optString("name") ?: "Gastgeber",
            parseMembers(h.optJSONArray("members")), h.optBoolean("allControl", true), h.optBoolean("autoWait", true),
            you.optString("id", c.id), you.optBoolean("control", true), mediaWeb = webUrl != null, mediaV = media.optInt("v"), rttMs = c.rtt)
        guestUrl = c.mediaUrl()
    }

    /** Wiedergabe-Eintrag für das Video der Runde (mit Untertiteln des Gastgebers) */
    fun guestEntry(): MediaEntry? {
        val c = client ?: return null
        val h = c.snapshot() ?: return null
        val url = c.mediaUrl() ?: return null
        val media = h.optJSONObject("media") ?: return null
        val subs = ArrayList<MediaSubtitle>()
        val arr = media.optJSONArray("subs") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val u = c.subUrl(i) ?: continue
            subs.add(MediaSubtitle(u, s.optString("label", "Untertitel") + " · vom Gastgeber", s.optString("lang", "")))
        }
        guestUrl = url
        return MediaEntry(url, media.optString("title", "Gemeinsam schauen"), subtitles = subs)
    }

    /** Startstelle für den Gast (s) */
    fun guestStartSec(): Double = P.predict(state, System.currentTimeMillis() + offsetMs.toLong())

    private fun onGuestEvent(c: PartyClient, ev: JSONObject) {
        when (ev.optString("type")) {
            "hello" -> c.snapshot()?.let { applyHello(c, it) }
            "state" -> {
                val st = P.State.from(ev.optJSONObject("state"))
                if (st != null && (state == null || st.v >= state!!.v)) state = st
                val by = ev.optJSONObject("by")
                val action = ev.optString("action")
                if (by != null && by.optString("id") != view?.youId && action in setOf("play", "pause", "seek", "rate") && st != null) {
                    showNotice("${by.optString("name")}: ${actionText(action, st.pos, st.rate)}")
                }
                onAnyEvent(ev)
            }
            "members", "rights" -> c.snapshot()?.let { applyHello(c, it) }
            "media" -> {
                c.snapshot()?.let { applyHello(c, it) }
                showNotice("Neues Video: " + (view?.title ?: ""))
                onGuestMedia?.invoke()
            }
            "offline" -> { offline = true; showNotice("Verbindung zum Gastgeber unterbrochen – verbinde neu …") }
            "online" -> { offline = false; showNotice("Wieder verbunden") }
            else -> onAnyEvent(ev)
        }
    }

    private fun guestEnded(reason: String) {
        client = null
        stopped()
        message = reason
        onGuestEnd?.invoke(reason)
    }

    /** Aktion als Gast (Main-Thread); [done] mit neuem Stand oder Fehler */
    fun act(type: String, payload: JSONObject = JSONObject(), done: (Result<JSONObject>) -> Unit = {}) {
        val c = client ?: return done(Result.failure(IllegalStateException("Keine Runde.")))
        io.execute {
            val r = runCatching { c.act(type, payload) }
            main.post {
                r.onSuccess { j -> P.State.from(j.optJSONObject("state"))?.let { st -> if (state == null || st.v >= state!!.v) state = st } }
                done(r)
            }
        }
    }

    fun leave() {
        val c = client
        client = null
        stopped()
        if (c != null) io.execute { c.leave() }
    }

    /** gerade Uhrenabgleich-Werte erneuern (alle 30 s aus dem Player) */
    fun refreshClock() {
        val c = client ?: return
        io.execute { runCatching { c.syncClock() } }
    }

    // ------------------------------------------------------------------ beide

    fun say(text: String, done: (Boolean) -> Unit = {}) {
        val t = P.cleanChat(text) ?: return done(false)
        val h = host
        if (h != null && h.active) { done(h.say(t)); return }
        act("chat", JSONObject().put("text", t)) { r -> r.exceptionOrNull()?.let { showNotice(it.message ?: "Fehler") }; done(r.isSuccess) }
    }

    fun react(emoji: String) {
        val h = host
        if (h != null && h.active) { h.react(emoji); return }
        act("react", JSONObject().put("emoji", emoji)) { r -> r.exceptionOrNull()?.let { showNotice(it.message ?: "Fehler") } }
    }

    fun loadNearby() {
        io.execute {
            val list = try { LanManager.nearbyParties().map { Nearby(it[0], it[1], it[2], it[3]) } } catch (_: Exception) { emptyList() }
            main.post { nearby = list }
        }
    }

    private fun onAnyEvent(ev: JSONObject) {
        when (ev.optString("type")) {
            "chat" -> ev.optJSONObject("msg")?.let { addChat(it, bubble = true) }
            "react" -> {
                val e = ev.optString("emoji")
                if (e in P.REACTIONS) {
                    val f = Flying(++keySeq, e, ev.optString("name"), ev.optString("from"), (Math.random() * 70).toFloat())
                    flying.add(f)
                    if (flying.size > 24) flying.removeAt(0)
                    main.postDelayed({ flying.remove(f) }, 3400)
                }
            }
            "state" -> {
                when (ev.optString("action")) {
                    "wait" -> {
                        val a = ev.optJSONArray("waiting")
                        waiting = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
                    }
                    "resume" -> { waiting = null; if (isGuest) showNotice("Alle bereit – weiter") }
                    else -> waiting = null
                }
            }
        }
    }

    private fun addChat(o: JSONObject, bubble: Boolean) {
        val m = ChatMsg(o.optInt("n"), o.optString("from"), o.optString("name"), o.optString("text"), o.optBoolean("system"))
        if (chat.any { it.n == m.n }) return
        chat.add(m)
        if (chat.size > 100) chat.removeAt(0)
        if (bubble) {
            val b = Bubble(++keySeq, m)
            bubbles.add(b)
            while (bubbles.size > 6) bubbles.removeAt(0)
            main.postDelayed({ bubbles.remove(b) }, minOf(14_000L, 6000L + m.text.length * 60L))
        }
    }

    private fun showNotice(text: String) { notice = text to System.currentTimeMillis() }

    private fun actionText(type: String, pos: Double, rate: Double) = when (type) {
        "play" -> "weiter"
        "pause" -> "Pause"
        "seek" -> "springt zu " + com.hexotronic.fluxplayer.util.Format.time((pos * 1000).toLong())
        "rate" -> "Tempo " + com.hexotronic.fluxplayer.util.Format.speed(rate.toFloat())
        else -> type
    }

    private fun parseMembers(a: JSONArray?): List<Member> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val m = a.optJSONObject(i) ?: return@mapNotNull null
            Member(m.optString("id"), m.optString("name"), m.optString("platform"), m.optBoolean("host"), m.optBoolean("own"),
                m.optBoolean("control"), m.optBoolean("allowed"), m.optBoolean("online", true), m.optBoolean("buffering"))
        }
    }

    private fun stopped() {
        view = null
        state = null
        waiting = null
        offline = false
        hostSrc = null
        guestUrl = null
        bubbles.clear()
        flying.clear()
    }
}
