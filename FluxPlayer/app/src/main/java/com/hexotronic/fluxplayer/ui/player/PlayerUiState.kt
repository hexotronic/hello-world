package com.hexotronic.fluxplayer.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.player.AudioEffects
import com.hexotronic.fluxplayer.render.RenderStats

enum class PlayerDialog {
    MENU, AUDIO, SUBTITLES, VIDEO_QUALITY, QUALITY, SPEED, FRAME_GEN, UPSCALER, UPSCALER_CATALOG, CAST, ZOOM, ADJUST, EQUALIZER,
    SLEEP, PLAYLIST, INFO, DECODER, ORIENTATION, CHAPTERS, BOOKMARKS, CLIP, PARTY
}

enum class FeedbackKind { SEEK_FORWARD, SEEK_BACK, BRIGHTNESS, VOLUME, ZOOM, SPEED, INFO }

/** Wiedergabe auf einem anderen Gerät (FluxLink), gesteuert von hier. */
data class RemoteState(
    val deviceId: String,
    val deviceName: String,
    val state: String,
    val title: String,
    val position: Long,
    val duration: Long
)

data class GestureFeedback(val kind: FeedbackKind, val text: String, val progress: Float? = null)

/** Qualitätsstufe für die Schnellwahl. [key]: Spur (TrackGroup + Index) oder andere Fassung (MediaEntry). */
data class QualityOption(val label: String, val detail: String?, val height: Int, val key: Any?)

/** Eine wählbare Spur. [key] ist für die Activity bestimmt (TrackGroup + Index). */
data class TrackOption(val label: String, val detail: String, val selected: Boolean, val key: Any?)

/** Beobachtbarer Zustand des Player-Bildschirms (Compose). */
class PlayerUiState {
    var title by mutableStateOf("")
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var bufferedPosition by mutableLongStateOf(0L)
    var seekable by mutableStateOf(true)
    var isLive by mutableStateOf(false)
    var controlsVisible by mutableStateOf(true)
    var locked by mutableStateOf(false)
    var feedback by mutableStateOf<GestureFeedback?>(null)
    var speed by mutableFloatStateOf(1f)
    var repeatMode by mutableIntStateOf(0)
    var shuffle by mutableStateOf(false)
    var aspect by mutableStateOf(AspectMode.FIT)
    var zoomPercent by mutableIntStateOf(100)
    var frameGenMode by mutableStateOf(FrameGenMode.MOTION)
    var frameGenQuality by mutableStateOf(FrameGenQuality.BALANCED)
    var highRefresh by mutableStateOf(true)
    var slowMoBoost by mutableStateOf(true)
    var artifactMask by mutableIntStateOf(1)
    var deinterlace by mutableStateOf(true)
    var upscaler by mutableStateOf(UpscalerMode.EDGE)
    var sharpness by mutableFloatStateOf(0.3f)
    /** 0 = automatisch, sonst frei gewählter Faktor. */
    var upscaleFactor by mutableFloatStateOf(0f)
    var customMotion by mutableStateOf(FrameGenQuality.CUSTOM.params)
    var customAspect by mutableFloatStateOf(2.39f)
    var longPressSpeed by mutableFloatStateOf(2f)
    var controlsScrim by mutableIntStateOf(60)
    var upscalerEnabled by mutableStateOf(true)
    var upscalerAuto by mutableStateOf(true)
    /** Inhalt für die Automatik: "auto", "film", "anime". */
    var upscaleContent by mutableStateOf("auto")
    var upscaleAiFilm by mutableStateOf(true)
    var zoomUpscale by mutableStateOf(true)
    var renderScale by mutableIntStateOf(100)
    var downscaleToDisplay by mutableStateOf(true)
    var customUpscalers by mutableStateOf<List<String>>(emptyList())
    var customUpscaler by mutableStateOf<String?>(null)
    /** Laufende Upscaler-Downloads (Katalog-ID bzw. CATALOG_URL_KEY -> Fortschritt). */
    var catalogProgress by mutableStateOf<Map<String, Float>>(emptyMap())
    var catalogMessage by mutableStateOf<String?>(null)
    /** Läuft gerade auf einem anderen Gerät (Fernbedienung). */
    var remote by mutableStateOf<RemoteState?>(null)
    var castMessage by mutableStateOf<String?>(null)
    var castBusy by mutableStateOf(false)
    var upscaleInfo by mutableStateOf("")
    var slowMoMuted by mutableStateOf(false)
    var displayHz by mutableFloatStateOf(60f)
    var displayMaxHz by mutableFloatStateOf(60f)
    /** vom Player angeforderte Bildwiederholrate (0 = System entscheidet) */
    var displayWantHz by mutableFloatStateOf(0f)
    /** alle Raten, die das System dieser App anbietet (für die Statistik) */
    var displayRates by mutableStateOf("")
    /** -1 = System, 0 = Display-Maximum, sonst fps. */
    var frameGenFps by mutableIntStateOf(0)
    var stats by mutableStateOf<RenderStats?>(null)
    var showStats by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** Fehlerkarte bietet „Mit VLC-Engine abspielen“ an */
    var errorVlc by mutableStateOf(false)
    /** Qualitätsstufen (≥ 2 = Knopf in der Steuerleiste), absteigend */
    var qualities by mutableStateOf<List<QualityOption>>(emptyList())
    /** Automatisch (Stream passt sich an) statt fester Stufe */
    var qualityAuto by mutableStateOf(true)
    /** gewählte feste Stufe (Index in [qualities]), -1 = Automatisch */
    var qualitySelected by mutableIntStateOf(-1)
    /** gerade laufende Höhe (für „Auto · 720p“) */
    var qualityNow by mutableIntStateOf(0)
    /** VPN-Anzeige oben („VPN · Tailscale“ / „Kein VPN“), null = ausgeblendet */
    var vpnBadge by mutableStateOf<String?>(null)
    var vpnOn by mutableStateOf(false)
    /** „Web-Videos nur mit VPN“: Video wartet auf das VPN (Hinweistext), null = nicht gesperrt */
    var vpnWait by mutableStateOf<String?>(null)
    var loadingMessage by mutableStateOf<String?>(null)
    var choices by mutableStateOf<List<MediaEntry>?>(null)
    var choicesTitle by mutableStateOf<String?>(null)
    var dialog by mutableStateOf<PlayerDialog?>(null)
    var abStart by mutableStateOf<Long?>(null)
    var abEnd by mutableStateOf<Long?>(null)
    var sleepEndsAt by mutableStateOf<Long?>(null)
    var sleepAtEnd by mutableStateOf(false)
    var inPip by mutableStateOf(false)
    var playlist by mutableStateOf<List<String>>(emptyList())
    var currentIndex by mutableIntStateOf(0)
    var decoderName by mutableStateOf<String?>(null)
    var audioDecoderName by mutableStateOf<String?>(null)
    var decoder by mutableStateOf(DecoderPreference.AUTO)
    var tracksVersion by mutableIntStateOf(0)
    var showRemaining by mutableStateOf(false)
    var subtitleDelayMs by mutableLongStateOf(0L)
    var subtitleDelaySupported by mutableStateOf(false)
    var subtitleScale by mutableFloatStateOf(1f)
    var backgroundPlayback by mutableStateOf(false)
    var orientation by mutableStateOf(OrientationMode.AUTO)
    var adjustments by mutableStateOf(floatArrayOf(0f, 1f, 1f, 1f))
    var boostPercent by mutableIntStateOf(100)
    var videoSize by mutableStateOf("")
    var seekStepSeconds by mutableIntStateOf(10)
    var hasVideo by mutableStateOf(true)
    /** Vorschaubild über der Zeitleiste beim Ziehen (nur lokale Dateien) */
    var previewImage by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    var previewMs by mutableLongStateOf(-1L)
    var nightMode by mutableStateOf(false)
    var normalize by mutableStateOf(false)
    /** Dialog verstärken: off, light, strong */
    var dialogBoost by mutableStateOf("off")
    /** Ton-Versatz (ms, positiv = Ton später) für das aktuelle Ausgabegerät */
    var audioDelay by mutableIntStateOf(0)
    var audioDevice by mutableStateOf("")
    var audioDelayOwn by mutableStateOf(false)
    /** Kapitel der Datei (MKV/MP4), aktuelles Kapitel und ob „Intro/Abspann überspringen“ gezeigt wird */
    var chapters by mutableStateOf<List<com.hexotronic.fluxplayer.player.Chapter>>(emptyList())
    var chapterIndex by mutableIntStateOf(-1)
    var skip by mutableStateOf<com.hexotronic.fluxplayer.player.ChapterReader.Skip?>(null)
    /** Countdown „Nächstes Video in … s“ (null = keiner) */
    var upNext by mutableStateOf<UpNextCard?>(null)
    var bookmarks by mutableStateOf<List<com.hexotronic.fluxplayer.data.Bookmark>>(emptyList())
    /** Vorschaubilder der Lesezeichen (ms -> Bild) */
    var bookmarkThumbs by mutableStateOf<Map<Long, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap())
    /** Beim Öffnen fortgesetzt bei … (Hinweis mit „Von vorne“) */
    var resumedAt by mutableStateOf<Long?>(null)
    /** Ausschnitt speichern: Von/Bis (ms), nur Ton, Format-Vorschau, Hinweise, Fortschritt, Ergebnis */
    var clipStart by mutableLongStateOf(0L)
    var clipEnd by mutableLongStateOf(0L)
    var clipAudioOnly by mutableStateOf(false)
    var clipInfo by mutableStateOf<String?>(null)
    var clipNotes by mutableStateOf<List<String>>(emptyList())
    var clipError by mutableStateOf<String?>(null)
    var clipProgress by mutableStateOf<Float?>(null)
    var clipDone by mutableStateOf<String?>(null)
    var clipCanShare by mutableStateOf(false)
}

/** Aktionen, die das Overlay auslösen kann (implementiert von der PlayerActivity). */
interface PlayerActions {
    fun userInteracted()
    fun togglePlay()
    fun seekBy(ms: Long)
    fun scrubStart()
    fun scrub(ms: Long)
    fun scrubEnd(ms: Long)
    fun next()
    fun previous()
    fun close()
    fun toggleLock()
    fun openDialog(dialog: PlayerDialog?)

    fun tracks(type: Int): List<TrackOption>
    fun selectTrack(type: Int, option: TrackOption?)
    fun autoTrack(type: Int)
    fun loadSubtitleFile()
    fun setSubtitleDelay(ms: Long)
    fun setSubtitleScale(scale: Float)

    fun setSpeed(speed: Float)
    fun setFrameGenMode(mode: FrameGenMode)
    fun setFrameGenQuality(quality: FrameGenQuality)
    fun setFrameGenFps(fps: Int)
    fun setCustomMotion(params: com.hexotronic.fluxplayer.data.MotionParams)
    fun setShowStats(enabled: Boolean)
    fun setSlowMoBoost(enabled: Boolean)
    fun setUpscaler(mode: UpscalerMode)
    fun setSharpness(value: Float)
    fun setUpscaleFactor(factor: Float)
    fun setUpscalerEnabled(enabled: Boolean)
    fun setUpscalerAuto(auto: Boolean)
    fun setArtifactMask(level: Int)
    fun setDeinterlace(on: Boolean)
    fun setUpscaleContent(type: String)
    fun setUpscaleAiFilm(on: Boolean)
    fun setZoomUpscale(enabled: Boolean)
    fun setRenderScale(percent: Int)
    fun setDownscaleToDisplay(enabled: Boolean)
    fun loadCustomUpscaler()
    fun selectCustomUpscaler(name: String)
    fun deleteCustomUpscaler(name: String)
    fun downloadUpscaler(id: String)
    fun downloadUpscalerFromUrl(url: String)
    fun openWebsite(url: String)
    fun castTo(deviceId: String)
    fun pairAndCast(deviceId: String, code: String)
    fun remoteControl(action: String, positionMs: Long = 0)
    fun endRemote(takeBack: Boolean)
    fun startMirror(deviceId: String)
    fun stopMirror()

    fun setAspect(mode: AspectMode)
    fun setCustomAspect(ratio: Float)
    fun setZoomPercent(percent: Int)
    fun resetZoom()
    fun setAdjustments(values: FloatArray)

    fun audioEffects(): AudioEffects
    fun setBoost(percent: Int)

    fun setSleepTimer(minutes: Int)
    fun cycleRepeat()
    fun toggleShuffle()
    fun abRepeat()
    fun snapshot()
    fun enterPip()
    fun setOrientation(mode: OrientationMode)
    fun toggleBackground()
    fun setDecoder(pref: DecoderPreference)
    fun playIndex(index: Int)
    fun retry()
    fun chooseCandidate(entry: MediaEntry)
    fun dismissChoices()
    fun mediaInfo(): List<Pair<String, String>>
    fun toggleRemainingTime()
    /** Pausieren und ein Bild vor (+1) / zurück (−1) */
    fun frameStep(dir: Int)
    fun setNightMode(on: Boolean)
    fun setNormalize(on: Boolean) {}
    fun setDialog(level: String) {}
    fun setAudioDelay(ms: Int) {}
    fun resetAudioDelay() {}

    // Kapitel, Lesezeichen, Fortsetzen
    fun seekTo(ms: Long) {}
    fun chapterNav(dir: Int) {}
    fun skipChapter() {}
    fun addBookmark() {}
    fun removeBookmark(ms: Long) {}
    fun renameBookmark(ms: Long, name: String) {}
    /** Hinweis „Fortgesetzt bei …“: true = von vorne, false = nur ausblenden */
    fun resumeChoice(fromStart: Boolean) {}
    /** Countdown „Nächstes Video“: jetzt weiter bzw. für dieses Video abbrechen */
    fun upNextGo() {}
    fun upNextCancel() {}

    // Ausschnitt speichern (ohne Umwandeln)
    fun clipOpen() {}
    fun clipSet(startMs: Long, endMs: Long) {}
    fun clipAudioOnly(on: Boolean) {}
    fun clipSave() {}
    fun clipCancel() {}
    fun clipShare() {}

    // VPN
    /** Android-Einstellungen „VPN“ öffnen (VPN-App starten/verbinden) */
    fun openVpnSettings() {}

    // Formate
    /** Aktuelles Video mit der eingebauten VLC-Engine abspielen */
    fun openInVlc() {}

    /** Qualität wählen (null = Automatisch) */
    fun selectQuality(option: QualityOption?) {}

    // Gemeinsam schauen
    /** Runde mit dem aktuellen Video starten */
    fun partyStart() {}
    /** Einladung annehmen und das Video der Runde abspielen */
    fun partyJoin(text: String) {}
    /** Gastgeber: Runde beenden; Gast: verlassen */
    fun partyLeave() {}
    fun partyFeedback(text: String) {}
}

/** Countdown-Karte: Titel des nächsten Videos, verbleibende Sekunden, Fortschritt 0…1 */
data class UpNextCard(val title: String, val seconds: Int, val progress: Float)
