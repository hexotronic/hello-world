package com.hexotronic.fluxplayer.nas

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileDirectoryInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.PipeShare
import com.hierynomus.smbj.share.Share
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Fehler mit deutscher Meldung und festem Code (gleiche Codes wie am PC: SMB_c000006d, ECONNREFUSED, …) */
open class NasException(message: String, val code: String = "", val status: Long = 0, cause: Throwable? = null) : IOException(message, cause)

/** Eintrag eines Ordners auf dem NAS */
data class NasItem(val name: String, val dir: Boolean, val size: Long = 0, val mtime: Long = 0, val hidden: Boolean = false)

data class NasShare(val name: String, val comment: String = "")

data class SmbInfo(val dialect: String, val serverGuid: String, val guest: Boolean, val signed: Boolean, val encrypted: Boolean)

/** Ohne Anmeldung gelesene Kennung eines SMB-Servers (für Suche und „NAS hat neue IP“) */
data class SmbPeek(val name: String, val dnsName: String, val domain: String, val serverGuid: String, val dialect: Int)

object SmbStatus {
    const val LOGON_FAILURE = 0xc000006dL
    const val ACCOUNT_RESTRICTION = 0xc000006eL
    const val PASSWORD_EXPIRED = 0xc0000071L
    const val ACCOUNT_DISABLED = 0xc0000072L
    const val ACCOUNT_LOCKED_OUT = 0xc0000234L
    const val PASSWORD_MUST_CHANGE = 0xc0000224L
    const val ACCESS_DENIED = 0xc0000022L
    const val BAD_NETWORK_NAME = 0xc00000ccL
    const val OBJECT_NAME_NOT_FOUND = 0xc0000034L
    const val OBJECT_PATH_NOT_FOUND = 0xc000003aL
    const val NO_SUCH_FILE = 0xc000000fL
    const val NOT_A_DIRECTORY = 0xc0000103L
    const val FILE_IS_A_DIRECTORY = 0xc00000baL
    const val SHARING_VIOLATION = 0xc0000043L
    const val NOT_SUPPORTED = 0xc00000bbL
    const val NETWORK_SESSION_EXPIRED = 0xc000035cL
    const val USER_SESSION_DELETED = 0xc0000203L
    const val NETWORK_NAME_DELETED = 0xc00000c9L
    const val FILE_CLOSED = 0xc0000128L
    const val MORE_PROCESSING = 0xc0000016L

    val MESSAGES = mapOf(
        LOGON_FAILURE to "Benutzername oder Passwort falsch",
        ACCOUNT_RESTRICTION to "Anmeldung für dieses Konto nicht erlaubt (leeres Passwort?)",
        ACCOUNT_DISABLED to "Dieses Benutzerkonto ist auf dem NAS deaktiviert",
        ACCOUNT_LOCKED_OUT to "Dieses Benutzerkonto ist nach zu vielen Fehlversuchen gesperrt",
        PASSWORD_EXPIRED to "Das Passwort ist abgelaufen – bitte auf dem NAS ändern",
        PASSWORD_MUST_CHANGE to "Das Passwort muss auf dem NAS geändert werden",
        ACCESS_DENIED to "Kein Zugriff – dieser Benutzer darf hier nicht lesen",
        BAD_NETWORK_NAME to "Freigabe nicht gefunden",
        OBJECT_NAME_NOT_FOUND to "Datei oder Ordner nicht gefunden",
        OBJECT_PATH_NOT_FOUND to "Ordner nicht gefunden",
        NO_SUCH_FILE to "Datei nicht gefunden",
        NOT_A_DIRECTORY to "Das ist kein Ordner",
        FILE_IS_A_DIRECTORY to "Das ist ein Ordner",
        SHARING_VIOLATION to "Die Datei wird gerade exklusiv von einem anderen Programm benutzt",
        NOT_SUPPORTED to "Vom NAS nicht unterstützt",
        NETWORK_SESSION_EXPIRED to "Anmeldung abgelaufen",
        USER_SESSION_DELETED to "Verbindung vom NAS beendet"
    )

    /** Nach diesen Fehlern lohnt neu verbinden + wiederholen */
    val RECONNECT = setOf(NETWORK_NAME_DELETED, USER_SESSION_DELETED, NETWORK_SESSION_EXPIRED, FILE_CLOSED)

    /** Anmeldefehler (Passwort-Dialog statt Fehlermeldung) */
    val AUTH = setOf(LOGON_FAILURE, ACCOUNT_RESTRICTION, PASSWORD_EXPIRED, ACCOUNT_DISABLED, PASSWORD_MUST_CHANGE, ACCOUNT_LOCKED_OUT, ACCESS_DENIED)

    fun code(status: Long) = "SMB_" + java.lang.Long.toHexString(status and 0xffffffffL)
}

/** Netzwerk-/SMB-Fehler → verständliche deutsche Meldung */
fun smbError(e: Throwable, host: String, port: Int = 445): NasException {
    if (e is NasException) return e
    var c: Throwable? = e
    val seen = HashSet<Throwable>()
    while (c != null && seen.add(c)) {
        when (c) {
            is SMBApiException -> {
                val st = c.statusCode and 0xffffffffL
                return NasException(SmbStatus.MESSAGES[st] ?: "SMB-Fehler 0x%08x".format(st), SmbStatus.code(st), st, e)
            }
            is ConnectException -> return NasException("NAS $host lehnt die Verbindung ab – ist SMB auf dem NAS eingeschaltet?", "ECONNREFUSED", cause = e)
            is NoRouteToHostException -> return NasException("NAS $host ist nicht erreichbar", "EHOSTUNREACH", cause = e)
            is UnknownHostException -> return NasException("NAS „$host“ nicht gefunden – Name falsch oder nicht im Netz", "ENOTFOUND", cause = e)
            is SocketTimeoutException -> return NasException("NAS $host antwortet nicht (Port $port)", "ETIMEDOUT", cause = e)
            is java.util.concurrent.TimeoutException -> return NasException("NAS $host antwortet nicht", "ETIMEDOUT", cause = e)
        }
        c = c.cause
    }
    val msg = e.message.orEmpty()
    return when {
        e is TransportException || msg.contains("closed", true) || msg.contains("reset", true) ->
            NasException("Verbindung zum NAS getrennt", "ECONNRESET", cause = e)
        else -> NasException(msg.ifBlank { "Fehler beim Zugriff auf das NAS" }, "EIO", cause = e)
    }
}

/** GUID in der Byte-Reihenfolge des Protokolls als Hex (wie am PC und in [SmbPeekProbe]) */
fun guidHex(u: UUID): String {
    val msb = u.mostSignificantBits; val lsb = u.leastSignificantBits
    val d1 = (msb ushr 32).toInt(); val d2 = ((msb ushr 16) and 0xffff).toInt(); val d3 = (msb and 0xffff).toInt()
    val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(d1).putShort(d2.toShort()).putShort(d3.toShort())
        .order(ByteOrder.BIG_ENDIAN).putLong(lsb).array()
    return b.joinToString("") { "%02x".format(it) }
}

/** „Ordner/Datei.mkv“ → „Ordner\Datei.mkv“ (ohne führenden Strich, ohne „..“) */
fun smbPath(p: String): String {
    val parts = p.split('/', '\\').filter { it.isNotEmpty() && it != "." }
    if (parts.any { it == ".." }) throw NasException("Ungültiger Pfad", "EINVAL")
    return parts.joinToString("\\")
}

/** Socket mit Verbindungs-Zeitlimit (smbj selbst wartet sonst minutenlang auf nicht erreichbare Adressen) */
private class TimeoutSocketFactory(private val connectMs: Int) : SocketFactory() {
    private fun open(addr: InetSocketAddress) = Socket().apply {
        tcpNoDelay = true; keepAlive = true
        try { connect(addr, connectMs) } catch (e: IOException) { runCatching { close() }; throw e }
    }
    override fun createSocket(): Socket = Socket()
    override fun createSocket(host: String, port: Int): Socket = open(InetSocketAddress(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket = open(InetSocketAddress(host, port))
    override fun createSocket(host: InetAddress, port: Int): Socket = open(InetSocketAddress(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket = open(InetSocketAddress(address, port))
}

/**
 * SMB2/3-Zugang zu einer NAS-Freigabe (UGREEN UGOS, Synology, QNAP, Windows …) über smbj – mit eigener Krypto
 * (FluxSecurityProvider), Freigabenliste über srvsvc und Neuverbinden nach Abbrüchen.
 */
class NasSmbClient(
    val host: String,
    val port: Int = 445,
    private val user: String = "",
    private val password: String = "",
    private val domain: String? = null,
    private val timeoutMs: Long = 15000
) : Closeable {
    private var client: SMBClient? = null
    private var conn: Connection? = null
    private var session: Session? = null
    private val shareCache = HashMap<String, Share>()
    @Volatile var info: SmbInfo? = null
        private set
    /** steigt bei jeder neuen Verbindung – offene Dateien merken so, dass sie neu öffnen müssen */
    @Volatile var generation = 0
        private set

    private fun config(): SmbConfig = SmbConfig.builder()
        .withSecurityProvider(FluxSecurityProvider())
        .withSocketFactory(TimeoutSocketFactory(minOf(timeoutMs, 8000L).toInt()))
        .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0, SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2)
        // Verschlüsselung anbieten (sonst lehnen NAS mit „Verschlüsselung erforderlich“ mit ACCESS_DENIED ab); smbj nutzt
        // sie dann bei jedem SMB3-Server mit Benutzerkonto – AES läuft auf aktuellen Handys in Hardware
        .withEncryptData(true)
        .withSigningRequired(false)
        .withDfsEnabled(false)
        .withDirectoryLeasingEnabled(false) // Ordner immer frisch lesen
        .withTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .withSoTimeout(0)
        .withBufferSize(READ_CHUNK)
        .withTransactBufferSize(65536)
        .withWorkStationName("FLUXPLAYER")
        .build()

    @Synchronized
    fun connect(): SmbInfo {
        info?.let { if (conn?.isConnected == true && session != null) return it }
        dropLocked()
        try {
            val c = SMBClient(config())
            client = c
            val connection = c.connect(host, port)
            conn = connection
            val s = authenticate(connection)
            session = s
            val ctx = connection.connectionContext
            val proto = ctx.negotiatedProtocol
            val i = SmbInfo(
                dialect = proto.dialect.name.removePrefix("SMB_").replace('_', '.'),
                serverGuid = ctx.serverGuid?.let { guidHex(it) }.orEmpty(),
                guest = s.isGuest || s.isAnonymous,
                signed = s.isSigningRequired,
                encrypted = runCatching { s.shouldEncryptData() }.getOrDefault(false)
            )
            info = i
            generation++
            return i
        } catch (e: Throwable) {
            dropLocked()
            throw smbError(e, host, port)
        }
    }

    private fun authenticate(connection: Connection): Session {
        if (user.isNotEmpty()) return connection.authenticate(AuthenticationContext(user, password.toCharArray(), domain))
        // Gastzugang: erst „Gast“ (UGOS/Samba: map to guest), dann ganz anonym
        return try {
            connection.authenticate(AuthenticationContext.guest())
        } catch (e: SMBApiException) {
            if (connection.isConnected) connection.authenticate(AuthenticationContext.anonymous()) else throw e
        }
    }

    private fun dropLocked() {
        shareCache.values.forEach { runCatching { it.close() } }
        shareCache.clear()
        runCatching { session?.close() }
        runCatching { conn?.close(true) }
        runCatching { client?.close() }
        session = null; conn = null; client = null; info = null
    }

    @Synchronized
    fun drop() = dropLocked()

    override fun close() = drop()

    @Synchronized
    private fun share(name: String): Share {
        connect()
        val key = name.lowercase()
        shareCache[key]?.let { if (it.isConnected) return it }
        val sh = session!!.connectShare(name)
        shareCache[key] = sh
        return sh
    }

    private fun disk(name: String): DiskShare =
        share(name) as? DiskShare ?: throw NasException("„$name“ ist keine Ordner-Freigabe", "ENOTDIR")

    /** Mit einem Neuversuch nach Verbindungsabbruch / abgelaufener Sitzung */
    fun <T> io(canRetry: () -> Boolean = { true }, block: () -> T): T {
        for (attempt in 0..2) {
            try {
                return block()
            } catch (e: Throwable) {
                val ne = smbError(e, host, port)
                val retry = attempt < 2 && canRetry() && (ne.code == "ECONNRESET" || ne.status in SmbStatus.RECONNECT || conn?.isConnected == false)
                if (!retry) throw ne
                drop()
            }
        }
        throw NasException("Verbindung zum NAS getrennt", "ECONNRESET")
    }

    /** Freigaben des NAS (ohne versteckte wie „IPC$“) – DCE/RPC NetrShareEnum über die Pipe „srvsvc“ */
    fun shares(): List<NasShare> = io {
        val ipc = share("IPC$") as? PipeShare ?: throw NasException("Freigabenliste nicht verfügbar", "ENOSYS")
        val pipe = ipc.open(
            "srvsvc", SMB2ImpersonationLevel.Impersonation,
            EnumSet.of(
                AccessMask.FILE_READ_DATA, AccessMask.FILE_WRITE_DATA, AccessMask.FILE_APPEND_DATA, AccessMask.FILE_READ_EA,
                AccessMask.FILE_WRITE_EA, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.FILE_WRITE_ATTRIBUTES, AccessMask.READ_CONTROL,
                AccessMask.SYNCHRONIZE
            ),
            null, EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE), SMB2CreateDisposition.FILE_OPEN, null
        )
        try {
            val buf = ByteArray(65536)
            fun call(pdu: ByteArray): ByteArray {
                val out = ByteArrayOutputStream()
                out.write(pipe.transact(pdu))
                // lange Antworten kommen in mehreren Fragmenten (je eine Pipe-Nachricht) – den Rest nachlesen
                var guard = 0
                while (!Srvsvc.complete(out.toByteArray()) && guard++ < 1000) {
                    val n = pipe.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
                return out.toByteArray()
            }
            Srvsvc.checkBindAck(call(Srvsvc.bind(1)))
            Srvsvc.parseShareEnum(call(Srvsvc.netShareEnum(2, host)))
                .filter { (it.type and 0x0fffffffL) == 0L && (it.type and 0x80000000L) == 0L && !it.name.endsWith("$") }
                .map { NasShare(it.name, it.comment) }
        } finally {
            runCatching { pipe.close() }
        }
    }

    /** Ordnerinhalt */
    fun readdir(shareName: String, dir: String = ""): List<NasItem> = io {
        val d = disk(shareName)
        d.list(smbPath(dir), FileDirectoryInformation::class.java, null, null)
            .asSequence()
            .filter { it.fileName != "." && it.fileName != ".." }
            .map {
                val a = it.fileAttributes
                NasItem(
                    name = it.fileName,
                    dir = a and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L,
                    size = it.endOfFile,
                    mtime = it.lastWriteTime.toEpochMillis(),
                    hidden = (a and (FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or FileAttributes.FILE_ATTRIBUTE_SYSTEM.value)) != 0L || it.fileName.startsWith(".")
                )
            }.toList()
    }

    fun stat(shareName: String, file: String): NasItem = io {
        val d = disk(shareName)
        val p = smbPath(file)
        val std = d.getFileInformation(p, FileStandardInformation::class.java)
        val basic = d.getFileInformation(p, FileBasicInformation::class.java)
        NasItem(p.substringAfterLast('\\'), std.isDirectory, std.endOfFile, basic.lastWriteTime.toEpochMillis())
    }

    /** Datei zum Lesen öffnen */
    fun open(shareName: String, file: String): NasSmbFile = io {
        NasSmbFile(this, shareName, smbPath(file), openRaw(shareName, smbPath(file)))
    }

    internal fun openRaw(shareName: String, path: String): Pair<File, Int> {
        val f = disk(shareName).openFile(
            path, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        )
        return f to generation
    }

    /** Größter sinnvoller Einzel-Lesezugriff */
    val chunk: Int
        get() {
            val max = runCatching { conn?.connectionContext?.negotiatedProtocol?.maxReadSize ?: 65536 }.getOrDefault(65536)
            return max.coerceIn(65536, READ_CHUNK)
        }

    /** Ohne Anmeldung: Name, Arbeitsgruppe und GUID (Suche im Netz, NAS nach IP-Wechsel wiederfinden) */
    fun peek(timeout: Int = 3000): SmbPeek = SmbPeekProbe.peek(host, port, timeout)

    companion object {
        const val READ_CHUNK = 1024 * 1024
    }
}

/** Geöffnete Datei: liest beliebige Stücke; nach Verbindungsabbruch wird automatisch neu geöffnet */
class NasSmbFile internal constructor(
    private val client: NasSmbClient,
    private val share: String,
    private val path: String,
    opened: Pair<File, Int>
) : Closeable {
    @Volatile private var file: File = opened.first
    @Volatile private var gen: Int = opened.second
    val size: Long = runCatching { file.getFileInformation(FileStandardInformation::class.java).endOfFile }.getOrDefault(-1L)
    private val lock = Any()
    @Volatile private var closed = false

    private fun reopen() {
        synchronized(lock) {
            if (gen == client.generation && client.info != null) return
            runCatching { file.close() }
            val (f, g) = client.openRaw(share, path)
            file = f; gen = g
        }
    }

    /** bis zu `len` Byte ab `offset`; -1 am Dateiende */
    fun read(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (size in 0..offset) return -1
        val want = if (size >= 0) minOf(len.toLong(), size - offset).toInt() else len
        if (closed) return -1
        // bereits geschlossen (z. B. Vorauslesen nach dem Spulen): nicht neu verbinden
        return client.io({ !closed }) {
            if (gen != client.generation || client.info == null) reopen()
            var done = 0
            val step = client.chunk
            while (done < want) {
                val n = file.read(buf, offset + done, off + done, minOf(step, want - done))
                if (n <= 0) break
                done += n
            }
            if (done == 0) -1 else done
        }
    }

    /** ganze (kleine) Datei */
    fun readAll(max: Long = 8L * 1024 * 1024): ByteArray {
        if (size > max) throw NasException("Datei zu groß", "EFBIG")
        val out = ByteArrayOutputStream()
        val b = ByteArray(65536)
        var pos = 0L
        while (true) {
            val n = read(pos, b, 0, b.size)
            if (n <= 0) break
            out.write(b, 0, n); pos += n
            if (pos > max) throw NasException("Datei zu groß", "EFBIG")
        }
        return out.toByteArray()
    }

    override fun close() {
        closed = true
        if (gen == client.generation) runCatching { file.close() }
    }
}

/** DCE/RPC über die benannte Pipe „srvsvc“: NetrShareEnum (Level 1) – wie Explorer und smbclient -L */
object Srvsvc {
    private const val SRVSVC_UUID = "4b324fc8-1670-01d3-1278-5a47bf6ee188"
    private const val NDR_UUID = "8a885d04-1ceb-11c9-9fe8-08002b104860"
    private const val PT_REQUEST = 0
    private const val PT_RESPONSE = 2
    private const val PT_FAULT = 3
    private const val PT_BIND = 11
    private const val PT_BIND_ACK = 12
    private const val FIRST = 1
    private const val LAST = 2

    data class Entry(val name: String, val type: Long, val comment: String)

    private fun le() = ByteOrder.LITTLE_ENDIAN

    fun uuidBytes(s: String): ByteArray {
        val h = s.replace("-", "")
        val b = ByteArray(16) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        b.reverse(0, 4); b.reverse(4, 6); b.reverse(6, 8)
        return b
    }

    private fun ByteArray.reverse(from: Int, to: Int) {
        var i = from; var j = to - 1
        while (i < j) { val t = this[i]; this[i] = this[j]; this[j] = t; i++; j-- }
    }

    private fun header(type: Int, callId: Int, body: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(16 + body.size).order(le())
        bb.put(5).put(0).put(type.toByte()).put((FIRST or LAST).toByte())
        bb.put(0x10).put(0).put(0).put(0)
        bb.putShort((16 + body.size).toShort()).putShort(0).putInt(callId)
        bb.put(body)
        return bb.array()
    }

    fun bind(callId: Int): ByteArray {
        val b = ByteBuffer.allocate(56).order(le())
        b.putShort(0, 4280.toShort()); b.putShort(2, 4280.toShort())
        b.put(8, 1)
        b.putShort(12, 0); b.put(14, 1)
        uuidBytes(SRVSVC_UUID).forEachIndexed { i, v -> b.put(16 + i, v) }
        b.putShort(32, 3); b.putShort(34, 0)
        uuidBytes(NDR_UUID).forEachIndexed { i, v -> b.put(36 + i, v) }
        b.putInt(52, 2)
        return header(PT_BIND, callId, b.array())
    }

    /** NDR-Schreiber mit Ausrichtung */
    private class W {
        val out = ByteArrayOutputStream()
        fun align(n: Int) { while (out.size() % n != 0) out.write(0) }
        fun u32(v: Long) { align(4); for (i in 0 until 4) out.write(((v ushr (8 * i)) and 255).toInt()) }
        fun wstr(s: String) {
            val t = (s + "\u0000").toByteArray(Charsets.UTF_16LE)
            val n = (t.size / 2).toLong()
            u32(n); u32(0); u32(n); out.write(t)
        }
    }

    fun netShareEnum(callId: Int, host: String): ByteArray {
        val w = W()
        w.u32(0x00020000); w.wstr("\\\\" + host)
        w.u32(1); w.u32(1); w.u32(0x00020004)
        w.u32(0); w.u32(0)
        w.u32(0xffffffffL)
        w.u32(0x00020008); w.u32(0)
        val stub = w.out.toByteArray()
        val req = ByteBuffer.allocate(8 + stub.size).order(le())
        req.putInt(stub.size).putShort(0).putShort(15).put(stub)
        return header(PT_REQUEST, callId, req.array())
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8)
    private fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong()) or (u16(b, o + 2).toLong() shl 16)

    /** Fragmente einer Antwort; null, solange das letzte noch fehlt */
    fun fragments(buf: ByteArray): List<ByteArray>? {
        val out = ArrayList<ByteArray>()
        var o = 0
        while (o + 16 <= buf.size) {
            val len = u16(buf, o + 8)
            if (len < 16 || o + len > buf.size) return null
            val last = buf[o + 3].toInt() and LAST
            out.add(buf.copyOfRange(o, o + len))
            o += len
            if (last != 0 && o == buf.size) return out
        }
        return null
    }

    fun complete(buf: ByteArray) = fragments(buf) != null

    fun checkBindAck(buf: ByteArray) {
        val f = fragments(buf)
        if (f == null || f[0][2].toInt() != PT_BIND_ACK) throw NasException("Freigabenliste: Dienst „srvsvc“ abgelehnt", "ERPC")
        val b = f[0]
        val secLen = u16(b, 24)
        var o = 26 + secLen
        o += (4 - (o % 4)) % 4
        if (o + 6 > b.size || (b[o].toInt() and 255) < 1 || u16(b, o + 4) != 0) throw NasException("Freigabenliste: Protokoll nicht akzeptiert", "ERPC")
    }

    private fun stub(buf: ByteArray): ByteArray {
        val f = fragments(buf) ?: throw NasException("Freigabenliste: unvollständige Antwort", "ERPC")
        val out = ByteArrayOutputStream()
        for (p in f) {
            if (p[2].toInt() == PT_FAULT) throw NasException("Freigabenliste: Fehler 0x" + java.lang.Long.toHexString(u32(p, 24)), "ERPC")
            if (p[2].toInt() != PT_RESPONSE) throw NasException("Freigabenliste: unerwartete Antwort", "ERPC")
            val authLen = u16(p, 10)
            out.write(p, 24, p.size - 24 - (if (authLen != 0) authLen + 8 else 0))
        }
        return out.toByteArray()
    }

    private class R(val b: ByteArray) {
        var o = 0
        fun align(n: Int) { o += (n - (o % n)) % n }
        fun u32(): Long {
            align(4)
            if (o + 4 > b.size) throw NasException("Freigabenliste: Antwort zu kurz", "ERPC")
            val v = u32(b, o); o += 4; return v
        }
        fun wstr(): String {
            u32(); u32(); val n = u32().toInt()
            if (n < 0 || o + n * 2 > b.size) throw NasException("Freigabenliste: Antwort zu kurz", "ERPC")
            val s = String(b, o, n * 2, Charsets.UTF_16LE).trimEnd('\u0000')
            o += n * 2
            return s
        }
    }

    fun parseShareEnum(buf: ByteArray): List<Entry> {
        val r = R(stub(buf))
        r.u32(); r.u32()
        if (r.u32() == 0L) return emptyList()
        val count = r.u32()
        if (r.u32() == 0L) return emptyList()
        val max = r.u32()
        val raw = ArrayList<LongArray>()
        for (i in 0 until minOf(count, max, 100000L)) raw.add(longArrayOf(r.u32(), r.u32(), r.u32()))
        val out = ArrayList<Entry>()
        for (e in raw) {
            val name = if (e[0] != 0L) r.wstr() else ""
            val comment = if (e[2] != 0L) r.wstr() else ""
            out.add(Entry(name, e[1], comment))
        }
        r.u32()
        if (r.u32() != 0L) r.u32()
        val err = r.u32()
        if (err != 0L) throw NasException("Freigabenliste: Fehler $err", "ERPC")
        return out
    }
}

/**
 * Ohne Anmeldung: SMB2-Aushandlung + NTLM-Begrüßung → Rechnername (z. B. „DXP4800PLUS-1A2B“), Arbeitsgruppe und
 * Server-GUID. Bewusst eigener kleiner Code (wie am PC), weil smbj diese Daten nach einer Anmeldung nicht herausgibt.
 */
object SmbPeekProbe {
    private val NTLMSSP = "NTLMSSP\u0000".toByteArray(Charsets.ISO_8859_1)
    private val SPNEGO_OID = byteArrayOf(0x06, 0x06, 0x2b, 0x06, 0x01, 0x05, 0x05, 0x02)
    private val NTLMSSP_OID = byteArrayOf(0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, 0x82.toByte(), 0x37, 0x02, 0x02, 0x0a)

    fun negotiateMessage(): ByteArray {
        val b = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        b.put(NTLMSSP).putInt(1)
        b.putInt(0x00000001 or 0x00000004 or 0x00000010 or 0x00000200 or 0x00008000 or 0x00080000 or 0x00800000 or 0x02000000 or 0x20000000 or 0x40000000 or 0x80000000.toInt())
        b.putShort(0).putShort(0).putInt(40)
        b.putShort(0).putShort(0).putInt(40)
        b.put(byteArrayOf(10, 0, 0x61, 0x4a, 0, 0, 0, 15))
        return b.array()
    }

    private fun der(tag: Int, vararg content: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { content.forEach { write(it) } }.toByteArray()
        val n = body.size
        val len = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + len + body
    }

    fun spnegoInit(token: ByteArray): ByteArray =
        der(0x60, SPNEGO_OID, der(0xa0, der(0x30, der(0xa0, der(0x30, NTLMSSP_OID)), der(0xa2, der(0x04, token)))))

    private fun smb2(cmd: Int, mid: Long, body: ByteArray, sessionId: Long = 0): ByteArray {
        val h = ByteBuffer.allocate(64 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        h.put(byteArrayOf(0xfe.toByte(), 'S'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte()))
        h.putShort(64).putShort(0).putInt(0).putShort(cmd.toShort()).putShort(1).putInt(0).putInt(0)
        h.putLong(mid).putInt(0xfeff).putInt(0).putLong(sessionId)
        h.put(ByteArray(16))
        h.put(body)
        val m = h.array()
        val frame = ByteArray(4 + m.size)
        frame[1] = (m.size shr 16).toByte(); frame[2] = (m.size shr 8).toByte(); frame[3] = m.size.toByte()
        System.arraycopy(m, 0, frame, 4, m.size)
        return frame
    }

    private fun readFrame(inp: DataInputStream): ByteArray {
        while (true) {
            val hdr = ByteArray(4); inp.readFully(hdr)
            val len = ((hdr[1].toInt() and 255) shl 16) or ((hdr[2].toInt() and 255) shl 8) or (hdr[3].toInt() and 255)
            if (len > 1 shl 20) throw IOException("Antwort zu groß")
            val m = ByteArray(len); inp.readFully(m)
            // Zwischenantwort STATUS_PENDING überspringen
            val bb = ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN)
            if (len >= 64 && bb.getInt(8) == 0x00000103) continue
            return m
        }
    }

    fun peek(host: String, port: Int = 445, timeout: Int = 3000): SmbPeek {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeout)
            s.soTimeout = timeout
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            val inp = DataInputStream(s.getInputStream().buffered())
            // NEGOTIATE ohne 3.1.1 (keine Kontexte nötig) – reicht für GUID und NTLM-Begrüßung
            val dialects = intArrayOf(0x0202, 0x0210, 0x0300, 0x0302)
            val nb = ByteBuffer.allocate(36 + dialects.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            nb.putShort(36).putShort(dialects.size.toShort()).putShort(1).putShort(0).putInt(0)
            val guid = UUID.randomUUID()
            nb.putLong(guid.mostSignificantBits).putLong(guid.leastSignificantBits).putLong(0)
            dialects.forEach { nb.putShort(it.toShort()) }
            out.write(smb2(0, 0, nb.array())); out.flush()
            val neg = readFrame(inp)
            val nbb = ByteBuffer.wrap(neg).order(ByteOrder.LITTLE_ENDIAN)
            if (neg.size < 64 + 64 || nbb.getInt(0) != 0x424d53fe) throw NasException("Keine SMB2-Antwort", "EPROTO")
            if (nbb.getInt(8) != 0) throw NasException("SMB-Aushandlung abgelehnt", SmbStatus.code(nbb.getInt(8).toLong() and 0xffffffffL))
            val dialect = nbb.getShort(64 + 4).toInt() and 0xffff
            val g = neg.copyOfRange(64 + 8, 64 + 24)
            val serverGuid = g.joinToString("") { "%02x".format(it) }
            // SESSION_SETUP mit NTLM-NEGOTIATE → CHALLENGE enthält die Namen
            val tok = spnegoInit(negotiateMessage())
            val sb = ByteBuffer.allocate(24 + tok.size).order(ByteOrder.LITTLE_ENDIAN)
            sb.putShort(25).put(0).put(1).putInt(0).putInt(0).putShort((64 + 24).toShort()).putShort(tok.size.toShort()).putLong(0)
            sb.put(tok)
            out.write(smb2(1, 1, sb.array())); out.flush()
            val r = readFrame(inp)
            val rb = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
            val st = rb.getInt(8).toLong() and 0xffffffffL
            if (st != SmbStatus.MORE_PROCESSING) throw NasException("Keine NTLM-Begrüßung", SmbStatus.code(st), st)
            val off = rb.getShort(64 + 4).toInt() and 0xffff
            val len = rb.getShort(64 + 6).toInt() and 0xffff
            if (off + len > r.size) throw NasException("Ungültige Antwort", "EPROTO")
            val blob = r.copyOfRange(off, off + len)
            val at = indexOf(blob, NTLMSSP)
            val av = if (at >= 0) avPairs(blob.copyOfRange(at, blob.size)) else emptyMap()
            fun s(id: Int) = av[id]?.let { String(it, Charsets.UTF_16LE) }.orEmpty()
            return SmbPeek(s(1), s(3), s(2), serverGuid, dialect)
        }
    }

    private fun indexOf(h: ByteArray, n: ByteArray): Int {
        outer@ for (i in 0..h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }

    /** AV-Paare aus der NTLM-CHALLENGE (Typ 2) */
    fun avPairs(ch: ByteArray): Map<Int, ByteArray> {
        if (ch.size < 48) return emptyMap()
        val b = ByteBuffer.wrap(ch).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(8) != 2) return emptyMap()
        val len = b.getShort(40).toInt() and 0xffff
        val at = b.getInt(44)
        if (at < 0 || at + len > ch.size) return emptyMap()
        val out = HashMap<Int, ByteArray>()
        var o = at
        while (o + 4 <= at + len) {
            val id = b.getShort(o).toInt() and 0xffff
            val l = b.getShort(o + 2).toInt() and 0xffff
            if (id == 0 || o + 4 + l > at + len) break
            out[id] = ch.copyOfRange(o + 4, o + 4 + l)
            o += 4 + l
        }
        return out
    }
}

