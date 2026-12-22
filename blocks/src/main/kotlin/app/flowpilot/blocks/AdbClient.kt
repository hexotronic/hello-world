package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** The RSA key-pair ADB authentication uses (RESEARCH §54); [sign] signs a 20-byte token. */
interface AdbKey {
    val publicKey: RSAPublicKey

    /** RSA PKCS#1 v1.5 signature of the token as if it were a SHA-1 digest (what adbd verifies). */
    fun sign(token: ByteArray): ByteArray

    companion object {
        /** DigestInfo prefix of SHA-1 (RFC 8017), put before the token for a "NONEwithRSA" signature. */
        val SHA1_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
    }
}

/** Keys of ADB shell command and ADB protocol set: FlowPilot's own, or one from the system keychain. */
interface AdbHost {
    /** The key of keychain [alias], or FlowPilot's own key (created on first use) when null. */
    fun key(alias: String?): AdbKey

    companion object {
        val NONE = object : AdbHost {
            override fun key(alias: String?): AdbKey = throw BlockFailure("ADB isn't supported here", "UnsupportedOperationException")
        }
    }
}

/** Output of a command run through ADB. */
data class AdbResult(val output: String, val error: String, val exitCode: Int)

/**
 * A small ADB client (the protocol between adb and adbd: CNXN, AUTH, OPEN, WRTE, OKAY, CLSE) over
 * TCP, unencrypted unless [secure] is given and the device asks for TLS; shell commands use shell protocol v2 (separate stderr and the exit code) when
 * the device offers it (RESEARCH §54).
 */
class AdbClient(
    private val host: String,
    private val port: Int,
    private val key: AdbKey,
    private val connectTimeoutMillis: Int = 10_000,
    /** How long the user has to allow the key on the device. */
    private val authTimeoutMillis: Int = 60_000,
    private val readTimeoutMillis: Int = 0,
    /** Turns the connection into TLS when the device asks for it (wireless debugging); null = not supported. */
    private val secure: ((Socket) -> Socket)? = null,
) : Closeable {
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private var features: Set<String> = emptySet()
    private var nextId = 1

    class Message(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    override fun close() {
        closed = true
        runCatching { socket?.close() }
    }

    fun connect() {
        val s = Socket()
        socket = s
        if (closed) throw IOException("cancelled")
        try {
            s.connect(InetSocketAddress(host, port), connectTimeoutMillis)
        } catch (e: IOException) {
            throw BlockFailure("ADB: can't connect to $host:$port (${e.message}). Is ADB over TCP/IP enabled?", "ConnectException", e)
        }
        s.soTimeout = authTimeoutMillis
        input = DataInputStream(s.getInputStream().buffered())
        output = s.getOutputStream()
        send(CNXN, VERSION, MAX_DATA, "host::features=shell_v2\u0000".toByteArray())
        var sentKey = false
        var signed = false
        var paired = false
        while (true) {
            val m = try {
                read()
            } catch (e: IOException) {
                // with TLS 1.3 the device refuses an unknown key only after the handshake
                if (paired) throw BlockFailure("ADB: the device doesn't know FlowPilot's key; pair again", "SecurityException", e)
                throw e
            }
            when (m.command) {
                CNXN -> {
                    val banner = String(m.data, Charsets.UTF_8)
                    features = banner.substringAfter("features=", "").substringBefore(';').split(',').map { it.trim().trimEnd('\u0000') }.toSet()
                    break
                }
                AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw failure("unexpected AUTH type ${m.arg0}")
                    when {
                        !signed -> {
                            signed = true
                            send(AUTH, AUTH_SIGNATURE, 0, key.sign(m.data))
                        }
                        !sentKey -> {
                            sentKey = true
                            // the device asks the user to allow this key
                            send(AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyBytes(key.publicKey, "flowpilot@android"))
                        }
                        else -> throw failure("the device refused the key")
                    }
                }
                STLS -> {
                    val upgrade = secure
                        ?: throw failure("the device wants a TLS connection (wireless debugging), which this block doesn't support")
                    send(STLS, STLS_VERSION, 0, ByteArray(0))
                    val encrypted = try {
                        upgrade(s)
                    } catch (e: IOException) {
                        throw BlockFailure("ADB: no secure connection (${e.message}). Is FlowPilot still paired?", "SecurityException", e)
                    }
                    input = DataInputStream(encrypted.getInputStream().buffered())
                    output = encrypted.getOutputStream()
                    paired = true
                }
                else -> Unit
            }
        }
        s.soTimeout = readTimeoutMillis
    }

    /** Runs [command] in the device's shell. */
    fun shell(command: String): AdbResult {
        if ("shell_v2" !in features) return shellV1(command)
        val packets = ByteArrayOutputStream()
        stream("shell,v2,raw:$command") { packets.write(it) }
        val bytes = packets.toByteArray()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        var exit = -1
        var p = 0
        while (p + 5 <= bytes.size) {
            val id = bytes[p].toInt()
            val length = ByteBuffer.wrap(bytes, p + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val end = minOf(bytes.size, p + 5 + length)
            when (id) {
                1 -> out.write(bytes, p + 5, end - p - 5)
                2 -> err.write(bytes, p + 5, end - p - 5)
                3 -> if (length > 0) exit = bytes[p + 5].toInt() and 0xFF
            }
            p = end
        }
        return AdbResult(out.toString(Charsets.UTF_8.name()), err.toString(Charsets.UTF_8.name()), exit)
    }

    /** Old devices: one stream, exit code from a marker line appended to the command ⚠. */
    private fun shellV1(command: String): AdbResult {
        val out = ByteArrayOutputStream()
        stream("shell:$command; echo \"\\n$MARKER\$?\"") { out.write(it) }
        val text = out.toString(Charsets.UTF_8.name()).replace("\r\n", "\n")
        val at = text.lastIndexOf(MARKER)
        if (at < 0) return AdbResult(text, "", -1)
        val exit = text.substring(at + MARKER.length).trim().toIntOrNull() ?: -1
        return AdbResult(text.substring(0, at).removeSuffix("\n").removeSuffix("\n"), "", exit)
    }

    /** Opens a service ("tcpip:5555", "usb:") and gives its whole answer. */
    fun service(name: String): String {
        val out = ByteArrayOutputStream()
        stream(name) { out.write(it) }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun stream(service: String, sink: (ByteArray) -> Unit) {
        val local = nextId++
        send(OPEN, local, 0, (service + "\u0000").toByteArray(Charsets.UTF_8))
        var remote = 0
        while (true) {
            val m = try {
                read()
            } catch (e: IOException) {
                // adbd may drop the connection when it restarts (tcpip:/usb:)
                if (service.startsWith("tcpip:") || service.startsWith("usb:")) return else throw e
            }
            when (m.command) {
                OKAY -> remote = m.arg0
                WRTE -> {
                    sink(m.data)
                    send(OKAY, local, m.arg0, ByteArray(0))
                }
                CLSE -> {
                    if (remote == 0 && m.arg1 == local && m.arg0 == 0) throw failure("the device refused the service ${service.substringBefore(':')}")
                    send(CLSE, local, remote, ByteArray(0))
                    return
                }
            }
        }
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        if (closed) throw IOException("cancelled")
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
            .putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv())
        synchronized(this) {
            output.write(header.array())
            output.write(data)
            output.flush()
        }
    }

    private fun read(): Message {
        val header = ByteArray(24)
        input.readFully(header)
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = b.int
        val arg0 = b.int
        val arg1 = b.int
        val length = b.int
        b.int
        val magic = b.int
        if (magic != command.inv()) throw failure("bad message")
        if (length < 0 || length > 16 * MAX_DATA) throw failure("message too long")
        val data = ByteArray(length)
        input.readFully(data)
        return Message(command, arg0, arg1, data)
    }

    private fun failure(message: String) = BlockFailure("ADB: $message", "IOException")

    companion object {
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val STLS = 0x534c5453
        const val STLS_VERSION = 0x01000000
        const val VERSION = 0x01000001
        const val MAX_DATA = 256 * 1024
        const val AUTH_TOKEN = 1
        const val AUTH_SIGNATURE = 2
        const val AUTH_RSAPUBLICKEY = 3
        private const val MARKER = "\u0001FLOWPILOT_EXIT:"

        /**
         * The public key in adb's format: base64 of {len=64, n0inv, n[64], rr[64], e} (little
         * endian words), a space, a name, and a NUL.
         */
        fun publicKeyBytes(key: RSAPublicKey, name: String): ByteArray {
            val words = 64
            val n = key.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toLong().toInt()
            val rr = BigInteger.ONE.shiftLeft(words * 32).pow(2).mod(n)
            val b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(words).putInt(n0inv)
            fun putWords(value: BigInteger) {
                var v = value
                repeat(words) {
                    b.putInt(v.mod(r32).toLong().toInt())
                    v = v.shiftRight(32)
                }
            }
            putWords(n)
            putWords(rr)
            b.putInt(key.publicExponent.toInt())
            return (Base64.getEncoder().encodeToString(b.array()) + " " + name + "\u0000").toByteArray(Charsets.UTF_8)
        }
    }
}
