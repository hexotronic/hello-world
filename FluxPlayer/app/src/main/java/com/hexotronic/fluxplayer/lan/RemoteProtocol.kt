package com.hexotronic.fluxplayer.lan

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Eingabe-Ereignis der Fernsteuerung (wie normalizeEvent in desktop/src/renderer/player/remote-protocol.js). */
sealed class RemoteEvent {
    /** Absolute Position, 0..1 im geteilten Bildschirm. */
    data class Move(val x: Double, val y: Double) : RemoteEvent()
    /** Relative Bewegung (Touchpad), Anteil der Bildschirmgröße. */
    data class Rel(val dx: Double, val dy: Double) : RemoteEvent()
    /** Maustaste b (0 links, 1 Mitte, 2 rechts), optional an Position. */
    data class Button(val down: Boolean, val b: Int, val x: Double? = null, val y: Double? = null) : RemoteEvent()
    /** Mausrad in Rastungen (positiv = nach unten/rechts). */
    data class Wheel(val dx: Double, val dy: Double, val x: Double? = null, val y: Double? = null) : RemoteEvent()
    /** Taste (Name wie KeyboardEvent.key, einzelne Zeichen klein). */
    data class Key(val key: String, val down: Boolean) : RemoteEvent()
    /** Text (Unicode, Tastaturlayout des Senders). */
    data class Text(val s: String) : RemoteEvent()
    /** Android-Navigation: back, home, recents, notifications. */
    data class Nav(val a: String) : RemoteEvent()

    fun toJson(): JSONObject = when (this) {
        is Move -> JSONObject().put("t", "move").put("x", x).put("y", y)
        is Rel -> JSONObject().put("t", "rel").put("dx", dx).put("dy", dy)
        is Button -> JSONObject().put("t", if (down) "down" else "up").put("b", b).apply { if (x != null && y != null) put("x", x).put("y", y) }
        is Wheel -> JSONObject().put("t", "wheel").put("dx", dx).put("dy", dy).apply { if (x != null && y != null) put("x", x).put("y", y) }
        is Key -> JSONObject().put("t", "key").put("key", key).put("down", down)
        is Text -> JSONObject().put("t", "text").put("s", s)
        is Nav -> JSONObject().put("t", "nav").put("a", a)
    }
}

object RemoteProtocol {
    val KEYS = listOf(
        "Enter", "Backspace", "Tab", "Escape", "Delete", "Insert", "Home", "End", "PageUp", "PageDown",
        "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "Shift", "Control", "Alt", "AltGraph", "Meta", "CapsLock",
        "ContextMenu", "PrintScreen", "Pause", "NumLock", "ScrollLock", " ",
        "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
        "AudioVolumeUp", "AudioVolumeDown", "AudioVolumeMute", "MediaPlayPause", "MediaTrackNext", "MediaTrackPrevious"
    )
    val NAV = listOf("back", "home", "recents", "notifications")
    private const val MAX_TEXT = 500
    private val CONTROL = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f]")

    private fun num(o: JSONObject, k: String): Double? = (o.opt(k) as? Number)?.toDouble()?.takeIf { it.isFinite() }

    /** Prüft ein Ereignis und bringt es in Normalform; null = ungültig. */
    fun normalize(o: JSONObject): RemoteEvent? {
        val x = num(o, "x")
        val y = num(o, "y")
        val px = if (x != null && y != null) x.coerceIn(0.0, 1.0) else null
        val py = if (x != null && y != null) y.coerceIn(0.0, 1.0) else null
        return when (o.optString("t")) {
            "move" -> if (px != null && py != null) RemoteEvent.Move(px, py) else null
            "rel" -> {
                val dx = num(o, "dx") ?: return null
                val dy = num(o, "dy") ?: return null
                RemoteEvent.Rel(dx.coerceIn(-1.0, 1.0), dy.coerceIn(-1.0, 1.0))
            }
            "down", "up" -> {
                val b = if (!o.has("b")) 0 else (o.opt("b") as? Number)?.toDouble()?.takeIf { it == 0.0 || it == 1.0 || it == 2.0 }?.toInt() ?: return null
                RemoteEvent.Button(o.optString("t") == "down", b, px, py)
            }
            "wheel" -> {
                val dx = num(o, "dx") ?: 0.0
                val dy = num(o, "dy") ?: 0.0
                if (dx == 0.0 && dy == 0.0) null else RemoteEvent.Wheel(dx.coerceIn(-50.0, 50.0), dy.coerceIn(-50.0, 50.0), px, py)
            }
            "key" -> {
                val k = o.opt("key") as? String ?: return null
                val single = k.codePointCount(0, k.length) == 1
                if (!single && k !in KEYS) return null
                RemoteEvent.Key(if (single) k.lowercase() else k, o.opt("down") != false)
            }
            "text" -> {
                val s = o.opt("s") as? String ?: return null
                val clean = CONTROL.replace(s, "")
                val cut = if (clean.codePointCount(0, clean.length) > MAX_TEXT) clean.substring(0, clean.offsetByCodePoints(0, MAX_TEXT)) else clean
                if (cut.isEmpty()) null else RemoteEvent.Text(cut)
            }
            "nav" -> (o.opt("a") as? String)?.takeIf { it in NAV }?.let { RemoteEvent.Nav(it) }
            else -> null
        }
    }

    /** Eine NDJSON-Zeile (Ereignis oder Array) -> gültige Ereignisse. */
    fun eventsFromLine(line: String): List<RemoteEvent> {
        val t = line.trim()
        if (t.isEmpty()) return emptyList()
        return try {
            if (t.startsWith("[")) {
                val a = JSONArray(t)
                (0 until minOf(a.length(), 200)).mapNotNull { i -> (a.opt(i) as? JSONObject)?.let { normalize(it) } }
            } else listOfNotNull(normalize(JSONObject(t)))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun line(events: List<RemoteEvent>): String = JSONArray().also { a -> events.forEach { a.put(it.toJson()) } }.toString() + "\n"
}

/**
 * Eingabekanal zu einer Fernsteuer-Sitzung: eine lang laufende POST-Anfrage (chunked), je Zeile ein Ereignis-Array.
 * Läuft in einem eigenen Thread; bricht die Verbindung ab, wird beim nächsten Senden neu verbunden.
 */
class InputSender(private val url: String) {
    private val queue = LinkedBlockingQueue<List<RemoteEvent>>()
    @Volatile private var running = true
    @Volatile var sent = 0
        private set
    @Volatile var connected = false
        private set
    private val thread = Thread({ loop() }, "FluxLink-Eingaben").apply { isDaemon = true; start() }

    fun send(events: List<RemoteEvent>) {
        if (running && events.isNotEmpty()) queue.offer(events)
    }

    fun send(event: RemoteEvent) = send(listOf(event))

    fun close() {
        running = false
        thread.interrupt()
    }

    private fun loop() {
        val u = URL(url)
        var sock: Socket? = null
        var out: OutputStream? = null
        while (running) {
            val first = try {
                queue.poll(20, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue
            val batch = ArrayList(first)
            while (true) batch.addAll(queue.poll() ?: break) // aufgelaufene Ereignisse zusammen senden
            val data = RemoteProtocol.line(batch).toByteArray(Charsets.UTF_8)
            for (attempt in 0..1) {
                try {
                    if (out == null) {
                        val s = Socket()
                        s.tcpNoDelay = true
                        s.connect(InetSocketAddress(u.host, if (u.port > 0) u.port else 80), 3000)
                        val o = s.getOutputStream()
                        o.write(("POST ${u.path} HTTP/1.1\r\nHost: ${u.host}:${u.port}\r\nContent-Type: application/x-ndjson\r\n" +
                            "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                        sock = s
                        out = o
                        connected = true
                        drainResponse(s.getInputStream())
                    }
                    out!!.write((Integer.toHexString(data.size) + "\r\n").toByteArray(Charsets.ISO_8859_1))
                    out!!.write(data)
                    out!!.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                    out!!.flush()
                    sent += batch.size
                    break
                } catch (_: Exception) {
                    try {
                        sock?.close()
                    } catch (_: Exception) {
                    }
                    sock = null
                    out = null
                    connected = false
                }
            }
        }
        try {
            out?.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            out?.flush()
        } catch (_: Exception) {
        }
        try {
            sock?.close()
        } catch (_: Exception) {
        }
    }

    /** Antwort des Servers lesen und verwerfen (kommt erst am Ende). */
    private fun drainResponse(input: InputStream) {
        Thread({
            try {
                val buf = ByteArray(1024)
                while (input.read(buf) >= 0) Unit
            } catch (_: Exception) {
            }
        }, "FluxLink-Eingaben-Antwort").apply { isDaemon = true; start() }
    }
}

/** Liest einen HTTP-Körper mit Transfer-Encoding: chunked. */
class ChunkedInputStream(private val input: InputStream) : InputStream() {
    private var left = 0
    private var done = false

    private fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw java.io.EOFException()
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 256) throw java.io.IOException("Ungültiger Chunk")
        }
        return sb.toString()
    }

    private fun next(): Boolean {
        if (done) return false
        if (left == 0) {
            val size = readLine().substringBefore(';').trim().toIntOrNull(16) ?: throw java.io.IOException("Ungültiger Chunk")
            if (size == 0) {
                while (readLine().isNotEmpty()) Unit // Trailer
                done = true
                return false
            }
            left = size
        }
        return true
    }

    override fun read(): Int {
        if (!next()) return -1
        val c = input.read()
        if (c < 0) throw java.io.EOFException()
        if (--left == 0) readLine()
        return c
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!next()) return -1
        val n = input.read(b, off, minOf(len, left))
        if (n < 0) throw java.io.EOFException()
        left -= n
        if (left == 0) readLine()
        return n
    }
}
