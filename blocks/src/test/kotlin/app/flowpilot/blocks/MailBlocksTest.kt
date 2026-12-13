package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/** Account generic add and E-mail send (RESEARCH §44). */
@OptIn(ExperimentalCoroutinesApi::class)
class MailBlocksTest {
    /** A scripted SMTP server on localhost: records commands and the DATA text. */
    private class FakeSmtp(private val extensions: List<String>, private val rcptReply: String = "250 OK") {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val commands: MutableList<String> = Collections.synchronizedList(ArrayList())
        val data = StringBuilder()
        val port get() = server.localPort

        init {
            thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                        val out = socket.getOutputStream()
                        fun reply(text: String) = out.write("$text\r\n".toByteArray()).also { out.flush() }
                        reply("220 test ESMTP")
                        while (true) {
                            val line = input.readLine() ?: break
                            commands += line
                            val verb = line.substringBefore(' ').uppercase()
                            when {
                                verb == "EHLO" -> reply((listOf("test") + extensions).let { all ->
                                    all.dropLast(1).joinToString("") { "250-$it\r\n" } + "250 " + all.last()
                                })
                                verb == "AUTH" -> reply("235 OK")
                                verb == "RCPT" -> reply(rcptReply)
                                verb == "DATA" -> {
                                    reply("354 go")
                                    while (true) {
                                        val d = input.readLine() ?: break
                                        if (d == ".") break
                                        data.append(d).append('\n')
                                    }
                                    reply("250 queued")
                                }
                                verb == "QUIT" -> {
                                    reply("221 bye")
                                    break
                                }
                                else -> reply("250 OK")
                            }
                        }
                    }
                }
            }
        }
    }

    private val fakes = Fakes()
    private var smtp: FakeSmtp? = null

    @AfterEach
    fun close() {
        smtp?.server?.close()
    }

    private fun send(server: FakeSmtp, params: Map<String, ParamValue>) = testFlow(
        begin(1, 2),
        block(2, "messaging.email_send", Port.OK to 3,
            params = mapOf("host" to fixed("127.0.0.1"), "port" to fixed(server.port), "security" to fixed("none")) + params),
        log(3, "sent"),
    )

    @Test
    fun `e-mail send logs in with the generic account and sends to all recipients`() = runTest {
        val server = FakeSmtp(listOf("AUTH LOGIN PLAIN", "8BITMIME")).also { smtp = it }
        val attachment = File(fakes.root, "notes.txt").apply { writeText("hello file") }
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "content.account_generic_add", Port.OK to 3,
                params = mapOf("name" to fixed("mail"), "username" to fixed("me@example.org"), "password" to fixed("pw"))),
            block(3, "messaging.email_send", Port.OK to 4, params = mapOf(
                "host" to fixed("127.0.0.1"), "port" to fixed(server.port), "security" to fixed("starttls_optional"),
                "account" to fixed("mail"), "to" to expr("[\"Anna Müller <anna@example.org>\", \"bob@example.org\"]"),
                "cc" to fixed("carl@example.org"), "bcc" to fixed("dora@example.org"),
                "subject" to fixed("Grüße"), "message" to fixed("Line 1\n.dot line"), "attachments" to fixed("notes.txt"),
            )),
            log(4, "sent"),
        ))
        advanceUntilIdle()
        assertEquals(listOf("sent"), engine.appended())
        assertEquals(Credentials("me@example.org", "pw"), fakes.credentials.get("mail"))
        val commands = server.commands.toList()
        // no STARTTLS offered: stays plain; AUTH PLAIN preferred
        assertEquals("AUTH PLAIN " + Base64.getEncoder().encodeToString("\u0000me@example.org\u0000pw".toByteArray()), commands[1])
        assertEquals(
            listOf("MAIL FROM:<me@example.org>", "RCPT TO:<anna@example.org>", "RCPT TO:<bob@example.org>",
                "RCPT TO:<carl@example.org>", "RCPT TO:<dora@example.org>", "DATA", "QUIT"),
            commands.drop(2),
        )
        val text = server.data.toString()
        assertTrue(text.contains("To: =?UTF-8?B?QW5uYSBNw7xsbGVy?= <anna@example.org>,\n bob@example.org\n"), text)
        assertTrue(text.contains("Cc: carl@example.org\n"))
        assertFalse(text.contains("dora"))
        assertTrue(text.contains("Subject: =?UTF-8?B?R3LDvMOfZQ==?=\n"))
        assertTrue(text.contains("Content-Type: multipart/mixed"))
        assertTrue(text.contains("Content-Disposition: attachment; filename=\"notes.txt\"\n\naGVsbG8gZmlsZQ==\n"))
        assertTrue(text.contains(Base64.getEncoder().encodeToString("Line 1\r\n.dot line".toByteArray())))
    }

    @Test
    fun `required STARTTLS and refused recipients fail`() = runTest {
        val plain = FakeSmtp(listOf("SIZE 1000")).also { smtp = it }
        val engine = engineWith(fakes)
        engine.start(send(plain, mapOf("security" to fixed("starttls"), "from" to fixed("a@b.c"), "to" to fixed("x@y.z"))))
        advanceUntilIdle()
        assertEquals(listOf("E-mail not sent: The server doesn't offer STARTTLS"), engine.appended())
        plain.server.close()

        val refusing = FakeSmtp(listOf("SIZE 1000"), rcptReply = "550 No such user").also { smtp = it }
        val other = engineWith(fakes)
        other.start(send(refusing, mapOf("from" to fixed("a@b.c"), "to" to fixed("x@y.z"))).copy(id = "flow-2"))
        advanceUntilIdle()
        assertEquals(listOf("E-mail not sent: Server replied 550 No such user"), other.appended("flow-2"))
    }

    @Test
    fun `missing account or sender is an error before connecting`() = runTest {
        val server = SmtpServer("127.0.0.1", 1, MailSecurity.NONE, false, null)
        assertThrows<BlockFailure> { SmtpClient(server).send(MailMessage("a@b.c", emptyList(), emptyList(), emptyList(), null, null)) {} }
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "messaging.email_send", Port.OK to 3,
            params = mapOf("host" to fixed("h"), "account" to fixed("nope"), "to" to fixed("x@y.z"))), log(3, "sent")))
        advanceUntilIdle()
        assertEquals(listOf("No generic credentials account 'nope'"), engine.appended())
    }

    @Test
    fun `MIME text folds long subjects and encodes file names`() {
        val lines = ArrayList<String>()
        val message = MailMessage("\"Me\" <me@x.org>", listOf("y@x.org"), emptyList(), emptyList(), "Ä".repeat(30), "hi")
        val date = ZonedDateTime.of(2026, 12, 13, 10, 5, 0, 0, ZoneOffset.ofHours(1))
        MimeWriter.write(message, listOf(MailAttachment("bild ä.jpg", "image/jpeg") { ByteArray(100).inputStream() }), date, "id@x.org", "B", lines::add)
        assertEquals("Date: Sun, 13 Dec 2026 10:05:00 +0100", lines[0])
        assertEquals("From: \"Me\" <me@x.org>", lines[1])
        val subject = lines.indexOfFirst { it.startsWith("Subject:") }
        // 30 × 2 bytes split into words of at most 45 bytes
        assertTrue(lines[subject + 1].startsWith(" =?UTF-8?B?"))
        assertTrue(lines.contains("Content-Disposition: attachment; filename*=UTF-8''bild%20%C3%A4.jpg"))
        assertEquals("--B--", lines.last())
        assertTrue(lines.filter { it.matches(Regex("[A-Za-z0-9+/=]+")) }.all { it.length <= 76 })
    }
}
