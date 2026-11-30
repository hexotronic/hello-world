package com.hexotronic.fluxplayer.lan

import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** FluxLink-Spiegelung: Paketformat (identisch zu desktop/src/renderer/player/mirror-protocol.js). */
object MirrorProtocol {
    val MAGIC = byteArrayOf(0x46, 0x4c, 0x58, 0x4d) // "FLXM"
    const val VERSION = 1
    const val HEADER = 13
    const val MAX_PACKET = 16 * 1024 * 1024

    class Packet(val type: Char, val ts: Long, val data: ByteArray) {
        val key: Boolean get() = type == 'V' && data.isNotEmpty() && (data[0].toInt() and 1) == 1
        val frame: ByteArray get() = if (type == 'V') data.copyOfRange(1, data.size) else data
        val config: JSONObject? get() = if (type == 'C') JSONObject(String(data, Charsets.UTF_8)) else null
    }

    fun header(): ByteArray = MAGIC + byteArrayOf(VERSION.toByte())

    fun packet(type: Char, ts: Long, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(HEADER + payload.size)
        out[0] = type.code.toByte()
        val n = payload.size
        out[1] = (n ushr 24).toByte(); out[2] = (n ushr 16).toByte(); out[3] = (n ushr 8).toByte(); out[4] = n.toByte()
        val t = ts.coerceAtLeast(0)
        for (i in 0 until 8) out[5 + i] = (t ushr (56 - 8 * i)).toByte()
        System.arraycopy(payload, 0, out, HEADER, n)
        return out
    }

    fun config(cfg: JSONObject): ByteArray = packet('C', 0, cfg.toString().toByteArray())

    fun video(ts: Long, key: Boolean, frame: ByteArray, offset: Int = 0, length: Int = frame.size): ByteArray {
        val p = ByteArray(length + 1)
        p[0] = if (key) 1 else 0
        System.arraycopy(frame, offset, p, 1, length)
        return packet('V', ts, p)
    }

    /** Liest Pakete blockierend aus einem Datenstrom. */
    class Reader(input: InputStream) {
        private val din = DataInputStream(input)

        init {
            val head = ByteArray(5)
            din.readFully(head)
            if (!head.copyOf(4).contentEquals(MAGIC)) throw java.io.IOException("Kein FluxLink-Spiegelstrom")
            if (head[4].toInt() != VERSION) throw java.io.IOException("Spiegel-Version ${head[4]} wird nicht unterstützt")
        }

        /** Nächstes Paket oder null am Ende des Stroms. */
        fun next(): Packet? {
            val type = try {
                din.readUnsignedByte()
            } catch (_: EOFException) {
                return null
            }
            val len = din.readInt()
            if (len < 0 || len > MAX_PACKET) throw java.io.IOException("Paket zu groß")
            val ts = din.readLong()
            val data = ByteArray(len)
            din.readFully(data)
            return Packet(type.toChar(), ts, data)
        }
    }
}

/** Jedes wievielte gerenderte Bild gesendet wird: gleichmäßiger Takt ≤ maxFps (144 Hz -> jedes 3. = 48 fps). */
fun mirrorStride(displayHz: Double, maxFps: Int = 60): Int {
    if (!(displayHz > 0)) return 1
    return maxOf(1, kotlin.math.ceil(displayHz / (maxFps + 0.5)).toInt())
}

/**
 * Ausgleichspuffer für den Empfang (wie PlayoutClock in mirror-protocol.js): bildet Sender-Zeitstempel (µs)
 * auf die lokale Uhr (ms) ab. Startet mit [start] ms Puffer, wächst bei verspäteten Paketen (bis [max]) und
 * schrumpft bei ruhigem Netz langsam wieder (bis [min]).
 */
class PlayoutClock(private var min: Double = 50.0, private var max: Double = 250.0, start: Double = 80.0) {
    @Volatile var delay = start
        private set
    private var offset: Double? = null
    private var calm = 0

    /** Ankunft eines Pakets mit Zeitstempel [ts] (µs) zur lokalen Zeit [now] (ms); liefert die Anzeigezeit (ms). */
    @Synchronized
    fun arrive(ts: Long, now: Double): Double {
        val base = now - ts / 1000.0
        val off = offset ?: (base + delay).also { offset = it }
        val due = ts / 1000.0 + off
        val slack = due - now
        if (slack < 5) {
            val grow = minOf(max - delay, 5 - slack + 15)
            if (grow > 0) {
                delay += grow
                offset = off + grow
            }
            calm = 0
        } else if (slack > delay + 40) {
            offset = base + delay // Uhr läuft auseinander (Sender pausiert o. Ä.): neu verankern
            calm = 0
        } else if (++calm > 300 && delay > min) {
            delay -= 5
            offset = off - 5
            calm = 0
        }
        return ts / 1000.0 + offset!!
    }

    /** Anzeigezeit (ms) für [ts] oder null, solange noch kein Paket angekommen ist. */
    @Synchronized
    fun time(ts: Long): Double? = offset?.let { ts / 1000.0 + it }

    /** Grenzen ändern (Einstellungen); der aktuelle Puffer wird in den neuen Bereich geschoben. */
    @Synchronized
    fun setLimits(newMin: Double, newMax: Double) {
        min = newMin
        max = maxOf(newMin, newMax)
        val d = delay.coerceIn(min, max)
        offset = offset?.let { it + d - delay }
        delay = d
    }
}

/** Bitraten-Regler: bei Stau im Sendepuffer runter, bei ruhiger Leitung langsam wieder hoch (wie in Windows). */
class BitrateGovernor(private val max: Int, private val min: Int = 2_000_000) {
    var rate = max
        private set
    private var calmMs = 0L
    private var lastChange = Long.MIN_VALUE / 2

    /** [backlog] = größter ungesendeter Rückstand eines Empfängers (Bytes); liefert neue Bitrate oder null. */
    fun update(backlog: Long, now: Long, dt: Long = 500): Int? {
        if (now - lastChange < 1500) return null
        if (backlog > 400_000 && rate > min) {
            rate = maxOf(min, Math.round(rate * 0.7).toInt())
            lastChange = now
            calmMs = 0
            return rate
        }
        if (backlog < 60_000) calmMs += dt else calmMs = 0
        if (calmMs >= 6000 && rate < max) {
            rate = minOf(max, Math.round(rate * 1.15).toInt())
            lastChange = now
            calmMs = 0
            return rate
        }
        return null
    }
}

/**
 * Verteilt einen Live-Spiegelstrom an mehrere Empfänger (je Empfänger eine Warteschlange).
 * [onNeedKey]: der Sender soll bald ein Schlüsselbild liefern.
 */
class MirrorHub(private val onNeedKey: () -> Unit = {}) {

    private class Client(val out: OutputStream) {
        val queue = LinkedBlockingQueue<ByteArray>()
        val queued = AtomicLong(0)
        @Volatile var waitKey = true
        @Volatile var closed = false
    }

    private val clients = CopyOnWriteArraySet<Client>()
    @Volatile private var config: ByteArray? = null
    @Volatile var ended = false
        private set
    val count: Int get() = clients.size
    var onClients: (Int) -> Unit = {}
    /** Eingaben der Empfänger (nur bei geteiltem Bildschirm mit erlaubter Steuerung). */
    @Volatile var onInput: ((RemoteEvent) -> Unit)? = null
    @Volatile private var lastKeyRequest = 0L

    /** Größter ungesendeter Rückstand eines Empfängers in Bytes (für die Bitraten-Anpassung). */
    fun backlog(): Long = clients.maxOfOrNull { it.queued.get() } ?: 0L

    /** Ein Empfänger bittet um ein Schlüsselbild (z. B. nach verworfenen Bildern); höchstens alle 300 ms. */
    fun requestKey(now: Long = System.currentTimeMillis()): Boolean {
        if (ended || now - lastKeyRequest < 300) return false
        lastKeyRequest = now
        onNeedKey()
        return true
    }

    /** Läuft im Verbindungs-Thread, bis die Spiegelung endet oder der Empfänger trennt. */
    fun serve(out: OutputStream) {
        val c = Client(out)
        try {
            out.write(MirrorProtocol.header())
            if (ended) {
                out.write(MirrorProtocol.packet('E', 0))
                out.flush()
                return
            }
            config?.let { out.write(it) }
            out.flush()
            clients += c
            onClients(clients.size)
            onNeedKey()
            while (!c.closed) {
                val p = c.queue.poll(2, TimeUnit.SECONDS) ?: continue
                c.queued.addAndGet(-p.size.toLong())
                out.write(p)
                out.flush()
                if (p.isNotEmpty() && p[0] == 'E'.code.toByte()) break
            }
        } catch (_: Exception) {
            // Empfänger hat getrennt
        } finally {
            c.closed = true
            if (clients.remove(c)) onClients(clients.size)
        }
    }

    private fun send(c: Client, p: ByteArray) {
        c.queued.addAndGet(p.size.toLong())
        c.queue.offer(p)
    }

    fun setConfig(cfg: JSONObject) {
        val p = MirrorProtocol.config(cfg)
        config = p
        for (c in clients) {
            send(c, p)
            c.waitKey = true
        }
        onNeedKey()
    }

    fun video(ts: Long, key: Boolean, frame: ByteArray, offset: Int = 0, length: Int = frame.size) {
        var p: ByteArray? = null
        for (c in clients) {
            if (c.waitKey && !key) continue
            if (c.queued.get() > MAX_BACKLOG) {
                if (!c.waitKey) {
                    c.waitKey = true
                    onNeedKey()
                }
                continue
            }
            c.waitKey = false
            if (p == null) p = MirrorProtocol.video(ts, key, frame, offset, length)
            send(c, p)
        }
    }

    fun audio(ts: Long, pcm: ByteArray) {
        var p: ByteArray? = null
        for (c in clients) {
            if (c.waitKey || c.queued.get() > MAX_BACKLOG) continue
            if (p == null) p = MirrorProtocol.packet('A', ts, pcm)
            send(c, p)
        }
    }

    fun end() {
        if (ended) return
        ended = true
        val p = MirrorProtocol.packet('E', 0)
        for (c in clients) send(c, p)
    }

    companion object {
        const val MAX_BACKLOG = 3L * 1024 * 1024
    }
}

/**
 * Ton-Ausrichtung beim Empfang: [bufferedMs] = schon vorgemerkter Ton, [desiredMs] = in wie vielen ms das
 * nächste Stück hörbar sein soll. Ergebnis > 0: so viele ms Stille davor; < 0: Stück auslassen; 0: einfach anhängen.
 */
fun audioAlign(bufferedMs: Double, desiredMs: Double): Double = when {
    bufferedMs < desiredMs - 25 -> minOf(desiredMs - bufferedMs, 250.0)
    bufferedMs > maxOf(desiredMs, 0.0) + 60 && bufferedMs > 80 -> -1.0
    else -> 0.0
}
