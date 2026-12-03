package com.hexotronic.fluxplayer

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.player.PlayerHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import android.app.Application
import android.content.ComponentName
import com.hexotronic.fluxplayer.player.PlaybackService
import org.junit.Before

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerActivityTest {

    @Before
    fun noServiceBinding() {
        // Robolectric liefert beim Binden keinen echten MediaSessionService-Binder.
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
    fun lifecycleWithMissingFileDoesNotCrash() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("file:///sdcard/gibtsnicht.mp4"), "video/mp4")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(1500)
        val player = PlayerHolder.get(ctx)
        assertEquals(1, player.mediaItemCount)
        assertEquals("file:///sdcard/gibtsnicht.mp4", player.currentMediaItem?.mediaId)
        controller.pause().stop()
        idle()
        controller.destroy()
        idle()
        assertEquals(0, player.mediaItemCount)
    }

    @Test
    fun chaptersAndBookmarksOfLocalFile() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val f = java.io.File(ctx.cacheDir, "Serie mit Kapiteln.mkv")
        f.writeBytes(javaClass.getResourceAsStream("/chapters/kapitel.mkv")!!.readBytes())
        val uri = Uri.fromFile(f).toString()
        // Lesezeichen aus einer früheren Sitzung
        com.hexotronic.fluxplayer.data.FileStateStore(ctx).update(uri) { it.copy(bookmarks = listOf(com.hexotronic.fluxplayer.data.Bookmark(3000, "Hier"))) }
        val intent = Intent(ctx, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "video/x-matroska")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val end = System.currentTimeMillis() + 5000
        while (activity.ui.chapters.isEmpty() && System.currentTimeMillis() < end) idle(100)
        assertEquals(listOf("Vorspann", "Die Reise beginnt – Größe", "Abspann"), activity.ui.chapters.map { it.title })
        assertEquals(listOf(com.hexotronic.fluxplayer.data.Bookmark(3000, "Hier")), activity.ui.bookmarks)
        assertEquals(0, activity.ui.chapterIndex)
        // Vorspann -> „Intro überspringen“ (bis 1,5 s vor Kapitelende)
        assertEquals(com.hexotronic.fluxplayer.player.ChapterReader.Skip.INTRO, activity.ui.skip)
        activity.skipChapter()
        idle(300)
        assertEquals(1, activity.ui.chapterIndex)
        assertEquals(null, activity.ui.skip)
        activity.chapterNav(1)
        idle(300)
        assertEquals(2, activity.ui.chapterIndex)
        activity.renameBookmark(3000, "  Lieblingsstelle ")
        activity.removeBookmark(999) // gibt es nicht
        assertEquals("Lieblingsstelle", com.hexotronic.fluxplayer.data.FileStateStore(ctx).get(uri)!!.bookmarks.single().name)
        activity.removeBookmark(3000)
        assertTrue(com.hexotronic.fluxplayer.data.FileStateStore(ctx).get(uri)!!.bookmarks.isEmpty())
        controller.pause().stop().destroy()
        idle()
        f.delete()
    }

    @Test
    fun bookmarksSurviveAndAreKeptLongest() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = com.hexotronic.fluxplayer.data.FileStateStore(ctx)
        val marks = listOf(com.hexotronic.fluxplayer.data.Bookmark(1000, "Ä „Anfang“"), com.hexotronic.fluxplayer.data.Bookmark(65_000, "Ende"))
        store.update("content://a/1") { it.copy(bookmarks = marks.reversed(), audio = "de||0") }
        Thread.sleep(2)
        // viele neuere Videos ohne Lesezeichen verdrängen ältere – Videos mit Lesezeichen bleiben
        for (i in 0 until 320) store.update("content://b/$i") { it.copy(subDelayMs = 100) }
        val st = com.hexotronic.fluxplayer.data.FileStateStore(ctx).get("content://a/1")!!
        assertEquals(marks, st.bookmarks)
        assertEquals("de||0", st.audio)
        assertEquals(null, store.get("content://b/0"))
    }

    @Test
    fun extremeSlowMotionMutesAudioAndRestoresIt() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("file:///sdcard/zeitlupe.mp4"), "video/mp4")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(800)
        val activity = controller.get()
        val player = PlayerHolder.get(ctx)

        activity.setSpeed(0.05f)
        idle(500)
        assertEquals(0.05f, player.playbackParameters.speed, 0.0001f)
        assertTrue(player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_AUDIO))

        activity.setSpeed(0.25f)
        idle(500)
        assertEquals(0.25f, player.playbackParameters.speed, 0.0001f)
        assertTrue(!player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_AUDIO))

        activity.setSpeed(0.01f) // unter Minimum -> 0,05
        idle(300)
        assertEquals(0.05f, player.playbackParameters.speed, 0.0001f)
        activity.setSpeed(1f)
        controller.pause().stop().destroy()
        idle()
    }

    @Test
    fun upscalerSwitchAndAutoArePersisted() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("file:///sdcard/upscale.mp4"), "video/mp4")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(500)
        val activity = controller.get()
        val prefs = com.hexotronic.fluxplayer.data.Prefs(ctx)
        activity.setUpscalerEnabled(false)
        assertTrue(!prefs.upscalerEnabled)
        activity.setUpscalerAuto(false)
        activity.setUpscaler(com.hexotronic.fluxplayer.data.UpscalerMode.AI_M)
        assertTrue(!prefs.upscalerAuto)
        assertEquals(com.hexotronic.fluxplayer.data.UpscalerMode.AI_M, prefs.upscaler)
        assertTrue("Modellwahl schaltet nicht ungefragt ein", !prefs.upscalerEnabled)
        activity.setUpscalerEnabled(true)
        activity.setUpscalerAuto(true)
        assertTrue(prefs.upscalerEnabled && prefs.upscalerAuto)
        activity.setZoomUpscale(false)
        activity.setRenderScale(75)
        activity.setDownscaleToDisplay(false)
        idle()
        assertTrue(!prefs.zoomUpscale && !prefs.downscaleToDisplay)
        assertEquals(75, prefs.renderScale)
        activity.setRenderScale(100)
        activity.setZoomUpscale(true)
        activity.setDownscaleToDisplay(true)
        controller.pause().stop().destroy()
        idle()
    }

    @Test
    fun customUpscalerSelectAndDelete() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = java.io.File(ctx.filesDir, "upscalers").apply { mkdirs() }
        val shader = "//!HOOK MAIN\n//!BIND HOOKED\n//!WIDTH HOOKED.w 2 *\n//!HEIGHT HOOKED.h 2 *\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }\n"
        java.io.File(dir, "mein_upscaler.glsl").writeText(shader)
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("file:///sdcard/custom.mp4"), "video/mp4")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(500)
        val activity = controller.get()
        val prefs = com.hexotronic.fluxplayer.data.Prefs(ctx)
        activity.selectCustomUpscaler("mein_upscaler.glsl")
        assertEquals("mein_upscaler.glsl", prefs.customUpscaler)
        assertEquals(com.hexotronic.fluxplayer.data.UpscalerMode.CUSTOM, prefs.upscaler)
        assertTrue(!prefs.upscalerAuto && prefs.upscalerEnabled)
        activity.deleteCustomUpscaler("mein_upscaler.glsl")
        assertTrue(!java.io.File(dir, "mein_upscaler.glsl").exists())
        assertEquals(null, prefs.customUpscaler)
        assertEquals(com.hexotronic.fluxplayer.data.UpscalerMode.EDGE, prefs.upscaler)
        controller.pause().stop().destroy()
        idle()
    }

    @Test
    fun sharedTextStartsResolver() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(ctx, PlayerActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Schau mal: rtsp://192.0.2.1:554/stream bitte")
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        idle(1500)
        val player = PlayerHolder.get(ctx)
        assertTrue(player.mediaItemCount == 1)
        assertEquals("rtsp://192.0.2.1:554/stream", player.currentMediaItem?.mediaId)
        controller.pause().stop().destroy()
        idle()
    }
}
