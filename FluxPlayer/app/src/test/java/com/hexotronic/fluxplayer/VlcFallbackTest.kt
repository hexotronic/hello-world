package com.hexotronic.fluxplayer

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.datasource.DefaultDataSource
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.player.ExternalIntent
import com.hexotronic.fluxplayer.player.FormatSupport
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.vlc.MediaBridge
import com.hexotronic.fluxplayer.vlc.VideoEngine
import com.hexotronic.fluxplayer.vlc.VlcPlayerActivity
import com.hexotronic.fluxplayer.vlc.VlcSource
import com.hexotronic.fluxplayer.vlc.VlcSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Fremde Formate: Erkennung, VLC-Ausweich-Player, lokale Brücke, Übergabe aus anderen Apps */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VlcFallbackTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    @After
    fun tearDown() {
        VlcSupport.forTest = null
        VlcPlayerActivity.engineFactory = { com.hexotronic.fluxplayer.vlc.VlcEngine(it) }
    }

    private fun idle(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    // ------------------------------------------------------------------ Erkennung

    @Test
    fun verdictNamesUndecodableTracks() {
        val v = C.TRACK_TYPE_VIDEO
        val a = C.TRACK_TYPE_AUDIO
        fun g(type: Int, mime: String?, ok: Boolean, codecs: String? = null) = FormatSupport.Group(type, mime, codecs, ok)
        // WMV: Bild und Ton fehlen
        var r = FormatSupport.verdict(listOf(g(v, "video/wvc1", false), g(a, "audio/x-ms-wma", false)))
        assertEquals("Video im Format VC-1 (Windows Media Video 9) und Ton im Format WMA", r.describe())
        // nur der Ton fehlt (DTS), aber eine zweite Tonspur in AAC geht -> alles gut
        r = FormatSupport.verdict(listOf(g(v, "video/avc", true), g(a, "audio/vnd.dts", false), g(a, "audio/mp4a-latm", true)))
        assertFalse(r.unsupported)
        // nur DTS -> Ton fehlt
        r = FormatSupport.verdict(listOf(g(v, "video/avc", true), g(a, "audio/vnd.dts", false)))
        assertEquals("Ton im Format DTS", r.describe())
        assertNull(r.video)
        // Titelbild (MP3/MKV-Cover) ist keine Videospur
        r = FormatSupport.verdict(listOf(g(v, "image/jpeg", false), g(a, "audio/mpeg", true)))
        assertFalse(r.unsupported)
        // HLS ohne Codec-Angabe: nicht beurteilen
        r = FormatSupport.verdict(listOf(g(v, null, false), g(a, null, false)))
        assertFalse(r.unsupported)
        // Bezeichnung über die Codec-Angabe
        assertEquals("MPEG-4 Part 2 (DivX/Xvid)", FormatSupport.label("video/x-unknown", "XVID"))
        assertEquals("RealVideo", FormatSupport.label(null, "rv40"))
        assertEquals("PRORES", FormatSupport.label("video/prores"))
    }

    @Test
    fun sourcePlan() {
        assertTrue(VlcSource.plan("nas://abc/Filme/a.avi", emptyMap()).bridged)
        assertTrue(VlcSource.plan("content://media/external/video/media/12", emptyMap()).bridged)
        assertTrue(VlcSource.plan("https://cdn.example.com/a.wmv?x=1", mapOf("Referer" to "https://example.com/")).bridged)
        // HLS: VLC lädt selbst, Kopfzeilen als Optionen
        val hls = VlcSource.plan("https://cdn.example.com/live/index.m3u8", mapOf("user-agent" to "UA/1", "Referer" to "https://example.com/"))
        assertFalse(hls.bridged)
        assertEquals("https://cdn.example.com/live/index.m3u8", hls.url)
        assertEquals(listOf(":http-user-agent=UA/1", ":http-referrer=https://example.com/"), hls.options)
        assertFalse(VlcSource.plan("rtsp://cam/stream", emptyMap()).bridged)
        val path = VlcSource.plan("/storage/emulated/0/Download/Film Name.rmvb", emptyMap())
        assertFalse(path.bridged)
        assertEquals("file:///storage/emulated/0/Download/Film%20Name.rmvb", path.url)
    }

    // ------------------------------------------------------------------ Brücke

    private class Resp(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun http(port: Int, request: String): Resp {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 3000)
            s.soTimeout = 5000
            s.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1))
            s.getOutputStream().flush()
            val all = s.getInputStream().readBytes()
            val sep = (0 until all.size - 3).first { all[it] == '\r'.code.toByte() && all[it + 1] == '\n'.code.toByte() && all[it + 2] == '\r'.code.toByte() && all[it + 3] == '\n'.code.toByte() }
            val head = String(all, 0, sep, Charsets.ISO_8859_1).split("\r\n")
            val status = head[0].split(' ')[1].toInt()
            val h = head.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            return Resp(status, h, all.copyOfRange(sep + 4, all.size))
        }
    }

    @Test
    fun bridgeServesRanges() {
        val f = File(ctx.cacheDir, "brücke.bin")
        val data = ByteArray(300_000) { (it % 251).toByte() }
        f.writeBytes(data)
        val bridge = MediaBridge(DefaultDataSource.Factory(ctx))
        try {
            val url = bridge.register(Uri.fromFile(f), "Film Name.avi", "video/x-msvideo")
            assertTrue(url, url.startsWith("http://127.0.0.1:${bridge.port}/"))
            val path = Uri.parse(url).encodedPath!!
            val port = bridge.port
            // ganz
            var r = http(port, "GET $path HTTP/1.1\r\nHost: x\r\n\r\n")
            assertEquals(200, r.status)
            assertEquals("300000", r.headers["content-length"])
            assertEquals("video/x-msvideo", r.headers["content-type"])
            assertEquals("bytes", r.headers["accept-ranges"])
            assertTrue(r.body.contentEquals(data))
            // Ausschnitt
            r = http(port, "GET $path HTTP/1.1\r\nRange: bytes=1000-1999\r\n\r\n")
            assertEquals(206, r.status)
            assertEquals("bytes 1000-1999/300000", r.headers["content-range"])
            assertTrue(r.body.contentEquals(data.copyOfRange(1000, 2000)))
            // ab Stelle bis Ende (VLC spult so)
            r = http(port, "GET $path HTTP/1.1\r\nRange: bytes=299990-\r\n\r\n")
            assertEquals(206, r.status)
            assertEquals("bytes 299990-299999/300000", r.headers["content-range"])
            assertTrue(r.body.contentEquals(data.copyOfRange(299990, 300000)))
            // letzte N Bytes (AVI-Index am Ende)
            r = http(port, "GET $path HTTP/1.1\r\nRange: bytes=-16\r\n\r\n")
            assertEquals(206, r.status)
            assertEquals("bytes 299984-299999/300000", r.headers["content-range"])
            assertTrue(r.body.contentEquals(data.copyOfRange(299984, 300000)))
            // HEAD
            r = http(port, "HEAD $path HTTP/1.1\r\n\r\n")
            assertEquals(200, r.status)
            assertEquals("300000", r.headers["content-length"])
            assertEquals(0, r.body.size)
            // hinter dem Ende
            r = http(port, "GET $path HTTP/1.1\r\nRange: bytes=400000-\r\n\r\n")
            assertEquals(416, r.status)
            // unbekannter Schlüssel / andere Methode
            assertEquals(404, http(port, "GET /0123456789abcdef0123456789abcdef/x HTTP/1.1\r\n\r\n").status)
            assertEquals(405, http(port, "POST $path HTTP/1.1\r\n\r\n").status)
            // abgemeldet -> weg
            bridge.unregister(url)
            assertEquals(404, http(port, "GET $path HTTP/1.1\r\n\r\n").status)
        } finally {
            bridge.stop()
        }
    }

    // ------------------------------------------------------------------ Ausweich-Player

    private class FakeEngine : VideoEngine {
        override var listener: VideoEngine.Listener? = null
        var attached = 0
        var opens = mutableListOf<Triple<String, List<String>, Long>>()
        var subtitle: String? = null
        var time = 0L
        var length = 0L
        var playing = false
        var stopped = 0
        var released = false
        var speed = 1f
        var audioSel = 1
        override fun attach(container: FrameLayout) { attached++ }
        override fun open(url: String, options: List<String>, startMs: Long, subtitle: String?) {
            opens += Triple(url, options, startMs); this.subtitle = subtitle; time = startMs; playing = true
        }
        override fun play() { playing = true; listener?.onPlaying(true) }
        override fun pause() { playing = false; listener?.onPlaying(false) }
        override fun stop() { stopped++; playing = false }
        override fun seek(ms: Long) { time = ms }
        override fun setRate(rate: Float) { speed = rate }
        override val timeMs: Long get() = time
        override val lengthMs: Long get() = length
        override val isPlaying: Boolean get() = playing
        override fun audioTracks() = listOf(VideoEngine.Track(1, "Deutsch"), VideoEngine.Track(2, "English"))
        override val audioTrack: Int get() = audioSel
        override fun selectAudio(id: Int) { audioSel = id }
        override fun subtitleTracks() = listOf(VideoEngine.Track(-1, "Aus"), VideoEngine.Track(3, "Deutsch"))
        override val subtitleTrack: Int get() = -1
        override fun selectSubtitle(id: Int) {}
        override fun detach() {}
        override fun release() { released = true }
    }

    @Test
    fun vlcPlayerPlaysSavesHistoryAndReportsEnd() {
        VlcSupport.forTest = true
        val fake = FakeEngine()
        VlcPlayerActivity.engineFactory = { fake }
        val uri = "file:///sdcard/Filme/Alter Film.wmv"
        val intent = VlcPlayerActivity.intent(ctx, uri, "Alter Film", startMs = 65_000, reason = "Video im Format VC-1 (Windows Media Video 9)", subtitle = "file:///sdcard/Filme/Alter Film.srt", hasNext = true)
        val controller = Robolectric.buildActivity(VlcPlayerActivity::class.java, intent).setup()
        val a = controller.get()
        idle()
        assertEquals(1, fake.attached)
        assertEquals(listOf(Triple(uri, emptyList<String>(), 65_000L)), fake.opens)
        assertEquals("file:///sdcard/Filme/Alter Film.srt", fake.subtitle)
        assertEquals("Alter Film", a.state.title)
        assertEquals("Video im Format VC-1 (Windows Media Video 9)", a.state.reason)
        assertTrue(a.state.hasNext)
        // Zeit/Länge, Spuren
        fake.length = 600_000
        fake.listener!!.onPlaying(true)
        fake.listener!!.onTime(70_000, 600_000)
        fake.listener!!.onTracksChanged()
        idle()
        assertTrue(a.state.playing)
        assertFalse(a.state.buffering)
        assertEquals(70_000, a.state.timeMs)
        assertEquals(600_000, a.state.lengthMs)
        assertEquals(listOf("Deutsch", "English"), a.state.audio.map { it.name })
        a.selectAudio(2)
        assertEquals(2, fake.audioSel)
        a.setSpeed(1.5f)
        assertEquals(1.5f, fake.speed)
        // Spulen
        fake.time = 70_000
        a.seekBy(10_000)
        assertEquals(80_000, fake.time)
        a.seekBy(-200_000)
        assertEquals(0, fake.time)
        a.seekTo(300_000)
        assertEquals(300_000, fake.time)
        // In den Hintergrund: Stelle merken, beim Zurückkommen dort neu öffnen
        controller.pause().stop()
        idle()
        assertEquals(1, fake.stopped)
        val h = HistoryStore(ctx).get(uri)
        assertNotNull(h)
        assertEquals(300_000, h!!.position)
        assertEquals(600_000, h.duration)
        controller.start().resume()
        idle()
        assertEquals(2, fake.opens.size)
        assertEquals(300_000L, fake.opens[1].third)
        // Ende -> gesehen, Ergebnis „zu Ende“
        fake.listener!!.onEnded()
        idle()
        assertTrue(a.isFinishing)
        assertEquals(VlcPlayerActivity.RESULT_ENDED, shadowOf(a).resultCode)
        assertTrue(HistoryStore(ctx).get(uri)!!.watched)
        controller.pause().stop().destroy()
        assertTrue(fake.released)
    }

    @Test
    fun vlcPlayerBridgesWebAndNasSourcesAndShowsErrors() {
        VlcSupport.forTest = true
        val fake = FakeEngine()
        VlcPlayerActivity.engineFactory = { fake }
        val intent = VlcPlayerActivity.intent(ctx, "https://cdn.example.com/video/Film.Name.2024.wmv", "Film", headers = mapOf("Referer" to "https://example.com/"))
        val controller = Robolectric.buildActivity(VlcPlayerActivity::class.java, intent).setup()
        val a = controller.get()
        idle()
        assertEquals(1, fake.opens.size)
        assertTrue(fake.opens[0].first, Regex("^http://127\\.0\\.0\\.1:\\d+/[0-9a-f]{32}/Film\\.Name\\.2024\\.wmv$").matches(fake.opens[0].first))
        assertEquals(mapOf("Referer" to "https://example.com/"), com.hexotronic.fluxplayer.player.HeaderStore.headers)
        // VLC meldet Fehler -> Karte, Schließen liefert die Meldung zurück
        fake.listener!!.onError("VLC kann diese Quelle nicht öffnen.")
        idle()
        assertEquals("VLC kann diese Quelle nicht öffnen.", a.state.error)
        a.retry()
        idle()
        assertNull(a.state.error)
        assertEquals(2, fake.opens.size)
        fake.listener!!.onError("Kaputt")
        idle()
        a.close()
        assertEquals(VlcPlayerActivity.RESULT_FAILED, shadowOf(a).resultCode)
        assertEquals("Kaputt", shadowOf(a).resultIntent.getStringExtra(VlcPlayerActivity.EXTRA_ERROR))
        controller.pause().stop().destroy()
    }

    @Test
    fun vlcPlayerWaitsForVpnAndExplainsMissingEngine() {
        VlcSupport.forTest = true
        val fake = FakeEngine()
        VlcPlayerActivity.engineFactory = { fake }
        val prefs = Prefs(ctx)
        prefs.vpnOnlyWeb = true
        try {
            val c = Robolectric.buildActivity(VlcPlayerActivity::class.java, VlcPlayerActivity.intent(ctx, "https://cdn.example.com/a.rmvb", "A")).setup()
            idle()
            assertTrue(c.get().state.vpnWait!!.contains("Kein VPN"))
            assertEquals(0, fake.opens.size)
            c.pause().stop().destroy()
            // Dateien sind von der VPN-Sperre ausgenommen
            val c2 = Robolectric.buildActivity(VlcPlayerActivity::class.java, VlcPlayerActivity.intent(ctx, "file:///sdcard/a.rmvb", "A")).setup()
            idle()
            assertNull(c2.get().state.vpnWait)
            assertEquals(1, fake.opens.size)
            c2.pause().stop().destroy()
        } finally {
            prefs.vpnOnlyWeb = false
        }
        // Engine fehlt (z. B. x86-Gerät): klare Meldung statt Absturz
        VlcSupport.forTest = false
        val c3 = Robolectric.buildActivity(VlcPlayerActivity::class.java, VlcPlayerActivity.intent(ctx, "file:///sdcard/a.rmvb", "A")).setup()
        idle()
        assertTrue(c3.get().state.error!!.contains("nicht verfügbar"))
        c3.pause().stop().destroy()
    }

    // ------------------------------------------------------------------ Haupt-Player wechselt selbst

    @Test
    fun playerHandsUndecodableVideoToVlcAndContinuesAfterEnd() {
        VlcSupport.forTest = true
        val f = File(ctx.cacheDir, "Xvid Film.mkv")
        f.writeBytes(javaClass.getResourceAsStream("/formats/divx.mkv")!!.readBytes())
        val f2 = File(ctx.cacheDir, "Zweiter.mkv")
        f2.writeBytes(f.readBytes())
        val entries = listOf(
            com.hexotronic.fluxplayer.data.MediaEntry(Uri.fromFile(f).toString(), "Xvid Film"),
            com.hexotronic.fluxplayer.data.MediaEntry(Uri.fromFile(f2).toString(), "Zweiter")
        )
        com.hexotronic.fluxplayer.data.PlaylistHandoff.put(entries, 0)
        val intent = Intent(ctx, PlayerActivity::class.java).putExtra("flux.handoff", true)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val a = controller.get()
        var started: Intent? = null
        val end = System.currentTimeMillis() + 8000
        while (started == null && System.currentTimeMillis() < end) {
            idle(100)
            started = shadowOf(a).nextStartedActivityForResult?.intent
        }
        assertNotNull("VLC-Player wurde nicht gestartet", started)
        assertEquals(VlcPlayerActivity::class.java.name, started!!.component!!.className)
        assertEquals(Uri.fromFile(f).toString(), started.getStringExtra(VlcPlayerActivity.EXTRA_URI))
        assertEquals("Xvid Film", started.getStringExtra(VlcPlayerActivity.EXTRA_TITLE))
        assertEquals("Video im Format MPEG-4 Part 2 (DivX/Xvid)", started.getStringExtra(VlcPlayerActivity.EXTRA_REASON))
        assertTrue(started.getBooleanExtra(VlcPlayerActivity.EXTRA_HAS_NEXT, false))
        assertNull(a.ui.error)
        val player = PlayerHolder.get(ctx)
        assertFalse(player.isPlaying)
        // VLC spielt zu Ende -> nächstes Video im Haupt-Player (das wieder an VLC geht)
        shadowOf(a).receiveResult(started, VlcPlayerActivity.RESULT_ENDED, Intent())
        idle(500)
        assertEquals(1, player.currentMediaItemIndex)
        var again: Intent? = null
        val end2 = System.currentTimeMillis() + 8000
        while (again == null && System.currentTimeMillis() < end2) {
            idle(100)
            again = shadowOf(a).nextStartedActivityForResult?.intent
        }
        assertEquals(Uri.fromFile(f2).toString(), again!!.getStringExtra(VlcPlayerActivity.EXTRA_URI))
        assertFalse(again.getBooleanExtra(VlcPlayerActivity.EXTRA_HAS_NEXT, true))
        // Zurück aus VLC -> Player schließt
        shadowOf(a).receiveResult(again, Activity.RESULT_CANCELED, Intent())
        idle()
        assertTrue(a.isFinishing)
        controller.pause().stop().destroy()
        idle()
    }

    @Test
    fun withoutVlcThePlayerExplainsTheFormat() {
        VlcSupport.forTest = false
        val f = File(ctx.cacheDir, "Xvid ohne VLC.mkv")
        f.writeBytes(javaClass.getResourceAsStream("/formats/divx.mkv")!!.readBytes())
        val intent = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "video/x-matroska")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val a = controller.get()
        val end = System.currentTimeMillis() + 8000
        while (a.ui.error == null && System.currentTimeMillis() < end) idle(100)
        assertTrue(a.ui.error, a.ui.error!!.contains("MPEG-4 Part 2 (DivX/Xvid)"))
        assertFalse(a.ui.errorVlc)
        assertNull(shadowOf(a).nextStartedActivityForResult)
        controller.pause().stop().destroy()
        idle()
    }

    // ------------------------------------------------------------------ Übergabe aus anderen Apps (VidGrab & Co.)

    @Test
    fun externalExtrasAreRead() {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://cdn.example.com/v/Film.mp4"))
            .putExtra("headers", arrayOf("Referer", "https://seite.example/", "User-Agent", "Grabber/2", "Cookie"))
            .putExtra("title", "  Mein Film  ")
            .putExtra("position", 42_000)
            .putExtra("subs", arrayOf<android.os.Parcelable>(Uri.parse("https://cdn.example.com/v/en.srt"), Uri.parse("https://cdn.example.com/v/de.srt")))
            .putExtra("subs.name", arrayOf("English", "Deutsch"))
            .putExtra("subs.enable", arrayOf<android.os.Parcelable>(Uri.parse("https://cdn.example.com/v/de.srt")))
        assertEquals(mapOf("Referer" to "https://seite.example/", "User-Agent" to "Grabber/2"), ExternalIntent.headers(i))
        assertEquals("Mein Film", ExternalIntent.title(i))
        assertEquals(42_000L, ExternalIntent.startMs(i))
        assertEquals(listOf("Deutsch", "English"), ExternalIntent.subtitles(i).map { it.label })
        // VLC-Konvention + Browser-Kopfzeilen
        val b = Bundle().apply { putString("Referer", "https://r.example/") }
        val j = Intent(Intent.ACTION_VIEW, Uri.parse("https://x/y.mkv"))
            .putExtra("com.android.browser.headers", b)
            .putExtra("position", 5_000L)
            .putExtra(Intent.EXTRA_TITLE, "VLC-Titel")
            .putExtra("subtitles_location", "/sdcard/sub.srt")
        assertEquals(mapOf("Referer" to "https://r.example/"), ExternalIntent.headers(j))
        assertEquals(5_000L, ExternalIntent.startMs(j))
        assertEquals("VLC-Titel", ExternalIntent.title(j))
        assertEquals("file:///sdcard/sub.srt", ExternalIntent.subtitles(j).single().uri)
        assertEquals(0L, ExternalIntent.startMs(Intent().putExtra("position", 9_000).putExtra("from_start", true)))
        // Liste
        val k = Intent(Intent.ACTION_VIEW, Uri.parse("https://x/2.mp4"))
            .putExtra("video_list", arrayOf<android.os.Parcelable>(Uri.parse("https://x/1.mp4"), Uri.parse("https://x/2.mp4"), Uri.parse("https://x/3.mp4")))
            .putExtra("video_list.name", arrayOf("Folge 1", "Folge 2", "Folge 3"))
        val (list, idx) = ExternalIntent.playlist(k, "https://x/2.mp4", emptyMap())!!
        assertEquals(listOf("Folge 1", "Folge 2", "Folge 3"), list.map { it.title })
        assertEquals(1, idx)
    }

    @Test
    fun otherAppsFindThePlayer() {
        val pm = ctx.packageManager
        fun handles(i: Intent) = pm.queryIntentActivities(i, 0).any { it.activityInfo.name == PlayerActivity::class.java.name }
        fun view(u: String, type: String? = null) = Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_DEFAULT).apply {
            if (type != null) setDataAndType(Uri.parse(u), type) else data = Uri.parse(u)
        }
        // Download-Apps: Datei mit allgemeinem Typ, Name mit mehreren Punkten
        assertTrue(handles(view("content://com.downloader.provider/files/Film.Name.2024.1080p.mkv", "application/octet-stream")))
        assertTrue(handles(view("content://com.downloader.provider/files/clip.mp4", "*/*")))
        assertTrue(handles(view("content://com.downloader.provider/files/42", "video/mp4")))
        // Links ohne Typ mit Videoendung, auch mit Punkten im Pfad
        assertTrue(handles(view("https://cdn.example.com/v1.2/Film.Name.mp4")))
        assertTrue(handles(view("https://cdn.example.com/a/b.flv")))
        assertTrue(handles(view("https://cdn.example.com/a/STREAM.M3U8")))
        // HLS mit Apple-Schreibweise des Typs
        assertTrue(handles(view("https://cdn.example.com/master", "application/x-mpegURL")))
        assertTrue(handles(view("https://cdn.example.com/master", "application/vnd.apple.mpegURL")))
        // normale Webseiten-Links übernimmt FluxPlayer nicht (kein Browser-Ersatz)
        assertFalse(handles(view("https://www.example.com/artikel/123")))
        assertFalse(handles(view("https://www.example.com/index.html")))
        // mehrere Videos teilen
        assertTrue(handles(Intent(Intent.ACTION_SEND_MULTIPLE).addCategory(Intent.CATEGORY_DEFAULT).setType("video/mp4")))
    }

    @Test
    fun playerUsesExtrasFromOtherApps() {
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("https://cdn.example.com/dl/Film.Name.2024.mp4?token=abc"), "video/mp4")
            .putExtra("headers", arrayOf("Referer", "https://seite.example/", "User-Agent", "Grabber/2"))
            .putExtra("title", "Mein Film")
            .putExtra("position", 42_000)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(500)
        val player = PlayerHolder.get(ctx)
        val item = player.currentMediaItem!!
        assertEquals("https://cdn.example.com/dl/Film.Name.2024.mp4?token=abc", item.mediaId)
        assertEquals("Mein Film", item.mediaMetadata.title)
        assertEquals(mapOf("Referer" to "https://seite.example/", "User-Agent" to "Grabber/2"), PlayerHolder.headersOf(item))
        assertTrue(player.currentPosition >= 42_000)
        controller.pause().stop().destroy()
        idle()

        // Download-App: Datei mit allgemeinem Typ wird direkt gespielt (nicht erst als Webseite untersucht)
        val f = File(ctx.cacheDir, "Film.Name.2024.mkv")
        f.writeBytes(javaClass.getResourceAsStream("/chapters/kapitel.mkv")!!.readBytes())
        val c2 = Robolectric.buildActivity(PlayerActivity::class.java,
            Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/octet-stream")).setup()
        idle(500)
        assertEquals(Uri.fromFile(f).toString(), PlayerHolder.get(ctx).currentMediaItem?.mediaId)
        c2.pause().stop().destroy()
        idle()

        // mehrere geteilte Videos -> Wiedergabeliste
        val f2 = File(ctx.cacheDir, "Zwei.mkv").also { it.writeBytes(f.readBytes()) }
        val send = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("video/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(Uri.fromFile(f), Uri.fromFile(f2)))
        val c3 = Robolectric.buildActivity(PlayerActivity::class.java, send).setup()
        idle(500)
        assertEquals(2, PlayerHolder.get(ctx).mediaItemCount)
        c3.pause().stop().destroy()
        idle()
    }
}
