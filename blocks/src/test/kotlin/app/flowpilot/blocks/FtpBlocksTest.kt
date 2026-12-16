package app.flowpilot.blocks

import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Collections
import kotlin.concurrent.thread

/** FTP delete, download, list, make directory, upload (RESEARCH §48), against a local test server. */
@OptIn(ExperimentalCoroutinesApi::class)
class FtpBlocksTest {
    private val fakes = Fakes()
    private val remoteRoot: File = Files.createTempDirectory("ftp-root").toFile()
    private val server = FakeFtp(remoteRoot)

    @AfterEach
    fun stop() {
        server.close()
        remoteRoot.deleteRecursively()
    }

    private fun choices(vararg ids: String) = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive(it) }))

    private fun ftp(id: Int, type: String, next: Int?, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap()) =
        block(id, type, *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
            params = mapOf("host" to fixed("127.0.0.1"), "port" to fixed(server.port), "account" to fixed("ftp")) + params,
            outputs = outputs)

    private fun remote(path: String, text: String) = File(remoteRoot, path).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    @Test
    fun `upload, list, download and delete through MLSD and passive mode`() = runTest {
        fakes.credentials.put("ftp", "user", "secret")
        File(fakes.root, "up/a.txt").apply { parentFile.mkdirs(); writeText("A") }
        File(fakes.root, "up/b.log").writeText("B")
        File(fakes.root, "up/sub/c.txt").apply { parentFile.mkdirs(); writeText("C") }
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            ftp(2, "file.ftp_upload", 3, "localPath" to fixed("up"), "remotePath" to fixed("/backup/2024/"), "recursive" to fixed(true)),
            ftp(3, "file.ftp_upload", 4, "localPath" to fixed("up/*.txt"), "remotePath" to fixed("txt")),
            ftp(4, "file.ftp_list", 5, "remotePath" to fixed("/backup/2024/up"), outputs = mapOf("filenames" to "all")),
            ftp(5, "file.ftp_list", 6, "remotePath" to fixed("/backup/2024/up/*.txt"), "contentType" to choices("files"),
                outputs = mapOf("filenames" to "txt")),
            log(6, "{all}|{txt}", next = 7),
            ftp(7, "file.ftp_download", 8, "remotePath" to fixed("/backup/2024/up"), "localPath" to fixed("down"), "recursive" to fixed(true)),
            ftp(8, "file.ftp_delete", 9, "remotePath" to fixed("backup/./2024/../2024/up/*.log")),
            ftp(9, "file.ftp_delete", 10, "remotePath" to fixed("/txt"), "recursive" to fixed(true)),
            log(10, "done"),
        ))
        advanceUntilIdle()
        assertEquals(
            listOf(
                "[\"/backup/2024/up/a.txt\",\"/backup/2024/up/b.log\",\"/backup/2024/up/sub\"]|[\"/backup/2024/up/a.txt\"]",
                "done",
            ),
            engine.appended(),
        )
        assertEquals("C", File(fakes.root, "down/sub/c.txt").readText())
        assertEquals("B", File(fakes.root, "down/b.log").readText())
        assertFalse(File(remoteRoot, "backup/2024/up/b.log").exists())
        assertTrue(File(remoteRoot, "backup/2024/up/a.txt").exists())
        assertFalse(File(remoteRoot, "txt").exists())
        assertTrue("USER user" in server.commands && "PASS secret" in server.commands && "TYPE I" in server.commands)
    }

    @Test
    fun `make directory creates parents, list falls back to LIST without MLSD, anonymous log in`() = runTest {
        server.mlsd = false
        remote("pub/readme.txt", "R")
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "file.ftp_make_directory", Port.OK to 3, params = mapOf(
                "host" to fixed("127.0.0.1"), "port" to fixed(server.port), "remotePath" to fixed("/a/b/c"),
            )),
            block(3, "file.ftp_list", Port.OK to 4, params = mapOf(
                "host" to fixed("127.0.0.1"), "port" to fixed(server.port), "remotePath" to fixed("/pub"),
            ), outputs = mapOf("filenames" to "f")),
            log(4, "{f}", next = 5),
            block(5, "file.ftp_download", params = mapOf(
                "host" to fixed("127.0.0.1"), "port" to fixed(server.port), "remotePath" to fixed("/missing.txt"), "localPath" to fixed("x"),
            )),
        ))
        advanceUntilIdle()
        assertTrue(File(remoteRoot, "a/b/c").isDirectory)
        val lines = engine.appended()
        assertEquals("[\"/pub/readme.txt\"]", lines[0])
        assertTrue(lines[1].startsWith("No such file or directory: /missing.txt"), lines[1])
        assertTrue("USER anonymous" in server.commands)
    }

    @Test
    fun `list lines and paths are parsed`() {
        val today = LocalDate.of(2026, 3, 10)
        val unix = FtpClient.parseList("-rw-r--r--    1 ftp      ftp          1234 Mar  9 14:05 report final.pdf", today)!!
        assertEquals("report final.pdf", unix.name)
        assertEquals(LocalDate.of(2026, 3, 9).atTime(14, 5).toInstant(ZoneOffset.UTC).toEpochMilli(), unix.modified)
        assertEquals(LocalDate.of(2025, 12, 24).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            FtpClient.parseList("drwxr-xr-x 2 u g 4096 Dec 24  2025 old", today)!!.modified)
        assertEquals("link", FtpClient.parseList("lrwxrwxrwx 1 u g 4 Dec 24 2025 link -> target", today)!!.name)
        val dos = FtpClient.parseList("03-09-26  02:05PM       <DIR>          Docs", today)!!
        assertTrue(dos.directory)
        assertEquals("Docs", dos.name)
        val mlsd = FtpClient.parseMlsd("type=file;size=3;modify=20260309140500.123; a b.txt")!!
        assertEquals(FtpEntry("a b.txt", false, unix.modified), mlsd)
        assertEquals("/a/c", FtpPaths.normalize("/a/./b/../c/"))
        assertEquals("../x", FtpPaths.normalize("a/../../x"))
        assertEquals("/", FtpPaths.parent("/a"))
    }
}

/** A minimal FTP server on localhost: one session at a time, passive mode, files under [root]. */
private class FakeFtp(private val root: File) : AutoCloseable {
    private val control = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val port: Int = control.localPort
    val commands: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var mlsd = true

    init {
        thread(isDaemon = true) {
            while (!control.isClosed) {
                val socket = runCatching { control.accept() }.getOrNull() ?: break
                runCatching { session(socket) }
                runCatching { socket.close() }
            }
        }
    }

    override fun close() {
        control.close()
    }

    private fun session(socket: Socket) {
        val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val out = socket.getOutputStream()
        fun reply(text: String) {
            out.write("$text\r\n".toByteArray())
            out.flush()
        }
        var cwd = "/"
        var passive: ServerSocket? = null
        fun file(path: String) = File(root, FtpPaths.normalize(if (path.startsWith("/")) path else "$cwd/$path").trimStart('/'))
        fun withData(block: (Socket) -> Unit) {
            val server = passive ?: return reply("425 No data connection")
            reply("150 Opening data connection")
            server.accept().use(block)
            server.close()
            passive = null
            reply("226 Transfer complete")
        }
        reply("220 Test FTP")
        while (true) {
            val line = input.readLine() ?: return
            commands += line
            val verb = line.substringBefore(' ').uppercase()
            val arg = line.substringAfter(' ', "")
            when (verb) {
                "USER" -> reply("331 Password required")
                "PASS" -> reply("230 Logged in")
                "FEAT" -> reply(if (mlsd) "211-Features:\r\n MLSD\r\n UTF8\r\n211 End" else "211-Features:\r\n UTF8\r\n211 End")
                "OPTS", "TYPE" -> reply("200 OK")
                "PWD" -> reply("257 \"$cwd\" is current directory")
                "CWD" -> {
                    val dir = file(arg)
                    if (dir.isDirectory) {
                        cwd = "/" + dir.relativeTo(root).invariantSeparatorsPath
                        reply("250 OK")
                    } else {
                        reply("550 Not a directory")
                    }
                }
                "EPSV" -> {
                    passive = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
                    reply("229 Entering Extended Passive Mode (|||${passive!!.localPort}|)")
                }
                "MLSD" -> {
                    val dir = file(arg)
                    if (!dir.isDirectory) {
                        passive?.close()
                        passive = null
                        reply("550 No such directory")
                    } else {
                        withData { data ->
                            val text = dir.listFiles().orEmpty().joinToString("") {
                                "type=${if (it.isDirectory) "dir" else "file"};modify=20260101000000; ${it.name}\r\n"
                            }
                            data.getOutputStream().write(text.toByteArray())
                        }
                    }
                }
                "LIST" -> withData { data ->
                    val text = file(arg).listFiles().orEmpty().joinToString("") {
                        "${if (it.isDirectory) "d" else "-"}rw-r--r-- 1 u g ${it.length()} Jan  1  2026 ${it.name}\r\n"
                    }
                    data.getOutputStream().write(text.toByteArray())
                }
                "RETR" -> {
                    val f = file(arg)
                    if (!f.isFile) {
                        passive?.close()
                        passive = null
                        reply("550 No such file")
                    } else {
                        withData { it.getOutputStream().write(f.readBytes()) }
                    }
                }
                "STOR" -> {
                    val f = file(arg)
                    withData { data -> f.writeBytes(data.getInputStream().readBytes()) }
                }
                "DELE" -> reply(if (file(arg).isFile && file(arg).delete()) "250 Deleted" else "550 Can't delete")
                "RMD" -> reply(if (file(arg).isDirectory && file(arg).delete()) "250 Removed" else "550 Can't remove")
                "MKD" -> reply(if (file(arg).mkdir()) "257 \"$arg\" created" else "550 Can't create")
                "QUIT" -> {
                    reply("221 Bye")
                    return
                }
                else -> reply("502 Not implemented")
            }
        }
    }
}
