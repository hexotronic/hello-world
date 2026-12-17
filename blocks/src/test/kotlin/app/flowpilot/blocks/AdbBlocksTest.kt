package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Signature
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/** Shell command superuser, ADB shell command, ADB protocol set (RESEARCH §54). */
@OptIn(ExperimentalCoroutinesApi::class)
class AdbBlocksTest {
    private val fakes = Fakes()
    private var server: FakeAdbd? = null

    @AfterEach
    fun stop() {
        server?.close()
    }

    private fun adb(id: Int, type: String, next: Int?, vararg params: Pair<String, app.flowpilot.model.ParamValue>) =
        block(id, type, *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
            params = mapOf("host" to fixed("127.0.0.1"), "port" to fixed(server!!.port)) + params,
            outputs = mapOf("output" to "o", "error" to "e", "exitCode" to "x"))

    @Test
    fun `shell command superuser runs su -c with the whole command`() = runTest {
        fakes.shell.result = ShellResult(0, "uid=0(root)\n", "")
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.shell_command_superuser", Port.OK to 3,
            params = mapOf("command" to fixed("id | head -1")), outputs = mapOf("output" to "o")), log(3, "{o}")))
        advanceUntilIdle()
        assertEquals(listOf("su", "-c", "id | head -1"), fakes.shell.commands.single().first)
        assertEquals(listOf("uid=0(root)\n"), engine.appended())
    }

    @Test
    fun `adb shell command authenticates, then uses shell protocol v2`() = runTest {
        server = FakeAdbd(fakes.adb, shellV2 = true, acceptSignature = false)
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), adb(2, "apps.adb_shell_command", 3, "command" to fixed("ls /nope")), log(3, "[{o}][{e}][{x}]")))
        advanceUntilIdle()
        assertEquals(listOf("[out\n][err\n][2]"), engine.appended())
        // the signature was refused, so the public key was offered for the user to allow
        assertTrue(server!!.log.containsAll(listOf("AUTH 2", "AUTH 3", "OPEN shell,v2,raw:ls /nope")), server!!.log.toString())
        assertEquals(listOf<String?>(null), fakes.adb.aliases)
    }

    @Test
    fun `adb shell command falls back to the old shell with an exit marker`() = runTest {
        server = FakeAdbd(fakes.adb, shellV2 = false, acceptSignature = true)
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), adb(2, "apps.adb_shell_command", 3, "command" to fixed("true")), log(3, "[{o}][{x}]")))
        advanceUntilIdle()
        assertEquals(listOf("[hello][0]"), engine.appended())
        assertTrue(server!!.log.none { it == "AUTH 3" })
    }

    @Test
    fun `adb protocol set opens the tcpip service`() = runTest {
        server = FakeAdbd(fakes.adb, shellV2 = true, acceptSignature = true)
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), adb(2, "apps.adb_protocol_set", null, "protocol" to fixed("tcpip"), "tcpPort" to fixed(5556))))
        advanceUntilIdle()
        assertTrue("OPEN tcpip:5556" in server!!.log, server!!.log.toString())
    }

    @Test
    fun `tls is refused`() = runTest {
        server = FakeAdbd(fakes.adb, shellV2 = true, acceptSignature = true)
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), adb(2, "apps.adb_shell_command", null, "command" to fixed("id"), "tls" to fixed(true))))
        advanceUntilIdle()
        assertTrue(engine.appended().single().startsWith("ADB over TLS"))
    }

    @Test
    fun `public key is in adb's format`() {
        val key = fakes.adb.key(null).publicKey
        val text = String(AdbClient.publicKeyBytes(key, "me"), Charsets.UTF_8)
        assertTrue(text.endsWith(" me\u0000"))
        val b = ByteBuffer.wrap(Base64.getDecoder().decode(text.substringBefore(' '))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, b.int)
        val n0inv = b.int.toLong() and 0xFFFFFFFFL
        val words = LongArray(64) { b.int.toLong() and 0xFFFFFFFFL }
        val n = words.indices.reversed().fold(BigInteger.ZERO) { acc, i -> acc.shiftLeft(32).add(BigInteger.valueOf(words[i])) }
        assertEquals(key.modulus, n)
        assertEquals(BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE), BigInteger.valueOf(n0inv).multiply(BigInteger.valueOf(words[0])).mod(BigInteger.ONE.shiftLeft(32)))
        repeat(64) { b.int }
        assertEquals(65537, b.int)
    }
}

/** A minimal adbd: AUTH with the fake key, shell (v1 or v2) and the tcpip service. */
private class FakeAdbd(private val adb: FakeAdb, private val shellV2: Boolean, private val acceptSignature: Boolean) : AutoCloseable {
    private val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val port = socket.localPort
    val log: MutableList<String> = Collections.synchronizedList(ArrayList())

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { session(DataInputStream(s.getInputStream()), s.getOutputStream()) }
                runCatching { s.close() }
            }
        }
    }

    override fun close() = socket.close()

    private fun send(out: OutputStream, command: Int, a0: Int, a1: Int, data: ByteArray) {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(command).putInt(a0).putInt(a1).putInt(data.size).putInt(0).putInt(command.inv())
        out.write(h.array())
        out.write(data)
        out.flush()
    }

    private fun read(input: DataInputStream): Triple<Int, IntArray, ByteArray> {
        val h = ByteArray(24).also { input.readFully(it) }
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int
        val a0 = b.int
        val a1 = b.int
        val len = b.int
        return Triple(cmd, intArrayOf(a0, a1), ByteArray(len).also { input.readFully(it) })
    }

    private fun session(input: DataInputStream, out: OutputStream) {
        val token = ByteArray(20) { it.toByte() }
        read(input) // CNXN
        send(out, AdbClient.AUTH, AdbClient.AUTH_TOKEN, 0, token)
        while (true) {
            val (cmd, args, data) = read(input)
            if (cmd != AdbClient.AUTH) continue
            log += "AUTH ${args[0]}"
            if (args[0] == AdbClient.AUTH_SIGNATURE) {
                val ok = Signature.getInstance("NONEwithRSA").run {
                    initVerify(adb.pair.public)
                    update(app.flowpilot.blocks.AdbKey.SHA1_PREFIX + token)
                    verify(data)
                }
                if (ok && acceptSignature) break
                send(out, AdbClient.AUTH, AdbClient.AUTH_TOKEN, 0, token)
            } else if (args[0] == AdbClient.AUTH_RSAPUBLICKEY) {
                break
            }
        }
        val features = if (shellV2) "shell_v2,cmd" else "cmd"
        send(out, AdbClient.CNXN, AdbClient.VERSION, AdbClient.MAX_DATA, "device::ro.product.name=test;features=$features".toByteArray())
        while (true) {
            val (cmd, args, data) = read(input)
            if (cmd != AdbClient.OPEN) continue
            val service = String(data).trimEnd('\u0000')
            log += "OPEN $service"
            val local = args[0]
            send(out, AdbClient.OKAY, 99, local, ByteArray(0))
            val payload = when {
                service.startsWith("shell,v2") -> packet(1, "out\n".toByteArray()) + packet(2, "err\n".toByteArray()) + packet(3, byteArrayOf(2))
                service.startsWith("shell:") -> "hello\n\u0001FLOWPILOT_EXIT:0\n".toByteArray()
                else -> "restarting in TCP mode port: 5556\n".toByteArray()
            }
            send(out, AdbClient.WRTE, 99, local, payload)
            read(input) // OKAY
            send(out, AdbClient.CLSE, 99, local, ByteArray(0))
            read(input) // CLSE
            return
        }
    }

    private fun packet(id: Int, data: ByteArray) =
        ByteBuffer.allocate(5 + data.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(data.size).put(data).array()
}
