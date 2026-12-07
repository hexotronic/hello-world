package com.hexotronic.fluxplayer.party

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * „Gemeinsam schauen“ – gemeinsame Regeln für Gastgeber und Gäste. Gleiches Verhalten wie
 * desktop/src/renderer/player/party-protocol.js (Abgleichstest: PartyTest).
 */
object PartyProtocol {
    const val PROTO = 1
    /** erlaubte Reaktionen (kleine feste Auswahl) */
    val REACTIONS = listOf("👍", "😂", "😮", "😢", "❤️", "🔥", "👏", "🎉")
    const val MAX_MEMBERS = 16
    const val MAX_CHAT = 500
    const val MAX_NAME = 40
    val KEY_RE = Regex("^[0-9a-f]{32}$")

    data class Invite(val hosts: List<String>, val port: Int, val key: String)

    /** Wiedergabe beim Gastgeber: Position [pos] (s) zum Zeitpunkt [at] (ms, Uhr des Gastgebers) */
    data class State(val v: Int, val playing: Boolean, val pos: Double, val rate: Double, val at: Long) {
        fun toJson(): JSONObject = JSONObject().put("v", v).put("playing", playing).put("pos", pos).put("rate", rate).put("at", at)

        companion object {
            fun from(o: JSONObject?): State? = o?.let {
                State(it.optInt("v", 0), it.optBoolean("playing", false), it.optDouble("pos", 0.0).takeIf { p -> p.isFinite() } ?: 0.0,
                    it.optDouble("rate", 1.0).takeIf { r -> r.isFinite() && r > 0 } ?: 1.0, it.optLong("at", 0L))
            }
        }
    }

    /** Abgleich: springen ([seek] in s) oder Tempo leicht anpassen */
    data class Advice(val seek: Double?, val rate: Double)

    data class ClockSample(val t0: Long, val server: Long, val t1: Long)
    data class Clock(val rtt: Long, val offset: Double)

    private val HOST_NAME = Regex("^[A-Za-z0-9.-]{1,253}$")
    private val HOST_V6 = Regex("^\\[[0-9A-Fa-f:.]{2,45}]$")
    private val MESH = Regex("^100\\.(\\d+)\\.\\d+\\.\\d+$")
    private val INVITE = Regex("https?://(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.-]+):(\\d{1,5})/party/([0-9a-f]{32})/?(#\\S*)?")
    private val ALT = Regex("[#&]alt=([^&\\s]*)")
    /** Steuerzeichen und Richtungs-Steuerzeichen (Text-Umkehr) */
    private val NAME_BAD = Regex("[\\u0000-\\u001f\\u007f\\u202a-\\u202e\\u2066-\\u2069]")
    private val CHAT_BAD = Regex("[\\u0000-\\u0009\\u000b-\\u001f\\u007f\\u202a-\\u202e\\u2066-\\u2069]")
    /** Leerraum wie in JavaScript (\s) */
    private const val JS_SPACE = "\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"
    private val SPACES = Regex("[$JS_SPACE]+")
    private val TRIM = Regex("^[$JS_SPACE]+|[$JS_SPACE]+$")

    /** Adresse eines Gastgebers: IPv4, Name oder [IPv6] – keine Pfade, Zugangsdaten o. Ä. */
    fun validHost(h: String?): Boolean = h != null && (HOST_NAME.matches(h) || HOST_V6.matches(h))

    /** Tailscale und NordVPN-Meshnet nutzen 100.64.0.0/10 */
    fun isMeshAddress(h: String?): Boolean {
        val m = MESH.matchEntire(h ?: "") ?: return false
        val n = m.groupValues[1].toIntOrNull() ?: return false
        return n in 64..127
    }

    /** Einladung: http://<Adresse>:<Port>/party/<Schlüssel>#alt=<weitere Adressen>; Meshnet/Tailscale zuerst */
    fun makeInvite(hosts: List<String>, port: Int, key: String): String {
        val list = hosts.filter(::validHost).distinct().sortedBy { if (isMeshAddress(it)) 0 else 1 }
        require(list.isNotEmpty()) { "Keine Netzwerk-Adresse für die Einladung" }
        require(KEY_RE.matches(key)) { "Ungültiger Schlüssel" }
        require(port in 1..65535) { "Ungültiger Port" }
        return "http://${list[0]}:$port/party/$key" + if (list.size > 1) "#alt=" + list.subList(1, minOf(6, list.size)).joinToString(",") else ""
    }

    /** Einladung (auch mitten in einem Text) → [Invite]; null, wenn keine darin steht */
    fun parseInvite(text: String?): Invite? {
        val m = INVITE.find(text ?: "") ?: return null
        val port = m.groupValues[2].toIntOrNull() ?: return null
        if (port !in 1..65535 || !validHost(m.groupValues[1])) return null
        val hosts = mutableListOf(m.groupValues[1])
        val alt = ALT.find(m.groupValues[4])
        val altText = alt?.let { decodeUriComponent(it.groupValues[1]) } ?: ""
        for (h in altText.split(',')) if (validHost(h) && h !in hosts) hosts.add(h)
        return Invite(hosts.take(6), port, m.groupValues[3])
    }

    /** decodeURIComponent: %-Folgen als UTF-8; kaputte Folge → null (wie der Fehler in JavaScript) */
    fun decodeUriComponent(s: String): String? {
        if ('%' !in s) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '%') {
                out.append(c)
                i++
                continue
            }
            val bytes = ByteArrayOutputStream()
            while (i < s.length && s[i] == '%') {
                if (i + 3 > s.length) return null
                val hex = s.substring(i + 1, i + 3)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                bytes.write(hex.toInt(16))
                i += 3
            }
            val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            try {
                out.append(dec.decode(ByteBuffer.wrap(bytes.toByteArray())))
            } catch (_: Exception) {
                return null
            }
        }
        return out.toString()
    }

    /** Stand beim Gastgeber zur Zeit [hostNow] (ms) */
    fun predict(state: State?, hostNow: Long): Double {
        if (state == null) return 0.0
        if (!state.playing) return state.pos
        val at = if (state.at != 0L) state.at else hostNow
        return state.pos + maxOf(0L, hostNow - at) / 1000.0 * state.rate
    }

    /**
     * Abgleich eines Gastes: Soll [expected] und Ist [actual] in Sekunden. Kleine Abweichung → Tempo ganz leicht anpassen
     * (unhörbar), große → springen.
     */
    fun syncAdvice(expected: Double, actual: Double, playing: Boolean, rate: Double): Advice {
        val base = if (rate.isFinite() && rate != 0.0) rate else 1.0
        val diff = expected - actual
        if (!playing) return Advice(if (Math.abs(diff) > 0.25) expected else null, base)
        if (Math.abs(diff) > 1.5) return Advice(expected, base)
        if (Math.abs(diff) <= 0.08) return Advice(null, base)
        val r = base * (1 + (diff / 2).coerceIn(-0.08, 0.08))
        return Advice(null, Math.round(r * 1000) / 1000.0)
    }

    /** Uhrenabgleich (wie NTP): Versatz Gastgeber − lokal aus der Probe mit der kürzesten Laufzeit */
    fun clockOffset(samples: List<ClockSample>): Clock? {
        var best: Clock? = null
        for (s in samples) {
            val rtt = s.t1 - s.t0
            if (rtt < 0) continue
            if (best == null || rtt < best.rtt) best = Clock(rtt, s.server - (s.t0 + s.t1) / 2.0)
        }
        return best
    }

    private fun jsTrim(s: String) = TRIM.replace(s, "")

    /** Name säubern: keine Steuerzeichen, gekürzt */
    fun cleanName(s: String?, fallback: String? = null): String {
        val t = jsTrim(SPACES.replace(NAME_BAD.replace(s ?: "", ""), " ")).take(MAX_NAME)
        return t.ifEmpty { fallback?.ifEmpty { null } ?: "Gast" }
    }

    /** Chat-Text säubern (Zeilenumbrüche erlaubt, höchstens 500 Zeichen); leer → null */
    fun cleanChat(s: String?): String? {
        val t = jsTrim(Regex("\\n{3,}").replace(CHAT_BAD.replace(s ?: "", ""), "\n\n")).take(MAX_CHAT)
        return t.ifEmpty { null }
    }

    /** feste Farbe je Teilnehmer (Chat im Bild) */
    val COLORS = listOf("#ff7a3d", "#4fc3f7", "#aed581", "#f06292", "#ffd54f", "#9575cd", "#4db6ac", "#e57373")

    fun colorFor(id: String?): String {
        var h = 0L
        val s = id ?: ""
        var i = 0
        while (i < s.length) {
            h = (h * 31 + s[i].code) and 0xffffffffL // wie JavaScript: erste UTF-16-Einheit je Zeichen
            i += Character.charCount(s.codePointAt(i))
        }
        return COLORS[(h % COLORS.size).toInt()]
    }
}
