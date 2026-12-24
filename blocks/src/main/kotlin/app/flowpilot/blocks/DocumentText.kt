package app.flowpilot.blocks

import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockFailure
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.ln

/** Reads documents as plain text and cuts them into parts for speech and small language models (RESEARCH §64). */
object DocumentText {
    /** What an AI gets of a document at most; more doesn't fit into the memory of small models. */
    const val AI_CHARS = 6_000

    /** One utterance; Android's engines take 4000 characters at most. */
    const val SPEECH_CHARS = 3_500
    private const val MAX_BYTES = 64L shl 20
    private const val MAX_ENTRY = 32 shl 20

    /** The text of [file]; [pdf] reads PDF files, which needs Android. */
    suspend fun read(file: File, name: String = file.name, pdf: suspend (File) -> String): String {
        if (file.length() > MAX_BYTES) throw BlockFailure("$name is too large to be read as text (64 MB at most)")
        val head = file.inputStream().use { it.readNBytesCompat(5) }
        val text = if (String(head, Charsets.ISO_8859_1) == "%PDF-") pdf(file) else plain(name, file.readBytes())
        return text.replace("\r\n", "\n").replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex(" ?\n ?"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()
            .ifEmpty { throw BlockFailure("There's no text in $name; scanned pages are only pictures") }
    }

    // InputStream.readNBytes needs Android 13
    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val buffer = ByteArray(n)
        var size = 0
        while (size < n) {
            val read = read(buffer, size, n - size)
            if (read < 0) break
            size += read
        }
        return buffer.copyOf(size)
    }

    internal fun plain(name: String, bytes: ByteArray): String {
        if (bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return office(name, bytes)
        val type = name.substringAfterLast('.', "").lowercase()
        // UTF-16 without a mark isn't recognized and counts as binary, too
        val text = decodeAuto(bytes)
        if (text.take(4_000).any { it == '\u0000' }) throw BlockFailure("$name isn't a text document")
        return when (type) {
            "html", "htm", "xhtml", "xml" -> markup(text)
            "md", "markdown" -> speakable(text)
            else -> text
        }
    }

    /** Word (docx), OpenDocument (odt) and EPUB files are ZIP archives with XML inside. */
    private fun office(name: String, bytes: ByteArray): String {
        val parts = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var total = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = entry.name
                if (path != "word/document.xml" && path != "content.xml" && path.substringAfterLast('.').lowercase() !in EPUB_PARTS) continue
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    total += n
                    // a small archive can unpack to gigabytes
                    if (total > MAX_ENTRY) throw BlockFailure("$name is too large to be read as text")
                    out.write(buffer, 0, n)
                }
                parts[path] = decodeAuto(out.toByteArray())
            }
        }
        parts["word/document.xml"]?.let { xml ->
            return markup(xml.replace(Regex("<w:(instrText|delText)\\b[^>]*>.*?</w:\\1>", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("<w:(tab|br|cr)\\b[^>]*/>")) { if (it.groupValues[1] == "tab") " " else "\n" }.replace("</w:p>", "\n"))
        }
        parts["content.xml"]?.let { xml -> return markup(xml.replace(Regex("<text:(line-break|tab|s)\\b[^>]*/>"), " ").replace(Regex("</text:(p|h)>"), "\n")) }
        val opf = parts.keys.firstOrNull { it.endsWith(".opf") } ?: throw BlockFailure("$name isn't a text document")
        return chapters(opf, parts).ifEmpty { throw BlockFailure("$name has no readable chapters") }.joinToString("\n\n") { markup(it) }
    }

    /** The chapters of an EPUB in reading order. */
    private fun chapters(opf: String, parts: Map<String, String>): List<String> {
        fun attribute(tag: String, name: String) = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)
        val xml = parts.getValue(opf)
        val folder = opf.substringBeforeLast('/', "")
        val files = Regex("<(?:\\w+:)?item\\b[^>]*>").findAll(xml).associate { attribute(it.value, "id") to attribute(it.value, "href") }
        return Regex("<(?:\\w+:)?itemref\\b[^>]*>").findAll(xml).mapNotNull { ref ->
            val href = files[attribute(ref.value, "idref")] ?: return@mapNotNull null
            val path = runCatching { java.net.URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8") }.getOrDefault(href)
            parts[if (folder.isEmpty()) path else "$folder/$path"]
        }.toList()
    }

    /** HTML or XML without tags, scripts and styles. */
    internal fun markup(text: String): String {
        val plain = text
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("<(script|style|head)\\b.*?</\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
            .replace(Regex("<(br|/p|/div|/li|/h[1-6]|/tr|/title|/section|/blockquote)\\b[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</t[dh]\\s*>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]*>"), "")
        return ENTITY.replace(plain) { m ->
            val code = m.groupValues[1]
            when {
                code.startsWith("#x", ignoreCase = true) -> code.drop(2).toIntOrNull(16)
                code.startsWith("#") -> code.drop(1).toIntOrNull()
                else -> ENTITIES[code]?.code
            }?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
        }
    }

    /** [text] without Markdown marks, which a voice would read out as "star star". */
    fun speakable(text: String): String = text
        .replace(Regex("(?m)^\\s*```.*$"), "")
        .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("(?m)^\\s*(#{1,6}|>|[-*+])\\s+"), "")
        .replace(Regex("(?m)^\\s*([-*_]\\s*){3,}$"), "")
        .replace(Regex("\\*\\*|__|`"), "")
        .replace(Regex("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])"), "$1")
        .trim()

    /** [text] in parts of at most [max] characters, cut between paragraphs, sentences or words if possible. */
    fun chunks(text: String, max: Int = SPEECH_CHARS): List<String> {
        val result = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > max) {
            val window = rest.substring(0, max)
            val cut = listOf(
                window.lastIndexOf("\n\n"),
                SENTENCE_END.findAll(window).lastOrNull()?.range?.last ?: -1,
                window.lastIndexOf('\n'),
                window.lastIndexOf(' '),
            ).firstOrNull { it >= max / 3 } ?: (if (window.last().isHighSurrogate()) max - 1 else max)
            result += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) result += rest
        return result.filter { it.isNotEmpty() }
    }

    /**
     * What of [text] helps to answer [question], at most [max] characters: all of a short text,
     * otherwise the passages that share its words (BM25), in the order of the text. Without a
     * match, e.g. for "Summarize this", the beginning and passages spread over the text.
     */
    fun passages(text: String, question: String, max: Int = AI_CHARS): String {
        if (text.length <= max) return text
        val parts = chunks(text, minOf(700, max))
        val room = max / (minOf(700, max) + 5)
        val words = parts.map { stems(it) }
        val average = words.sumOf { it.size }.toDouble() / parts.size
        val asked = stems(question).toSet()
        val scores = words.map { found ->
            asked.sumOf { word ->
                val count = found.count { it == word }
                if (count == 0) return@sumOf 0.0
                val rare = ln(1 + (parts.size - words.count { word in it } + 0.5) / (words.count { word in it } + 0.5))
                rare * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * found.size / average))
            }
        }
        val best = parts.indices.filter { scores[it] > 0 }.sortedByDescending { scores[it] }
        val spread = (0 until room).map { (it.toLong() * parts.size / room).toInt() }
        return (best + spread).distinct().take(maxOf(1, room)).sorted().joinToString("\n…\n") { parts[it] }.take(max)
    }

    /** Words by their first letters, so that "Rechnung" also finds "Rechnungen". */
    private fun stems(text: String) = WORD.findAll(text.lowercase()).map { it.value }.filter { it.length > 2 && it !in FILLERS }.map { it.take(6) }.toList()

    private val EPUB_PARTS = setOf("opf", "xhtml", "html", "htm")
    private val SENTENCE_END = Regex("[.!?…:;][\"“”»)]?\\s")
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val ENTITY = Regex("&(#?\\w{1,10});")
    private val ENTITIES = mapOf(
        "amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'', "nbsp" to ' ', "auml" to 'ä', "ouml" to 'ö', "uuml" to 'ü',
        "Auml" to 'Ä', "Ouml" to 'Ö', "Uuml" to 'Ü', "szlig" to 'ß', "euro" to '€', "ndash" to '–', "mdash" to '—', "hellip" to '…',
        "bdquo" to '„', "ldquo" to '“', "rdquo" to '”', "lsquo" to '‘', "rsquo" to '’', "laquo" to '«', "raquo" to '»', "copy" to '©', "deg" to '°',
        "eacute" to 'é', "egrave" to 'è', "agrave" to 'à', "ccedil" to 'ç', "shy" to '\u00AD',
    )
    private val FILLERS = setOf(
        "the", "and", "for", "what", "who", "how", "when", "where", "which", "does", "are", "was", "this", "that", "with", "about", "from",
        "der", "die", "das", "den", "dem", "des", "und", "ist", "sind", "war", "wie", "was", "wer", "wann", "wo", "welche", "welcher", "welches",
        "ein", "eine", "einen", "einem", "einer", "mit", "von", "für", "über", "auf", "dieser", "dieses", "diese", "steht",
    )
}

/** Reads the file of a block's argument [id] as text. */
class DocumentReader(private val content: ContentHosts, private val media: MediaHost) {
    internal suspend fun read(ctx: BlockContext, id: String = "file", label: String = "File"): String {
        val path = ctx.requiredPath(id, label)
        content.storage.checkAccess()
        val file = content.storage.resolve(path)
        return kotlinx.coroutines.withContext(content.io) {
            if (!file.isFile) notFound(file)
            try {
                DocumentText.read(file) { media.pdfText(it) }
            } catch (e: java.io.IOException) {
                throw BlockFailure("${file.name} can't be read: ${e.message}", e.javaClass.simpleName, e)
            }
        }
    }
}
