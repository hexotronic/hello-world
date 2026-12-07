package com.hexotronic.fluxplayer.vlc

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Kleine HTTP-Brücke nur für dieses Gerät (127.0.0.1): Die VLC-Engine liest Quellen, die nur FluxPlayer öffnen kann
 * (NAS über nas://, content:// von anderen Apps, Links mit eigenen Kopfzeilen), über dieselben Datenquellen wie der
 * Player – inklusive „Web-Videos nur mit VPN“. Spulen über Range-Anfragen.
 */
@OptIn(UnstableApi::class)
class MediaBridge(private val factory: DataSource.Factory) {
    private data class Entry(val uri: Uri, val mime: String)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "flux-bridge").apply { isDaemon = true } }
    private var server: ServerSocket? = null
    private val random = SecureRandom()

    val port: Int get() = server?.localPort ?: 0

    @Synchronized
    fun start(): MediaBridge {
        if (server != null) return this
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                pool.execute { serve(c) }
            }
        }
        return this
    }

    /** Quelle freigeben -> http://127.0.0.1:<port>/<Zufallsschlüssel>/<Name> */
    fun register(uri: Uri, name: String = "video", mime: String = "application/octet-stream"): String {
        start()
        val key = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        entries[key] = Entry(uri, mime)
        return "http://127.0.0.1:$port/$key/" + Uri.encode(name.ifBlank { "video" })
    }

    fun unregister(url: String) {
        Regex("/([0-9a-f]{32})/").find(url)?.let { entries.remove(it.groupValues[1]) }
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: Exception) { }
        server = null
        entries.clear()
    }

    private fun serve(sock: Socket) {
        sock.use { c ->
            c.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.ISO_8859_1))
            val request = reader.readLine() ?: return
            val headers = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val parts = request.split(' ')
            val out = c.getOutputStream()
            if (parts.size < 2 || (parts[0] != "GET" && parts[0] != "HEAD")) return reply(out, 405, "Method Not Allowed")
            val key = Regex("^/([0-9a-f]{32})(/|$)").find(parts[1])?.groupValues?.get(1)
            val e = key?.let { entries[it] } ?: return reply(out, 404, "Not Found")
            handle(out, e, parts[0] == "HEAD", headers["range"])
        }
    }

    private fun handle(out: OutputStream, e: Entry, head: Boolean, range: String?) {
        val ds = factory.createDataSource()
        var sent = false
        try {
            val m = range?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
            val a = m?.groupValues?.get(1).orEmpty()
            val b = m?.groupValues?.get(2).orEmpty()
            var from = a.toLongOrNull() ?: 0L
            if (m != null && a.isEmpty() && b.isNotEmpty()) {
                // „die letzten N Bytes“: erst die Gesamtlänge
                val total = ds.open(DataSpec(e.uri)).also { ds.close() }
                if (total == C.LENGTH_UNSET.toLong()) return reply(out, 416, "Range Not Satisfiable")
                from = maxOf(0L, total - b.toLong())
            }
            val rest = try {
                ds.open(DataSpec.Builder().setUri(e.uri).setPosition(from).build())
            } catch (ex: java.io.IOException) {
                val outOfRange = androidx.media3.datasource.DataSourceException.isCausedByPositionOutOfRange(ex) ||
                    (ex as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode == 416
                if (from > 0 && outOfRange) return reply(out, 416, "Range Not Satisfiable")
                throw ex
            }
            val total = if (rest == C.LENGTH_UNSET.toLong()) -1L else from + rest
            if (total in 0..from && from > 0) return reply(out, 416, "Range Not Satisfiable", "Content-Range: bytes */$total\r\n")
            val to = if (m != null && a.isNotEmpty() && b.isNotEmpty()) minOf(b.toLong(), if (total >= 0) total - 1 else b.toLong()) else if (total >= 0) total - 1 else -1L
            val len = if (to >= 0) to - from + 1 else -1L
            val partial = m != null && total >= 0
            val sb = StringBuilder()
            sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            sb.append("Content-Type: ${e.mime}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
            if (len >= 0) sb.append("Content-Length: $len\r\n")
            if (partial) sb.append("Content-Range: bytes $from-$to/$total\r\n")
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            sent = true
            if (head) { out.flush(); return }
            val buf = ByteArray(256 * 1024)
            var left = if (len >= 0) len else Long.MAX_VALUE
            while (left > 0) {
                val n = ds.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
                left -= n
            }
            out.flush()
        } catch (ex: Exception) {
            // Kopfzeilen schon gesendet (z. B. VLC bricht beim Spulen ab): Verbindung einfach schließen
            if (!sent) runCatching { reply(out, 502, "Bad Gateway: " + (ex.message ?: ex.javaClass.simpleName).take(120).replace(Regex("[\\r\\n]"), " ")) }
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun reply(out: OutputStream, code: Int, text: String, extra: String = "") {
        val body = text.toByteArray()
        out.write("HTTP/1.1 $code $text\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n$extra\r\n".toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }
}
