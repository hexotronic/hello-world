package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileSystems
import java.nio.file.Paths
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Compression methods of Zip compress (RESEARCH §47); [level] is the Deflater level, null = stored. */
enum class ZipMethod(val id: String, val label: String, val level: Int?) {
    STORED("stored", "Stored (no compression)", null),
    FASTEST("deflated_fastest", "Deflated fastest", Deflater.BEST_SPEED),
    FAST("deflated_fast", "Deflated fast", 3),
    NORMAL("deflated_normal", "Deflated normal", Deflater.DEFAULT_COMPRESSION),
    MAXIMUM("deflated_maximum", "Deflated maximum", Deflater.BEST_COMPRESSION),
    ;

    companion object {
        fun of(id: String?): ZipMethod = entries.firstOrNull { it.id == id } ?: NORMAL
    }
}

/** One item inside a zip archive: [path] without a trailing slash, [time] in milliseconds. */
data class ZipItem(val path: String, val directory: Boolean, val time: Long)

/** Zip compress, extract and list on files (java.util.zip); paths inside the archive use "/". */
object ZipTools {
    private fun clean(path: String?): String = path.orEmpty().replace('\\', '/').trim('/')

    private fun parentOf(path: String) = path.substringBeforeLast('/', "")

    private fun nameOf(path: String) = path.substringAfterLast('/')

    /** Every file and directory of [zip], directories also when only implied by the paths of files. */
    fun items(zip: File): List<ZipItem> = ZipFile(zip).use { z ->
        val found = LinkedHashMap<String, ZipItem>()
        for (entry in z.entries()) {
            val path = clean(entry.name)
            if (path.isEmpty()) continue
            found[path] = ZipItem(path, entry.isDirectory, entry.time)
            var parent = parentOf(path)
            while (parent.isNotEmpty() && parent !in found) {
                found[parent] = ZipItem(parent, true, entry.time)
                parent = parentOf(parent)
            }
        }
        found.values.sortedBy { it.path }
    }

    /**
     * The items a path inside the archive names, like File list: the content of a directory, or the
     * matches of a glob pattern in the last level; [recursive] adds everything below directories.
     */
    fun select(items: List<ZipItem>, sourcePath: String?, recursive: Boolean): List<ZipItem> {
        val source = clean(sourcePath)
        val name = nameOf(source)
        val top = if (isGlob(name)) {
            val matcher = FileSystems.getDefault().getPathMatcher("glob:$name")
            items.filter { parentOf(it.path) == parentOf(source) && matcher.matches(Paths.get(nameOf(it.path))) }
        } else {
            val item = items.firstOrNull { it.path == source }
            when {
                source.isEmpty() || item?.directory == true -> items.filter { parentOf(it.path) == source }
                item != null -> listOf(item)
                else -> throw BlockFailure("No such file or directory in zip: $source", "FileNotFoundException")
            }
        }
        if (!recursive) return top
        return top.flatMap { t -> listOf(t) + if (t.directory) items.filter { it.path.startsWith(t.path + "/") } else emptyList() }
            .distinctBy { it.path }
    }

    /** Zip list: paths of the selected items, filtered by type and modification time. */
    fun list(zip: File, sourcePath: String?, recursive: Boolean, types: Set<String>, sinceMillis: Long?): List<String> =
        select(items(zip), sourcePath, recursive).filter { item ->
            (types.isEmpty() || (if (item.directory) "directories" else "files") in types) &&
                (sinceMillis == null || item.time > sinceMillis)
        }.map { it.path }

    /**
     * Zip extract: writes the selected items into the directory [destination], each at its path
     * relative to the directory of the source path; returns the written files.
     */
    fun extract(zip: File, sourcePath: String?, destination: File, recursive: Boolean): List<File> {
        val all = items(zip)
        val source = clean(sourcePath)
        val selected = select(all, sourcePath, recursive)
        val base = if (isGlob(nameOf(source)) || all.none { it.path == source && it.directory }) parentOf(source) else source
        val root = destination.canonicalFile
        val written = ArrayList<File>()
        ZipFile(zip).use { z ->
            for (item in selected) {
                val relative = if (base.isEmpty()) item.path else item.path.removePrefix("$base/")
                val target = File(root, relative).canonicalFile
                if (!target.path.startsWith(root.path + File.separator) && target != root) {
                    throw BlockFailure("Zip entry outside of the destination: ${item.path}", "IOException")
                }
                if (item.directory) {
                    if (!target.isDirectory && !target.mkdirs()) throw IOException("Can't create directory ${target.path}")
                    continue
                }
                val entry = z.getEntry(item.path) ?: continue
                target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
                z.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
                if (entry.time > 0) target.setLastModified(entry.time)
                written += target
            }
        }
        return written
    }

    /**
     * Zip compress: adds [sources] (files, or directories with their content when [recursive]) under
     * [folder] of [zip]. With [update] the entries already in an existing archive are kept, unless
     * replaced; otherwise the archive is created anew.
     */
    fun compress(zip: File, sources: List<File>, folder: String?, recursive: Boolean, update: Boolean, method: ZipMethod): Int {
        val prefix = clean(folder).let { if (it.isEmpty()) "" else "$it/" }
        val adds = LinkedHashMap<String, File>()
        fun collect(file: File, path: String) {
            if (file.isDirectory) {
                if (!recursive) throw BlockFailure("${file.path} is a directory, enable Recursive", "IOException")
                adds["$path/"] = file
                file.listFiles().orEmpty().sortedBy { it.name }.forEach { collect(it, "$path/${it.name}") }
            } else {
                adds[path] = file
            }
        }
        for (source in sources) {
            if (!source.exists()) throw BlockFailure("No such file or directory: ${source.path}", "FileNotFoundException")
            if (source.canonicalFile == zip.canonicalFile) continue
            collect(source, prefix + source.name)
        }
        zip.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Can't create directory ${it.path}") }
        val temp = File(zip.parentFile, ".${zip.name}.tmp")
        try {
            ZipOutputStream(temp.outputStream().buffered()).use { out ->
                out.setLevel(method.level ?: Deflater.DEFAULT_COMPRESSION)
                if (update && zip.isFile) {
                    ZipFile(zip).use { old ->
                        for (entry in old.entries()) {
                            if (entry.name in adds) continue
                            val copy = ZipEntry(entry.name).apply {
                                time = entry.time
                                if (entry.method == ZipEntry.STORED) {
                                    this.method = ZipEntry.STORED
                                    size = entry.size
                                    compressedSize = entry.size
                                    crc = entry.crc
                                }
                            }
                            out.putNextEntry(copy)
                            old.getInputStream(entry).use { it.copyTo(out) }
                            out.closeEntry()
                        }
                    }
                }
                for ((path, file) in adds) {
                    val entry = ZipEntry(path).apply { time = file.lastModified() }
                    if (method.level == null || path.endsWith("/")) {
                        val bytes = if (path.endsWith("/")) ByteArray(0) else file.readBytes()
                        entry.method = ZipEntry.STORED
                        entry.size = bytes.size.toLong()
                        entry.compressedSize = bytes.size.toLong()
                        entry.crc = CRC32().apply { update(bytes) }.value
                        out.putNextEntry(entry)
                        out.write(bytes)
                    } else {
                        out.putNextEntry(entry)
                        file.inputStream().use { it.copyTo(out) }
                    }
                    out.closeEntry()
                }
            }
            if (zip.exists() && !zip.delete()) throw IOException("Can't replace ${zip.path}")
            if (!temp.renameTo(zip)) throw IOException("Can't write ${zip.path}")
        } finally {
            temp.delete()
        }
        return adds.size
    }
}

/**
 * Decoder of Android's binary XML (the compiled AndroidManifest.xml of an APK) into XML text
 * (RESEARCH §47). Resource references are written as "@0x7f010001", attributes as "?0x…".
 */
object BinaryXml {
    private const val RES_STRING_POOL = 0x0001
    private const val RES_XML = 0x0003
    private const val XML_START_NAMESPACE = 0x0100
    private const val XML_END_NAMESPACE = 0x0101
    private const val XML_START_ELEMENT = 0x0102
    private const val XML_END_ELEMENT = 0x0103
    private const val XML_CDATA = 0x0104
    private const val NO_INDEX = -1

    /** The AndroidManifest.xml of an APK file as text. */
    fun manifest(apk: File): String = ZipFile(apk).use { zip ->
        val entry = zip.getEntry("AndroidManifest.xml") ?: throw BlockFailure("No AndroidManifest.xml in ${apk.path}", "IOException")
        decode(zip.getInputStream(entry).use { it.readBytes() })
    }

    fun decode(bytes: ByteArray): String {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bytes.size < 8 || buf.getShort(0).toInt() and 0xFFFF != RES_XML) {
            throw BlockFailure("Not a binary XML file", "IOException")
        }
        var strings = emptyList<String>()
        val out = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        val pending = ArrayList<Pair<String, String>>()
        val prefixes = HashMap<String, String>()
        var depth = 0
        var open = false
        var pos = buf.getShort(2).toInt() and 0xFFFF
        fun str(index: Int) = if (index == NO_INDEX || index !in strings.indices) "" else strings[index]
        fun indent() = "\n" + "  ".repeat(depth)
        while (pos + 8 <= bytes.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val size = buf.getInt(pos + 4)
            if (size < 8 || pos + size > bytes.size) break
            when (type) {
                RES_STRING_POOL -> strings = stringPool(buf, pos)
                XML_START_NAMESPACE -> {
                    val prefix = str(buf.getInt(pos + 16))
                    val uri = str(buf.getInt(pos + 20))
                    prefixes[uri] = prefix
                    pending += prefix to uri
                }
                XML_END_NAMESPACE -> Unit
                XML_START_ELEMENT -> {
                    if (open) out.append('>')
                    val ns = str(buf.getInt(pos + 16))
                    val name = str(buf.getInt(pos + 20))
                    val attrStart = buf.getShort(pos + 24).toInt() and 0xFFFF
                    val attrSize = buf.getShort(pos + 26).toInt() and 0xFFFF
                    val attrCount = buf.getShort(pos + 28).toInt() and 0xFFFF
                    out.append(indent()).append('<').append(qualified(prefixes, ns, name))
                    for ((prefix, uri) in pending) out.append(" xmlns:").append(prefix).append("=\"").append(escape(uri)).append('"')
                    pending.clear()
                    val first = pos + 16 + attrStart
                    for (i in 0 until attrCount) {
                        val a = first + i * attrSize
                        val attrNs = str(buf.getInt(a))
                        val attrName = str(buf.getInt(a + 4))
                        val raw = buf.getInt(a + 8)
                        val value = if (raw != NO_INDEX) str(raw) else typedValue(buf, a + 12, ::str)
                        out.append(' ').append(qualified(prefixes, attrNs, attrName)).append("=\"").append(escape(value)).append('"')
                    }
                    open = true
                    depth++
                }
                XML_END_ELEMENT -> {
                    depth--
                    if (open) {
                        out.append(" />")
                    } else {
                        val ns = str(buf.getInt(pos + 16))
                        out.append(indent()).append("</").append(qualified(prefixes, ns, str(buf.getInt(pos + 20)))).append('>')
                    }
                    open = false
                }
                XML_CDATA -> {
                    if (open) out.append('>')
                    open = false
                    out.append(escape(str(buf.getInt(pos + 16))))
                }
            }
            pos += if (type == RES_XML) headerSize else size
        }
        return out.append('\n').toString()
    }

    private fun qualified(prefixes: Map<String, String>, ns: String, name: String): String {
        val prefix = if (ns.isEmpty()) null else prefixes[ns]
        return if (prefix.isNullOrEmpty()) name else "$prefix:$name"
    }

    private fun escape(text: String) = buildString {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

    /** A Res_value at [at] (size, res0, dataType, data) as text. */
    private fun typedValue(buf: ByteBuffer, at: Int, str: (Int) -> String): String {
        val dataType = buf.get(at + 3).toInt() and 0xFF
        val data = buf.getInt(at + 4)
        return when (dataType) {
            0x00 -> ""
            0x01 -> "@0x%08x".format(data)
            0x02 -> "?0x%08x".format(data)
            0x03 -> str(data)
            0x04 -> java.lang.Float.intBitsToFloat(data).toString()
            0x05 -> complex(data, listOf("px", "dp", "sp", "pt", "in", "mm"), 1f)
            0x06 -> complex(data, listOf("%", "%p"), 100f)
            0x10 -> data.toString()
            0x11 -> "0x%x".format(data)
            0x12 -> if (data != 0) "true" else "false"
            in 0x1C..0x1F -> "#%08x".format(data)
            else -> "0x%08x".format(data)
        }
    }

    private fun complex(data: Int, units: List<String>, scale: Float): String {
        val radix = floatArrayOf(1f / (1 shl 0), 1f / (1 shl 7), 1f / (1 shl 15), 1f / (1 shl 23))
        val value = (data shr 8) * radix[(data shr 4) and 3] * scale
        val unit = units.getOrElse(data and 0xF) { "" }
        val number = if (value == value.toLong().toFloat()) value.toLong().toString() else value.toString()
        return number + unit
    }

    private fun stringPool(buf: ByteBuffer, pos: Int): List<String> {
        val count = buf.getInt(pos + 8)
        val flags = buf.getInt(pos + 16)
        val stringsStart = buf.getInt(pos + 20)
        val utf8 = flags and 0x100 != 0
        val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
        return List(count) { i ->
            val at = pos + stringsStart + buf.getInt(pos + headerSize + i * 4)
            if (utf8) utf8String(buf, at) else utf16String(buf, at)
        }
    }

    private fun utf16String(buf: ByteBuffer, at: Int): String {
        var p = at
        var length = buf.getShort(p).toInt() and 0xFFFF
        p += 2
        if (length and 0x8000 != 0) {
            length = ((length and 0x7FFF) shl 16) or (buf.getShort(p).toInt() and 0xFFFF)
            p += 2
        }
        val chars = CharArray(length) { buf.getChar(p + it * 2) }
        return String(chars)
    }

    private fun utf8String(buf: ByteBuffer, at: Int): String {
        var p = at
        // character count (skipped), then byte count; each 1 or 2 bytes
        p += if (buf.get(p).toInt() and 0x80 != 0) 2 else 1
        var length = buf.get(p).toInt() and 0xFF
        if (length and 0x80 != 0) {
            length = ((length and 0x7F) shl 8) or (buf.get(p + 1).toInt() and 0xFF)
            p += 2
        } else {
            p += 1
        }
        val bytes = ByteArray(length) { buf.get(p + it) }
        return String(bytes, Charsets.UTF_8)
    }
}

/** One part of a multipart body: its headers (names as given) and content bytes. */
class MultipartPart(val headers: Map<String, String>, val body: ByteArray) {
    /** The name of a form-data part (Content-Disposition: form-data; name="…"). */
    val name: String? get() = headers.entries.firstOrNull { it.key.equals("Content-Disposition", true) }?.value
        ?.let { Regex("""(?i)(?:^|;)\s*name\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;\s]*))""").find(it) }
        ?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.replace("\\\"", "\"") }

    /** The file name of a part, if it has one. */
    val filename: String? get() = headers.entries.firstOrNull { it.key.equals("Content-Disposition", true) }?.value
        ?.let { Regex("""(?i)(?:^|;)\s*filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;\s]*))""").find(it) }
        ?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
        ?.substringAfterLast('/')?.substringAfterLast('\\')?.ifEmpty { null }

    /** The charset of the Content-Type, if given. */
    val charset: String? get() = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
        ?.let { Regex("""(?i)charset\s*=\s*"?([^";\s]+)""").find(it)?.groupValues?.get(1) }
}

/** Splits multipart bodies (RFC 2046) at a boundary mark. */
object Multipart {
    fun parts(body: ByteArray, boundary: String): List<MultipartPart> {
        require(boundary.isNotEmpty()) { "Boundary mark is required" }
        val delimiter = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val parts = ArrayList<MultipartPart>()
        var at = indexOf(body, delimiter, 0)
        while (at >= 0) {
            var start = at + delimiter.size
            if (start + 1 < body.size && body[start] == '-'.code.toByte() && body[start + 1] == '-'.code.toByte()) break
            // rest of the delimiter line (transport padding) and its line break
            while (start < body.size && body[start] != '\n'.code.toByte()) start++
            start++
            val next = indexOf(body, delimiter, start)
            if (next < 0) break
            var end = next
            if (end > start && body[end - 1] == '\n'.code.toByte()) end--
            if (end > start && body[end - 1] == '\r'.code.toByte()) end--
            parts += part(body.copyOfRange(minOf(start, end), end))
            at = next
        }
        return parts
    }

    private fun part(bytes: ByteArray): MultipartPart {
        val crlf = indexOf(bytes, "\r\n\r\n".toByteArray(), 0)
        val lf = indexOf(bytes, "\n\n".toByteArray(), 0)
        val (headerEnd, bodyStart) = when {
            bytes.isNotEmpty() && (bytes[0] == '\n'.code.toByte() || (bytes.size > 1 && bytes[0] == '\r'.code.toByte() && bytes[1] == '\n'.code.toByte())) ->
                0 to (if (bytes[0] == '\r'.code.toByte()) 2 else 1)
            crlf >= 0 && (lf < 0 || crlf <= lf) -> crlf to crlf + 4
            lf >= 0 -> lf to lf + 2
            else -> bytes.size to bytes.size
        }
        val headers = LinkedHashMap<String, String>()
        var last: String? = null
        for (line in String(bytes, 0, headerEnd, Charsets.UTF_8).split('\n').map { it.trimEnd('\r') }) {
            if (line.isEmpty()) continue
            if ((line[0] == ' ' || line[0] == '\t') && last != null) {
                headers[last] = headers[last] + " " + line.trim()
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            last = line.substring(0, colon).trim()
            headers[last] = line.substring(colon + 1).trim()
        }
        return MultipartPart(headers, bytes.copyOfRange(bodyStart, bytes.size))
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
        if (pattern.isEmpty()) return from
        outer@ for (i in from..data.size - pattern.size) {
            for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
            return i
        }
        return -1
    }

    /** Test helper and reference: builds a multipart body. */
    fun build(boundary: String, parts: List<Pair<Map<String, String>, ByteArray>>): ByteArray = ByteArrayOutputStream().apply {
        for ((headers, body) in parts) {
            write("--$boundary\r\n".toByteArray())
            headers.forEach { (k, v) -> write("$k: $v\r\n".toByteArray()) }
            write("\r\n".toByteArray())
            write(body)
            write("\r\n".toByteArray())
        }
        write("--$boundary--\r\n".toByteArray())
    }.toByteArray()
}
