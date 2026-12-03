package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.player.Chapter
import com.hexotronic.fluxplayer.player.ChapterReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/** Kapitel aus echten (mit FFmpeg erzeugten) MKV/MP4/MOV-Dateien und aus selbst gebauten Matroska-Strukturen. */
class ChapterReaderTest {
    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/chapters/$name")!!.readBytes()
    private val expected = listOf(
        Chapter(0, 2000, "Vorspann"),
        Chapter(2000, 5000, "Die Reise beginnt – Größe"),
        Chapter(5000, 6000, "Abspann")
    )

    @Test
    fun matroska() {
        assertEquals(expected, ChapterReader.read(ChapterReader.BytesSource(fixture("kapitel.mkv")), 6000))
    }

    @Test
    fun mp4Nero() {
        assertEquals(expected, ChapterReader.read(ChapterReader.BytesSource(fixture("kapitel.mp4")), 6000))
    }

    @Test
    fun quickTimeChapterTrack() {
        // „chpl“ unkenntlich machen -> nur die QuickTime-Kapitelspur bleibt (wie bei Apple-/HandBrake-Dateien)
        for (name in listOf("kapitel.mov", "kapitel.mp4")) {
            val b = fixture(name)
            val i = String(b, Charsets.ISO_8859_1).indexOf("chpl")
            assertTrue(i > 0)
            "xxxx".toByteArray().copyInto(b, i)
            assertEquals(name, expected, ChapterReader.read(ChapterReader.BytesSource(b), 6000))
        }
    }

    @Test
    fun fileAndEnd() {
        val f = File.createTempFile("kap", ".mkv")
        try {
            f.writeBytes(fixture("kapitel.mkv"))
            val c = ChapterReader.read(f) // ohne Dauer: letztes Kapitel offen
            assertEquals(3, c.size)
            assertEquals(Long.MAX_VALUE, c[2].endMs)
        } finally {
            f.delete()
        }
    }

    @Test
    fun noChapters() {
        assertEquals(emptyList<Chapter>(), ChapterReader.read(ChapterReader.BytesSource(ByteArray(0))))
        assertEquals(emptyList<Chapter>(), ChapterReader.read(ChapterReader.BytesSource("RIFF....AVI LIST".toByteArray())))
        // abgeschnittene Datei: kein Absturz
        val cut = fixture("kapitel.mp4").copyOf(600)
        assertEquals(emptyList<Chapter>(), ChapterReader.read(ChapterReader.BytesSource(cut)))
    }

    // ------------------------------------------------------------------ Matroska von Hand: Kapitel am Dateiende über SeekHead
    private fun vint(v: Long): ByteArray {
        var len = 1
        while (len < 8 && v >= (1L shl (7 * len)) - 1) len++
        val out = ByteArray(len)
        var x = v
        for (i in len - 1 downTo 0) { out[i] = (x and 0xFF).toByte(); x = x shr 8 }
        out[0] = (out[0].toInt() or (0x80 shr (len - 1))).toByte()
        return out
    }

    private fun id(v: Long): ByteArray = when {
        v > 0xFFFFFF -> byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFFFF -> byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        v > 0xFF -> byteArrayOf((v shr 8).toByte(), v.toByte())
        else -> byteArrayOf(v.toByte())
    }

    private fun el(idv: Long, vararg body: ByteArray): ByteArray {
        val data = ByteArrayOutputStream().apply { body.forEach { write(it) } }.toByteArray()
        return id(idv) + vint(data.size.toLong()) + data
    }

    private fun uint(idv: Long, v: Long, n: Int = 8) = el(idv, ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() })
    private fun str(idv: Long, s: String) = el(idv, s.toByteArray())

    private fun atom(startMs: Long, vararg names: Pair<String, String>, hidden: Boolean = false) = el(
        0xB6, uint(0x91, startMs * 1_000_000), uint(0x98, if (hidden) 1 else 0, 1),
        *names.map { (lang, t) -> el(0x80, str(0x85, t), str(0x437C, lang)) }.toTypedArray()
    )

    @Test
    fun matroskaChaptersAtEndViaSeekHead() {
        val chapters = el(
            0x1043A770,
            el(0x45B9, uint(0x45BD, 1, 1), atom(0, "eng" to "Versteckte Ausgabe")), // versteckte Edition -> übergehen
            el(0x45B9, atom(0, "eng" to "Opening", "ger" to "Vorspann"), atom(90_000, "eng" to "Part 1", "ger" to "Teil 1"),
                atom(100_000, "eng" to "hidden", hidden = true), atom(1_200_000, "eng" to "Credits"))
        )
        val cluster = el(0x1F43B675, uint(0xE7, 0, 1), ByteArray(300))
        // SeekHead mit fester Länge: Position der Kapitel = SeekHead + Cluster
        fun seekHead(pos: Long) = el(0x114D9B74, el(0x4DBB, el(0x53AB, id(0x1043A770)), uint(0x53AC, pos, 4)))
        val sh = seekHead(0)
        val segBody = seekHead((sh.size + cluster.size).toLong()) + cluster + chapters
        val ebml = el(0x1A45DFA3, str(0x4282, "matroska"))
        // Segment mit „unbekannter Größe“ (wie bei laufenden Aufnahmen)
        val file = ebml + id(0x18538067) + byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()) + segBody
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val c = ChapterReader.read(ChapterReader.BytesSource(file), 1_500_000)
            assertEquals(listOf("Vorspann", "Teil 1", "Credits"), c.map { it.title })
            assertEquals(listOf(0L, 90_000L, 1_200_000L), c.map { it.startMs })
            assertEquals(1_500_000L, c.last().endMs)
            Locale.setDefault(Locale.US)
            assertEquals("Opening", ChapterReader.read(ChapterReader.BytesSource(file))[0].title)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun skipKinds() {
        assertEquals(ChapterReader.Skip.INTRO, ChapterReader.skipKind("Intro"))
        assertEquals(ChapterReader.Skip.INTRO, ChapterReader.skipKind("Vorspann"))
        assertEquals(ChapterReader.Skip.INTRO, ChapterReader.skipKind("Rückblick"))
        assertEquals(ChapterReader.Skip.INTRO, ChapterReader.skipKind("OP"))
        assertEquals(ChapterReader.Skip.CREDITS, ChapterReader.skipKind("Abspann"))
        assertEquals(ChapterReader.Skip.CREDITS, ChapterReader.skipKind("Ending Credits"))
        assertEquals(ChapterReader.Skip.CREDITS, ChapterReader.skipKind("ED"))
        assertNull(ChapterReader.skipKind("Introduction to Physics".replace("Introduction", "Einführung")))
        assertNull(ChapterReader.skipKind("Opernhaus"))
        assertNull(ChapterReader.skipKind("Teil 2"))
        assertNull(ChapterReader.skipKind(""))
        val list = ChapterReader.finish(listOf(5000L to "B", 0L to "", 5000L to "doppelt"), 9000)
        assertEquals(listOf(Chapter(0, 5000, "Kapitel 1"), Chapter(5000, 9000, "B")), list)
        assertEquals(1, ChapterReader.indexAt(list, 4960))
        assertEquals(0, ChapterReader.indexAt(list, 4900))
        assertEquals(-1, ChapterReader.indexAt(emptyList(), 10))
    }
}
