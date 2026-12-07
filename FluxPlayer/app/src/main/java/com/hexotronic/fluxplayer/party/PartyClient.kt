package com.hexotronic.fluxplayer.party

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import com.hexotronic.fluxplayer.party.PartyProtocol as P

/**
 * Gast einer Runde „Gemeinsam schauen“ (gleiches Verhalten wie PartyClient in desktop/src/main/party/index.js).
 * Alle Aufrufe blockieren – nicht auf dem UI-Thread verwenden. Ereignisse kommen auf einem eigenen Thread.
 */
class PartyClient(
    private val name: String,
    private val platform: String,
    private val device: String,
    /** Kopplungs-Token für (Host, Port), falls das andere Gerät gekoppelt ist (eigenes Gerät) */
    private val pairedToken: (String, Int) -> String? = { _, _ -> null }
) {
    interface Listener {
        /** hello, state, members, rights, chat, react, media, offline, online */
        fun onEvent(ev: JSONObject)
        fun onEnd(reason: String, kicked: Boolean)
    }

    class PartyException(val status: Int, val code: String, message: String) : Exception(message)

    @Volatile var listener: Listener? = null
    @Volatile var offset = 0.0
        private set
    @Volatile var rtt = 0L
        private set
    @Volatile var closed = false
        private set
    var base = ""
        private set
    var key = ""
        private set
    var member = ""
        private set
    var id = ""
        private set
    private var hello: JSONObject? = null
    private var offlineFlag = false
    private var retries = 0
    @Volatile private var conn: HttpURLConnection? = null
    private var eventThread: Thread? = null
    private var clockThread: Thread? = null

    /** Kopie des aktuellen Stands (hello mit allen Änderungen seither) */
    fun snapshot(): JSONObject? = synchronized(this) { hello?.let { JSONObject(it.toString()) } }

    /** Einladung annehmen: Adressen gleichzeitig probieren, beitreten, Uhr abgleichen, Ereignisse empfangen */
    fun join(invite: String): JSONObject {
        val inv = P.parseInvite(invite) ?: throw PartyException(0, "EBADINVITE", "Das ist keine FluxPlayer-Einladung.")
        key = inv.key
        val found = AtomicReference<String?>(null)
        val gone = AtomicReference(false)
        val done = CountDownLatch(1)
        var left = inv.hosts.size
        val lock = Any()
        for (h in inv.hosts) {
            Thread({
                val b = "http://$h:${inv.port}"
                try {
                    request("GET", "$b/party/${inv.key}", timeout = 4000)
                    if (found.compareAndSet(null, b)) done.countDown()
                } catch (e: PartyException) {
                    if (e.status == 404) gone.set(true)
                } catch (_: Exception) {
                }
                synchronized(lock) { if (--left == 0) done.countDown() }
            }, "Party-Probe").apply { isDaemon = true }.start()
        }
        done.await(6, TimeUnit.SECONDS)
        val b = found.get() ?: throw if (gone.get()) PartyException(404, "ENOPARTY", "Diese Runde gibt es nicht mehr.")
        else PartyException(0, "EUNREACH", "Gastgeber nicht erreichbar – gleiches WLAN oder Meshnet/Tailscale an?")
        base = b
        val u = URL(b)
        val pt = pairedToken(u.host.trim('[', ']'), u.port)
        val r = request("POST", "$b/party/${inv.key}/join", JSONObject().put("name", name).put("platform", platform).put("device", device),
            if (pt != null) mapOf("Authorization" to "Bearer $pt") else emptyMap())
        member = r.getString("member")
        id = r.getString("id")
        synchronized(this) { hello = r.getJSONObject("hello") }
        syncClock()
        clockThread = Thread({
            while (!closed) {
                try {
                    Thread.sleep(60_000)
                    syncClock()
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                }
            }
        }, "Party-Uhr").apply { isDaemon = true; start() }
        eventThread = Thread({ eventLoop() }, "Party-Ereignisse").apply { isDaemon = true; start() }
        return snapshot()!!
    }

    /** Versatz Uhr des Gastgebers − eigene Uhr (5 Proben, kürzeste Laufzeit zählt) */
    fun syncClock(): P.Clock? {
        val samples = ArrayList<P.ClockSample>()
        repeat(5) {
            val t0 = System.currentTimeMillis()
            val r = request("GET", "$base/party/$key/time", timeout = 4000)
            samples.add(P.ClockSample(t0, r.optLong("t"), System.currentTimeMillis()))
        }
        val best = P.clockOffset(samples)
        if (best != null) {
            offset = best.offset
            rtt = best.rtt
        }
        return best
    }

    fun hostNow(): Long = System.currentTimeMillis() + offset.toLong()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Adresse des Videos (nur dieses eine) */
    fun mediaUrl(): String? {
        val m = synchronized(this) { hello?.optJSONObject("media") } ?: return null
        val url = m.optString("url", "")
        if (!m.isNull("url") && url.isNotEmpty()) return url
        return "$base/party/$key/media/${enc(m.optString("name", "video").ifEmpty { "video" })}?m=$member&v=${m.optInt("v")}"
    }

    fun subUrl(i: Int): String? {
        val s = synchronized(this) { hello?.optJSONObject("media")?.optJSONArray("subs")?.optJSONObject(i) } ?: return null
        return "$base/party/$key/sub/$i/${enc(s.optString("name", "untertitel.srt"))}?m=$member"
    }

    private fun eventLoop() {
        while (!closed) {
            var status = 0
            try {
                val c = URL("$base/party/$key/events?m=$member").openConnection() as HttpURLConnection
                c.connectTimeout = 5000
                c.readTimeout = 40_000 // Gastgeber schickt alle 15 s ein Lebenszeichen
                c.setRequestProperty("Accept", "text/event-stream")
                conn = c
                status = c.responseCode
                if (status == 403 || status == 404) {
                    finish(if (status == 404) "Die Runde ist beendet." else "Nicht mehr in der Runde.", false)
                    return
                }
                if (status != 200) throw java.io.IOException("HTTP $status")
                if (offlineFlag) {
                    offlineFlag = false
                    emit(JSONObject().put("type", "online"))
                }
                retries = 0
                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { rd ->
                    val data = StringBuilder()
                    while (!closed) {
                        val line = rd.readLine() ?: break
                        if (line.isEmpty()) {
                            if (data.isNotEmpty()) {
                                try {
                                    on(JSONObject(data.toString()))
                                } catch (_: Exception) {
                                }
                                data.setLength(0)
                            }
                        } else if (line.startsWith("data:")) {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.substring(5).trimStart())
                        }
                    }
                }
            } catch (_: Exception) {
                // getrennt – unten neu verbinden
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
            if (closed) return
            if (!offlineFlag) {
                offlineFlag = true
                emit(JSONObject().put("type", "offline"))
            }
            retries++
            if (retries > 30) {
                finish("Verbindung zum Gastgeber verloren.", false)
                return
            }
            try {
                Thread.sleep(minOf(5000L, 500L * retries))
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun on(ev: JSONObject) {
        synchronized(this) {
            val h = hello
            when (ev.optString("type")) {
                "hello" -> hello = ev
                "state" -> h?.put("state", ev.optJSONObject("state"))
                "members" -> if (h != null) {
                    h.put("members", ev.optJSONArray("members")).put("allControl", ev.optBoolean("allControl", true))
                    val arr = ev.optJSONArray("members")
                    if (arr != null) for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        if (m.optString("id") == id) h.optJSONObject("you")?.put("control", m.optBoolean("control"))
                    }
                }
                "rights" -> if (h != null) {
                    h.put("allControl", ev.optBoolean("allControl", true))
                    if (ev.has("autoWait")) h.put("autoWait", ev.optBoolean("autoWait"))
                }
                "chat" -> if (h != null) {
                    val arr = h.optJSONArray("chat") ?: org.json.JSONArray().also { h.put("chat", it) }
                    arr.put(ev.optJSONObject("msg"))
                    if (arr.length() > 100) arr.remove(0)
                }
                "media" -> if (h != null) {
                    h.put("media", ev.optJSONObject("media")).put("state", ev.optJSONObject("state"))
                    h.put("title", ev.optJSONObject("media")?.optString("title") ?: "")
                }
                else -> {}
            }
        }
        when (ev.optString("type")) {
            "kicked" -> finish(ev.optString("reason", "").ifEmpty { "Du wurdest aus der Runde entfernt." }, true)
            "end" -> finish(ev.optString("reason", "").ifEmpty { "Die Runde ist beendet." }, false)
            else -> emit(ev)
        }
    }

    private fun emit(ev: JSONObject) {
        try {
            listener?.onEvent(ev)
        } catch (_: Exception) {
        }
    }

    private fun finish(reason: String, kicked: Boolean) {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        clockThread?.interrupt()
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
        try {
            listener?.onEnd(reason, kicked)
        } catch (_: Exception) {
        }
    }

    /** Aktion: play/pause/seek/rate (mit Rechten), chat, react, status, leave */
    fun act(type: String, payload: JSONObject = JSONObject()): JSONObject {
        val b = JSONObject(payload.toString()).put("type", type)
        return request("POST", "$base/party/$key/act?m=$member", b)
    }

    fun leave() {
        if (closed) return
        try {
            act("leave")
        } catch (_: Exception) {
        }
        finish("Du hast die Runde verlassen.", false)
    }

    fun close() = finish("Beendet.", false)

    companion object {
        /** HTTP mit JSON; Fehler mit Meldung des Gastgebers */
        fun request(method: String, url: String, body: JSONObject? = null, headers: Map<String, String> = emptyMap(), timeout: Int = 8000): JSONObject {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = timeout
                c.readTimeout = timeout
                c.useCaches = false
                for ((k, v) in headers) c.setRequestProperty(k, v)
                if (body != null) {
                    val data = body.toString().toByteArray(Charsets.UTF_8)
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.setFixedLengthStreamingMode(data.size)
                    c.outputStream.use { it.write(data) }
                }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                val j = try {
                    if (text.isBlank()) JSONObject() else JSONObject(text)
                } catch (_: Exception) {
                    JSONObject()
                }
                if (code !in 200..299) throw PartyException(code, "HTTP", j.optString("error", "").ifEmpty { "HTTP $code" })
                return j
            } catch (e: java.net.SocketTimeoutException) {
                throw PartyException(0, "ETIMEDOUT", "Gastgeber antwortet nicht")
            } finally {
                c.disconnect()
            }
        }
    }
}
