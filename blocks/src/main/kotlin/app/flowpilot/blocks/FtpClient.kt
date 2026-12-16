package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.Charset
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Connection security of the FTP blocks (RESEARCH §48). */
enum class FtpSecurity(val id: String, val label: String) {
    NONE("none", "None (plain FTP)"),
    EXPLICIT("explicit", "FTPS explicit (AUTH TLS)"),
    IMPLICIT("implicit", "FTPS implicit"),
    ;

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** Where and how to connect; [credentials] null = anonymous. */
data class FtpServer(
    val host: String,
    val port: Int,
    val credentials: Credentials?,
    val encoding: Charset = Charsets.UTF_8,
    val security: FtpSecurity = FtpSecurity.NONE,
    val trustAll: Boolean = false,
    val protectData: Boolean = false,
)

/** One item of a remote directory; [modified] in milliseconds, if the server tells. */
data class FtpEntry(val name: String, val directory: Boolean, val modified: Long?)

/** FTP paths: normalized, "/" separated, relative ones start at the login directory. */
object FtpPaths {
    fun normalize(path: String): String {
        val absolute = path.startsWith("/")
        val parts = ArrayList<String>()
        for (part in path.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty() && parts.last() != "..") parts.removeAt(parts.lastIndex) else if (!absolute) parts += ".."
                else -> parts += part
            }
        }
        val joined = parts.joinToString("/")
        return if (absolute) "/$joined" else joined.ifEmpty { "." }
    }

    fun parent(path: String): String = when {
        path == "/" || path == "." -> path
        '/' !in path -> "."
        else -> path.substringBeforeLast('/').ifEmpty { "/" }
    }

    fun name(path: String) = path.substringAfterLast('/')

    fun child(dir: String, name: String) = when (dir) {
        "." -> name
        "/" -> "/$name"
        else -> "$dir/$name"
    }
}

/**
 * A small FTP client (RFC 959, 2228, 2389, 3659): login, FTPS explicit/implicit with protected data
 * channel, passive mode (EPSV, then PASV), MLSD with a LIST fallback, binary transfers.
 */
class FtpClient(
    private val server: FtpServer,
    private val connectTimeoutMillis: Int = 20_000,
    private val readTimeoutMillis: Int = 60_000,
) : Closeable {
    data class Reply(val code: Int, val text: String)

    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null
    @Volatile private var data: Socket? = null
    private lateinit var reader: BufferedReader
    private lateinit var out: OutputStream
    private var features: Set<String> = emptySet()
    private var home: String = "/"

    /** Ends the connection; a blocking read or transfer fails at once. */
    override fun close() {
        closed = true
        runCatching { data?.close() }
        runCatching { socket?.close() }
    }

    fun connect() {
        val plain = Socket()
        socket = plain
        if (closed) throw IOException("cancelled")
        plain.connect(InetSocketAddress(server.host, server.port), connectTimeoutMillis)
        plain.soTimeout = readTimeoutMillis
        if (server.security == FtpSecurity.IMPLICIT) layer(plain) else streams(plain)
        expect(read(), 220)
        if (server.security == FtpSecurity.EXPLICIT) {
            expect(command("AUTH TLS"), 234)
            layer(plain)
        }
        val user = server.credentials?.username?.ifEmpty { null } ?: "anonymous"
        val pass = server.credentials?.password ?: "anonymous@"
        var reply = command("USER $user")
        if (reply.code == 331) reply = command("PASS $pass")
        if (reply.code == 332) throw failure("Server needs an account (ACCT), not supported")
        if (reply.code !in 200..299) throw BlockFailure("FTP log in failed: ${reply.code} ${reply.text}".trim(), "IOException")
        if (server.security != FtpSecurity.NONE) {
            command("PBSZ 0")
            expect(command(if (server.protectData) "PROT P" else "PROT C"), 200)
        }
        val feat = command("FEAT")
        features = if (feat.code == 211) feat.text.lines().drop(1).map { it.trim().uppercase(Locale.ROOT) }.toSet() else emptySet()
        if (features.any { it.startsWith("UTF8") } && server.encoding == Charsets.UTF_8) command("OPTS UTF8 ON")
        expect(command("TYPE I"), 200)
        home = pwd()
    }

    fun quit() {
        runCatching { command("QUIT") }
        close()
    }

    private fun pwd(): String {
        val reply = command("PWD")
        return Regex("\"((?:[^\"]|\"\")*)\"").find(reply.text)?.groupValues?.get(1)?.replace("\"\"", "\"") ?: "/"
    }

    /** Whether [path] is a directory (CWD into it and back). */
    fun isDirectory(path: String): Boolean {
        if (path == "." || path == "/") return true
        val ok = command("CWD $path").code in 200..299
        if (ok) command("CWD $home")
        return ok
    }

    /** Entries of the directory [path]; fails if it isn't one. */
    fun list(path: String): List<FtpEntry> {
        if (features.any { it == "MLSD" || it.startsWith("MLST") }) {
            val text = transfer("MLSD $path") { String(it.readBytes(), server.encoding) }
            return text.lines().mapNotNull(::parseMlsd).filter { it.name != "." && it.name != ".." }
        }
        if (!isDirectory(path)) throw BlockFailure("No such directory: $path", "FileNotFoundException")
        val text = transfer("LIST $path") { String(it.readBytes(), server.encoding) }
        return text.lines().mapNotNull { parseList(it) }.filter { it.name != "." && it.name != ".." }
    }

    fun retrieve(path: String, target: OutputStream) {
        transfer("RETR $path") { it.copyTo(target) }
    }

    fun store(path: String, source: InputStream) {
        transferOut("STOR $path") { source.copyTo(it) }
    }

    fun deleteFile(path: String) = expect(command("DELE $path"), 250)

    fun removeDirectory(path: String) = expect(command("RMD $path"), 250)

    fun makeDirectory(path: String) {
        val reply = command("MKD $path")
        if (reply.code != 257 && !isDirectory(path)) expect(reply, 257)
    }

    /** Opens a passive data connection, then runs [command] and reads its data. */
    private fun <T> transfer(command: String, read: (InputStream) -> T): T {
        val channel = openData()
        try {
            expectPreliminary(command(command))
            val result = protect(channel).getInputStream().use(read)
            runCatching { channel.close() }
            expect(read(), 226, 250)
            return result
        } finally {
            runCatching { channel.close() }
            data = null
        }
    }

    private fun transferOut(command: String, write: (OutputStream) -> Unit) {
        val channel = openData()
        try {
            expectPreliminary(command(command))
            val socket = protect(channel)
            socket.getOutputStream().let { stream ->
                write(stream)
                stream.flush()
            }
            socket.close()
            expect(read(), 226, 250)
        } finally {
            runCatching { channel.close() }
            data = null
        }
    }

    private fun expectPreliminary(reply: Reply) {
        if (reply.code != 125 && reply.code != 150) {
            if (reply.code == 550) throw BlockFailure("FTP: ${reply.text}".trim(), "FileNotFoundException")
            throw failure("Server replied ${reply.code} ${reply.text}".trim())
        }
    }

    private fun protect(channel: Socket): Socket {
        if (server.security == FtpSecurity.NONE || !server.protectData) return channel
        val ssl = factory().createSocket(channel, server.host, channel.port, true) as SSLSocket
        ssl.useClientMode = true
        ssl.soTimeout = readTimeoutMillis
        ssl.startHandshake()
        data = ssl
        return ssl
    }

    private fun openData(): Socket {
        // the server's address from PASV is ignored: behind NAT it is often a private one (App decision)
        val port = epsv() ?: pasv()
        val channel = Socket()
        data = channel
        if (closed) throw IOException("cancelled")
        channel.connect(InetSocketAddress(socket!!.inetAddress, port), connectTimeoutMillis)
        channel.soTimeout = readTimeoutMillis
        return channel
    }

    private fun epsv(): Int? {
        val reply = command("EPSV")
        if (reply.code != 229) return null
        return Regex("""\(\s*(.)\1\1(\d+)\1\s*\)""").find(reply.text)?.groupValues?.get(2)?.toIntOrNull()
    }

    private fun pasv(): Int {
        val reply = command("PASV")
        expect(reply, 227)
        val numbers = Regex("""(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)""").find(reply.text)?.groupValues?.drop(1)?.map { it.toInt() }
            ?: throw failure("Can't read the PASV reply: ${reply.text}")
        return numbers[4] * 256 + numbers[5]
    }

    private fun layer(plain: Socket) {
        val ssl = factory().createSocket(plain, server.host, server.port, true) as SSLSocket
        if (!server.trustAll) ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        ssl.soTimeout = readTimeoutMillis
        ssl.startHandshake()
        socket = ssl
        streams(ssl)
    }

    private fun streams(s: Socket) {
        reader = BufferedReader(InputStreamReader(s.getInputStream(), server.encoding))
        out = s.getOutputStream().buffered()
    }

    private fun command(text: String): Reply {
        if (closed) throw IOException("cancelled")
        out.write((text + "\r\n").toByteArray(server.encoding))
        out.flush()
        return read()
    }

    private fun read(): Reply {
        val first = reader.readLine() ?: throw failure("Connection closed by the server")
        if (first.length < 3 || first.substring(0, 3).toIntOrNull() == null) throw failure("Unexpected reply: $first")
        val code = first.substring(0, 3).toInt()
        val lines = arrayListOf(first.drop(4))
        if (first.length > 3 && first[3] == '-') {
            while (true) {
                val line = reader.readLine() ?: throw failure("Connection closed by the server")
                if (line.startsWith("$code ")) {
                    lines += line.drop(4)
                    break
                }
                lines += line
            }
        }
        return Reply(code, lines.joinToString("\n"))
    }

    private fun expect(reply: Reply, vararg codes: Int) {
        if (reply.code in codes) return
        if (reply.code == 550) throw BlockFailure("FTP: ${reply.text}".trim(), "FileNotFoundException")
        throw failure("Server replied ${reply.code} ${reply.text}".trim())
    }

    private fun failure(message: String) = BlockFailure("FTP: $message", "IOException")

    private fun factory(): SSLSocketFactory {
        if (!server.trustAll) return SSLSocketFactory.getDefault() as SSLSocketFactory
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }.socketFactory
    }

    companion object {
        private val MLSD_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** One MLSD line: "type=file;modify=20240101120000; name" (times in UTC). */
        fun parseMlsd(line: String): FtpEntry? {
            val space = line.indexOf(' ')
            if (space <= 0) return null
            val facts = line.substring(0, space).split(';').filter { '=' in it }
                .associate { it.substringBefore('=').lowercase(Locale.ROOT) to it.substringAfter('=') }
            val type = facts["type"]?.lowercase(Locale.ROOT) ?: return null
            if (type == "cdir" || type == "pdir") return null
            val modified = facts["modify"]?.take(14)?.let {
                runCatching { LocalDateTime.parse(it, MLSD_TIME).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
            }
            return FtpEntry(line.substring(space + 1), type == "dir", modified)
        }

        /** One LIST line in Unix ("drwxr-xr-x 2 u g 4096 Jan 1 12:00 name") or DOS style; times as UTC ⚠. */
        fun parseList(line: String, today: LocalDate = LocalDate.now(ZoneOffset.UTC)): FtpEntry? {
            val unix = Regex("""^([dl\-])[rwxsStT\-]{9}\S*\s+\d+\s+\S+\s+\S+\s+\d+\s+(\w{3})\s+(\d{1,2})\s+(\d{1,2}:\d{2}|\d{4})\s+(.+)$""")
            unix.find(line)?.let { m ->
                val (kind, mon, day, timeOrYear, rest) = m.destructured
                val month = MONTHS.indexOf(mon.lowercase(Locale.ROOT)) + 1
                val name = if (kind == "l") rest.substringBefore(" -> ") else rest
                val modified = runCatching {
                    if (':' in timeOrYear) {
                        var date = LocalDate.of(today.year, month, day.toInt())
                        if (date.isAfter(today.plusDays(1))) date = date.minusYears(1)
                        val (h, min) = timeOrYear.split(':').map { it.toInt() }
                        date.atTime(h, min)
                    } else {
                        LocalDate.of(timeOrYear.toInt(), month, day.toInt()).atStartOfDay()
                    }.toInstant(ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
                return FtpEntry(name, kind == "d", modified)
            }
            val dos = Regex("""^(\d{2})-(\d{2})-(\d{2,4})\s+(\d{1,2}):(\d{2})(AM|PM)?\s+(<DIR>|\d+)\s+(.+)$""", RegexOption.IGNORE_CASE)
            dos.find(line)?.let { m ->
                val (mm, dd, yy, hh, min, ampm, size, name) = m.destructured
                val year = yy.toInt().let { if (it < 100) if (it < 70) 2000 + it else 1900 + it else it }
                var hour = hh.toInt() % 12
                if (ampm.equals("PM", true)) hour += 12 else if (ampm.isEmpty()) hour = hh.toInt()
                val modified = runCatching {
                    LocalDateTime.of(year, mm.toInt(), dd.toInt(), hour, min.toInt()).toInstant(ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
                return FtpEntry(name, size.equals("<DIR>", true), modified)
            }
            return null
        }
    }
}
