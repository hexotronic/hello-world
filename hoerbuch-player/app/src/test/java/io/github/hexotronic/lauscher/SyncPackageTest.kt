package io.github.hexotronic.lauscher

import io.github.hexotronic.lauscher.analysis.core.Anchor
import io.github.hexotronic.lauscher.analysis.core.BookText
import io.github.hexotronic.lauscher.analysis.core.SceneCut
import io.github.hexotronic.lauscher.analysis.core.SceneMerger
import io.github.hexotronic.lauscher.analysis.core.TranscriptWindow
import io.github.hexotronic.lauscher.analysis.core.WindowMood
import io.github.hexotronic.lauscher.music.synth.Mood
import io.github.hexotronic.lauscher.music.synth.MusicCue
import io.github.hexotronic.lauscher.music.synth.Pace
import io.github.hexotronic.lauscher.music.synth.Setting
import io.github.hexotronic.lauscher.sync.core.BookAnalysis
import io.github.hexotronic.lauscher.sync.core.BookKey
import io.github.hexotronic.lauscher.sync.core.SyncMerge
import io.github.hexotronic.lauscher.sync.core.SyncPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPackageTest {
    private fun w(start: Long, mood: Mood?, source: String = SceneMerger.SOURCE_LLM, len: Long = 120_000) =
        WindowMood(start, start + len, mood, 2, "Szene $start", source, Setting.FOREST, listOf(MusicCue.CHASE), Pace.FAST)

    @Test
    fun sameBookIsFoundAcrossDevices() {
        val phone = BookKey("Die Glut von Weidenbach", "Mira Holt", 36_000_000, 12)
        // Another decoder measures a little differently; the folder name differs, the tags do not.
        assertEquals(3, phone.match(BookKey("Die Glut von Weidenbach", "Mira Holt", 36_004_000, 12)))
        assertEquals(2, phone.match(BookKey("Die Glut von Weidenbach (ungekürzt)", null, 36_000_500, 12)))
        assertEquals(0, phone.match(BookKey("Die Glut von Weidenbach", "Mira Holt", 36_000_000, 11)))
        assertEquals(0, phone.match(BookKey("Die Glut von Weidenbach", "Mira Holt", 37_000_000, 12)))
        assertEquals(0, phone.match(BookKey("Anderes Buch", null, 36_100_000, 12)))
        val candidates = listOf(BookKey("Anderes Buch", null, 1_000, 1), BookKey("die glut von weidenbach!", null, 36_000_000, 12))
        assertEquals(candidates[1], BookKey.best(phone, candidates) { it })
    }

    @Test
    fun correctionsWinAndGapsAreFilled() {
        val key = BookKey("Buch", null, 3_600_000, 1)
        val local = BookAnalysis(
            key,
            windows = listOf(w(0, Mood.CALM), w(120_000, Mood.TENSE, SceneMerger.SOURCE_MANUAL)),
            transcripts = listOf(TranscriptWindow(0, 120_000, "Am Morgen")),
            story = "",
        )
        val incoming = BookAnalysis(
            key,
            windows = listOf(
                w(0, Mood.HAPPY, SceneMerger.SOURCE_MANUAL), // a correction on the other device: wins
                w(120_000, Mood.CALM, SceneMerger.SOURCE_MANUAL), // local correction stays
                w(240_000, Mood.ACTION), // new: fills the gap
                w(360_000, Mood.SAD), // also new
                w(60_000, Mood.SAD), // overlaps local windows on another grid: left out
            ),
            transcripts = listOf(TranscriptWindow(0, 120_000, "anders"), TranscriptWindow(240_000, 360_000, "Später")),
            cuts = listOf(SceneCut(120_000, 131_000)),
            story = "Lena flieht.",
            text = BookText("Kapitel 1\nText", listOf(BookText.TextChapter("Kapitel 1", 0))),
            anchors = listOf(Anchor(0, 0)),
            textSource = "buch.epub",
        )
        val r = SyncMerge.merge(local, incoming)
        assertEquals(listOf(0L, 240_000L, 360_000L), r.windows.map { it.startMs })
        assertEquals(Mood.HAPPY, r.windows.first().mood)
        assertEquals(listOf(240_000L), r.transcripts.map { it.startMs })
        assertEquals(1, r.cuts.size)
        assertEquals("Lena flieht.", r.story)
        assertEquals("buch.epub", r.textSource)
        assertEquals(1, r.anchors.size)

        // Nothing new the second time round.
        val after = local.copy(
            windows = local.windows.filter { it.startMs != 0L } + r.windows,
            transcripts = local.transcripts + r.transcripts,
            cuts = r.cuts,
            story = r.story!!,
            text = r.text,
        )
        val again = SyncMerge.merge(after, incoming)
        assertTrue(again.isEmpty)
        assertNull(again.text)
    }

    @Test
    fun packageSurvivesTheRoundTrip() {
        val book = BookAnalysis(
            BookKey("Titel mit „Anführungszeichen“ und \"Quotes\"", "Autorin", 7_200_000, 3),
            windows = listOf(w(0, Mood.TENSE), w(120_000, null, SceneMerger.SOURCE_MANUAL)),
            transcripts = listOf(TranscriptWindow(0, 120_000, "Zeile 1\nZeile 2\t– Ende")),
            cuts = listOf(SceneCut(120_000, 125_500)),
            story = "Bisher: …",
            text = BookText("Text", listOf(BookText.TextChapter("Eins", 0), BookText.TextChapter("Zwei", 2))),
            anchors = listOf(Anchor(60_000, 1)),
            textSource = "datei.txt",
        )
        val pkg = SyncPackage(listOf(book), setOf("b"), setOf("a"), setOf("c"), 123L, "Pixel")
        val back = SyncPackage.fromJson(pkg.toJson())
        assertEquals(pkg, back)
    }

    @Test(expected = IllegalArgumentException::class)
    fun foreignFilesAreRefused() {
        SyncPackage.fromJson("""{"app":"Lauscher","version":99,"books":[]}""")
    }
}
