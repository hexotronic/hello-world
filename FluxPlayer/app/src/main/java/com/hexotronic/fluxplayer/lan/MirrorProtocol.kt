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
