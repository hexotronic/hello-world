package app.flowpilot.blocks

import java.io.ByteArrayOutputStream

/** One part of an MMS: text or a file. */
class MmsPart(val contentType: String, val name: String, val data: ByteArray, val utf8Text: Boolean = false)

/**
 * Encodes an MMS "m-send-req" PDU (OMA MMS Encapsulation 1.2 with WAP-230 WSP encoding; RESEARCH §45),
 * which SmsManager.sendMultimediaMessage reads. Parts go into a multipart/mixed body.
 */
object MmsPdu {
    private const val MESSAGE_TYPE = 0x8C
    private const val TRANSACTION_ID = 0x98
    private const val MMS_VERSION = 0x8D
    private const val FROM = 0x89
    private const val TO = 0x97
    private const val SUBJECT = 0x96
    private const val CONTENT_TYPE = 0x84
    private const val CONTENT_LOCATION = 0x8E
    private const val M_SEND_REQ = 0x80
    private const val VERSION_1_2 = 0x92
    private const val INSERT_ADDRESS_TOKEN = 0x81
    private const val UTF_8 = 0xEA // MIBenum 106 as short integer
    private const val MULTIPART_MIXED = 0xA3
    private const val PARAM_CHARSET = 0x81
    private const val PARAM_NAME = 0x85

    /** Well-known media types (WSP content type assignments) used for parts. */
    private val WELL_KNOWN = mapOf(
        "text/plain" to 0x03, "image/gif" to 0x1D, "image/jpeg" to 0x1E, "image/png" to 0x20, "image/vnd.wap.wbmp" to 0x21,
    )

    /** "+49 170 12-34" → "+491701234/TYPE=PLMN"; e-mail addresses stay as they are. */
    fun address(recipient: String): String {
        val trimmed = recipient.trim()
        if ('@' in trimmed) return trimmed
        val number = trimmed.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        require(number.isNotEmpty()) { "'$recipient' isn't a phone number or e-mail address" }
        return "$number/TYPE=PLMN"
    }

    fun sendRequest(transactionId: String, recipients: List<String>, subject: String?, parts: List<MmsPart>): ByteArray {
        require(recipients.isNotEmpty()) { "no recipient" }
        val out = ByteArrayOutputStream()
        out.write(MESSAGE_TYPE)
        out.write(M_SEND_REQ)
        out.write(TRANSACTION_ID)
        textString(out, transactionId)
        out.write(MMS_VERSION)
        out.write(VERSION_1_2)
        // the MMSC inserts the sender's number
        out.write(FROM)
        out.write(1)
        out.write(INSERT_ADDRESS_TOKEN)
        for (recipient in recipients) {
            out.write(TO)
            encodedString(out, address(recipient))
        }
        subject?.takeIf { it.isNotEmpty() }?.let {
            out.write(SUBJECT)
            encodedString(out, it)
        }
        out.write(CONTENT_TYPE)
        out.write(MULTIPART_MIXED)
        uintvar(out, parts.size.toLong())
        for (part in parts) {
            val headers = ByteArrayOutputStream()
            partContentType(headers, part)
            headers.write(CONTENT_LOCATION)
            textString(headers, part.name)
            val h = headers.toByteArray()
            uintvar(out, h.size.toLong())
            uintvar(out, part.data.size.toLong())
            out.write(h)
            out.write(part.data)
        }
        return out.toByteArray()
    }

    private fun partContentType(out: ByteArrayOutputStream, part: MmsPart) {
        val value = ByteArrayOutputStream()
        val type = part.contentType.lowercase().substringBefore(';').trim()
        WELL_KNOWN[type]?.let { value.write(it or 0x80) } ?: textString(value, type)
        if (part.utf8Text) {
            value.write(PARAM_CHARSET)
            value.write(UTF_8)
        } else {
            value.write(PARAM_NAME)
            textString(value, part.name)
        }
        valueLength(out, value.size())
        value.writeTo(out)
    }

    /** Text-string: NUL-terminated, with a quote byte if it starts with a byte ≥ 0x80. */
    private fun textString(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) >= 0x80) out.write(0x7F)
        out.write(bytes)
        out.write(0)
    }

    /** Encoded-string-value: plain text-string for ASCII, else value-length, charset UTF-8 and text. */
    private fun encodedString(out: ByteArrayOutputStream, text: String) {
        if (text.all { it.code in 0x20..0x7E }) {
            textString(out, text)
            return
        }
        val value = ByteArrayOutputStream()
        value.write(UTF_8)
        textString(value, text)
        valueLength(out, value.size())
        value.writeTo(out)
    }

    private fun valueLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 31) {
            out.write(length)
        } else {
            out.write(31)
            uintvar(out, length.toLong())
        }
    }

    /** Variable length unsigned integer: 7 bits per byte, high bit set on all but the last. */
    internal fun uintvar(out: ByteArrayOutputStream, value: Long) {
        val groups = ArrayList<Int>()
        var v = value
        do {
            groups += (v and 0x7F).toInt()
            v = v ushr 7
        } while (v != 0L)
        for (i in groups.indices.reversed()) out.write(if (i > 0) groups[i] or 0x80 else groups[i])
    }
}
