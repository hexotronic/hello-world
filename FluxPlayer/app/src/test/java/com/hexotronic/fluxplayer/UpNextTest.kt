package com.hexotronic.fluxplayer

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.PlaylistHandoff
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.player.Chapter
import com.hexotronic.fluxplayer.player.ChapterReader
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.player.UpNext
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
import java.util.concurrent.TimeUnit

/** Countdown „Nächstes Video“ am Ende bzw. ab dem Abspann */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpNextTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    @After
    fun tearDown() {
        Prefs(ctx).nextCountdown = 10
        PlayerHolder.get(ctx).pauseAtEndOfMediaItems = false
    }

    private fun idle(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    @Test
    fun windowAtEndOrFromCredits() {
        // wie PlayerFeatures.upNextWindow am PC
        assertEquals(UpNext.Window(1_490_000, 1_500_000, false), UpNext.window(1_500_000, emptyList(), 10))
        val ch = listOf(Chapter(0, 90_000, "Vorspann"), Chapter(90_000, 1_380_000, "Teil 1"), Chapter(1_380_000, 1_500_000, "Abspann"))
        assertEquals(UpNext.Window(1_380_000, 1_390_000, true), UpNext.window(1_500_000, ch, 10))
        assertFalse(UpNext.window(1_500_000, listOf(Chapter(0, 60_000, "Credits")), 10)!!.credits)
        assertEquals(UpNext.Window(1_490_000, 1_500_000, false), UpNext.window(1_500_000, listOf(Chapter(1_495_000, 1_500_000, "End Credits")), 10))
        assertNull(UpNext.window(1_500_000, emptyList(), 0))
        assertNull(UpNext.window(0, emptyList(), 10))
        assertNull(UpNext.window(45_000, emptyList(), 10))
        assertNull(UpNext.window(90_000, emptyList(), 40))
    }

    private fun episodes(): List<MediaEntry> {
        val bytes = javaClass.getResourceAsStream("/chapters/folge70.mkv")!!.readBytes()
        return listOf("Folge 1", "Folge 2").map { t ->
            val f = File(ctx.cacheDir, "$t.mkv").also { it.writeBytes(bytes) }
            MediaEntry(Uri.fromFile(f).toString(), t)
        }
    }

    @Test
    fun countdownInCreditsGoesOnOrCancels() {
        Prefs(ctx).nextCountdown = 10
        PlaylistHandoff.put(episodes(), 0)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra("flux.handoff", true)).setup()
        val a = controller.get()
        val player = PlayerHolder.get(ctx)
        val end = System.currentTimeMillis() + 8000
        while ((a.ui.chapters.size < 2 || a.ui.duration <= 0) && System.currentTimeMillis() < end) idle(100)
        assertEquals(70_000L, a.ui.duration)
        assertEquals(listOf("Teil 1", "Abspann"), a.ui.chapters.map { it.title })
        // mitten im Video: nichts
        a.seekTo(30_000)
        idle(400)
        assertNull(a.ui.upNext)
        // im Abspann: Karte mit Titel und Restzeit, statt „Nächstes Video“-Knopf
        a.seekTo(52_000)
        idle(400)
        val card = a.ui.upNext
        assertNotNull(card)
        assertEquals("Folge 2", card!!.title)
        assertTrue("${card.seconds}", card.seconds in 7..8)
        assertTrue("${card.progress}", card.progress in 0.15f..0.35f)
        assertNull(a.ui.skip)
        // „Jetzt ansehen“ -> Folge 2
        a.upNextGo()
        idle(400)
        assertEquals(1, player.currentMediaItemIndex)
        assertNull(a.ui.upNext)
        // zurück zu Folge 1, Abbrechen: Karte weg, am Ende anhalten statt weiter; „Nächstes Video“-Knopf wieder da
        player.seekTo(0, 52_000)
        idle(600)
        assertNotNull(a.ui.upNext)
        a.upNextCancel()
        idle(400)
        assertNull(a.ui.upNext)
        assertTrue(player.pauseAtEndOfMediaItems)
        assertEquals(ChapterReader.Skip.CREDITS, a.ui.skip)
        // nächstes Video von Hand: wieder normal
        a.next()
        idle(400)
        assertEquals(1, player.currentMediaItemIndex)
        assertFalse(player.pauseAtEndOfMediaItems)
        // letztes Video: kein Countdown
        a.seekTo(65_000)
        idle(400)
        assertNull(a.ui.upNext)
        controller.pause().stop().destroy()
        idle()
    }

    @Test
    fun countdownOffOrRepeatOne() {
        Prefs(ctx).nextCountdown = 0
        PlaylistHandoff.put(episodes(), 0)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, Intent(ctx, PlayerActivity::class.java).putExtra("flux.handoff", true)).setup()
        val a = controller.get()
        val end = System.currentTimeMillis() + 8000
        while (a.ui.duration <= 0 && System.currentTimeMillis() < end) idle(100)
        a.seekTo(55_000)
        idle(400)
        assertNull(a.ui.upNext)
        Prefs(ctx).nextCountdown = 10
        PlayerHolder.get(ctx).repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
        idle(400)
        assertNull(a.ui.upNext)
        PlayerHolder.get(ctx).repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF
        idle(400)
        assertTrue("${a.ui.upNext}", (a.ui.upNext?.seconds ?: -1) in 4..5)
        controller.pause().stop().destroy()
        idle()
    }
}
