package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.JsonValues
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Builds HTTP bodies from block arguments (RESEARCH §27.3). */
object HttpBodies {
    const val FORM = "application/x-www-form-urlencoded"

    /** Text of a body value: a dictionary as JSON when [contentType] says JSON, otherwise form-URL-encoded. */
    fun encode(value: Value, contentType: String?): ByteArray = when (value) {
        is Value.Dict -> if (contentType?.contains("json", ignoreCase = true) == true) {
            Json.encodeToString(JsonElement.serializer(), JsonValues.toJson(value)).toByteArray()
        } else {
            value.entries.flatMap { (k, v) ->
                val values = if (v is Value.Arr) v.items else listOf(v)
                values.map { enc(k) + "=" + enc(it.toText()) }
            }.joinToString("&").toByteArray()
        }
        else -> value.toText().toByteArray()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Interleaves body elements and files: body 1, file 1, body 2, file 2 …; the rest of the longer
     * list follows. null elements are skipped.
     */
    fun parts(body: Value, files: List<File?>, contentType: String?): List<BodyPart> {
        val texts: List<Value> = when (body) {
            Value.Null -> emptyList()
            is Value.Arr -> body.items
            else -> listOf(body)
        }
        val parts = mutableListOf<BodyPart>()
        for (i in 0 until maxOf(texts.size, files.size)) {
            texts.getOrNull(i)?.takeIf { it != Value.Null }?.let { parts += BodyPart.Bytes(encode(it, contentType)) }
            files.getOrNull(i)?.let { parts += BodyPart.FilePart(it) }
        }
        return parts
    }

    /** The content type to send: the given one, form for a dictionary, otherwise none. */
    fun contentType(given: String?, body: Value): String? = given ?: if (body is Value.Dict) FORM else null

    /** Charset of a Content-Type header, UTF-8 if none or unknown. */
    fun charset(contentType: String?): java.nio.charset.Charset {
        val name = contentType?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"')
        return runCatching { name?.let { java.nio.charset.Charset.forName(it) } }.getOrNull() ?: Charsets.UTF_8
    }

    fun write(parts: List<BodyPart>, out: OutputStream) {
        for (part in parts) when (part) {
            is BodyPart.Bytes -> out.write(part.bytes)
            is BodyPart.FilePart -> part.file.inputStream().use { it.copyTo(out) }
        }
    }
}

/** HTTP client of HTTP request on the JVM's HttpURLConnection (Android's is OkHttp-based). */
object JvmHttp {
    private val trustAllContext: SSLContext by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), SecureRandom()) }
    }

    suspend fun execute(spec: HttpSpec, dispatcher: CoroutineDispatcher = Dispatchers.IO): HttpResult = withContext(dispatcher) {
        val url = try {
            URL(spec.url)
        } catch (e: java.net.MalformedURLException) {
            throw BlockFailure("Invalid argument Request URL: ${e.message}")
        }
        if (url.protocol != "http" && url.protocol != "https") throw BlockFailure("Invalid argument Request URL: only http and https")
        val connection = url.openConnection() as HttpURLConnection
        try {
            if (spec.trustAll && connection is HttpsURLConnection) {
                connection.sslSocketFactory = trustAllContext.socketFactory
                connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            connection.requestMethod = spec.method
            connection.connectTimeout = spec.timeoutMillis
            connection.readTimeout = spec.timeoutMillis
            connection.instanceFollowRedirects = spec.followRedirects
            spec.contentType?.let { connection.setRequestProperty("Content-Type", it) }
            for ((k, v) in spec.headers) connection.setRequestProperty(k, v)
            if (spec.body.isNotEmpty()) {
                connection.doOutput = true
                val chunked = spec.headers.entries.any { it.key.equals("Transfer-Encoding", true) && it.value.contains("chunked", true) }
                if (chunked) connection.setChunkedStreamingMode(0) else connection.setFixedLengthStreamingMode(spec.body.sumOf { it.length })
                connection.outputStream.use { HttpBodies.write(spec.body, it) }
            }
            val status = connection.responseCode
            val headers = LinkedHashMap<String, String>()
            for ((k, v) in connection.headerFields) if (k != null) headers[k] = v.joinToString(", ")
            val stream: InputStream? = if (status >= 400) connection.errorStream else runCatching { connection.inputStream }.getOrNull()
            var body: ByteArray? = null
            var file: File? = null
            if (stream != null) stream.use { input ->
                when {
                    !spec.save -> { val buffer = ByteArray(8192); while (input.read(buffer) != -1) Unit }
                    spec.saveTo != null -> {
                        spec.saveTo.parentFile?.mkdirs()
                        spec.saveTo.outputStream().use { input.copyTo(it) }
                        file = spec.saveTo
                    }
                    else -> body = input.readBytes()
                }
            }
            HttpResult(status, headers, body, file)
        } catch (e: IOException) {
            throw BlockFailure("${e.javaClass.simpleName}: ${e.message}", e.javaClass.simpleName)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The small HTTP/1.1 server of HTTP accept and HTTP response (RESEARCH §27.3). One server per port;
 * it only answers while an HTTP accept block waits, and closes [idleMillis] after the last one.
 * An accepted request must be answered within [replyMillis], otherwise 500 is sent.
 */
class HttpServerHub(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val idleMillis: Long = 5_000,
    private val replyMillis: Long = 5_000,
) {
    data class AcceptSpec(val port: Int, val allInterfaces: Boolean, val uri: Regex, val method: String, val contentType: String?)

    /** An accepted request: [uri] holds the whole request URI and the capture groups. */
    class Request(
        val uri: List<String?>,
        val method: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private class Waiter(val spec: AcceptSpec, val result: CompletableDeferred<Pair<Request, Exchange>> = CompletableDeferred())

    /** An open connection waiting for its response. */
    private class Exchange(val socket: Socket) {
        @Volatile var done = false

        @Synchronized
        fun send(status: Int, headers: Map<String, String>, contentType: String?, body: List<BodyPart>) {
            if (done) return
            done = true
            socket.use { s ->
                val out = s.getOutputStream().buffered()
                val head = StringBuilder("HTTP/1.1 $status ${reason(status)}\r\n")
                contentType?.let { head.append("Content-Type: $it\r\n") }
                head.append("Content-Length: ${body.sumOf { it.length }}\r\n")
                head.append("Connection: close\r\n")
                for ((k, v) in headers) {
                    if (k.equals("Content-Length", true) || k.equals("Connection", true)) continue
                    head.append("$k: $v\r\n")
                }
                head.append("\r\n")
                out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                HttpBodies.write(body, out)
                out.flush()
            }
        }
    }

    private inner class Server(val port: Int, val allInterfaces: Boolean) {
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(if (allInterfaces) InetSocketAddress(port) else InetSocketAddress(InetAddress.getLoopbackAddress(), port))
        }
        val waiters = mutableListOf<Waiter>()
        val scope = CoroutineScope(SupervisorJob() + io)
        @Volatile var lastUse = System.currentTimeMillis()

        init {
            scope.launch {
                while (isActive) {
                    val client = try {
                        socket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    scope.launch { handle(this@Server, client) }
                }
            }
            scope.launch {
                while (isActive) {
                    delay(500)
                    val idle = synchronized(waiters) { waiters.isEmpty() } && System.currentTimeMillis() - lastUse >= idleMillis
                    if (idle && removeIfIdle(this@Server)) break
                }
            }
        }

        fun close() {
            runCatching { socket.close() }
            scope.cancel()
        }
    }

    private val servers = HashMap<Int, Server>()
    private val pending = ConcurrentHashMap<String, Exchange>()
    private val timers = CoroutineScope(SupervisorJob() + io)

    private fun removeIfIdle(server: Server): Boolean = synchronized(servers) {
        if (synchronized(server.waiters) { server.waiters.isNotEmpty() }) return false
        if (servers[server.port] === server) servers.remove(server.port)
        server.close()
        true
    }

    private fun server(spec: AcceptSpec): Server = synchronized(servers) {
        servers[spec.port]?.let {
            if (it.allInterfaces != spec.allInterfaces) {
                throw BlockFailure("Port ${spec.port} is already served on ${if (it.allInterfaces) "all interfaces" else "loopback"}")
            }
            return it
        }
        val server = try {
            Server(spec.port, spec.allInterfaces)
        } catch (e: IOException) {
            throw BlockFailure("Can't listen on port ${spec.port}: ${e.message}", e.javaClass.simpleName)
        }
        servers[spec.port] = server
        server
    }

    /** Waits for a request matching [spec]; the connection stays open for [respond] under [key]. */
    suspend fun accept(key: String, spec: AcceptSpec): Request {
        val waiter = Waiter(spec)
        val server = server(spec)
        synchronized(server.waiters) { server.waiters += waiter }
        server.lastUse = System.currentTimeMillis()
        var handed = false
        try {
            val (request, exchange) = waiter.result.await()
            handed = true
            pending.put(key, exchange)?.send(500, emptyMap(), null, emptyList())
            timers.launch {
                delay(replyMillis)
                if (pending.remove(key, exchange)) exchange.send(500, emptyMap(), "text/plain", listOf(BodyPart.Bytes("No response".toByteArray())))
            }
            return request
        } finally {
            synchronized(server.waiters) { server.waiters -= waiter }
            server.lastUse = System.currentTimeMillis()
            // a request that arrived just as the block was stopped must not hang until the client times out
            if (!handed && !waiter.result.completeExceptionally(kotlinx.coroutines.CancellationException("Stopped"))) {
                @OptIn(ExperimentalCoroutinesApi::class)
                val exchange = runCatching { waiter.result.getCompleted().second }.getOrNull()
                if (exchange != null) withContext(NonCancellable + io) { runCatching { exchange.send(503, emptyMap(), null, emptyList()) } }
            }
        }
    }

    /** Sends the response to the request [key] accepted; fails if there is none (any more). */
    suspend fun respond(key: String, status: Int, headers: Map<String, String>, contentType: String?, body: List<BodyPart>) {
        val exchange = pending.remove(key)
            ?: throw BlockFailure("No accepted HTTP request to respond to; HTTP response must follow HTTP accept within ${replyMillis / 1000} seconds")
        withContext(io) {
            try {
                exchange.send(status, headers, contentType, body)
            } catch (e: IOException) {
                throw BlockFailure("Sending the response failed: ${e.message}", e.javaClass.simpleName)
            }
        }
    }

    /** Closes all servers and open requests. */
    fun close() {
        synchronized(servers) {
            servers.values.forEach { it.close() }
            servers.clear()
        }
        pending.values.forEach { runCatching { it.socket.close() } }
        pending.clear()
        timers.cancel()
    }

    private fun handle(server: Server, client: Socket) {
        val exchange = Exchange(client)
        try {
            client.soTimeout = READ_TIMEOUT_MILLIS
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readLine(input) ?: return client.close()
            val parts = requestLine.split(' ')
            if (parts.size < 3) return exchange.send(400, emptyMap(), null, emptyList())
            val method = parts[0]
            val target = parts[1]
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                headers[name] = headers[name]?.let { "$it, $value" } ?: value
            }
            val body = readBody(input, headers)
            server.lastUse = System.currentTimeMillis()
            val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
            var uriMatched = false
            while (true) {
                val waiter = synchronized(server.waiters) {
                    server.waiters.firstOrNull { w ->
                        val match = w.spec.uri.matches(target)
                        if (match) uriMatched = true
                        match && w.spec.method.equals(method, true) && typeMatches(w.spec.contentType, contentType) && !w.result.isCompleted
                    }?.also { server.waiters -= it }
                } ?: break
                val match = waiter.spec.uri.matchEntire(target)!!
                val request = Request(listOf(target) + match.groupValues.drop(1).map { it.ifEmpty { null } }, method, headers, body)
                if (waiter.result.complete(request to exchange)) return
            }
            exchange.send(if (uriMatched) 405 else 404, emptyMap(), null, emptyList())
        } catch (_: IOException) {
            runCatching { client.close() }
        }
    }

    private fun typeMatches(wanted: String?, actual: String?): Boolean {
        if (wanted.isNullOrBlank() || wanted == "*/*") return true
        val type = actual?.substringBefore(';')?.trim() ?: return false
        return if (wanted.endsWith("/*")) type.startsWith(wanted.dropLast(1), true) else type.equals(wanted.substringBefore(';').trim(), true)
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (out.size() > MAX_LINE) throw IOException("Line too long")
            out.write(b)
        }
        return out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        if (header("Transfer-Encoding")?.contains("chunked", true) == true) {
            val out = ByteArrayOutputStream()
            while (true) {
                val size = readLine(input)?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: throw IOException("Bad chunk")
                if (size == 0) {
                    while (readLine(input)?.isNotEmpty() == true) Unit
                    break
                }
                if (out.size() + size > MAX_BODY) throw IOException("Body too large")
                out.write(readExactly(input, size))
                readLine(input)
            }
            return out.toByteArray()
        }
        val length = header("Content-Length")?.toLongOrNull() ?: 0L
        if (length > MAX_BODY) throw IOException("Body too large")
        return readExactly(input, length.toInt())
    }

    /** InputStream.readNBytes needs Android 13; this reads exactly [n] bytes or fails. */
    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val bytes = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(bytes, read, n - read)
            if (r < 0) throw IOException("Unexpected end of request body")
            read += r
        }
        return bytes
    }

    private companion object {
        const val READ_TIMEOUT_MILLIS = 15_000
        const val MAX_LINE = 16_384
        const val MAX_BODY = 64 * 1024 * 1024

        fun reason(status: Int) = when (status) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            301 -> "Moved Permanently"
            302 -> "Found"
            304 -> "Not Modified"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
    }
}
