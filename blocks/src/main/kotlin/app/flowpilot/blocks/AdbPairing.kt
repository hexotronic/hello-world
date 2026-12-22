package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * The key FlowPilot shows to this device's wireless debugging (RESEARCH §59): an RSA key-pair with
 * a self-signed certificate, since adbd compares the certificate's key with its paired keys.
 */
class AdbIdentity(private val privateKey: PrivateKey, override val publicKey: RSAPublicKey) : AdbKey {
    val certificate: X509Certificate = SelfSigned.certificate(privateKey, publicKey)

    /** PKCS#8 form, for encrypted storage; read back with [decode]. */
    fun encode(): ByteArray = privateKey.encoded

    override fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(privateKey)
        update(AdbKey.SHA1_PREFIX + token)
        sign()
    }

    private val keyManager = object : X509ExtendedKeyManager() {
        // adbd names its known keys as issuers; there is only this one to offer
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = privateKey
    }

    /** [context] set up with this key; the other side is always accepted, see [AcceptAnyPeer]. */
    fun init(context: SSLContext): SSLContext = context.apply {
        init(arrayOf<KeyManager>(keyManager), arrayOf<TrustManager>(AcceptAnyPeer), SecureRandom())
    }

    companion object {
        private const val ALIAS = "adb"

        fun generate(): AdbIdentity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return AdbIdentity(pair.private, pair.public as RSAPublicKey)
        }

        fun decode(pkcs8: ByteArray): AdbIdentity {
            val factory = KeyFactory.getInstance("RSA")
            val key = factory.generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as RSAPrivateCrtKey
            return AdbIdentity(key, factory.generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent)) as RSAPublicKey)
        }
    }
}

/**
 * adbd's certificate is self-signed and new for each start, so it can't be checked; adb accepts any
 * as well. Pairing is protected by the code, which is bound to the TLS session. Only used for
 * connections to this device (127.0.0.1), and nothing secret is sent over them.
 */
private object AcceptAnyPeer : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** The TLS 1.3 of the platform: [context] and the key exporter of RFC 8446, which has no public Android API. */
interface AdbTls {
    fun context(): SSLContext

    /** [length] bytes of keying material of [socket]'s session for [label], without a context. */
    fun export(socket: SSLSocket, label: String, length: Int): ByteArray
}

/** Starts TLS on the connected [socket] with [identity]. */
internal fun AdbTls.start(socket: Socket, identity: AdbIdentity, client: Boolean = true): SSLSocket {
    val factory = identity.init(context()).socketFactory
    return (factory.createSocket(socket, "127.0.0.1", socket.port, true) as SSLSocket).apply {
        useClientMode = client
        if (!client) needClientAuth = true
        enabledProtocols = arrayOf("TLSv1.3")
        startHandshake()
    }
}

/** Pairs [identity] with a device that shows a pairing code (Wireless debugging → Pair device with pairing code). */
class AdbPairing(private val tls: AdbTls, private val identity: AdbIdentity, private val name: String) {
    /** Blocks until paired; fails with a [BlockFailure] if the code is wrong or nobody pairs at [port]. */
    fun pair(port: Int, code: String, host: String = "127.0.0.1", timeoutMillis: Int = 8_000) {
        val socket = Socket()
        try {
            try {
                socket.connect(InetSocketAddress(host, port), timeoutMillis)
            } catch (e: IOException) {
                throw BlockFailure("Pairing: nothing answers at port $port. Keep the dialog with the pairing code open.", "ConnectException", e)
            }
            socket.soTimeout = timeoutMillis
            val secure = tls.start(socket, identity)
            exchange(secure, code, alice = true, AdbKeyInfo.publicKey(identity.publicKey, name))
        } catch (e: IOException) {
            throw BlockFailure("Pairing failed: ${e.message ?: e.javaClass.simpleName}", "IOException", e)
        } finally {
            runCatching { socket.close() }
        }
    }

    /** The messages after the handshake; [alice] is the side that knows the code by typing it. Returns the other side's info. */
    internal fun exchange(socket: SSLSocket, code: String, alice: Boolean, info: ByteArray): ByteArray {
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        val password = code.toByteArray(Charsets.UTF_8) + tls.export(socket, EXPORT_LABEL, EXPORT_SIZE)
        val spake = Spake2(alice, password)
        send(output, SPAKE2_MESSAGE, spake.message)
        val cipher = PairingCipher(spake.key(receive(input, SPAKE2_MESSAGE)))
        send(output, PEER_INFO, cipher.encrypt(info))
        val answer = try {
            receive(input, PEER_INFO)
        } catch (e: IOException) {
            // the device hangs up when it can't read our info: the keys differ, so did the codes
            throw BlockFailure(WRONG_CODE, "SecurityException", e)
        }
        return cipher.decrypt(answer) ?: throw BlockFailure(WRONG_CODE, "SecurityException")
    }

    private fun send(output: DataOutputStream, type: Int, payload: ByteArray) {
        val packet = ByteBuffer.allocate(6 + payload.size).put(PROTOCOL).put(type.toByte()).putInt(payload.size).put(payload)
        output.write(packet.array())
        output.flush()
    }

    private fun receive(input: DataInputStream, type: Int): ByteArray {
        val version = input.readUnsignedByte()
        val actual = input.readUnsignedByte()
        val size = input.readInt()
        if (version != PROTOCOL.toInt() || actual != type || size !in 1..2 * AdbKeyInfo.SIZE) throw IOException("unexpected answer")
        return ByteArray(size).also(input::readFully)
    }

    private companion object {
        const val PROTOCOL: Byte = 1
        const val SPAKE2_MESSAGE = 0
        const val PEER_INFO = 1

        /** adb passes the label with its terminating NUL. */
        const val EXPORT_LABEL = "adb-label\u0000"
        const val EXPORT_SIZE = 64
        const val WRONG_CODE = "Pairing failed: the pairing code is wrong or no longer valid"
    }
}

/** "Peer info" of adb's pairing: one byte type and 8191 bytes of data. */
internal object AdbKeyInfo {
    const val SIZE = 8192

    fun publicKey(key: RSAPublicKey, name: String): ByteArray = of(0, AdbClient.publicKeyBytes(key, name))

    fun of(type: Int, data: ByteArray): ByteArray = ByteArray(SIZE).also {
        it[0] = type.toByte()
        data.copyInto(it, 1)
    }
}

/** AES-128-GCM of the pairing: key by HKDF-SHA256, the nonce counts the messages of each direction. */
internal class PairingCipher(secret: ByteArray) {
    private val key = SecretKeySpec(hkdf(secret), "AES")
    private var sent = 0L
    private var received = 0L

    fun encrypt(data: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, sent++).doFinal(data)

    /** Null if [data] was encrypted with another key. */
    fun decrypt(data: ByteArray): ByteArray? = try {
        cipher(Cipher.DECRYPT_MODE, received++).doFinal(data)
    } catch (_: java.security.GeneralSecurityException) {
        null
    }

    private fun cipher(mode: Int, sequence: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(sequence).array()
        init(mode, key, GCMParameterSpec(128, nonce))
    }

    private fun hkdf(secret: ByteArray): ByteArray {
        val extracted = hmac(ByteArray(32), secret)
        return hmac(extracted, "adb pairing_auth aes-128-gcm key".toByteArray() + 1).copyOf(16)
    }

    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
}

/**
 * SPAKE2 over Curve25519's Edwards form in the variant adb uses (RESEARCH §59): both sides prove to
 * know the same password without revealing it. Not constant-time, which is fine here: every run has
 * a fresh secret, and the password is a code that is valid once.
 */
internal class Spake2(private val alice: Boolean, password: ByteArray, random: SecureRandom = SecureRandom()) {
    private val passwordHash = sha512(password)

    /** The password as a multiple of 8 (adding the group order doesn't change it otherwise). */
    private val passwordScalar: BigInteger = run {
        var w = Edwards.littleEndian(passwordHash).mod(Edwards.ORDER)
        for (bit in 0..2) if (w.testBit(bit)) w = w.add(Edwards.ORDER.shiftLeft(bit))
        w
    }
    private val secret: BigInteger =
        Edwards.littleEndian(ByteArray(64).also(random::nextBytes)).mod(Edwards.ORDER).shiftLeft(3)

    /** What this side sends: secret·B + password·M (or N). */
    val message: ByteArray = (Edwards.BASE * secret + (if (alice) M else N) * passwordScalar).encode()

    /** The shared key, equal on both sides if the passwords are. */
    fun key(other: ByteArray): ByteArray {
        val point = Edwards.decode(other) ?: throw IOException("invalid pairing message")
        val shared = ((point + ((if (alice) N else M) * passwordScalar).negate()) * secret).encode()
        val transcript = ByteArrayOutputStream()
        val parts = listOf(
            CLIENT, SERVER, if (alice) message else other, if (alice) other else message, shared, passwordHash,
        )
        for (part in parts) {
            transcript.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(part.size.toLong()).array())
            transcript.write(part)
        }
        return sha512(transcript.toByteArray())
    }

    private fun sha512(data: ByteArray) = MessageDigest.getInstance("SHA-512").digest(data)

    private companion object {
        val CLIENT = "adb pair client\u0000".toByteArray()
        val SERVER = "adb pair server\u0000".toByteArray()

        // the two fixed points of the protocol
        val M = point("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        val N = point("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        fun point(hex: String) = requireNotNull(Edwards.decode(ByteArray(32) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }))
    }
}

/** Points of the curve -x² + y² = 1 + d·x²·y² modulo 2²⁵⁵ − 19 (RFC 8032), in extended coordinates. */
internal class Edwards private constructor(
    private val x: BigInteger,
    private val y: BigInteger,
    private val z: BigInteger,
    private val t: BigInteger,
) {
    operator fun plus(o: Edwards): Edwards {
        val a = ((y - x) * (o.y - o.x)).mod(P)
        val b = ((y + x) * (o.y + o.x)).mod(P)
        val c = (t * D2 * o.t).mod(P)
        val d = (z * o.z).shiftLeft(1).mod(P)
        val e = b - a
        val f = d - c
        val g = d + c
        val h = b + a
        return Edwards((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
    }

    operator fun times(scalar: BigInteger): Edwards {
        var result = ZERO
        for (bit in scalar.bitLength() - 1 downTo 0) {
            result += result
            if (scalar.testBit(bit)) result += this
        }
        return result
    }

    fun negate() = Edwards(P - x, y, z, P - t)

    /** 32 bytes: y, little endian, with the lowest bit of x on top. */
    fun encode(): ByteArray {
        val inverse = z.modInverse(P)
        val ay = (y * inverse).mod(P)
        val bytes = ByteArray(32) { i -> ay.shiftRight(8 * i).toInt().toByte() }
        if ((x * inverse).mod(P).testBit(0)) bytes[31] = (bytes[31].toInt() or 0x80).toByte()
        return bytes
    }

    companion object {
        private val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        private val D: BigInteger = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val D2 = D.shiftLeft(1)
        private val ROOT_OF_MINUS_ONE: BigInteger = BigInteger.valueOf(2).modPow((P - BigInteger.ONE).shiftRight(2), P)
        private val ZERO = Edwards(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

        /** Order of the main subgroup. */
        val ORDER: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        val BASE: Edwards = requireNotNull(decode(ByteArray(32) { if (it == 0) 0x58 else 0x66 }))

        fun littleEndian(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())

        /** The point of [bytes], or null if there is none. */
        fun decode(bytes: ByteArray): Edwards? {
            if (bytes.size != 32) return null
            val value = littleEndian(bytes)
            val y = value.clearBit(255).mod(P)
            val yy = (y * y).mod(P)
            val xx = ((yy - BigInteger.ONE) * (D * yy + BigInteger.ONE).modInverse(P)).mod(P)
            var x = xx.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
            if ((x * x).mod(P) != xx) x = (x * ROOT_OF_MINUS_ONE).mod(P)
            if ((x * x).mod(P) != xx) return null
            if (x.testBit(0) != value.testBit(255)) x = (P - x).mod(P)
            return Edwards(x, y, BigInteger.ONE, (x * y).mod(P))
        }
    }
}

/** A minimal self-signed X.509 certificate (DER), as adb makes one for its key. */
private object SelfSigned {
    fun certificate(key: PrivateKey, publicKey: RSAPublicKey): X509Certificate {
        // sha256WithRSAEncryption, NULL
        val algorithm = der(0x30, hex("06092a864886f70d01010b") + hex("0500"))
        // CN=FlowPilot
        val name = der(0x30, der(0x31, der(0x30, hex("0603550403") + der(0x0c, "FlowPilot".toByteArray()))))
        val validity = der(0x30, der(0x17, "200101000000Z".toByteArray()) + der(0x17, "491231235959Z".toByteArray()))
        val body = der(
            0x30,
            der(0xa0, der(0x02, byteArrayOf(2))) + der(0x02, byteArrayOf(1)) + algorithm + name + validity + name + publicKey.encoded,
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key)
            update(body)
            sign()
        }
        val encoded = der(0x30, body + algorithm + der(0x03, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
    }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val n = content.size
        val length = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + content
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
