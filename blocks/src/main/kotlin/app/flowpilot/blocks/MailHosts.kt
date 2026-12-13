package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Username and password of a generic credentials account. */
data class Credentials(val username: String, val password: String)

/**
 * Generic credentials accounts (RESEARCH §44): named accounts holding a username and password,
 * which flows use without reading them.
 */
interface CredentialHost {
    /** Adds the account [name] or replaces its username and password. */
    fun put(name: String, username: String, password: String)

    /** Credentials of the account [name]; null if there is no such generic account. */
    fun get(name: String): Credentials?
}

/** Connection security of E-mail send. */
enum class MailSecurity(val id: String, val label: String, val help: String) {
    NONE("none", "None", "Plain connection, nothing is encrypted."),
    STARTTLS_OPTIONAL("starttls_optional", "STARTTLS if available", "Switch to TLS when the server offers it."),
    STARTTLS("starttls", "STARTTLS", "Require the switch to TLS; fail if the server doesn't offer it."),
    TLS("tls", "SSL/TLS", "Encrypt from the start (usually port 465)."),
    ;

    companion object {
        fun byId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** A file attached to an e-mail. */
class MailAttachment(val name: String, val mimeType: String, val open: () -> InputStream)

/** An e-mail as E-mail send composes it; [to], [cc] and [bcc] are header forms ("Name <a@b>" or "a@b"). */
data class MailMessage(
    val from: String,
    val to: List<String>,
    val cc: List<String>,
    val bcc: List<String>,
    val subject: String?,
    val body: String?,
)

/** RFC 5322 / MIME text of an e-mail, written line by line (without line ends). */
object MimeWriter {
    private val DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH)
    private const val LINE_BYTES = 57 // 76 base64 characters

    /** The bare address of "Name <a@b>", or [address] itself. */
    fun bareAddress(address: String): String {
        val open = address.lastIndexOf('<')
        val close = address.lastIndexOf('>')
        return if (open >= 0 && close > open) address.substring(open + 1, close).trim() else address.trim()
    }

    /** [text] as is if it's printable ASCII, else as RFC 2047 encoded words (folded). */
    fun encodeHeader(text: String): String {
        if (text.all { it in ' '..'~' }) return text
        val words = ArrayList<String>()
        val chunk = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + len > 45 && chunk.isNotEmpty()) {
                words += word(chunk.toString())
                chunk.clear()
                bytes = 0
            }
            chunk.appendCodePoint(cp)
            bytes += len
            i += Character.charCount(cp)
        }
        if (chunk.isNotEmpty()) words += word(chunk.toString())
        return words.joinToString("\r\n ")
    }

    private fun word(text: String) = "=?UTF-8?B?" + Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8)) + "?="

    /** "Name <a@b>" with an encoded name if needed. */
    fun encodeAddress(address: String): String {
        val bare = bareAddress(address)
        val open = address.lastIndexOf('<')
        if (open <= 0) return bare
        val name = address.substring(0, open).trim().removeSurrounding("\"").trim()
        if (name.isEmpty()) return bare
        val shown = if (name.all { it in ' '..'~' }) "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else encodeHeader(name)
        return "$shown <$bare>"
    }

    /** Filename parameter, RFC 2231 encoded when it isn't plain ASCII. */
    private fun filename(name: String): String =
        if (name.all { it in ' '..'~' && it != '"' && it != '\\' }) {
            "filename=\"$name\""
        } else {
            "filename*=UTF-8''" + name.toByteArray(Charsets.UTF_8).joinToString("") { b ->
                val c = b.toInt() and 0xFF
                if (c.toChar().isLetterOrDigit() && c < 0x80 || c.toChar() in "-._~") c.toChar().toString() else "%%%02X".format(c)
            }
        }

    /**
     * Writes [message] with [attachments]; [line] gets each line without CRLF. The BCC recipients
     * are not written. [boundary] separates the parts of a multipart message.
     */
    fun write(
        message: MailMessage,
        attachments: List<MailAttachment>,
        date: ZonedDateTime,
        messageId: String,
        boundary: String,
        line: (String) -> Unit,
    ) {
        fun header(name: String, value: String) = "$name: $value".split("\r\n").forEach(line)
        header("Date", DATE.format(date))
        header("From", encodeAddress(message.from))
        if (message.to.isNotEmpty()) header("To", message.to.joinToString(",\r\n ") { encodeAddress(it) })
        if (message.cc.isNotEmpty()) header("Cc", message.cc.joinToString(",\r\n ") { encodeAddress(it) })
        message.subject?.let { header("Subject", encodeHeader(it)) }
        header("Message-ID", "<$messageId>")
        header("MIME-Version", "1.0")
        val text = (message.body ?: "").replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
        if (attachments.isEmpty()) {
            textPart(text, line)
            return
        }
        header("Content-Type", "multipart/mixed; boundary=\"$boundary\"")
        line("")
        line("This is a multi-part message in MIME format.")
        line("--$boundary")
        textPart(text, line)
        for (attachment in attachments) {
            line("--$boundary")
            line("Content-Type: ${attachment.mimeType}")
            line("Content-Transfer-Encoding: base64")
            line("Content-Disposition: attachment; ${filename(attachment.name)}")
            line("")
            attachment.open().use { base64Lines(it, line) }
        }
        line("--$boundary--")
    }

    private fun textPart(text: ByteArray, line: (String) -> Unit) {
        line("Content-Type: text/plain; charset=UTF-8")
        line("Content-Transfer-Encoding: base64")
        line("")
        base64Lines(text.inputStream(), line)
    }

    private fun base64Lines(input: InputStream, line: (String) -> Unit) {
        val buffer = ByteArray(LINE_BYTES)
        val encoder = Base64.getEncoder()
        while (true) {
            var filled = 0
            while (filled < LINE_BYTES) {
                val n = input.read(buffer, filled, LINE_BYTES - filled)
                if (n < 0) break
                filled += n
            }
            if (filled == 0) return
            line(encoder.encodeToString(buffer.copyOf(filled)))
            if (filled < LINE_BYTES) return
        }
    }
}

/** Where E-mail send delivers to. */
data class SmtpServer(
    val host: String,
    val port: Int,
    val security: MailSecurity,
    val trustAll: Boolean,
    val credentials: Credentials?,
)

/**
 * A small SMTP client (RFC 5321) with STARTTLS (RFC 3207) and AUTH PLAIN/LOGIN (RFC 4954). One
 * message per connection. Blocking: run it on an I/O thread; [close] aborts it.
 */
class SmtpClient(
    private val server: SmtpServer,
    private val connectTimeoutMillis: Int = 30_000,
    private val readTimeoutMillis: Int = 60_000,
) {
    private var socket: Socket? = null
    private lateinit var reader: BufferedReader
    private lateinit var out: OutputStream

    /** A reply: code and text lines. */
    data class Reply(val code: Int, val lines: List<String>) {
        val text: String get() = lines.joinToString(" ")
    }

    @Volatile
    private var closed = false

    fun close() {
        closed = true
        runCatching { socket?.close() }
    }

    /** Sends [message] to all recipients (To, CC and BCC); [writeData] writes the DATA lines. */
    fun send(message: MailMessage, writeData: ((String) -> Unit) -> Unit) {
        val recipients = (message.to + message.cc + message.bcc).map { MimeWriter.bareAddress(it) }.filter { it.isNotEmpty() }
        if (recipients.isEmpty()) throw BlockFailure("No recipient", "IllegalArgumentException")
        try {
            connect()
            var extensions = hello()
            val tls = socket is SSLSocket
            if (!tls && server.security != MailSecurity.NONE) {
                val offered = extensions.any { it.equals("STARTTLS", ignoreCase = true) }
                if (offered) {
                    expect(command("STARTTLS"), 220)
                    upgrade()
                    extensions = hello()
                } else if (server.security == MailSecurity.STARTTLS) {
                    throw failure("The server doesn't offer STARTTLS")
                }
            }
            server.credentials?.let { login(it, extensions) }
            expect(command("MAIL FROM:<${MimeWriter.bareAddress(message.from)}>"), 250)
            for (recipient in recipients) expect(command("RCPT TO:<$recipient>"), 250, 251)
            expect(command("DATA"), 354)
            writeData { text ->
                // dot-stuffing (RFC 5321 §4.5.2)
                write(if (text.startsWith(".")) ".$text" else text)
            }
            expect(command("."), 250)
            runCatching { command("QUIT") }
        } catch (e: BlockFailure) {
            throw e
        } catch (e: Exception) {
            if (closed) throw e
            throw BlockFailure("E-mail not sent: ${e.message ?: e.javaClass.simpleName}", "IOException", e)
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun connect() {
        val plain = Socket()
        socket = plain
        if (closed) throw java.io.IOException("cancelled")
        plain.connect(InetSocketAddress(server.host, server.port), connectTimeoutMillis)
        plain.soTimeout = readTimeoutMillis
        if (server.security == MailSecurity.TLS) layer(plain) else streams(plain)
        expect(read(), 220)
    }

    private fun upgrade() = layer(socket!!)

    private fun layer(plain: Socket) {
        val factory: SSLSocketFactory = if (server.trustAll) trustAllFactory() else SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = factory.createSocket(plain, server.host, server.port, true) as SSLSocket
        if (!server.trustAll) ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        ssl.soTimeout = readTimeoutMillis
        ssl.startHandshake()
        socket = ssl
        streams(ssl)
    }

    private fun streams(s: Socket) {
        reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
        out = s.getOutputStream().buffered()
    }

    /** EHLO (HELO if refused); the extension keywords. */
    private fun hello(): List<String> {
        val local = socket!!.localAddress
        val name = if (local is Inet6Address) "[IPv6:${local.hostAddress?.substringBefore('%')}]" else "[${local.hostAddress}]"
        val reply = command("EHLO $name")
        if (reply.code == 250) return reply.lines.drop(1)
        expect(command("HELO $name"), 250)
        return emptyList()
    }

    private fun login(credentials: Credentials, extensions: List<String>) {
        val mechanisms = extensions.firstOrNull { it.uppercase().startsWith("AUTH") }
            ?.split(' ', '=')?.drop(1)?.map { it.uppercase() }.orEmpty()
        val encoder = Base64.getEncoder()
        fun b64(text: String) = encoder.encodeToString(text.toByteArray(Charsets.UTF_8))
        when {
            "PLAIN" in mechanisms -> expect(command("AUTH PLAIN " + b64("\u0000${credentials.username}\u0000${credentials.password}")), 235)
            "LOGIN" in mechanisms -> {
                expect(command("AUTH LOGIN"), 334)
                expect(command(b64(credentials.username)), 334)
                expect(command(b64(credentials.password)), 235)
            }
            else -> throw failure("The server offers no supported log in (PLAIN, LOGIN)")
        }
    }

    private fun write(text: String) {
        out.write(text.toByteArray(Charsets.UTF_8))
        out.write(CRLF)
    }

    private fun command(text: String): Reply {
        write(text)
        out.flush()
        return read()
    }

    private fun read(): Reply {
        val lines = ArrayList<String>()
        while (true) {
            val line = reader.readLine() ?: throw java.io.IOException("Connection closed by the server")
            if (line.length < 3) throw java.io.IOException("Invalid reply '$line'")
            lines += line.drop(4)
            if (line.length == 3 || line[3] != '-') return Reply(line.take(3).toIntOrNull() ?: throw java.io.IOException("Invalid reply '$line'"), lines)
        }
    }

    private fun expect(reply: Reply, vararg codes: Int) {
        if (reply.code !in codes) throw failure("Server replied ${reply.code} ${reply.text}".trim())
    }

    private fun failure(message: String) = BlockFailure("E-mail not sent: $message", "IOException")

    private fun trustAllFactory(): SSLSocketFactory {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }.socketFactory
    }

    private companion object {
        val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
    }
}
