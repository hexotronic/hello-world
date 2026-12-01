package com.hexotronic.fluxplayer

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.hexotronic.fluxplayer.ui.theme.ThemeState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Bildschirmfotos der Einstellungen (nur wenn FLUX_SHOTS gesetzt ist – zur Sichtprüfung). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun shot(name: String) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun einstellungen() {
        if (System.getenv("FLUX_SHOTS") == null) return
        rule.onNodeWithText("Einstellungen").performClick()
        shot("android-settings-overview")
        rule.onNodeWithText("Darstellung").performClick()
        shot("android-appearance-dark")
        rule.onNodeWithText("Hell").performScrollTo().performClick()
        shot("android-appearance-light")
        rule.onNodeWithText("Standard-Design wiederherstellen").performScrollTo().performClick()
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ThemeState.accent = "#4d8dff"
        ThemeState.base = "midnight"
        rule.onNodeWithText("Upscaler & Downscaler").performClick()
        shot("android-upscaler-midnight")
        ThemeState.base = "dark"
        ThemeState.accent = "#ff7a3d"
    }
}
