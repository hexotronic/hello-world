package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTextTest {
    @TempDir
    lateinit var dir: File

    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()) } }
    }.toByteArray()

    private suspend fun read(name: String, bytes: ByteArray) = DocumentText.read(File(dir, name).apply { writeBytes(bytes) }) { "from pdf" }

    @Test
    fun `text of all supported kinds`() = runTest {
        assertEquals("Grüße\nzwei", read("a.txt", "Grüße\r\n  zwei ".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("Titel\nHallo & Tschüs €", read("a.html", "<head><style>x{}</style></head><h1>Titel</h1><p>Hallo &amp; Tsch&uuml;s &#8364;</p><script>1</script>".toByteArray()))
        assertEquals("from pdf", read("a.pdf", "%PDF-1.7 …".toByteArray()))
        assertEquals("Eins zwei\nDrei", read("a.docx", zip("[Content_Types].xml" to "", "word/document.xml" to
            "<w:p><w:r><w:t>Eins</w:t><w:tab/><w:t>zwei</w:t><w:instrText>PAGE</w:instrText></w:r></w:p><w:p><w:t>Drei</w:t></w:p>")))
        assertEquals("Eins\nZwei", read("a.odt", zip("content.xml" to "<text:h>Eins</text:h><text:p>Zwei</text:p>")))
        val epub = zip(
            "o/book.opf" to """<manifest><item id="b" href="b%201.xhtml"/><item href="a.xhtml" id="a"/></manifest><spine><itemref idref="b"/><itemref idref="a"/></spine>""",
            "o/a.xhtml" to "<p>second</p>", "o/b 1.xhtml" to "<p>first</p>",
        )
        assertEquals("first\n\nsecond", read("a.epub", epub))
    }

    @Test
    fun `other files are refused`() {
        for ((name, bytes) in listOf("a.jpg" to byteArrayOf(1, 0, 2, 0), "a.apk" to zip("classes.dex" to "x"), "a.txt" to "  ".toByteArray())) {
            assertThrows(BlockFailure::class.java, { runTest { read(name, bytes) } }, name)
        }
    }

    @Test
    fun `parts end between sentences and lose nothing`() {
        val text = (1..200).joinToString(" ") { "Das ist Satz $it." }
        val parts = DocumentText.chunks(text, 300)
        assertTrue(parts.all { it.length <= 300 && it.endsWith(".") })
        assertEquals(text, parts.joinToString(" "))
        assertEquals("x".repeat(1000), DocumentText.chunks("x".repeat(1000), 300).joinToString(""))
        assertEquals(emptyList<String>(), DocumentText.chunks(" "))
    }

    @Test
    fun `a question finds its passage in a long text`() {
        val text = (1..300).joinToString("\n\n") { if (it == 217) "Die Kündigungsfrist beträgt drei Monate zum Quartalsende." else "Absatz $it über das Wetter und andere Dinge ohne Bedeutung." }
        val found = DocumentText.passages(text, "Welche Kündigungsfristen gibt es?", 2_000)
        assertTrue("drei Monate" in found && found.length <= 2_000, found)
        // nothing to search for: the beginning and something of the rest
        val overview = DocumentText.passages(text, "Worum geht es?", 2_000)
        assertTrue(overview.startsWith("Absatz 1 ") && Regex("Absatz 1\\d\\d ").containsMatchIn(overview.substringAfter("…")), overview)
        assertEquals("short", DocumentText.passages("short", "?"))
    }

    @Test
    fun `marks aren't spoken`() {
        assertEquals("Titel\nEin wichtiger Link und 3 * 4\nPunkt", DocumentText.speakable("# Titel\nEin **wichtiger** [Link](http://x) und 3 * 4\n- Punkt"))
    }

    @Test
    fun `languages by tag or name`() {
        val region = { tag: String -> if (tag == "de") "DE" else null }
        for (text in listOf("de-DE", "de_DE", "de", "German", "german", "Deutsch")) assertEquals("de-DE", SpeechLanguages.tag(text, region), text)
        assertEquals("en-GB", SpeechLanguages.tag("en-GB", region))
        assertEquals("klingon", SpeechLanguages.tag("klingon", region))
    }

    @Test
    fun `a wav file has a right header`() {
        val file = File(dir, "a.wav").apply { writeBytes(WavFormat.header(4, 24_000) + WavFormat.pcm16(floatArrayOf(2f, -0.5f))) }
        val sound = javax.sound.sampled.AudioSystem.getAudioInputStream(file)
        assertEquals(24_000f, sound.format.sampleRate)
        assertEquals(2, sound.frameLength)
        assertEquals(listOf(0xFF, 0x7F, 0x01, 0xC0), sound.readAllBytes().map { it.toInt() and 0xFF })
    }
}
