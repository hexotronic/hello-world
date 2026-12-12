package app.flowpilot.blocks

import app.flowpilot.expression.Value
import app.flowpilot.expression.ValueCodec
import app.flowpilot.expression.toText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/** One NDEF record (NFC Forum NDEF 1.0): type name format, type, id and payload. */
class NdefRecordData(val tnf: Int, val type: ByteArray, val id: ByteArray, val payload: ByteArray) {
    override fun equals(other: Any?) = other is NdefRecordData && tnf == other.tnf && type.contentEquals(other.type) &&
        id.contentEquals(other.id) && payload.contentEquals(other.payload)

    override fun hashCode() = ((tnf * 31 + type.contentHashCode()) * 31 + id.contentHashCode()) * 31 + payload.contentHashCode()

    override fun toString() = "NdefRecordData(tnf=$tnf, type=${String(type, Charsets.US_ASCII)}, payload=${payload.size} bytes)"
}

/** NDEF messages as bytes, and the record types FlowPilot writes and reads (RESEARCH §40). */
object NdefCodec {
    const val TNF_EMPTY = 0
    const val TNF_WELL_KNOWN = 1
    const val TNF_MIME_MEDIA = 2
    const val TNF_ABSOLUTE_URI = 3
    const val TNF_EXTERNAL = 4

    private const val MB = 0x80
    private const val ME = 0x40
    private const val SR = 0x10
    private const val IL = 0x08

    /** External type of FlowPilot's own tags; the payload is a value in [ValueCodec] JSON. */
    const val FLOWPILOT_TYPE = "app.flowpilot:value"

    /** External type of an Android Application Record (AAR); the payload is a package name. */
    const val AAR_TYPE = "android.com:pkg"

    /** URI identifier codes of the URI record type definition, index = code. */
    private val URI_PREFIXES = listOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:", "ftp://anonymous:anonymous@",
        "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:",
        "rtsp://", "urn:", "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://", "tcpobex://",
        "irdaobex://", "file://", "urn:epc:id:", "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:",
    )

    fun encode(records: List<NdefRecordData>): ByteArray {
        require(records.isNotEmpty()) { "An NDEF message needs at least one record" }
        val out = ByteArrayOutputStream()
        records.forEachIndexed { i, r ->
            val short = r.payload.size < 256
            var header = r.tnf and 0x07
            if (i == 0) header = header or MB
            if (i == records.lastIndex) header = header or ME
            if (short) header = header or SR
            if (r.id.isNotEmpty()) header = header or IL
            out.write(header)
            out.write(r.type.size)
            if (short) {
                out.write(r.payload.size)
            } else {
                val n = r.payload.size
                out.write(n ushr 24); out.write(n ushr 16 and 0xFF); out.write(n ushr 8 and 0xFF); out.write(n and 0xFF)
            }
            if (r.id.isNotEmpty()) out.write(r.id.size)
            out.write(r.type)
            out.write(r.id)
            out.write(r.payload)
        }
        return out.toByteArray()
    }

    /** The records of an NDEF message; chunked records are not supported. */
    fun decode(bytes: ByteArray): List<NdefRecordData> {
        val records = ArrayList<NdefRecordData>()
        var pos = 0
        fun next(): Int {
            if (pos >= bytes.size) throw IllegalArgumentException("Truncated NDEF message")
            return bytes[pos++].toInt() and 0xFF
        }
        fun take(n: Int): ByteArray {
            if (n < 0 || pos + n > bytes.size) throw IllegalArgumentException("Truncated NDEF message")
            return bytes.copyOfRange(pos, pos + n).also { pos += n }
        }
        while (pos < bytes.size) {
            val header = next()
            if (header and 0x20 != 0) throw IllegalArgumentException("Chunked NDEF records aren't supported")
            val typeLength = next()
            val payloadLength = if (header and SR != 0) next() else (next() shl 24) or (next() shl 16) or (next() shl 8) or next()
            val idLength = if (header and IL != 0) next() else 0
            records += NdefRecordData(header and 0x07, take(typeLength), take(idLength), take(payloadLength))
            if (header and ME != 0) break
        }
        return records
    }

    fun external(type: String, payload: ByteArray) =
        NdefRecordData(TNF_EXTERNAL, type.lowercase().toByteArray(Charsets.US_ASCII), ByteArray(0), payload)

    fun applicationRecord(packageName: String) = external(AAR_TYPE, packageName.toByteArray(Charsets.US_ASCII))

    /** Text record (RTD "T"), UTF-8 with [language]. */
    fun text(text: String, language: String = "en"): NdefRecordData {
        val lang = language.toByteArray(Charsets.US_ASCII)
        val body = text.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(1 + lang.size + body.size)
        payload[0] = lang.size.toByte()
        lang.copyInto(payload, 1)
        body.copyInto(payload, 1 + lang.size)
        return NdefRecordData(TNF_WELL_KNOWN, byteArrayOf('T'.code.toByte()), ByteArray(0), payload)
    }

    /** URI record (RTD "U") with the longest matching identifier code. */
    fun uri(uri: String): NdefRecordData {
        val code = URI_PREFIXES.indices.drop(1).filter { uri.startsWith(URI_PREFIXES[it]) }.maxByOrNull { URI_PREFIXES[it].length } ?: 0
        val rest = uri.substring(URI_PREFIXES[code].length).toByteArray(Charsets.UTF_8)
        return NdefRecordData(TNF_WELL_KNOWN, byteArrayOf('U'.code.toByte()), ByteArray(0), byteArrayOf(code.toByte()) + rest)
    }

    private fun isWellKnown(r: NdefRecordData, type: Char) = r.tnf == TNF_WELL_KNOWN && r.type.size == 1 && r.type[0] == type.code.toByte()

    fun isExternal(r: NdefRecordData, type: String) =
        r.tnf == TNF_EXTERNAL && String(r.type, Charsets.US_ASCII).equals(type, ignoreCase = true)

    /** The text of a text record, null for other records. */
    fun readText(r: NdefRecordData): String? {
        if (!isWellKnown(r, 'T') || r.payload.isEmpty()) return null
        val status = r.payload[0].toInt()
        val langLength = status and 0x3F
        if (1 + langLength > r.payload.size) return null
        val charset = if (status and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8
        return String(r.payload, 1 + langLength, r.payload.size - 1 - langLength, charset)
    }

    /** The URI of a URI or absolute URI record, null for other records. */
    fun readUri(r: NdefRecordData): String? = when {
        isWellKnown(r, 'U') && r.payload.isNotEmpty() ->
            (URI_PREFIXES.getOrNull(r.payload[0].toInt() and 0xFF) ?: "") + String(r.payload, 1, r.payload.size - 1, Charsets.UTF_8)
        r.tnf == TNF_ABSOLUTE_URI -> String(r.type, Charsets.UTF_8)
        else -> null
    }
}

/** What NFC tag write puts on a tag. */
enum class NdefContentType(val id: String, val label: String) {
    FLOWPILOT("flowpilot", "FlowPilot"),
    TEXT("text", "Text"),
    URI("uri", "URI"),
    ;

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** Which tags NFC tag scanned waits for. */
enum class NfcTagFilter(val id: String, val label: String) {
    FLOWPILOT("flowpilot", "FlowPilot"),
    ANY("any", "Any"),
    ;

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** Contents of NFC tags: written as records, read back as values. */
object NfcContent {
    /**
     * The records of [value] as [type]; FlowPilot tags get their Android Application Record
     * added by the app, which knows its package name.
     */
    fun records(value: Value, type: NdefContentType): List<NdefRecordData> = when (type) {
        NdefContentType.FLOWPILOT ->
            listOf(NdefCodec.external(NdefCodec.FLOWPILOT_TYPE, ValueCodec.encodeToString(value).toByteArray(Charsets.UTF_8)))
        NdefContentType.TEXT -> listOf(NdefCodec.text(value.toText()))
        NdefContentType.URI -> listOf(NdefCodec.uri(value.toText()))
    }

    fun isFlowPilot(records: List<NdefRecordData>?) = records.orEmpty().any { NdefCodec.isExternal(it, NdefCodec.FLOWPILOT_TYPE) }

    /**
     * The content of a tag: the value of a FlowPilot tag, else the text of the first text or
     * URI record, else null ⚠.
     */
    fun read(records: List<NdefRecordData>?): Value {
        if (records.isNullOrEmpty()) return Value.Null
        val own = records.firstOrNull { NdefCodec.isExternal(it, NdefCodec.FLOWPILOT_TYPE) }
        if (own != null) {
            return try {
                ValueCodec.decodeFromString(String(own.payload, Charsets.UTF_8))
            } catch (_: Exception) {
                Value.Null
            }
        }
        for (r in records) {
            (NdefCodec.readText(r) ?: NdefCodec.readUri(r))?.let { return Value.Text(it) }
        }
        return Value.Null
    }

    /** Tag id as lower-case hex text, as the blocks output it. */
    fun hex(id: ByteArray): String = id.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

/** A scanned tag: its id (hex, may be empty) and its NDEF records, null if it has none. */
data class NfcTag(val id: String, val records: List<NdefRecordData>?)

/** Hands scanned tags to waiting fibers of NFC tag scanned. */
class NfcHub {
    private class Waiter(val any: Boolean, val result: CompletableDeferred<NfcTag>)

    private val waiters = CopyOnWriteArrayList<Waiter>()
    private val anyCount = MutableStateFlow(0)

    /** Number of fibers waiting for any tag; Android only listens for foreign tags while above 0. */
    val anyWaiting: StateFlow<Int> get() = anyCount

    fun waiting(): Int = waiters.size

    /** Suspends until a FlowPilot tag (or with [any] any tag) was scanned. */
    suspend fun await(any: Boolean): NfcTag {
        val waiter = Waiter(any, CompletableDeferred())
        waiters += waiter
        if (any) anyCount.update { it + 1 }
        try {
            return waiter.result.await()
        } finally {
            waiters -= waiter
            if (any) anyCount.update { it - 1 }
        }
    }

    /** Delivers [tag] to every fiber waiting for it; false if none was. */
    fun deliver(tag: NfcTag): Boolean {
        val own = NfcContent.isFlowPilot(tag.records)
        var delivered = false
        for (w in waiters) {
            if ((w.any || own) && w.result.complete(tag)) delivered = true
        }
        return delivered
    }

    companion object {
        val shared = NfcHub()
    }
}
