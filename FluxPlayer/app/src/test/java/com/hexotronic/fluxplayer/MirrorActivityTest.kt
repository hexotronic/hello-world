package com.hexotronic.fluxplayer

import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * Live-Ansicht: Die Bildfläche darf beim ersten Öffnen nie auf 0 Pixel schrumpfen – sonst legt Android keine
 * Zeichenfläche an, der Empfang startet nie („erst beim zweiten Mal Spiegeln klappt es“, Fernsteuerung verbindet nicht).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MirrorActivityTest {

    private fun surfaceOf(a: MirrorActivity): SurfaceView {
        fun find(v: View): SurfaceView? = when (v) {
            is SurfaceView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(a.window.decorView)!!
    }

    private fun assertUsable(sv: SurfaceView, what: String) {
        val lp = sv.layoutParams
        val ok = { v: Int -> v == ViewGroup.LayoutParams.MATCH_PARENT || v > 1 }
        assertTrue("$what: Bildfläche ${lp.width}×${lp.height}", ok(lp.width) && ok(lp.height))
    }

    @Test
    fun bildflaecheBeimErstenOeffnenNutzbar() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        for (input in listOf(null, "http://127.0.0.1:9/remote/" + "0".repeat(32) + "/input")) {
            val intent = MirrorActivity.intent(ctx, "http://127.0.0.1:9/mirror/test", "Test", "PC", input, if (input != null) "screen" else "mirror", "windows")
            val c = Robolectric.buildActivity(MirrorActivity::class.java, intent).setup()
            ShadowLooper.idleMainLooper()
            val sv = surfaceOf(c.get())
            assertUsable(sv, if (input != null) "Fernsteuerung" else "Spiegeln")
            // Stream-Konfiguration (1920×1080) kommt an, bevor das Fenster ausgemessen ist
            MirrorActivity::class.java.getDeclaredMethod("fitSurface", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(c.get(), 1920, 1080)
            ShadowLooper.idleMainLooper()
            assertUsable(sv, "Konfiguration vor Layout")
            // nach dem Ausmessen: auf die Fenstergröße eingepasst (16:9), nie 0
            val root = sv.parent as FrameLayout
            assertTrue(root.width > 1 && root.height > 1)
            val k = minOf(root.width / 1920f, root.height / 1080f)
            assertEquals((1920 * k).toInt(), sv.layoutParams.width)
            assertEquals((1080 * k).toInt(), sv.layoutParams.height)
            c.pause().stop().destroy()
        }
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    @Test
    fun fernsteuernLeisteAusblendenUndZoomen() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MirrorActivity.intent(ctx, "http://127.0.0.1:9/mirror/test", "Test", "PC", "http://127.0.0.1:9/remote/" + "0".repeat(32) + "/input", "screen", "windows")
        val c = Robolectric.buildActivity(MirrorActivity::class.java, intent).setup()
        ShadowLooper.idleMainLooper()
        val a = c.get()
        val all = views(a.window.decorView)
        val bar = all.first { it is android.widget.LinearLayout && it.parent is FrameLayout && (it as ViewGroup).childCount >= 3 }
        val handle = all.first { it.contentDescription == "Leiste einblenden" }
        val hideBtn = all.first { it.contentDescription == "Leiste ausblenden" }
        val zoomBtn = all.first { it.contentDescription == "Zoom zurücksetzen" } as android.widget.Button
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals(View.GONE, handle.visibility)
        // blendet sich nach ein paar Sekunden von selbst aus, Griff „▾“ holt sie zurück
        ShadowLooper.idleMainLooper(MirrorActivity.BAR_HIDE_MS + 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(View.GONE, bar.visibility)
        assertEquals(View.VISIBLE, handle.visibility)
        handle.performClick()
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals(View.GONE, handle.visibility)
        // Knopf „▴“ blendet sofort aus
        hideBtn.performClick()
        assertEquals(View.GONE, bar.visibility)
        handle.performClick()
        // Tippen aufs Bild (Fernsteuern) blendet sie sofort aus
        val frame = surfaceOf(a).parent as FrameLayout
        frame.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 300f, 400f, 0))
        frame.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 50, android.view.MotionEvent.ACTION_UP, 300f, 400f, 0))
        assertEquals(View.GONE, bar.visibility)
        handle.performClick()
        // Zoomen: Bildfläche größer als das Fenster, Zoom-Knopf zeigt den Faktor, Tippen setzt zurück
        MirrorActivity::class.java.getDeclaredMethod("fitSurface", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, 1920, 1080)
        ShadowLooper.idleMainLooper()
        val sv = surfaceOf(a)
        val root = sv.parent as FrameLayout
        val baseW = sv.layoutParams.width
        val zoomer = MirrorActivity::class.java.getDeclaredField("zoomer").apply { isAccessible = true }.get(a) as ViewZoom
        zoomer.scaleBy(2.5f, root.width / 2f, root.height / 2f)
        MirrorActivity::class.java.getDeclaredMethod("applyZoom").apply { isAccessible = true }.invoke(a)
        assertEquals((baseW * 2.5f).toInt().toFloat(), sv.layoutParams.width.toFloat(), 2f)
        assertTrue((sv.layoutParams as FrameLayout.LayoutParams).leftMargin < 0)
        assertEquals(View.VISIBLE, zoomBtn.visibility)
        assertTrue(zoomBtn.text.toString(), zoomBtn.text.contains("2,5×"))
        zoomBtn.performClick()
        assertEquals(baseW, sv.layoutParams.width)
        assertEquals(View.GONE, zoomBtn.visibility)
        c.pause().stop().destroy()
    }
}
