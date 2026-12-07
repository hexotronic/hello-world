package com.hexotronic.fluxplayer

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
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
import com.hexotronic.fluxplayer.ui.home.VideoList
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
        rule.setContent { FluxTheme { ContinueRow(items, onRemove = {}) } }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Weiterschauen").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Noch 45 Min.").fetchSemanticsNodes().isNotEmpty())
        shot("android-continue")
    }

    @Test
    fun kapitelUndLesezeichen() {
        val ui = PlayerUiState().apply {
            title = "Serie S01E03 – Der Sturm"
            duration = 2_640_000
            position = 45_000
            playlist = List(8) { "Folge $it" }
            currentIndex = 2
            videoSize = "1920×1080"
            chapters = listOf(
                com.hexotronic.fluxplayer.player.Chapter(0, 85_000, "Rückblick"),
                com.hexotronic.fluxplayer.player.Chapter(85_000, 150_000, "Vorspann"),
                com.hexotronic.fluxplayer.player.Chapter(150_000, 1_200_000, "Akt 1"),
                com.hexotronic.fluxplayer.player.Chapter(1_200_000, 2_500_000, "Akt 2"),
                com.hexotronic.fluxplayer.player.Chapter(2_500_000, 2_640_000, "Abspann")
            )
            chapterIndex = 0
            skip = com.hexotronic.fluxplayer.player.ChapterReader.Skip.INTRO
            bookmarks = listOf(com.hexotronic.fluxplayer.data.Bookmark(900_000, "Der Sturm zieht auf"), com.hexotronic.fluxplayer.data.Bookmark(1_830_000, "Rettung"))
            resumedAt = 45_000
        }
        rule.setContent {
            FluxTheme { Box(Modifier.fillMaxSize().background(Color(0xFF203040))) { PlayerOverlay(ui, actions) } }
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Intro überspringen").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("3 von 8 · 1080p · Rückblick").fetchSemanticsNodes().isNotEmpty())
        shot("android-chapters-skip")
        rule.runOnIdle { ui.dialog = PlayerDialog.CHAPTERS }
        shot("android-chapters", dialog = true)
        rule.runOnIdle { ui.dialog = PlayerDialog.BOOKMARKS }
        shot("android-bookmarks", dialog = true)
    }

    @Test
    fun raster() {
        val now = System.currentTimeMillis()
        val names = listOf("Dokumentation Alpen", "Familienfeier 2025", "Konzert Mitschnitt", "Urlaub Kroatien", "Geburtstag Oma", "Drohnenflug Küste", "Skifahren", "Hochzeit Anna & Tom")
        val items = names.mapIndexed { i, n ->
            VideoItem(i + 1L, Uri.parse("content://media/external/video/media/${i + 1}"), "$n.mp4", (i + 2) * 600_000L, (i + 1L) shl 28, 1920, 1080, "Kamera", "k", now - i)
        }
        val history = mapOf(
            items[0].uri.toString() to HistoryEntry(items[0].uri.toString(), names[0], 400_000, 1_200_000, now),
            items[2].uri.toString() to HistoryEntry(items[2].uri.toString(), names[2], 0, 2_400_000, now - 5, watched = true)
        )
        rule.setContent { FluxTheme { androidx.compose.material3.Surface(Modifier.fillMaxSize()) { VideoList(items, history, grid = true) } } }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Urlaub Kroatien.mp4").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Noch 13 Min.").fetchSemanticsNodes().isNotEmpty())
        shot("android-grid")
    }

    @Test
    fun meshnetKarte() {
        rule.setContent {
            FluxTheme {
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.padding(16.dp)) { com.hexotronic.fluxplayer.ui.home.MeshCard(listOf("100.70.1.2")) }
                }
            }
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Meshnet-Adresse dieses Handys: 100.70.1.2").fetchSemanticsNodes().isNotEmpty())
        shot("android-meshnet")
    }

    @Test
    fun bedienungshilfeStatus() {
        rule.setContent {
            FluxTheme {
                androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                        com.hexotronic.fluxplayer.ui.home.AccessibilityStatus(0)
                        com.hexotronic.fluxplayer.ui.home.AccessibilityStatus(1)
                        com.hexotronic.fluxplayer.ui.home.AccessibilityStatus(2)
                    }
                }
            }
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("App-Infos öffnen").fetchSemanticsNodes().size == 1)
        assertTrue(rule.onAllNodesWithText("eingeschaltet, aber nicht verbunden", substring = true).fetchSemanticsNodes().isNotEmpty())
        shot("android-bedienungshilfe")
    }

    @Test
    fun ausschnittSpeichern() {
        val ui = PlayerUiState().apply {
            title = "Konzert Mitschnitt"
            duration = 5_400_000
            position = 1_234_000
            dialog = PlayerDialog.MENU
        }
        rule.setContent {
            FluxTheme { Box(Modifier.fillMaxSize().background(Color(0xFF203040))) { PlayerOverlay(ui, actions) } }
        }
        rule.waitForIdle()
        assertTrue("Kachel im Schnellmenü", rule.onAllNodesWithText("Ausschnitt").fetchSemanticsNodes().isNotEmpty())
        rule.runOnIdle {
            ui.dialog = PlayerDialog.CLIP
            ui.clipStart = 1_234_000
            ui.clipEnd = 1_264_000
            ui.clipInfo = "MP4 · H.264 · AAC"
            ui.clipNotes = listOf("Tonspur AC-3 lässt sich ohne Umwandeln nicht übernehmen – es wird die AAC-Tonspur (Englisch) gespeichert.")
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Länge: 00:30").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Format: MP4 · H.264 · AAC (unverändert übernommen)").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Speichern").fetchSemanticsNodes().isNotEmpty())
        shot("android-ausschnitt-speichern", dialog = true)
        rule.runOnIdle { ui.clipProgress = 0.42f }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Speichere … 42 %").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Abbrechen").fetchSemanticsNodes().isNotEmpty())
        rule.runOnIdle {
            ui.clipProgress = null
            ui.clipDone = "Gespeichert unter Filme/FluxPlayer:\nKonzert Mitschnitt (20.34–21.04).mp4"
            ui.clipCanShare = true
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Teilen").fetchSemanticsNodes().isNotEmpty())
    }
}
