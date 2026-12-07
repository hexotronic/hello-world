package com.hexotronic.fluxplayer.lan

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Eingehende HTTP-Anfrage. Header-Namen in Kleinbuchstaben. */
class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: String,
    /** Körper als Datenstrom (nur bei Transfer-Encoding: chunked, z. B. Eingabekanal der Fernsteuerung). */
    val stream: InputStream? = null,
    /** Eigene Adresse, über die die Anfrage kam (für Adressen in Antworten). */
    val local: String = ""
)

/** Schreibt genau eine Antwort (Verbindung wird danach geschlossen). */
class HttpResponder(private val out: OutputStream, private val head: Boolean) {
    var sent = false
        private set

    fun send(code: Int, headers: Map<String, String>, body: ByteArray) {
        writeHead(code, headers + ("Content-Length" to body.size.toString()))
        if (!head) out.write(body)
        out.flush()
    }

    fun json(code: Int, json: String) = send(code, mapOf("Content-Type" to "application/json; charset=utf-8", "Cache-Control" to "no-store"), json.toByteArray())

    fun stream(code: Int, headers: Map<String, String>, length: Long, input: () -> InputStream) {
        writeHead(code, headers + ("Content-Length" to length.toString()))
        if (!head && length > 0) {
            input().use { src ->
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
            }
        }
        out.flush()
    }

    /** Antwort ohne Länge (Live-Strom): Kopf schreiben, dann [body] in den Strom schreiben lassen. */
    fun open(code: Int, headers: Map<String, String>, body: (OutputStream) -> Unit) {
        writeHead(code, headers)
        out.flush()
        if (!head) body(out)
        out.flush()
    }

    private fun writeHead(code: Int, headers: Map<String, String>) {
        sent = true
        val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        403 -> "Forbidden"; 404 -> "Not Found"; 413 -> "Payload Too Large"; 416 -> "Range Not Satisfiable"
        429 -> "Too Many Requests"; 503 -> "Service Unavailable"; else -> if (code < 400) "OK" else "Error"
    }
}

/**
 * Minimaler HTTP/1.1-Server (eine Anfrage pro Verbindung) für FluxLink.
 * Begrenzte Header-/Body-Größe, begrenzte Anzahl gleichzeitiger Verbindungen.
 */
class MiniHttpServer(private val handler: (HttpRequest, HttpResponder) -> Unit) {

    private var socket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "FluxLink-HTTP").apply { isDaemon = true } }
    private val slots = Semaphore(MAX_CONNECTIONS)
    val port: Int get() = socket?.localPort ?: 0

    /** Bindet den ersten freien Port in [ports] (0 = beliebig) und gibt ihn zurück. */
    fun start(bind: InetAddress?, ports: IntRange): Int {
        var last: Exception? = null
        for (p in ports) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(bind, p), 50)
                socket = s
                Thread({ acceptLoop(s) }, "FluxLink-Accept").apply { isDaemon = true }.start()
                return s.localPort
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("Kein Port frei")
    }

    fun stop() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try {
                s.accept()
            } catch (_: SocketException) {
                return
            } catch (_: Exception) {
                continue
            }
            if (!slots.tryAcquire(2, TimeUnit.SECONDS)) {
                c.close()
                continue
            }
            pool.execute {
                try {
                    serve(c)
                } finally {
                    slots.release()
                }
            }
        }
    }

    private fun serve(c: Socket) {
        c.use { sock ->
            try {
                sock.soTimeout = 15000
                sock.tcpNoDelay = true // kleine Pakete (Ton, Steuerung) sofort senden
                val input = BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()
                val req = readRequest(input, sock.inetAddress?.hostAddress ?: "", sock.localAddress?.hostAddress ?: "") ?: return
                if (req.stream != null) sock.soTimeout = 120_000 // lang laufender Eingabekanal
                val responder = HttpResponder(out, req.method == "HEAD")
                try {
                    handler(req, responder)
                } catch (e: Exception) {
                    if (!responder.sent) responder.json(500, "{\"error\":\"${(e.message ?: "Fehler").replace("\"", "'")}\"}")
                }
            } catch (_: Exception) {
                // Verbindung abgebrochen (z. B. Player springt) – normal
            }
        }
    }

    private fun readRequest(input: InputStream, remote: String, local: String): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) return null
            headerBytes.write(b)
            if (headerBytes.size() > MAX_HEADER) return null
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
        }
        val lines = headerBytes.toString(Charsets.ISO_8859_1.name()).split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val chunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val length = if (chunked) 0 else headers["content-length"]?.toIntOrNull() ?: 0
        if (length > MAX_BODY) return null
        val body = ByteArray(length.coerceAtLeast(0))
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n < 0) break
            read += n
        }
        val target = parts[1]
        val path = URLDecoder.decode(target.substringBefore('?'), "UTF-8")
        val query = HashMap<String, String>()
        target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.forEach {
            query[URLDecoder.decode(it.substringBefore('='), "UTF-8")] = URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        return HttpRequest(parts[0].uppercase(), path, query, headers, body, remote, if (chunked) ChunkedInputStream(input) else null, local)
    }

    companion object {
        const val MAX_HEADER = 16 * 1024
        const val MAX_BODY = 64 * 1024
        const val MAX_CONNECTIONS = 40 // Gemeinsam schauen: je Gast ein dauerhafter Ereignisstrom
    }
}
