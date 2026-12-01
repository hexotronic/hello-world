package com.hexotronic.fluxplayer

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Bildschirmfoto der Fernsteuer-Leiste im Querformat (nur wenn FLUX_SHOTS gesetzt ist – zur Sichtprüfung). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MirrorShotTest {
    @Test
    fun fernsteuerLeiste() {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MirrorActivity.intent(ctx, "http://127.0.0.1:9/mirror/test", "Fernsteuerung: DESKTOP-M5CDR72", "DESKTOP-M5CDR72", "http://127.0.0.1:9/remote/" + "0".repeat(32) + "/input", "screen", "windows")
        val c = Robolectric.buildActivity(MirrorActivity::class.java, intent).setup()
        ShadowLooper.idleMainLooper()
        val a = c.get()
        fun shot(name: String) {
            ShadowLooper.idleMainLooper()
            val v = a.window.decorView
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            File(dir).mkdirs()
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        MirrorActivity::class.java.getDeclaredMethod("fitSurface", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(a, 1920, 1080)
        val zoomer = MirrorActivity::class.java.getDeclaredField("zoomer").apply { isAccessible = true }.get(a) as ViewZoom
        zoomer.scaleBy(2f, 400f, 300f)
        MirrorActivity::class.java.getDeclaredMethod("applyZoom").apply { isAccessible = true }.invoke(a)
        shot("android-remote-bar")
        ShadowLooper.idleMainLooper(MirrorActivity.BAR_HIDE_MS + 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        shot("android-remote-bar-hidden")
        c.pause().stop().destroy()
    }
}
