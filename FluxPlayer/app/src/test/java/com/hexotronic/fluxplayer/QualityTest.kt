package com.hexotronic.fluxplayer

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.player.Quality
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/** Qualitäts-Schnellwahl: Stufen aus Spuren bzw. Fassungen einer Webseite */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QualityTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    private fun idle(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    @Test
    fun levelsLabelsAndHints() {
        fun t(h: Int, br: Int, fps: Float = 0f) = Quality.Track(h, h * 16 / 9, br, fps, "$h/$br")
        // je Höhe die beste Bitrate, absteigend; eine Höhe allein ergibt keine Auswahl
        val l = Quality.levels(listOf(t(720, 2_000_000), t(1080, 5_000_000), t(720, 3_000_000), t(0, 1), t(360, 600_000)))
        assertEquals(listOf(1080, 720, 360), l.map { it.height })
        assertEquals("720/3000000", l[1].key)
        assertTrue(Quality.levels(listOf(t(720, 1), t(720, 2))).isEmpty())
        assertEquals("1080p60", Quality.label(1080, 59.94f))
        assertEquals("720p", Quality.label(720, 30f))
        assertEquals("2160p (4K)", Quality.label(2160))
        assertEquals("1440p (2K)", Quality.label(1440))
        assertEquals("4K", Quality.short(2160))
        assertEquals("480p", Quality.short(480))
        assertEquals("5,2 Mbit/s", Quality.bitrate(5_200_000))
        assertEquals("800 kbit/s", Quality.bitrate(800_000))
        assertNull(Quality.bitrate(0))
        assertEquals(1, Quality.pick(l, 900))
        assertEquals(2, Quality.pick(l, 240))
        assertEquals(-1, Quality.pick(l, 0))
        // Auflösung aus Adressen
        assertEquals(720, Quality.heightHint("https://cdn.x/film_720p.mp4"))
        assertEquals(1080, Quality.heightHint("https://cdn.x/v/1080.mp4?sig=720"))
        assertEquals(2160, Quality.heightHint("https://cdn.x/clip-4k.webm"))
        assertEquals(480, Quality.heightHint("https://cdn.x/480/index.m3u8"))
        assertEquals(720, Quality.heightHint("https://cdn.x/folge_720_hd.mp4"))
        assertNull(Quality.heightHint("https://cdn.x/film2024.mp4"))
        assertNull(Quality.heightHint("https://cdn.x/12720.mp4"))
        assertNull(Quality.heightHint("https://cdn.x/master.m3u8"))
    }

    /** Webseite mit zwei Fassungen: beste startet sofort, Schnellwahl wechselt an derselben Stelle */
    @Test
    fun webPageVariantsBecomeQualityLevels() {
        val video = javaClass.getResourceAsStream("/chapters/kapitel.mkv")!!.readBytes()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hits = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            hits += path
            val (type, body) = when (path) {
                "/seite" -> "text/html; charset=utf-8" to """<!DOCTYPE html><html><head><title>Mein Film</title></head><body>
                    <video controls><source src="/media/film_480p.mkv" type="video/x-matroska"><source src="/media/film_1080p.mkv" type="video/x-matroska"></video>
                    </body></html>""".toByteArray()
                "/media/film_480p.mkv", "/media/film_1080p.mkv" -> "video/x-matroska" to video
                else -> "text/plain" to ByteArray(0)
            }
            ex.responseHeaders.add("Content-Type", type)
            if (body.isEmpty()) ex.sendResponseHeaders(404, -1) else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        try {
            val intent = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("$base/seite"))
            val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
            val a = controller.get()
            val player = PlayerHolder.get(ctx)
            val end = System.currentTimeMillis() + 10_000
            while (a.ui.qualities.size < 2 && System.currentTimeMillis() < end) idle(100)
            // keine Auswahlliste, sondern gleich die beste Fassung
            assertNull(a.ui.choices)
            assertEquals("$base/media/film_1080p.mkv", player.currentMediaItem?.mediaId)
            assertEquals("Mein Film", player.currentMediaItem?.mediaMetadata?.title?.toString())
            assertEquals(1, player.mediaItemCount)
            assertEquals(listOf("1080p", "480p"), a.ui.qualities.map { it.label })
            assertFalse(a.ui.qualityAuto)
            assertEquals(0, a.ui.qualitySelected)
            // Referer der Seite geht mit
            assertEquals("$base/seite", PlayerHolder.headersOf(player.currentMediaItem)["Referer"])
            // auf 480p wechseln: gleiche Stelle, gleicher Titel
            player.seekTo(1_500)
            idle(300)
            a.selectQuality(a.ui.qualities[1])
            idle(500)
            assertEquals("$base/media/film_480p.mkv", player.currentMediaItem?.mediaId)
            assertEquals("Mein Film", player.currentMediaItem?.mediaMetadata?.title?.toString())
            assertEquals(1, player.mediaItemCount)
            assertTrue("Position ${player.currentPosition}", player.currentPosition >= 1_400)
            assertEquals(1, a.ui.qualitySelected)
            assertTrue(hits.contains("/media/film_480p.mkv"))
            // neues einzelnes Video: Schnellwahl verschwindet
            val single = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("$base/media/film_480p.mkv"), "video/x-matroska")
            controller.newIntent(single)
            idle(800)
            assertTrue(a.ui.qualities.isEmpty())
            controller.pause().stop().destroy()
            idle()
        } finally {
            server.stop(0)
        }
    }
}
