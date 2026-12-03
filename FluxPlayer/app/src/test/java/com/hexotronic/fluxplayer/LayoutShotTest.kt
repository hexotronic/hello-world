package com.hexotronic.fluxplayer

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onFirst
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.VideoItem
import com.hexotronic.fluxplayer.ui.home.ContinueRow
import com.hexotronic.fluxplayer.ui.player.PlayerActions
import com.hexotronic.fluxplayer.ui.player.PlayerDialog
import com.hexotronic.fluxplayer.ui.player.PlayerOverlay
import com.hexotronic.fluxplayer.ui.player.PlayerUiState
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy

/** Neues Layout: Bedienung im Querformat, Schnellmenü, „Weiterschauen“ (Bilder nur mit FLUX_SHOTS). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutShotTest {
    @get:Rule
    val rule = createComposeRule()

    /** Alle Aktionen tun nichts (nur Darstellung) */
    private val actions = Proxy.newProxyInstance(PlayerActions::class.java.classLoader, arrayOf(PlayerActions::class.java)) { _, m, _ ->
        when (m.returnType) {
            java.util.List::class.java -> emptyList<Any>()
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            else -> if (m.name == "audioEffects") effects else null
        }
    } as PlayerActions
    private val effects by lazy {
        com.hexotronic.fluxplayer.player.AudioEffects(com.hexotronic.fluxplayer.data.Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext()))
    }

    private fun shot(name: String, dialog: Boolean = false) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        rule.waitForIdle()
        val node = if (dialog) rule.onAllNodes(isDialog()).onFirst() else rule.onRoot()
        val bmp = node.captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun playerUndMenue() {
        val ui = PlayerUiState().apply {
            title = "Urlaub am Meer 2026"
            duration = 5_400_000
            position = 1_234_000
            playlist = List(12) { "Folge $it" }
            currentIndex = 3
            videoSize = "1920×1080"
            speed = 1.5f
            nightMode = true
            subtitleDelayMs = 250
        }
        rule.setContent {
            FluxTheme { Box(Modifier.fillMaxSize().background(Color(0xFF203040))) { PlayerOverlay(ui, actions) } }
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("4 von 12 · 1080p").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Nachtmodus").fetchSemanticsNodes().isNotEmpty())
        shot("android-player-paused")
        rule.runOnIdle { ui.dialog = PlayerDialog.MENU }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("+0,25 s").fetchSemanticsNodes().isNotEmpty())
        shot("android-quick-menu", dialog = true)
    }

    @Test
    fun weiterschauen() {
        val now = System.currentTimeMillis()
        val items = listOf("Dokumentation Alpen", "Familienfeier", "Konzert Mitschnitt").mapIndexed { i, n ->
            val uri = "content://media/external/video/media/${i + 1}"
            VideoItem(i + 1L, Uri.parse(uri), "$n.mp4", 3_600_000, 1L shl 30, 1920, 1080, "Kamera", "k", now) to
                HistoryEntry(uri, n, (i + 1) * 900_000L, 3_600_000, now - i)
        }
        rule.setContent { FluxTheme { ContinueRow(items) {} } }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Weiterschauen").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Noch 45 Min.").fetchSemanticsNodes().isNotEmpty())
        shot("android-continue")
    }
}
