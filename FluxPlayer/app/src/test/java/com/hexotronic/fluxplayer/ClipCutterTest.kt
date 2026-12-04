package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.player.ClipCutter
import com.hexotronic.fluxplayer.player.ClipCutter.Track
import com.hexotronic.fluxplayer.player.ClipExport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/** Ausschnitt speichern ohne Umwandeln: Schnittlogik mit nachgebauter Datei (B-Bilder, offene GOPs, ohne Index). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipCutterTest {
    private data class Sample(val track: Int, val pts: Long, val sync: Boolean, val size: Int = 100)

    /** Nachgebaute Datei in Dateireihenfolge. cues = false: Springen landet immer am Anfang (Datei ohne Index). */
    private class FakeSource(val samples: List<Sample>, val cues: Boolean = true) : ClipCutter.Source {
        val selected = HashSet<Int>()
        var pos = 0
        override fun select(index: Int) { selected += index }
        private fun skip() { while (pos < samples.size && samples[pos].track !in selected) pos++ }
        override fun seekTo(us: Long) {
            pos = 0
            if (cues) {
                val vTrack = samples.firstOrNull { it.track == 0 && it.track in selected }?.track
                val i = if (vTrack != null) samples.indices.lastOrNull { samples[it].track == vTrack && samples[it].sync && samples[it].pts <= us }
                else samples.indices.lastOrNull { samples[it].track in selected && samples[it].pts <= us }
                pos = i ?: 0
            }
            skip()
        }
        override fun sampleTrack() = if (pos < samples.size) samples[pos].track else -1
        override fun sampleTime() = samples[pos].pts
        override fun isSync() = samples[pos].sync
        override fun read(buf: ByteBuffer): Int {
            if (pos >= samples.size) return -1
            val s = samples[pos]
            if (buf.capacity() < s.size) throw IllegalArgumentException("buffer too small")
            buf.put(ByteArray(s.size) { (s.pts % 251).toByte() })
            return s.size
        }
        override fun advance(): Boolean { pos++; skip(); return pos < samples.size }
    }

    private class FakeSink : ClipCutter.Sink {
        val tracks = ArrayList<Track>()
        val written = ArrayList<Triple<Int, Long, Boolean>>()
        var started = false
        var finished = false
        var aborted = false
        override fun addTrack(track: Track): Int { check(!started); tracks += track; return tracks.size - 1 }
        override fun start() { started = true }
        override fun write(track: Int, buf: ByteBuffer, size: Int, ptsUs: Long, sync: Boolean) {
            check(started && size > 0 && ptsUs >= 0)
            written += Triple(track, ptsUs, sync)
        }
        override fun finish() { finished = true }
        override fun abort() { aborted = true }
        fun video(tr: Int = 0) = written.filter { it.first == tr }
    }

    private val frameUs = 40_000L // 25 fps
    private val audioUs = 21_333L // AAC 1024 bei 48 kHz

    /** Video-Bildnummern in Dekodier-Reihenfolge: GOP 25, Muster I P B B; offen = führende B-Bilder nach jedem I */
    private fun videoOrder(seconds: Int, open: Boolean): List<Pair<Int, Boolean>> {
        val out = ArrayList<Pair<Int, Boolean>>()
        val frames = seconds * 25
        var g = 0
        while (g < frames) {
            out += g to true
            if (!open) {
                var k = 0
                while (k + 3 <= 24 && g + k + 3 < frames) { out += (g + k + 3) to false; out += (g + k + 1) to false; out += (g + k + 2) to false; k += 3 }
            } else {
                if (g > 0) { out += (g - 2) to false; out += (g - 1) to false }
                var k = 0
                while (k + 3 <= 21 && g + k + 3 < frames) { out += (g + k + 3) to false; out += (g + k + 1) to false; out += (g + k + 2) to false; k += 3 }
                if (g + 22 < frames) out += (g + 22) to false
            }
            g += 25
        }
        return out
    }

    private fun file(seconds: Int = 10, open: Boolean = false, withAudio: Boolean = true, bigFrame: Int = -1): List<Sample> {
        val v = videoOrder(seconds, open).mapIndexed { i, (n, sync) -> Triple(i * frameUs, 0, Sample(0, n * frameUs, sync, if (n == bigFrame) 3_000_000 else 4000)) }
        val a = if (withAudio) (0 until (seconds * 1_000_000L / audioUs).toInt()).map { i -> Triple(i * audioUs, 1, Sample(1, i * audioUs, true, 300)) } else emptyList()
        return (v + a).sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    }

    private val vTrack = Track(0, "video/avc")
    private val aTrack = Track(1, "audio/mp4a-latm", language = "deu")
    private val plan = ClipCutter.Plan(ClipCutter.Container.MP4, vTrack, aTrack)

    private fun checkCut(src: FakeSource, sink: FakeSink, r: ClipCutter.Result) {
        assertEquals("Beginn auf dem Schlüsselbild vor 3,3 s", 3_000_000, r.startUs)
        val v = sink.video(0)
        assertTrue("erstes Bild ist ein Schlüsselbild bei 0", v.first().third && v.first().second == 0L)
        assertTrue(v.all { it.second in 0..2_500_000 })
        // Bilder 75 … 137 vollständig (Bild 137 = 5,48 s ≤ 5,5 s), keins doppelt
        assertEquals((75..137).map { (it - 75) * frameUs }.toSet(), v.map { it.second }.toSet())
        assertEquals(v.size, v.map { it.second }.toSet().size)
        val a = sink.video(1)
        assertTrue(a.isNotEmpty())
        assertTrue(a.all { it.second in 0..2_500_000 })
        assertTrue("Ton beginnt mit dem Bild", a.first().second < audioUs)
        assertTrue(sink.finished)
        assertFalse(sink.aborted)
        assertEquals(v.size, r.videoSamples)
        assertEquals(a.size, r.audioSamples)
    }

    @Test
    fun schneidetAmSchluesselbildMitBBildern() {
        val src = FakeSource(file())
        val sink = FakeSink()
        val prog = ArrayList<Float>()
        val r = ClipCutter.cut(src, sink, plan, 3_300_000, 5_500_000) { prog += it }
        checkCut(src, sink, r)
        // geschriebene Bilder = lückenloser Anfang der Dekodier-Reihenfolge ab Bild 75 (alle Bezüge vorhanden)
        val order = videoOrder(10, false).map { it.first }
        val from = order.indexOf(75)
        val written = sink.video(0).map { (it.second / frameUs).toInt() + 75 }
        assertEquals(order.subList(from, from + written.size), written)
        assertTrue("Fortschritt steigt", prog.zipWithNext().all { (x, y) -> y >= x })
        assertEquals(1f, prog.last())
        assertEquals(listOf(vTrack, aTrack), sink.tracks)
    }

    @Test
    fun dateiOhneIndexGleichesErgebnis() {
        val sink = FakeSink()
        val r = ClipCutter.cut(FakeSource(file(), cues = false), sink, plan, 3_300_000, 5_500_000)
        checkCut(FakeSource(file()), sink, r)
    }

    @Test
    fun offeneGopFuehrendeBilderWeggelassen() {
        val sink = FakeSink()
        val r = ClipCutter.cut(FakeSource(file(open = true)), sink, plan, 4_100_000, 6_000_000)
        assertEquals(4_000_000, r.startUs)
        val v = sink.video(0)
        assertTrue(v.first().third)
        assertTrue("keine Bilder vor dem Schlüsselbild", v.all { it.second >= 0 })
        // die beiden führenden B-Bilder (98, 99) gehören zum Abschnitt davor
        assertFalse(v.any { it.second < 0 })
        assertEquals(v.size, v.map { it.second }.toSet().size)
    }

    @Test
    fun nurTon() {
        val p = ClipCutter.plan(listOf(vTrack, aTrack), audioOnly = true)
        assertNull(p.video)
        assertEquals("m4a", p.extension)
        assertEquals("audio/mp4", p.mimeType)
        val sink = FakeSink()
        val r = ClipCutter.cut(FakeSource(file()), sink, p, 3_300_000, 5_500_000)
        assertTrue("Ton beginnt genau am Start (nicht am Schlüsselbild)", r.startUs in 3_300_000 until 3_300_000 + audioUs)
        assertEquals(1, sink.tracks.size)
        assertTrue(sink.written.all { it.first == 0 && it.second in 0..2_200_000 })
        assertEquals(0L, sink.written.first().second)
    }

    @Test
    fun abbrechenUndLeererBereich() {
        val sink = FakeSink()
        var n = 0
        val e = runCatching { ClipCutter.cut(FakeSource(file()), sink, plan, 1_000_000, 8_000_000, cancelled = { ++n > 20 }) }.exceptionOrNull()
        assertTrue(e is CancellationException)
        assertTrue(sink.aborted)
        assertFalse(sink.finished)

        val sink2 = FakeSink()
        val e2 = runCatching { ClipCutter.cut(FakeSource(file(seconds = 4)), sink2, plan, 20_000_000, 25_000_000) }.exceptionOrNull()
        assertTrue(e2 is ClipCutter.NothingInRange)
        assertTrue(sink2.aborted)
        assertTrue(runCatching { ClipCutter.cut(FakeSource(file()), FakeSink(), plan, 5_000_000, 4_000_000) }.isFailure)
    }

    @Test
    fun grossesBildVergroessertPuffer() {
        val sink = FakeSink()
        val r = ClipCutter.cut(FakeSource(file(bigFrame = 80)), sink, plan, 3_000_000, 4_000_000)
        assertEquals(26, r.videoSamples) // Bilder 75 … 100
        assertTrue(r.bytes > 3_000_000)
    }

    @Test
    fun formatWahl() {
        val h264 = Track(0, "video/avc")
        val ac3 = Track(1, "audio/ac3", "ger")
        val aacEng = Track(2, "audio/mp4a-latm", "eng")
        // bevorzugte Sprache (Deutsch) ist AC-3 → englische AAC-Spur mit Hinweis
        val p1 = ClipCutter.plan(listOf(h264, ac3, aacEng), audioOnly = false, preferredLang = "de")
        assertEquals(ClipCutter.Container.MP4, p1.container)
        assertEquals(aacEng, p1.audio)
        assertTrue(p1.notes.single().contains("AC-3"))
        assertEquals("MP4 · H.264 · AAC", p1.summary)
        // nur DTS → ohne Ton
        val p2 = ClipCutter.plan(listOf(Track(0, "video/hevc"), Track(1, "audio/vnd.dts")), false)
        assertEquals(ClipCutter.Container.MP4, p2.container)
        assertNull(p2.audio)
        assertTrue(p2.notes.single().contains("ohne Ton"))
        // MPEG-2 geht nicht
        val p3 = ClipCutter.plan(listOf(Track(0, "video/mpeg2"), Track(1, "audio/mpeg")), false)
        assertNotNull(p3.error)
        assertTrue(p3.error!!.contains("MPEG-2"))
        // … aber „Nur Ton“ als MP3
        val p4 = ClipCutter.plan(listOf(Track(0, "video/mpeg2"), Track(1, "audio/mpeg")), true)
        assertEquals(ClipCutter.Container.MP3, p4.container)
        assertEquals("mp3", p4.extension)
        // VP9 + Opus → WebM
        val p5 = ClipCutter.plan(listOf(Track(0, "video/x-vnd.on2.vp9"), Track(1, "audio/opus")), false)
        assertEquals(ClipCutter.Container.WEBM, p5.container)
        assertEquals("webm", p5.extension)
        assertEquals("video/webm", p5.mimeType)
        // FLAC nur Ton geht nicht
        assertNotNull(ClipCutter.plan(listOf(Track(0, "audio/flac")), true).error)
        // reine Tondatei wird automatisch „nur Ton“
        val p6 = ClipCutter.plan(listOf(Track(0, "audio/mp4a-latm")), false)
        assertTrue(p6.audioOnly)
        // AV1 erst ab Android 14
        assertNotNull(ClipCutter.plan(listOf(Track(0, "video/av01")), false, sdk = 33).error)
        assertNull(ClipCutter.plan(listOf(Track(0, "video/av01")), false, sdk = 34).error)
        // Sprachkürzel
        assertEquals("de", ClipCutter.normLang("ger"))
        assertEquals("de", ClipCutter.normLang("deu"))
        assertEquals("de", ClipCutter.normLang("de-DE"))
        assertEquals("en", ClipCutter.normLang("eng"))
        assertNull(ClipCutter.normLang("und"))
    }

    @Test
    fun dateinameUndNichtUnterstuetzt() {
        assertEquals("Urlaub_ am Meer (1.05–1.35).mp4", ClipExport.fileName("Urlaub: am Meer.mkv", 65_000, 95_000, "mp4"))
        assertEquals("Film (1.02.03–1.02.33).m4a", ClipExport.fileName("Film", 3_723_000, 3_753_000, "m4a"))
        assertNotNull(ClipExport.unsupportedReason(android.net.Uri.parse("https://x/live/index.m3u8")))
        assertNotNull(ClipExport.unsupportedReason(android.net.Uri.parse("rtsp://cam/1")))
        assertTrue(ClipExport.unsupportedReason(android.net.Uri.parse("file:///sd/film.avi"))!!.contains("AVI"))
        assertNull(ClipExport.unsupportedReason(android.net.Uri.parse("content://media/external/video/media/5")))
        assertNull(ClipExport.unsupportedReason(android.net.Uri.parse("http://nas:8200/MediaItems/22.mkv")))
    }

    /** Absturz beim Speichern: der gemerkte Auftrag wird beim nächsten Start einmal geliefert, die halbe Datei gelöscht */
    @Test
    fun abgebrochenesSpeichernWirdAufgeraeumt() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        assertNull(ClipExport.recover(ctx))
        val half = java.io.File(ctx.cacheDir, "Film (1.00–1.30).mp4").apply { writeBytes(ByteArray(1000)) }
        val p = ClipExport.Pending("content://media/external/video/media/7", "Film: Teil 1", 60_000, 90_000, false, "de", half.absolutePath, half.name)
        assertEquals(p, ClipExport.Pending.fromJson(p.toJson()))
        assertNull(ClipExport.Pending.fromJson("kaputt"))
        ClipExport.remember(ctx, p)
        val r = ClipExport.recover(ctx)
        assertEquals(p, r)
        assertFalse("halbe Datei gelöscht", half.exists())
        assertNull("nur einmal angeboten", ClipExport.recover(ctx))
        // fertig gespeichert: Eintrag wieder weg
        ClipExport.remember(ctx, p.copy(lang = null))
        ClipExport.remember(ctx, null)
        assertNull(ClipExport.recover(ctx))
    }
}
