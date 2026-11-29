package android.net

import java.io.File
import java.io.ByteArrayOutputStream

/**
 * Android's Uri as a plain string: file:///C:/Hörbücher/…, http(s)://…, or anything else the
 * shared code stores. Percent-encoding and decoding follow Android's rules.
 */
class Uri private constructor(private val text: String) : Comparable<Uri> {
    val scheme: String? get() = SCHEME.find(text)?.groupValues?.get(1)?.lowercase()

    private val rest: String get() = scheme?.let { text.substring(it.length + 1) } ?: text

    val isHierarchical: Boolean get() = scheme == null || rest.startsWith("/")
    val isAbsolute: Boolean get() = scheme != null

    val encodedAuthority: String?
        get() = rest.takeIf { it.startsWith("//") }?.substring(2)?.let { a -> a.substring(0, a.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) a.length else it }) }

    val authority: String? get() = encodedAuthority?.let(::decode)

    val host: String? get() = authority?.substringAfter('@')?.substringBefore(':')

    val encodedPath: String?
        get() {
            var r = rest
            if (r.startsWith("//")) r = r.substring(2).let { a -> a.indexOf('/').let { if (it < 0) "" else a.substring(it) } }
            return r.substringBefore('#').substringBefore('?').takeIf { scheme == null || isHierarchical }
        }

    val path: String? get() = encodedPath?.let(::decode)

    val pathSegments: List<String> get() = path?.split('/')?.filter { it.isNotEmpty() } ?: emptyList()

    val lastPathSegment: String? get() = pathSegments.lastOrNull()

    val encodedQuery: String? get() = text.substringBefore('#').substringAfter('?', "").takeIf { '?' in text.substringBefore('#') }

    val query: String? get() = encodedQuery?.let(::decode)

    val fragment: String? get() = text.substringAfter('#', "").takeIf { '#' in text }?.let(::decode)

    fun getQueryParameter(key: String): String? =
        encodedQuery?.split('&')?.firstOrNull { decode(it.substringBefore('=')) == key }?.let { decode(it.substringAfter('=', "").replace('+', ' ')) }

    override fun toString(): String = text
    override fun equals(other: Any?): Boolean = other is Uri && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun compareTo(other: Uri): Int = text.compareTo(other.text)

    companion object {
        private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
        private const val HEX = "0123456789ABCDEF"

        @JvmField
        val EMPTY: Uri = Uri("")

        @JvmStatic
        fun parse(uriString: String): Uri = Uri(uriString)

        /** file:///C:/Users/… on Windows, file:///home/… elsewhere. */
        @JvmStatic
        fun fromFile(file: File): Uri {
            var p = file.absoluteFile.path.replace('\\', '/')
            if (!p.startsWith("/")) p = "/$p"
            return Uri("file://" + encode(p, "/:"))
        }

        @JvmStatic
        fun encode(s: String?): String? = encode(s, null)

        @JvmStatic
        fun encode(s: String?, allow: String?): String? {
            if (s == null) return null
            val out = StringBuilder()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = (b.toInt() and 0xFF)
                val ch = c.toChar()
                if (c < 0x80 && (ch.isLetterOrDigit() || ch in "_-!.~'()*" || (allow != null && ch in allow))) {
                    out.append(ch)
                } else {
                    out.append('%').append(HEX[c shr 4]).append(HEX[c and 0xF])
                }
            }
            return out.toString()
        }

        @JvmStatic
        fun decode(s: String): String {
            if ('%' !in s) return s
            val bytes = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 < s.length) {
                    val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                    if (v != null) {
                        bytes.write(v)
                        i += 3
                        continue
                    }
                }
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
            return bytes.toString(Charsets.UTF_8)
        }
    }
}
