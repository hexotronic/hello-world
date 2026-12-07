package com.hexotronic.fluxplayer

import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onAllNodesWithText
import androidx.media3.common.C
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.player.AudioEffects
import com.hexotronic.fluxplayer.render.RenderStats
import com.hexotronic.fluxplayer.ui.player.FeedbackKind
import com.hexotronic.fluxplayer.ui.player.GestureFeedback
import com.hexotronic.fluxplayer.ui.player.PlayerActions
import com.hexotronic.fluxplayer.ui.player.PlayerDialog
import com.hexotronic.fluxplayer.ui.player.PlayerOverlay
import com.hexotronic.fluxplayer.ui.player.PlayerUiState
import com.hexotronic.fluxplayer.ui.player.TrackOption
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerOverlayTest {

    @get:Rule
    val rule = createComposeRule()

    private val effects = AudioEffects(Prefs(ApplicationProvider.getApplicationContext()))

    private val actions = object : PlayerActions {
        override fun userInteracted() {}
        override fun togglePlay() {}
        override fun seekBy(ms: Long) {}
        override fun scrubStart() {}
        override fun scrub(ms: Long) {}
        override fun scrubEnd(ms: Long) {}
        override fun next() {}
        override fun previous() {}
        override fun close() {}
        override fun toggleLock() {}
        override fun tracks(type: Int): List<TrackOption> = when (type) {
            C.TRACK_TYPE_AUDIO -> listOf(TrackOption("Deutsch", "AAC · Stereo", true, null), TrackOption("Englisch", "Dolby Digital · 5.1", false, null))
            C.TRACK_TYPE_TEXT -> listOf(TrackOption("Deutsch", "SRT", false, null))
            else -> listOf(TrackOption("1080p", "1920×1080", true, null))
        }
        override fun selectTrack(type: Int, option: TrackOption?) {}
        override fun autoTrack(type: Int) {}
        override fun loadSubtitleFile() {}
        override fun setSubtitleDelay(ms: Long) {}
        override fun setSubtitleScale(scale: Float) {}
        override fun setSpeed(speed: Float) {}
        override fun setFrameGenMode(mode: FrameGenMode) {}
        override fun setFrameGenQuality(quality: FrameGenQuality) {}
        override fun setFrameGenFps(fps: Int) {}
        override fun setShowStats(enabled: Boolean) {}
        override fun setSlowMoBoost(enabled: Boolean) {}
        override fun setUpscaler(mode: UpscalerMode) {}
        override fun setSharpness(value: Float) {}
        override fun setUpscaleFactor(factor: Float) {}
        override fun setUpscalerEnabled(enabled: Boolean) {}
        override fun setUpscalerAuto(auto: Boolean) {}
        override fun setArtifactMask(level: Int) {}
        override fun setDeinterlace(on: Boolean) {}
        override fun setUpscaleContent(type: String) {}
        override fun setUpscaleAiFilm(on: Boolean) {}
        override fun setZoomUpscale(enabled: Boolean) {}
        override fun setRenderScale(percent: Int) {}
        override fun setDownscaleToDisplay(enabled: Boolean) {}
        override fun loadCustomUpscaler() {}
        override fun selectCustomUpscaler(name: String) {}
        override fun deleteCustomUpscaler(name: String) {}
        override fun downloadUpscaler(id: String) {}
        override fun downloadUpscalerFromUrl(url: String) {}
        override fun openWebsite(url: String) {}
        override fun castTo(deviceId: String) {}
        override fun pairAndCast(deviceId: String, code: String) {}
        override fun remoteControl(action: String, positionMs: Long) {}
        override fun endRemote(takeBack: Boolean) {}
        override fun startMirror(deviceId: String) {}
        override fun stopMirror() {}
        override fun setAspect(mode: AspectMode) {}
        override fun setCustomAspect(ratio: Float) {}
        override fun setCustomMotion(params: com.hexotronic.fluxplayer.data.MotionParams) {}
        override fun setZoomPercent(percent: Int) {}
        override fun resetZoom() {}
        override fun setAdjustments(values: FloatArray) {}
        override fun audioEffects(): AudioEffects = effects
        override fun setBoost(percent: Int) {}
        override fun setSleepTimer(minutes: Int) {}
        override fun cycleRepeat() {}
        override fun toggleShuffle() {}
        override fun abRepeat() {}
        override fun snapshot() {}
        override fun enterPip() {}
        override fun setOrientation(mode: OrientationMode) {}
        override fun toggleBackground() {}
        override fun setDecoder(pref: DecoderPreference) {}
        override fun playIndex(index: Int) {}
        override fun retry() {}
        override fun chooseCandidate(entry: MediaEntry) {}
        override fun dismissChoices() {}
        override fun mediaInfo(): List<Pair<String, String>> = listOf("Allgemein" to "", "Titel" to "Test")
        override fun toggleRemainingTime() {}
        override fun frameStep(dir: Int) { steps += dir }
        override fun setNightMode(on: Boolean) { night = on }
        override fun seekTo(ms: Long) { calls += "seek:$ms" }
        override fun chapterNav(dir: Int) { calls += "chapter:$dir" }
        override fun skipChapter() { calls += "skip" }
        override fun addBookmark() { calls += "bm-add" }
        override fun removeBookmark(ms: Long) { calls += "bm-del:$ms" }
        override fun renameBookmark(ms: Long, name: String) { calls += "bm-name:$ms:$name" }
        override fun resumeChoice(fromStart: Boolean) { calls += "resume:$fromStart" }
        override fun openDialog(dialog: PlayerDialog?) { dialogs += dialog }
        override fun upNextGo() { calls += "upnext-go" }
        override fun upNextCancel() { calls += "upnext-cancel" }
        override fun selectQuality(option: com.hexotronic.fluxplayer.ui.player.QualityOption?) { calls += "quality:${option?.label}" }
    }
    private var steps = 0
    private var night = false
    private val calls = mutableListOf<String>()
    private val dialogs = mutableListOf<PlayerDialog?>()

    @Test
    fun upNextCountdownCard() {
        val ui = PlayerUiState().apply { title = "Folge 1"; duration = 1_500_000; controlsVisible = false }
        rule.setContent { FluxTheme { PlayerOverlay(ui, actions) } }
        rule.waitForIdle()
        rule.onNodeWithTag("upnext").assertDoesNotExist()
        rule.runOnIdle { ui.upNext = com.hexotronic.fluxplayer.ui.player.UpNextCard("Folge 2 – Die Rückkehr", 7, 0.3f) }
        rule.waitForIdle()
        rule.onNodeWithText("Nächstes Video in 7 s").assertExists()
        rule.onNodeWithText("Folge 2 – Die Rückkehr").assertExists()
        rule.onNodeWithText("Jetzt ansehen").performClick()
        rule.onNodeWithText("Abbrechen").performClick()
        rule.runOnIdle { assertEquals(listOf("upnext-go", "upnext-cancel"), calls.toList()); calls.clear() }
    }

    @Test
    fun qualityChipAndDialog() {
        fun q(label: String, detail: String?, height: Int, key: Any?) = com.hexotronic.fluxplayer.ui.player.QualityOption(label, detail, height, key)
        val ui = PlayerUiState().apply {
            title = "Stream"
            duration = 600_000
            controlsVisible = true
        }
        rule.setContent { FluxTheme { PlayerOverlay(ui, actions) } }
        rule.waitForIdle()
        // nur eine Stufe -> kein Knopf
        rule.onNodeWithTag("quality-chip").assertDoesNotExist()
        rule.runOnIdle {
            ui.qualities = listOf(q("1080p60", "5,2 Mbit/s", 1080, 0), q("720p", "2,1 Mbit/s", 720, 1), q("480p", null, 480, 2))
            ui.qualityAuto = true
            ui.qualityNow = 720
        }
        rule.waitForIdle()
        rule.onNodeWithTag("quality-chip").assertExists()
        rule.onNodeWithText("Auto · 720p").performClick()
        rule.runOnIdle { assertEquals(listOf(PlayerDialog.QUALITY), dialogs.toList()); ui.dialog = PlayerDialog.QUALITY }
        rule.waitForIdle()
        rule.onNodeWithText("Passt sich der Verbindung an – gerade 720p").assertExists()
        rule.onNodeWithText("5,2 Mbit/s").assertExists()
        rule.onNodeWithText("480p").performClick()
        rule.runOnIdle { assertEquals(listOf("quality:480p"), calls.toList()); calls.clear() }
        // feste Stufe: Knopf zeigt sie
        rule.runOnIdle { ui.dialog = null; ui.qualityAuto = false; ui.qualitySelected = 0; ui.qualityNow = 1080 }
        rule.waitForIdle()
        rule.onNodeWithText("1080p").assertExists()
        rule.onNodeWithText("Auto", substring = true).assertDoesNotExist()
        // Fassungen einer Webseite: kein „Automatisch“
        rule.runOnIdle {
            ui.qualities = listOf(
                q("2160p (4K)", "MP4", 2160, MediaEntry("https://x/film_4k.mp4", "Film")),
                q("Andere Quelle (M3U8)", null, 0, MediaEntry("https://x/master.m3u8", "Film"))
            )
            ui.qualitySelected = 1
            ui.dialog = PlayerDialog.QUALITY
        }
        rule.waitForIdle()
        rule.onNodeWithText("Automatisch").assertDoesNotExist()
        rule.onNodeWithText("2160p (4K)").performClick()
        rule.runOnIdle { assertEquals(listOf("quality:2160p (4K)"), calls.toList()); calls.clear(); ui.dialog = null; ui.qualitySelected = 0 }
        rule.waitForIdle()
        rule.onNodeWithText("4K").assertExists()
    }

    @Test
    fun chaptersSkipBookmarksAndResume() {
        val ui = PlayerUiState().apply {
            title = "Serie S01E01"
            duration = 1_500_000
            position = 30_000
            playlist = listOf("Folge 1", "Folge 2")
            chapters = listOf(
                com.hexotronic.fluxplayer.player.Chapter(0, 90_000, "Vorspann"),
                com.hexotronic.fluxplayer.player.Chapter(90_000, 1_400_000, "Teil 1"),
                com.hexotronic.fluxplayer.player.Chapter(1_400_000, 1_500_000, "Abspann")
            )
            chapterIndex = 0
            skip = com.hexotronic.fluxplayer.player.ChapterReader.Skip.INTRO
            bookmarks = listOf(com.hexotronic.fluxplayer.data.Bookmark(600_000, "Lieblingsszene"))
            resumedAt = 754_000
        }
        rule.setContent { FluxTheme { PlayerOverlay(ui, actions) } }
        rule.waitForIdle()
        // aktuelles Kapitel in der Zusatzzeile, Knopf „Intro überspringen“, Hinweis „Fortgesetzt“
        assertTrue(rule.onAllNodesWithText("Vorspann", substring = true).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("Intro überspringen").performClick()
        rule.onNodeWithText("Fortgesetzt bei 12:34").assertExists()
        rule.onNodeWithText("Von vorne").performClick()
        rule.runOnIdle { assertEquals(listOf("skip", "resume:true"), calls.toList()) }
        // Abspann mit nächster Folge -> „Nächstes Video“; auch bei ausgeblendeter Bedienung sichtbar
        rule.runOnIdle {
            ui.skip = com.hexotronic.fluxplayer.player.ChapterReader.Skip.CREDITS
            ui.chapterIndex = 2
            ui.controlsVisible = false
            ui.resumedAt = null
        }
        rule.waitForIdle()
        rule.onNodeWithText("Nächstes Video").assertExists()
        assertTrue(rule.onAllNodesWithText("Fortgesetzt", substring = true).fetchSemanticsNodes().isEmpty())
        rule.runOnIdle { ui.playlist = listOf("Folge 2"); ui.controlsVisible = true }
        rule.waitForIdle()
        rule.onNodeWithText("Abspann überspringen").assertExists()
        // Kapitel-Liste: Sprung und vor/zurück
        rule.onNodeWithContentDescription("Kapitel").performClick()
        rule.runOnIdle { ui.dialog = PlayerDialog.CHAPTERS }
        rule.waitForIdle()
        rule.onNodeWithText("Kapitel (3)").assertExists()
        rule.onNodeWithText("Teil 1").performClick()
        rule.onNodeWithText("‹ Vorheriges").performClick()
        rule.runOnIdle { assertEquals(listOf("seek:90000", "chapter:-1"), calls.drop(2)) }
        // Schnellmenü: Kacheln Kapitel und Lesezeichen
        rule.runOnIdle { ui.dialog = PlayerDialog.MENU }
        rule.waitForIdle()
        rule.onNodeWithText("Lesezeichen").performScrollTo().assertExists()
        rule.onNodeWithText("Kapitel").performScrollTo().assertExists()
        // Lesezeichen: setzen, umbenennen, löschen, springen
        rule.runOnIdle { ui.dialog = PlayerDialog.BOOKMARKS; calls.clear() }
        rule.waitForIdle()
        rule.onNodeWithText("Hier setzen", substring = true).performClick()
        rule.onNodeWithContentDescription("Umbenennen").performClick()
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextReplacement("Showdown")
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithContentDescription("Löschen").performClick()
        rule.onNodeWithText("Lieblingsszene").performClick()
        rule.runOnIdle { assertEquals(listOf("bm-add", "bm-name:600000:Showdown", "bm-del:600000", "seek:600000"), calls.toList()) }
        rule.runOnIdle { ui.dialog = null; ui.bookmarks = emptyList(); ui.dialog = PlayerDialog.BOOKMARKS }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Markiere Lieblingsszenen", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun everyDialogAndOverlayStateRenders() {
        val ui = PlayerUiState().apply {
            title = "Testvideo"
            duration = 600_000
            position = 120_000
            playlist = List(30) { "Titel $it" }
            stats = RenderStats(23.98f, 120f, 80, "Bewegung (bidirektional)", 1920, 1080, 960, 540, true, "Ultra (Zeitlupe)", true, true, "Kantenadaptiv", 1.33f, 900)
            showStats = true
            subtitleDelaySupported = true
            abStart = 1000
            speed = 0.05f
            slowMoMuted = true
            upscaleInfo = "854×480 → 1708×960 (×2,00)"
            upscaler = UpscalerMode.AI_M
            customUpscalers = listOf("FSRCNNX_x2_8-0-4-1.glsl")
            customUpscaler = "FSRCNNX_x2_8-0-4-1.glsl"
        }
        rule.setContent { FluxTheme { PlayerOverlay(ui, actions) } }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Testvideo").fetchSemanticsNodes().isNotEmpty())
        // Zusatzzeile oben, Bild-für-Bild in der Pause
        assertTrue(rule.onAllNodesWithText("1 von 30", substring = true).fetchSemanticsNodes().isNotEmpty())
        rule.onNodeWithText("Bild vor ›").performClick()
        rule.onNodeWithText("‹ Bild zurück").performClick()
        rule.onNodeWithText("Bild vor ›").performClick()
        rule.runOnIdle { assertEquals(1, steps) }
        rule.runOnIdle { ui.isPlaying = true }
        rule.waitForIdle()
        assertTrue("Bild-für-Bild nur in der Pause", rule.onAllNodesWithText("Bild vor ›").fetchSemanticsNodes().isEmpty())
        rule.runOnIdle { ui.isPlaying = false }

        for (d in PlayerDialog.entries) {
            rule.runOnIdle { ui.dialog = d }
            rule.waitForIdle()
            assertTrue("Dialog $d", rule.onAllNodesWithText("Fertig").fetchSemanticsNodes().isNotEmpty())
            if (d == PlayerDialog.MENU) {
                for (g in listOf("Wiedergabe", "Ton & Untertitel", "Bild", "Mehr", "Bildschirmfoto", "A-B-Schleife")) {
                    assertTrue("Menü: $g", rule.onAllNodesWithText(g).fetchSemanticsNodes().isNotEmpty())
                }
            }
            if (d == PlayerDialog.EQUALIZER) {
                rule.onNodeWithText("Nachtmodus (Dynamik angleichen)").performScrollTo().performClick()
                rule.runOnIdle { assertTrue(night) }
            }
            if (d == PlayerDialog.FRAME_GEN) {
                assertTrue(rule.onAllNodesWithText("Bewegung Pro").fetchSemanticsNodes().isNotEmpty())
            }
            if (d == PlayerDialog.CAST) {
                assertTrue(rule.onAllNodesWithText("Keine Geräte gefunden", substring = true).fetchSemanticsNodes().isNotEmpty())
                // Live spiegeln: direkt „Ganzer Bildschirm“ wählbar, Steuerung standardmäßig an
                rule.onNodeWithText("📱 Ganzer Bildschirm").performScrollTo().performClick()
                rule.waitForIdle()
                assertTrue(rule.onAllNodesWithText("Steuerung erlauben").fetchSemanticsNodes().isNotEmpty())
                assertTrue(com.hexotronic.fluxplayer.data.Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext()).shareAllowControl)
                assertEquals("screen", com.hexotronic.fluxplayer.data.Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext()).mirrorTarget)
                rule.onNodeWithText("▶ Nur Player-Bild").performScrollTo().performClick()
                rule.waitForIdle()
                assertTrue(rule.onAllNodesWithText("Zeigt das fertige Bild", substring = true).fetchSemanticsNodes().isNotEmpty())
            }
            if (d == PlayerDialog.UPSCALER_CATALOG) {
                assertTrue(rule.onAllNodesWithText("RAVU-Lite AR (r4)").fetchSemanticsNodes().isNotEmpty())
                assertTrue(rule.onAllNodesWithText("Von einer Webseite laden").fetchSemanticsNodes().isNotEmpty())
            }
        }
        rule.runOnIdle {
            ui.remote = com.hexotronic.fluxplayer.ui.player.RemoteState("pc", "Wohnzimmer-PC", "playing", "Film", 60_000, 600_000)
            ui.dialog = PlayerDialog.CAST
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Läuft auf Wohnzimmer-PC").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Hier weiterschauen").fetchSemanticsNodes().isNotEmpty())
        rule.runOnIdle { ui.remote = null }
        // Upscaler-Dialog in beiden Varianten und ausgeschaltet
        for ((auto, on) in listOf(true to true, false to true, false to false)) {
            rule.runOnIdle {
                ui.upscalerAuto = auto
                ui.upscalerEnabled = on
                ui.dialog = PlayerDialog.UPSCALER
            }
            rule.waitForIdle()
            assertTrue(rule.onAllNodesWithText("Selbst bestimmen").fetchSemanticsNodes().isNotEmpty())
            val manualVisible = rule.onAllNodesWithText("Hochrechnen auf").fetchSemanticsNodes().isNotEmpty()
            assertTrue("Manuelle Optionen nur bei „Selbst bestimmen“", manualVisible == !auto)
            assertTrue(rule.onAllNodesWithText("Zoom-Ausschnitt hochrechnen").fetchSemanticsNodes().isNotEmpty())
            assertTrue(rule.onAllNodesWithText("75 %").fetchSemanticsNodes().isNotEmpty())
        }
        rule.runOnIdle {
            ui.dialog = null
            ui.feedback = GestureFeedback(FeedbackKind.VOLUME, "150 % (Boost)", 1.5f)
            ui.loadingMessage = "Adresse wird analysiert…"
            ui.error = "Testfehler"
            ui.choices = listOf(MediaEntry("https://a/b.m3u8", "HLS-Stream · b.m3u8"))
            ui.isLive = true
            ui.seekable = false
        }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Testfehler").fetchSemanticsNodes().isNotEmpty())
        rule.runOnIdle {
            ui.choices = null
            ui.locked = true
        }
        rule.waitForIdle()
    }
}
