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
}
