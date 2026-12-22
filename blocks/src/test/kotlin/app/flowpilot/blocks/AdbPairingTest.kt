package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import org.conscrypt.Conscrypt
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Wireless debugging: pairing and the TLS connection against a simulated device (RESEARCH §59). */
class AdbPairingTest {
    private object Tls : AdbTls {
        private val provider = Conscrypt.newProvider()
        override fun context(): SSLContext = SSLContext.getInstance("TLSv1.3", provider)
        override fun export(socket: SSLSocket, label: String, length: Int): ByteArray =
            Conscrypt.exportKeyingMaterial(socket, label, null, length)
    }

    /** The device's side: a pairing server and an adbd that asks for TLS and knows only paired keys. */
    private class Device(private val code: String) : AutoCloseable {
        private val identity = AdbIdentity.generate()
        val pairing = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val adbd = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val paired = CopyOnWriteArrayList<String>()
        val commands = CopyOnWriteArrayList<String>()

        init {
            serve(pairing) { socket ->
                val secure = Tls.start(socket, identity, client = false)
                val info = AdbPairing(Tls, identity, "device")
                    .exchange(secure, code, alice = false, AdbKeyInfo.of(1, "adb-TEST-abcdef\u0000".toByteArray()))
                check(info.size == AdbKeyInfo.SIZE && info[0].toInt() == 0)
                paired += String(info, 1, info.size - 1).substringBefore('\u0000')
            }
            serve(adbd, ::debug)
        }

        private fun serve(server: ServerSocket, handle: (java.net.Socket) -> Unit) = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use { runCatching { handle(it) } } }
            }
        }

        private fun debug(socket: java.net.Socket) {
            var input = DataInputStream(socket.getInputStream())
            var output = socket.getOutputStream()
            fun send(command: Int, a: Int, b: Int, data: ByteArray) {
                val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(command).putInt(a).putInt(b).putInt(data.size)
                    .putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv())
                output.write(header.array() + data)
                output.flush()
            }
            fun read(): Triple<Int, Int, ByteArray> {
                val h = ByteBuffer.wrap(ByteArray(24).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
                return Triple(h.getInt(0), h.getInt(4), ByteArray(h.getInt(12)).also(input::readFully))
            }
            check(read().first == AdbClient.CNXN)
            send(AdbClient.STLS, AdbClient.STLS_VERSION, 0, ByteArray(0))
            check(read().first == AdbClient.STLS)
            val secure = Tls.start(socket, identity, client = false)
            val key = AdbClient.publicKeyBytes(secure.session.peerCertificates[0].publicKey as java.security.interfaces.RSAPublicKey, "x")
            if (paired.none { it.substringBefore(' ') == String(key).substringBefore(' ') }) return
            input = DataInputStream(secure.inputStream)
            output = secure.outputStream
            send(AdbClient.CNXN, AdbClient.VERSION, 4096, "device::ro.product.name=test;features=shell_v2,cmd\u0000".toByteArray())
            while (true) {
                val (command, id, data) = read()
                if (command != AdbClient.OPEN) continue
                commands += String(data).trimEnd('\u0000')
                send(AdbClient.OKAY, 7, id, ByteArray(0))
                fun packet(type: Int, text: ByteArray) = ByteBuffer.allocate(5 + text.size).order(ByteOrder.LITTLE_ENDIAN)
                    .put(type.toByte()).putInt(text.size).put(text).array()
                send(AdbClient.WRTE, 7, id, packet(1, "hello\n".toByteArray()) + packet(3, byteArrayOf(5)))
                send(AdbClient.CLSE, 7, id, ByteArray(0))
            }
        }

        override fun close() {
            pairing.close()
            adbd.close()
        }
    }

    private val device = Device("482913")
    private val identity = AdbIdentity.generate()

    @AfterEach
    fun stop() = device.close()

    private fun client(id: AdbIdentity) = AdbClient("127.0.0.1", device.adbd.localPort, id, secure = { Tls.start(it, id) })

    @Test
    fun `pairs with the code, then runs commands over TLS`() {
        AdbPairing(Tls, identity, "FlowPilot").pair(device.pairing.localPort, "482913")
        waitFor { device.paired.isNotEmpty() }
        assertTrue(device.paired.single().endsWith(" FlowPilot"))
        client(identity).use {
            it.connect()
            assertEquals(AdbResult("hello\n", "", 5), it.shell("id"))
        }
        assertEquals(listOf("shell,v2,raw:id"), device.commands.toList())
    }

    @Test
    fun `a wrong code and an unknown key are refused with a clear message`() {
        val wrong = assertThrows(BlockFailure::class.java) { AdbPairing(Tls, identity, "FlowPilot").pair(device.pairing.localPort, "482914") }
        assertTrue(wrong.message!!.contains("code is wrong"), wrong.message)
        assertTrue(device.paired.isEmpty())
        val unknown = assertThrows(BlockFailure::class.java) { client(identity).use { it.connect() } }
        assertTrue(unknown.message!!.contains("pair again"), unknown.message)
        val nobody = assertThrows(BlockFailure::class.java) { AdbPairing(Tls, identity, "x").pair(1, "482913") }
        assertTrue(nobody.message!!.contains("port 1"), nobody.message)
    }

    @Test
    fun `the key survives storing`() {
        val again = AdbIdentity.decode(identity.encode())
        assertEquals(identity.publicKey, again.publicKey)
        again.certificate.verify(identity.publicKey)
        again.certificate.checkValidity()
    }

    @Test
    fun `both sides of SPAKE2 agree only on the same password`() {
        val a = Spake2(true, "123456".toByteArray())
        val b = Spake2(false, "123456".toByteArray())
        assertArrayEquals(a.key(b.message), b.key(a.message))
        val c = Spake2(false, "123457".toByteArray())
        assertFalse(a.key(c.message).contentEquals(c.key(a.message)))
    }

    @Test
    fun `curve arithmetic matches RFC 8032`() {
        // B·order is the neutral element; the base point encodes as the RFC says
        assertEquals("01" + "00".repeat(31), hex((Edwards.BASE * Edwards.ORDER).encode()))
        assertEquals("58" + "66".repeat(31), hex(Edwards.BASE.encode()))
        // test 1 of RFC 8032 §7.1: the public key of the all-known secret key
        val h = java.security.MessageDigest.getInstance("SHA-512")
            .digest(bytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = ((h[31].toInt() and 63) or 64).toByte()
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", hex((Edwards.BASE * Edwards.littleEndian(h)).encode()))
    }

    /** Google's own adb pairs with and connects to the simulated device; only where ADB_PATH names it. */
    @Test
    fun `the simulated device speaks the protocol of the real adb`() {
        val adb = System.getenv("ADB_PATH")?.takeIf { File(it).canExecute() }
        assumeTrue(adb != null, "ADB_PATH not set")
        val home = java.nio.file.Files.createTempDirectory("adb").toFile()
        val port = ServerSocket(0).use { it.localPort }.toString()
        fun run(vararg args: String): String {
            val process = ProcessBuilder(adb, "-P", port, *args).redirectErrorStream(true)
                .apply { environment()["HOME"] = home.path; environment()["ANDROID_USER_HOME"] = home.path }
                .redirectOutput(File(home, "out")).start()
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "adb ${args.toList()} hangs")
            return File(home, "out").readText()
        }
        try {
            run("start-server")
            val refused = run("pair", "127.0.0.1:${device.pairing.localPort}", "111111")
            assertFalse(refused.contains("Successfully paired"), refused)
            val paired = run("pair", "127.0.0.1:${device.pairing.localPort}", "482913")
            assertTrue(paired.contains("Successfully paired"), paired)
            val target = "127.0.0.1:${device.adbd.localPort}"
            val connected = run("connect", target)
            assertTrue(connected.contains("connected to"), connected)
            assertEquals("hello", run("-s", target, "shell", "id").trim())
            println("REAL ADB: ${paired.trim()} / ${connected.trim()}")
        } finally {
            run("kill-server")
            home.deleteRecursively()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "timeout" }
            Thread.sleep(10)
        }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun bytes(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
