package com.hexotronic.fluxplayer

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.widget.ContinueWidget
import org.junit.After
import org.junit.Assert.assertEquals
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

/** Startbildschirm-Widget „Weiterschauen“ */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContinueWidgetTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        HistoryStore(ctx).clear()
    }

    @After
    fun tearDown() = HistoryStore(ctx).clear()

    private fun idle(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    private fun file(name: String): String {
        val f = File(ctx.cacheDir, name).also { it.writeBytes(ByteArray(16)) }
        return Uri.fromFile(f).toString()
    }

    @Test
    fun angefangeneVideosNeuesteZuerst() {
        val now = System.currentTimeMillis()
        val a = file("Serie.S01E02.mkv")
        val b = file("Film.mp4")
        val gone = Uri.fromFile(File(ctx.cacheDir, "weg.mp4")).toString()
        val list = listOf(
            HistoryEntry(a, "Serie.S01E02.mkv", 600_000, 1_500_000, now - 1000),
            HistoryEntry(b, "Film.mp4", 3_000_000, 5_400_000, now),
            HistoryEntry(gone, "weg.mp4", 60_000, 600_000, now + 5),
            HistoryEntry(file("fertig.mp4"), "fertig.mp4", 0, 600_000, now + 6, watched = true),
            HistoryEntry(file("kurz.mp4"), "kurz.mp4", 2_000, 600_000, now + 7),
            HistoryEntry("https://cdn.example.com/clip.mp4", "Clip", 30_000, 0, now - 2000),
            HistoryEntry(file("alt.mp4"), "alt.mp4", 30_000, 600_000, now - 3000)
        )
        val e = ContinueWidget.entries(ctx, list)
        assertEquals(listOf(b, a, "https://cdn.example.com/clip.mp4"), e.map { it.uri })
        assertEquals("Noch 40 Min.", ContinueWidget.detail(e[0]))
        assertEquals("Noch 15 Min.", ContinueWidget.detail(e[1]))
        assertEquals("Bei 00:30", ContinueWidget.detail(e[2]))

        // Inhalt: großes Video oben, zwei Zeilen darunter, Titel ohne Endung
        val root = ContinueWidget.views(ctx, e, withThumbs = false).apply(ctx, FrameLayout(ctx))
        assertEquals("Film", root.findViewById<TextView>(R.id.w_title).text.toString())
        assertEquals("Noch 40 Min.", root.findViewById<TextView>(R.id.w_detail).text.toString())
        assertEquals(555, root.findViewById<ProgressBar>(R.id.w_progress).progress)
        assertEquals("Serie.S01E02", root.findViewById<TextView>(R.id.w_row1_title).text.toString())
        assertEquals("15 min", root.findViewById<TextView>(R.id.w_row1_detail).text.toString())
        assertEquals("Clip", root.findViewById<TextView>(R.id.w_row2_title).text.toString())
        assertEquals(View.GONE, root.findViewById<View>(R.id.w_empty).visibility)

        // nur eines: keine Zeilen; nichts: Hinweis
        val one = ContinueWidget.views(ctx, e.take(1), withThumbs = false).apply(ctx, FrameLayout(ctx))
        assertEquals(View.GONE, one.findViewById<View>(R.id.w_row1).visibility)
        assertEquals(View.GONE, one.findViewById<View>(R.id.w_row2).visibility)
        // niedriges Widget: nur das große Video bzw. eine Zeile
        assertEquals(0, ContinueWidget.rowsFor(110))
        assertEquals(1, ContinueWidget.rowsFor(150))
        assertEquals(2, ContinueWidget.rowsFor(200))
        val low = ContinueWidget.views(ctx, e, withThumbs = false, rows = 1).apply(ctx, FrameLayout(ctx))
        assertEquals(View.VISIBLE, low.findViewById<View>(R.id.w_row1).visibility)
        assertEquals(View.GONE, low.findViewById<View>(R.id.w_row2).visibility)
        val none = ContinueWidget.views(ctx, emptyList(), withThumbs = false).apply(ctx, FrameLayout(ctx))
        assertEquals(View.VISIBLE, none.findViewById<View>(R.id.w_empty).visibility)
        assertEquals(View.GONE, none.findViewById<View>(R.id.w_main).visibility)
    }

    @Test
    fun widgetFolgtDemVerlauf() {
        val manager = AppWidgetManager.getInstance(ctx)
        val id = shadowOf(manager).createWidget(ContinueWidget::class.java, R.layout.widget_continue)
        val store = HistoryStore(ctx)
        val uri = file("Doku Alpen.mp4")
        store.save(uri, "Doku Alpen.mp4", 600_000, 3_600_000)
        val end = System.currentTimeMillis() + 5000
        fun title() = shadowOf(manager).getViewFor(id)?.findViewById<TextView>(R.id.w_title)?.text?.toString()
        while (title() != "Doku Alpen" && System.currentTimeMillis() < end) idle(100)
        assertEquals("Doku Alpen", title())
        // entfernt -> Hinweis
        store.remove(uri)
        val end2 = System.currentTimeMillis() + 5000
        fun empty() = shadowOf(manager).getViewFor(id)?.findViewById<View>(R.id.w_empty)?.visibility
        while (empty() != View.VISIBLE && System.currentTimeMillis() < end2) idle(100)
        assertEquals(View.VISIBLE, empty())
    }

    @Test
    fun antippenSetztAnDerStelleFort() {
        val bytes = javaClass.getResourceAsStream("/chapters/folge70.mkv")!!.readBytes()
        val f = File(ctx.cacheDir, "Folge 1.mkv").also { it.writeBytes(bytes) }
        val uri = Uri.fromFile(f).toString()
        // Verlauf ist neuer als das Widget: Stand aus dem Verlauf zählt
        HistoryStore(ctx).save(uri, "Folge 1.mkv", 31_000, 70_000)
        val intent = PlayerActivity.historyIntent(ctx, uri, "Folge 1", 10_000)
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup()
        val a = controller.get()
        val player = PlayerHolder.get(ctx)
        val end = System.currentTimeMillis() + 8000
        while ((a.ui.duration <= 0 || player.currentPosition < 30_000) && System.currentTimeMillis() < end) idle(100)
        assertEquals(uri, player.currentMediaItem?.mediaId)
        assertEquals("Folge 1", a.ui.title)
        assertTrue("Position ${player.currentPosition}", player.currentPosition in 30_000..40_000)
        controller.pause().stop().destroy()
        idle()
    }
}
