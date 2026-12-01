package com.hexotronic.fluxplayer

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.MotionParams
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.ui.common.ValueSpec
import com.hexotronic.fluxplayer.ui.common.fmtValue
import com.hexotronic.fluxplayer.ui.theme.ThemeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Einstellungen 2.0: Kategorien, Darstellung, eigene Werte, Übernahme alter Einstellungen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsUiTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val prefs get() = Prefs(ApplicationProvider.getApplicationContext())

    private fun openSettings(page: String) {
        rule.onNodeWithText("Einstellungen").performClick()
        rule.onNodeWithText(page).performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test
    fun alleKategorienOeffnen() {
        rule.onNodeWithText("Einstellungen").performClick()
        for ((page, inside) in listOf(
            "Darstellung" to "Akzentfarbe", "Frame-Generierung" to "Ziel-Bildrate", "Upscaler & Downscaler" to "Render-Auflösung",
            "Wiedergabe" to "Sprungweite", "Gesten & Steuerung" to "Tippen & Drücken", "Untertitel" to "So sehen Untertitel aus",
            "Netzwerk & Live-Spiegelung" to "Live-Spiegelung", "Über FluxPlayer" to "Wiedergabe-Engine", 
        )) {
            rule.onNodeWithText(page).performScrollTo().performClick()
            rule.waitForIdle()
            assertTrue("$page: $inside", rule.onAllNodesWithText(inside, substring = true).fetchSemanticsNodes().isNotEmpty())
            rule.onNodeWithContentDescription("Zurück").assertExists()
            rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
        }
    }

    @Test
    fun darstellungWirktSofort() {
        openSettings("Darstellung")
        rule.onNodeWithText("Hell").performScrollTo().performClick()
        assertEquals("light", ThemeState.base)
        assertEquals("light", prefs.themeBase)
        rule.onNodeWithText("Groß").performScrollTo().performClick()
        assertEquals(1.15f, ThemeState.textScale, 1e-4f)
        rule.onNodeWithText("Eckig").performScrollTo().performClick()
        assertEquals(0, ThemeState.radius)
        rule.onNodeWithText("Standard-Design wiederherstellen").performScrollTo().performClick()
        assertEquals("dark", ThemeState.base)
        assertEquals(1f, ThemeState.textScale, 1e-4f)
    }

    @Test
    fun eigenerWertPerDialog() {
        prefs.upscalerEnabled = true
        prefs.upscalerAuto = false
        openSettings("Upscaler & Downscaler")
        rule.onAllNodesWithText("✎ Eigener Wert…")[0].performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("abc")
        rule.onNodeWithText("Übernehmen").performClick()
        assertTrue(rule.onAllNodesWithText("Ungültiger Wert", substring = true).fetchSemanticsNodes().isNotEmpty())
        rule.onNode(hasSetTextAction()).performTextReplacement("1,7")
        rule.onNodeWithText("Übernehmen").performClick()
        rule.waitForIdle()
        assertEquals(1.7f, prefs.upscaleFactor, 1e-4f)
        rule.onNodeWithText("✎ 1,7×").assertExists()
        // über der Grenze -> auf 8× begrenzt
        rule.onNodeWithText("✎ 1,7×").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("20")
        rule.onNodeWithText("Übernehmen").performClick()
        assertEquals(8f, prefs.upscaleFactor, 1e-4f)
    }

    @Test
    fun alteEinstellungenUndGrenzen() {
        val sp = ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("flux_prefs", 0)
        sp.edit().clear().putString("upscale_factor", UpscaleFactor.X3.name).putString("fg_fps", FrameGenFps.F90.name)
            .putBoolean("volume_boost", false).putBoolean("sub_bg", true).commit()
        val p = prefs
        assertEquals(3f, p.upscaleFactor, 1e-4f)
        assertEquals(90, p.frameGenFps)
        assertEquals(100, p.volumeBoostMax)
        assertEquals(60, p.subtitleBgOpacity)
        p.upscaleFactor = 1.37f
        p.frameGenFps = 75
        assertEquals(1.37f, p.upscaleFactor, 1e-4f)
        assertEquals(75, p.frameGenFps)
        val m = MotionParams.custom(9, 2, 99, true)
        assertEquals(4, m.fineLod)
        assertEquals(5, m.coarseLod)
        assertEquals(8, m.coarseRadius)
        p.customMotion = m
        assertEquals(m, p.customMotion)
        val spec = ValueSpec("Test", 0.05, 8.0, 0.01, "×")
        assertEquals(1.37, spec.parse("1,37")!!, 1e-9)
        assertNull(spec.parse("x"))
        assertEquals("1,37×", fmtValue(1.37, "×"))
        assertEquals("7 s", fmtValue(7.0, "s"))
    }
}
