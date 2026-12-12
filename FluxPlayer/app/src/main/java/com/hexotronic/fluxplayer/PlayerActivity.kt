package com.hexotronic.fluxplayer

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Rational
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format as MediaFormat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.google.common.util.concurrent.ListenableFuture
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.FileState
import com.hexotronic.fluxplayer.data.Bookmark
import com.hexotronic.fluxplayer.data.FileStateStore
import com.hexotronic.fluxplayer.player.ChapterReader
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.TrackKey
import com.hexotronic.fluxplayer.player.SeekPreview
import androidx.compose.ui.graphics.asImageBitmap
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.MediaRepository
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.PlaylistHandoff
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.net.StreamResolver
import com.hexotronic.fluxplayer.player.AudioEffects
import com.hexotronic.fluxplayer.player.HeaderStore
import com.hexotronic.fluxplayer.player.PlaybackService
import com.hexotronic.fluxplayer.player.ClipExport
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.render.FrameGenRenderer
import com.hexotronic.fluxplayer.render.RenderStats
import com.hexotronic.fluxplayer.render.VideoSurfaceView
import com.hexotronic.fluxplayer.render.ZoomState
import com.hexotronic.fluxplayer.ui.player.FeedbackKind
import com.hexotronic.fluxplayer.ui.player.GestureFeedback
import com.hexotronic.fluxplayer.ui.player.PlayerActions
import com.hexotronic.fluxplayer.ui.player.PlayerDialog
import com.hexotronic.fluxplayer.ui.player.RemoteState
import com.hexotronic.fluxplayer.ui.player.PlayerOverlay
import com.hexotronic.fluxplayer.ui.player.PlayerUiState
import com.hexotronic.fluxplayer.ui.player.QualityOption
import com.hexotronic.fluxplayer.ui.player.TrackOption
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import com.hexotronic.fluxplayer.util.Format
import io.github.anilbeesetti.nextlib.media3ext.renderer.OffsetRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.hexotronic.fluxplayer.net.isVpnBlocked
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity(),
    VideoSurfaceView.GestureListener,
    FrameGenRenderer.Listener,
    PlayerActions {

    companion object {
        /** Hinweis auf die automatische Direktanzeige nur einmal je App-Start */
        @Volatile private var directNoticeShown = false
        /** Hinweis „System begrenzt die Bildwiederholrate“ nur einmal je App-Start */
        @Volatile private var refreshNoticeShown = false
        private const val EXTRA_URL = "flux.url"
        private const val EXTRA_HEADER_KEYS = "flux.hk"
        private const val EXTRA_HEADER_VALUES = "flux.hv"
        private const val EXTRA_HANDOFF = "flux.handoff"
        private const val EXTRA_TITLE = "flux.title"
        private const val EXTRA_START_MS = "flux.start"
        private const val EXTRA_HISTORY = "flux.history"
        private const val EXTRA_PARTY = "flux.party"
        private const val TAG = "FluxPlayer"
        private const val MIN_SPEED = 0.05f
        private const val MAX_SPEED = 8f
        private const val SLOWMO_AUDIO_LIMIT = 0.1f

        fun playEntries(context: Context, entries: List<MediaEntry>, index: Int) {
            PlaylistHandoff.put(entries, index)
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra(EXTRA_HANDOFF, true))
        }

        /** Intent für ein Video von einem anderen Gerät (FluxLink): Titel und Startposition. */
        fun urlIntent(context: Context, url: String, title: String, startMs: Long): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_START_MS, startMs)

        /** „Weiterschauen“ (Widget): Video aus dem Verlauf an der gespeicherten Stelle fortsetzen */
        fun historyIntent(context: Context, uri: String, title: String, startMs: Long): Intent =
            Intent(context, PlayerActivity::class.java)
                .setAction("com.hexotronic.fluxplayer.CONTINUE")
                .setData(Uri.parse("flux-continue:" + Uri.encode(uri))) // je Video eigener Eintrag (PendingIntent)
                .putExtra(EXTRA_HISTORY, uri)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_START_MS, startMs)

        /** Video der Runde abspielen, der man gerade beigetreten ist (Gemeinsam schauen) */
        fun playParty(context: Context) {
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra(EXTRA_PARTY, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }

        fun playUrl(context: Context, url: String, headers: Map<String, String> = emptyMap()) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_HEADER_KEYS, headers.keys.toTypedArray())
                    .putExtra(EXTRA_HEADER_VALUES, headers.values.toTypedArray())
            )
        }
    }

    private lateinit var prefs: Prefs
    private lateinit var history: HistoryStore
    private lateinit var fileStates: FileStateStore
    private var seekPreview: SeekPreview? = null
    /** Kapitel/Lesezeichen gehören zu diesem Video (mediaId) */
    private var extrasFor: String? = null
    private var extrasJob: Job? = null
    private var resumeJob: Job? = null
    /** Für dieses Video wurden die gemerkten Spuren schon wiederhergestellt */
    private var restoredFor: String? = null
    private lateinit var player: ExoPlayer
    /** Gemeinsam schauen: Player ↔ Runde */
    private lateinit var party: com.hexotronic.fluxplayer.party.PartyBridge
    private lateinit var glView: VideoSurfaceView
    private lateinit var subtitleView: SubtitleView
    private lateinit var audioManager: AudioManager
    private lateinit var effects: AudioEffects
    @androidx.annotation.VisibleForTesting
    internal val ui = PlayerUiState()
    private val zoom = ZoomState()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var currentSurface: Surface? = null
    private var hideJob: Job? = null
    private var feedbackJob: Job? = null
    private var resolveJob: Job? = null
    private var lastResolve: Pair<String, Map<String, String>>? = null
    private var lastHistorySave = 0L

    // Gesten-Zustand
    private var swipeIgnored = false
    private var swipeStartPos = 0L
    private var swipeStartBrightness = 0.5f
    private var swipeStartVolume = 0
    private var seekTarget = -1L
    private var lastLiveSeek = 0L
    private var longPressActive = false
    private var audioMutedForSlowMo = false
    private var speedBeforeLongPress = 1f

    // Fehlerbehandlung
    private val triedFfmpegExtractor = HashSet<String>()
    private var triedSoftwareDecoder = false
    /** Formate dieses Eintrags schon geprüft (Bild/Ton dekodierbar?) */
    private var formatCheckedFor: String? = null
    /** Einträge, die schon an die VLC-Engine gingen (nach Fehlern nicht endlos hin und her) */
    private val vlcTried = HashSet<String>()
    /** Video läuft gerade in der VLC-Engine: Weiterschauen speichert dort, nicht hier */
    private var vlcHandoff = false
    /** Welches Format fehlt („Video im Format VC-1 …“) – für die VLC-Anzeige */
    private var formatReason: String? = null
    /** Mehrere Fassungen desselben Videos von einer Webseite (1080p/720p/… als eigene Dateien) */
    private var sourceVariants: List<MediaEntry> = emptyList()
    private val vlcLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> onVlcResult(r.resultCode, r.data) }
    private var keepPlayingInBackground = false

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addSubtitle(uri)
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val upscalerPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCustomUpscaler(uri)
    }

    private fun upscalerDir(): java.io.File = java.io.File(filesDir, "upscalers").apply { mkdirs() }

    private fun refreshCustomUpscalers() {
        ui.customUpscalers = upscalerDir().listFiles { f -> f.name.endsWith(".glsl") && f.isFile }
            ?.map { it.name }?.sorted() ?: emptyList()
        val sel = prefs.customUpscaler?.takeIf { it in ui.customUpscalers }
        ui.customUpscaler = sel
        glView.renderer.customModelPath = sel?.let { java.io.File(upscalerDir(), it).absolutePath }
        // Automatik: geladenes Realfilm-Modell (RAVU-Lite AR …) bei Filmen & Spielen
        glView.renderer.realModelPath = com.hexotronic.fluxplayer.data.UpscalerCatalog.autoRealFile(ui.customUpscalers)
            ?.let { java.io.File(upscalerDir(), it).absolutePath }
    }

    private fun importCustomUpscaler(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val name = MediaRepository.displayName(this@PlayerActivity, uri)
                    val bytes = contentResolver.openInputStream(uri)?.use { StreamResolver.readLimited(it, 4 * 1024 * 1024) }
                        ?: return@withContext "Datei konnte nicht gelesen werden."
                    val text = bytes.toString(Charsets.UTF_8)
                    com.hexotronic.fluxplayer.render.MpvHook.validate(text)?.let { return@withContext it }
                    val safe = name.replace(Regex("[^A-Za-z0-9._+-]"), "_").removeSuffix(".hook").let { if (it.endsWith(".glsl")) it else "$it.glsl" }
                    java.io.File(upscalerDir(), safe).writeText(text)
                    "OK:$safe"
                } catch (e: Exception) {
                    "Fehler beim Laden: ${e.message}"
                }
            }
            if (result.startsWith("OK:")) {
                val file = result.removePrefix("OK:")
                refreshCustomUpscalers()
                selectCustomUpscaler(file)
                showFeedback(FeedbackKind.INFO, "Upscaler geladen: $file", autoHideMs = 2500)
            } else {
                Toast.makeText(this@PlayerActivity, "Nicht geladen: $result", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            updateDisplayRate()
        }
    }

    // ============================================================================== Lebenszyklus

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        history = HistoryStore(this)
        fileStates = FileStateStore(this)
        effects = AudioEffects(prefs)
        ui.nightMode = prefs.nightMode
        ui.normalize = prefs.loudnessNormalize
        ui.dialogBoost = prefs.dialogLevel
        com.hexotronic.fluxplayer.player.AudioOutput.start(this)
        com.hexotronic.fluxplayer.player.AudioOutput.addListener(audioOutListener)
        syncAudioOut()
        seekPreview = SeekPreview(this) { ms, bmp ->
            ui.previewImage = bmp?.asImageBitmap()
            ui.previewMs = ms
        }
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC
        setupWindow()

        player = PlayerHolder.get(this)
        if (savedInstanceState == null) recoverClip()

        glView = VideoSurfaceView(this)
        glView.gestureListener = this
        glView.edgeMarginDp = prefs.edgeGuardDp
        glView.renderer.listener = this
        glView.renderer.renderPath = prefs.renderPath
        subtitleView = SubtitleView(this)
        val overlay = ComposeView(this).apply {
            setContent { FluxTheme { PlayerOverlay(ui, this@PlayerActivity) } }
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            val mp = ViewGroup.LayoutParams.MATCH_PARENT
            addView(glView, FrameLayout.LayoutParams(mp, mp))
            addView(subtitleView, FrameLayout.LayoutParams(mp, mp))
            addView(overlay, FrameLayout.LayoutParams(mp, mp))
        }
        setContentView(root)
        glView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            zoom.setViewSize(v.width.toFloat(), v.height.toFloat())
            applyRenderScale()
            applyZoom()
        }

        loadSettings()
        com.hexotronic.fluxplayer.lan.LanManager.ensureStarted(this)
        com.hexotronic.fluxplayer.lan.LanManager.controlHandler = lanControl
        com.hexotronic.fluxplayer.lan.LanManager.statusProvider = lanStatus
        player.addListener(playerListener)
        player.addAnalyticsListener(analyticsListener)
        com.hexotronic.fluxplayer.party.Party.loadPrefs(this)
        party = com.hexotronic.fluxplayer.party.PartyBridge(player, partyHost).also { it.attach() }
        effects.attach(player.audioSessionId)
        syncFromPlayer()
        connectSession()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, mainHandler)

        onBackPressedDispatcher.addCallback(this) {
            when {
                ui.dialog != null -> ui.dialog = null
                ui.locked -> showControls()
                else -> close()
            }
        }

        startTicker()
        // VPN-Status (Anzeige oben, „Web-Videos nur mit VPN“) – solange der Player offen ist, auch im Hintergrund
        com.hexotronic.fluxplayer.net.VpnMonitor.start(this)
        lifecycleScope.launch { com.hexotronic.fluxplayer.net.VpnMonitor.state.collect { onVpn(it) } }
        // VLC-Engine vorab laden (native Bibliothek), damit der Wechsel bei fremden Formaten ohne Ruckler klappt
        if (prefs.vlcFallback) lifecycleScope.launch(Dispatchers.IO) { com.hexotronic.fluxplayer.vlc.VlcSupport.available() }
        handleIntent(intent, fromCreate = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val hasContent = intent.data != null || intent.hasExtra(EXTRA_URL) || intent.getBooleanExtra(EXTRA_PARTY, false) ||
            intent.getBooleanExtra(EXTRA_HANDOFF, false) || intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
        if (hasContent) {
            setIntent(intent)
            saveHistory()
            handleIntent(intent, fromCreate = false)
        }
    }

    override fun onStart() {
        super.onStart()
        glView.onResume()
        glView.renderer.renderPath = prefs.renderPath
        keepPlayingInBackground = false
        party.foreground(true)
        currentSurface?.let { player.setVideoSurface(it) }
        hideSystemBars()
        updateDisplayRate()
    }

    override fun onStop() {
        super.onStop()
        saveHistory()
        val background = ui.backgroundPlayback && player.isPlaying && !isFinishing
        if (background) {
            keepPlayingInBackground = true
            player.clearVideoSurface()
        } else if (!isChangingConfigurations) {
            party.foreground(false) // Gast: nur hier anhalten, nicht für alle
            player.pause()
        }
        glView.onPause()
    }

    // Ausgabegerät gewechselt (z. B. Bluetooth-Kopfhörer verbunden): gemerkten Ton-Versatz anzeigen
    private val audioOutListener: () -> Unit = {
        runOnUiThread {
            val before = ui.audioDevice
            syncAudioOut()
            if (before.isNotEmpty() && before != ui.audioDevice && ui.audioDelay != 0) {
                showFeedback(FeedbackKind.VOLUME, "${ui.audioDevice}: Ton-Versatz ${if (ui.audioDelay > 0) "+" else ""}${ui.audioDelay} ms", autoHideMs = 2000)
            }
        }
    }

    private fun syncAudioOut() {
        val o = com.hexotronic.fluxplayer.player.AudioOutput
        ui.audioDevice = o.deviceKey
        ui.audioDelay = o.offsetMs
        ui.audioDelayOwn = o.hasOwn(prefs)
    }

    override fun onDestroy() {
        com.hexotronic.fluxplayer.player.AudioOutput.removeListener(audioOutListener)
        com.hexotronic.fluxplayer.net.VpnMonitor.stop()
        if (!isChangingConfigurations) clipCancelled = true
        // Spiegelung hängt am Renderer dieser Activity
        if (!isChangingConfigurations && com.hexotronic.fluxplayer.lan.LanManager.mirror != null) {
            Thread { com.hexotronic.fluxplayer.lan.LanManager.stopMirror() }.start()
        }
        if (com.hexotronic.fluxplayer.lan.LanManager.controlHandler === lanControl) com.hexotronic.fluxplayer.lan.LanManager.controlHandler = null
        if (com.hexotronic.fluxplayer.lan.LanManager.statusProvider === lanStatus) com.hexotronic.fluxplayer.lan.LanManager.statusProvider = null
        saveHistory()
        seekPreview?.release()
        seekPreview = null
        player.removeListener(playerListener)
        player.removeAnalyticsListener(analyticsListener)
        party.detach()
        if (!isChangingConfigurations) {
            // Runde hängt am Player: beim Schließen beenden bzw. verlassen
            val P = com.hexotronic.fluxplayer.party.Party
            if (P.isHost) P.end() else if (P.isGuest) P.leave()
        }
        val keep = isChangingConfigurations || (keepPlayingInBackground && player.isPlaying)
        currentSurface?.let { player.clearVideoSurface(it) }
        if (!keep) {
            player.stop()
            player.clearMediaItems()
            HeaderStore.headers = emptyMap()
        }
        glView.renderer.releaseSurface()
        if (!keep) effects.release()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        if (!keep) stopService(Intent(this, PlaybackService::class.java))
        try {
            (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && prefs.autoPip && player.isPlaying && ui.hasVideo) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        ui.inPip = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            ui.controlsVisible = false
            ui.dialog = null
            ui.feedback = null
        }
        applySubtitleStyle()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!ui.controlsVisible) {
                    togglePlay(); return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!ui.controlsVisible) {
                seekBy(-ui.seekStepSeconds * 1000L); return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!ui.controlsVisible) {
                seekBy(ui.seekStepSeconds * 1000L); return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (!ui.controlsVisible) {
                showControls(); return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ============================================================================== Einrichtung

    private fun setupWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun loadSettings() {
        ui.frameGenMode = prefs.frameGenMode
        ui.frameGenQuality = prefs.frameGenQuality
        ui.highRefresh = prefs.highRefreshRate
        ui.frameGenFps = prefs.frameGenFps
        ui.slowMoBoost = prefs.slowMoBoost
        ui.artifactMask = prefs.artifactMask
        ui.deinterlace = prefs.deinterlace
        ui.upscaler = prefs.upscaler
        ui.sharpness = prefs.sharpness
        ui.upscaleFactor = prefs.upscaleFactor
        ui.upscalerEnabled = prefs.upscalerEnabled
        ui.upscalerAuto = prefs.upscalerAuto
        ui.upscaleContent = prefs.upscaleContent
        ui.upscaleAiFilm = prefs.upscaleAiFilm
        ui.zoomUpscale = prefs.zoomUpscale
        ui.renderScale = prefs.renderScale
        ui.downscaleToDisplay = prefs.downscaleToDisplay
        ui.showStats = prefs.showStats
        ui.backgroundPlayback = prefs.backgroundPlayback
        ui.orientation = prefs.orientation
        ui.decoder = prefs.decoder
        ui.subtitleScale = prefs.subtitleScale
        ui.seekStepSeconds = prefs.seekStepSeconds
        ui.customMotion = prefs.customMotion
        ui.customAspect = prefs.customAspect
        ui.longPressSpeed = prefs.longPressSpeedValue
        ui.controlsScrim = prefs.controlsScrim
        zoom.customRatio = ui.customAspect
        zoom.setAspect(prefs.defaultAspect)
        val r = glView.renderer
        r.customMotion = ui.customMotion
        r.mode = ui.frameGenMode
        r.quality = ui.frameGenQuality
        r.statsEnabled = ui.showStats
        r.adjustments = ui.adjustments
        r.slowMoBoost = ui.slowMoBoost
        r.artifactMask = ui.artifactMask
        r.deinterlace = ui.deinterlace
        r.upscaler = if (ui.upscalerEnabled) ui.upscaler else UpscalerMode.OFF
        r.upscalerAuto = ui.upscalerAuto
        r.contentType = ui.upscaleContent
        r.aiForFilm = ui.upscaleAiFilm
        r.zoomUpscale = ui.zoomUpscale
        r.downscaleToDisplay = ui.downscaleToDisplay
        applyRenderScale()
        r.sharpness = ui.sharpness
        r.upscaleFactor = ui.upscaleFactor
        val appAssets = applicationContext.assets
        r.assetLoader = { path ->
            if (path.startsWith("file:")) java.io.File(path.removePrefix("file:")).readText()
            else appAssets.open(path).bufferedReader().use { it.readText() }
        }
        refreshCustomUpscalers()
        applyDisplayMode(ui.frameGenFps)
        applySubtitleStyle()
        applyZoom()
        if (ui.orientation != OrientationMode.AUTO) applyOrientation()
    }

    private fun connectSession() {
        try {
            val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
            controllerFuture = MediaController.Builder(this, token).buildAsync()
        } catch (_: Exception) {
        }
    }

    private fun currentDisplay(): Display? {
        try {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display
            else @Suppress("DEPRECATION") windowManager.defaultDisplay
        } catch (_: Exception) {
        }
        return try {
            (getSystemService(DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Display-Modus passend zur Ziel-fps: bevorzugt eine Bildwiederholrate, die genau der Ziel-fps
     * oder einem ganzzahligen Vielfachen entspricht (z. B. 60 Hz für 60 fps, 120 Hz für 30 fps),
     * sonst das Maximum; der Renderer taktet die Ausgabe dann auf die Ziel-fps.
     */
    /** setting: -1 = System, 0 = Display-Maximum, sonst Ziel-fps (frei wählbar). */
    private fun applyDisplayMode(setting: Int) {
        val d = currentDisplay()
        val modes = d?.let { disp ->
            val current = disp.mode
            disp.supportedModes.filter {
                it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
            }
        } ?: emptyList()
        ui.displayMaxHz = modes.maxOfOrNull { it.refreshRate } ?: (d?.refreshRate ?: 60f)
        val modeId = when {
            setting < 0 || modes.isEmpty() -> 0
            setting == 0 -> modes.maxByOrNull { it.refreshRate }?.modeId ?: 0
            else -> {
                val target = setting.toFloat()
                val multiples = modes.filter {
                    val r = it.refreshRate / target
                    r >= 0.98f && kotlin.math.abs(r - Math.round(r)) < 0.02f
                }
                (multiples.minByOrNull { it.refreshRate } ?: modes.maxByOrNull { it.refreshRate })?.modeId ?: 0
            }
        }
        val wantHz = modes.firstOrNull { it.modeId == modeId }?.refreshRate ?: 0f
        ui.displayWantHz = wantHz
        ui.displayRates = d?.supportedModes?.map { Math.round(it.refreshRate) }?.distinct()?.sorted()?.joinToString("/") ?: ""
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = modeId
            preferredRefreshRate = wantHz
        }
        glView.desiredFrameRate = wantHz
        // Android 15+: hohe Bildrate auch über die View-Stimme anfordern (System-VRR)
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                glView.requestedFrameRate = if (wantHz > 0f) wantHz else android.view.View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
            } catch (_: Throwable) {
            }
        }
        glView.renderer.targetFps = if (setting > 0) setting else 0
        requestXiaomiRate()
        mainHandler.postDelayed({ updateDisplayRate() }, 600)
        updateDisplayRate()
    }

    /**
     * HyperOS/MIUI: PowerKeeper legt die Bildwiederholrate pro App fest und hält Video-Apps bei 60 Hz,
     * egal was das Fenster anfordert. Über dieselbe Nachricht, die der Spiele-Dienst nutzt, kann eine App
     * für sich selbst eine höhere Rate anmelden. Auf anderen Geräten ist das wirkungslos.
     * PowerKeeper vergisst die Anmeldung bei einem Neustart, daher regelmäßig erneuern.
     */
    private fun requestXiaomiRate() {
        mainHandler.removeCallbacks(xiaomiRateTick)
        val want = Math.round(ui.displayWantHz)
        if (want <= 0 || !isXiaomiRom) return
        try {
            sendBroadcast(
                Intent("com.xiaomi.joyose.OVERRIDE_GAME_FRESHRATE")
                    .setPackage("com.miui.powerkeeper")
                    .putExtra("override_pkg_name", packageName)
                    .putExtra("override_freshrate", want)
            )
        } catch (_: Throwable) {
        }
        if (want > 60 && !isFinishing) mainHandler.postDelayed(xiaomiRateTick, 15_000)
    }

    private val xiaomiRateTick = Runnable { if (hasWindowFocus() || isResumedNow) requestXiaomiRate() }
    private var isResumedNow = false

    private val isXiaomiRom: Boolean by lazy {
        try {
            packageManager.getPackageInfo("com.miui.powerkeeper", 0); true
        } catch (_: Throwable) {
            false
        }
    }

    override fun onResume() {
        super.onResume()
        isResumedNow = true
        requestXiaomiRate()
    }

    override fun onPause() {
        super.onPause()
        isResumedNow = false
        mainHandler.removeCallbacks(xiaomiRateTick)
    }

    private fun updateDisplayRate() {
        val hz = currentDisplay()?.refreshRate ?: 60f
        if (hz > 1f) {
            ui.displayHz = hz
            glView.renderer.nominalVsyncNs = (1e9 / hz).toLong()
        }
        // System ignoriert die Anfrage (z. B. HyperOS hält Video-Apps bei 60 Hz): einmal erklären
        val want = ui.displayWantHz
        if (want > hz + 5f && !refreshNoticeShown) {
            mainHandler.postDelayed({
                val now = currentDisplay()?.refreshRate ?: 60f
                if (ui.displayWantHz > now + 5f && !refreshNoticeShown && !isFinishing) {
                    refreshNoticeShown = true
                    Toast.makeText(
                        this,
                        String.format(Locale.GERMANY, "Das System hält den Player bei %.0f Hz (angefordert %.0f Hz). ", now, ui.displayWantHz) +
                            "Bei Xiaomi/POCO: Einstellungen → Display → Bildwiederholrate auf 120 Hz (nicht „Dynamisch“), dann den Player neu öffnen.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }, 3000)
        }
    }

    // ============================================================================== Intents & Start

    private fun handleIntent(intent: Intent, fromCreate: Boolean) {
        val handoff = if (intent.getBooleanExtra(EXTRA_HANDOFF, false)) PlaylistHandoff.take() else null
        val data = intent.data
        when {
            intent.getBooleanExtra(EXTRA_PARTY, false) -> playPartyGuest(fromCreate)
            handoff != null -> startPlayback(handoff.first, handoff.second)
            intent.hasExtra(EXTRA_HISTORY) -> {
                var uri = intent.getStringExtra(EXTRA_HISTORY) ?: ""
                val h = history.get(uri)
                // Video eines gekoppelten Geräts: aktuelle Adresse holen (neue IP)
                if (h != null && h.remote) uri = runCatching {
                    com.hexotronic.fluxplayer.lan.LanManager.init(this)
                    com.hexotronic.fluxplayer.lan.LanManager.refreshRemoteUrl(uri, h.peer, h.media)
                }.getOrDefault(uri)
                // neuester Stand aus dem Verlauf (das Widget kann älter sein)
                pendingStartMs = if (h != null && h.inProgress) h.position else intent.getLongExtra(EXTRA_START_MS, 0L)
                val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: h?.title ?: ""
                val scheme = Uri.parse(uri).scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    pendingTitle = title
                    resolveAndPlay(uri, emptyMap())
                } else startPlayback(listOf(MediaEntry(uri, title)), 0)
            }
            intent.hasExtra(EXTRA_URL) -> {
                pendingStartMs = intent.getLongExtra(EXTRA_START_MS, 0L)
                pendingTitle = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
                val keys = intent.getStringArrayExtra(EXTRA_HEADER_KEYS) ?: emptyArray()
                val values = intent.getStringArrayExtra(EXTRA_HEADER_VALUES) ?: emptyArray()
                val headers = keys.indices.associate { keys[it] to (values.getOrNull(it) ?: "") }
                resolveAndPlay(intent.getStringExtra(EXTRA_URL) ?: "", headers)
            }
            intent.action == Intent.ACTION_SEND_MULTIPLE -> {
                // mehrere Videos aus einer anderen App teilen: als Wiedergabeliste
                val streams = com.hexotronic.fluxplayer.player.ExternalIntent.streams(intent)
                if (streams.isEmpty()) { if (fromCreate) finish(); return }
                startPlayback(streams.map { MediaEntry(it.toString(), MediaRepository.displayName(this, it)) }, 0)
            }
            intent.action == Intent.ACTION_SEND -> {
                val stream = com.hexotronic.fluxplayer.player.ExternalIntent.streams(intent).firstOrNull()
                val ext = com.hexotronic.fluxplayer.player.ExternalIntent
                if (stream != null) {
                    pendingStartMs = ext.startMs(intent)
                    pendingTitle = ext.title(intent)
                    startPlayback(listOf(MediaEntry(stream.toString(), MediaRepository.displayName(this, stream), headers = ext.headers(intent), subtitles = ext.subtitles(intent))), 0)
                } else {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
                    if (com.hexotronic.fluxplayer.party.PartyProtocol.parseInvite(text) != null) {
                        // geteilte Einladung „Gemeinsam schauen“
                        if (fromCreate && player.mediaItemCount > 0) restoreFromPlayer()
                        partyJoin(text, fromCreate)
                    } else if (com.hexotronic.fluxplayer.net.UpscalerDownloader.looksLikeShader(text)) {
                        // geteilter Shader-Link aus dem Browser -> als Upscaler laden statt abspielen
                        if (player.mediaItemCount > 0) {
                            if (fromCreate) restoreFromPlayer()
                        } else {
                            shaderOnlyLaunch = true
                        }
                        openDialog(PlayerDialog.UPSCALER_CATALOG)
                        downloadUpscalerFromUrl(text)
                    } else {
                        pendingTitle = ext.title(intent)?.takeIf { it != text.trim() }
                        resolveAndPlay(StreamResolver.extractUrl(text) ?: text.trim(), ext.headers(intent))
                    }
                }
            }
            data != null -> {
                val scheme = data.scheme?.lowercase()
                val type = intent.type?.lowercase()
                val ext = StreamResolver.extensionOf(data.toString())
                val isWeb = scheme == "http" || scheme == "https"
                // Was die aufrufende App mitgibt (MX-/VLC-Konvention): Titel, Kopfzeilen, Startposition, Untertitel, Liste
                val x = com.hexotronic.fluxplayer.player.ExternalIntent
                val headers = x.headers(intent)
                val given = x.title(intent)
                pendingStartMs = x.startMs(intent)
                // Web-Link ohne Medientyp/Endung (z. B. Seite) bzw. Wiedergabeliste: erst auflösen
                val media = type != null && (type.startsWith("video/") || type.startsWith("audio/") || isHlsType(type) || type.contains("dash") ||
                    type in setOf("application/mp4", "application/x-matroska", "application/ogg", "application/octet-stream", "binary/octet-stream"))
                val knownExt = ext in StreamResolver.MEDIA_EXT
                if ((isWeb && !media && !knownExt) || ext in StreamResolver.PLAYLIST_EXT && !isHlsType(type)) {
                    pendingTitle = given
                    resolveAndPlay(data.toString(), headers)
                } else {
                    val mime = when {
                        type == null || type == "application/octet-stream" || type == "binary/octet-stream" -> StreamResolver.mimeFor(data.toString())
                        type.contains("mpegurl", true) -> MimeTypes.APPLICATION_M3U8
                        type.contains("dash", true) -> MimeTypes.APPLICATION_MPD
                        else -> null
                    }
                    val title = given ?: if (isWeb) com.hexotronic.fluxplayer.net.PlaylistParser.nameFromUrl(data.toString())
                    else MediaRepository.displayName(this, data)
                    val entry = MediaEntry(data.toString(), title, mime, headers = headers, subtitles = x.subtitles(intent))
                    val list = x.playlist(intent, data.toString(), headers)
                    if (list != null) {
                        val (entries, idx) = list
                        startPlayback(entries.mapIndexed { i, e -> if (i == idx) entry else e }, idx)
                    } else startPlayback(listOf(entry), 0)
                }
            }
            player.mediaItemCount > 0 -> restoreFromPlayer()
            fromCreate -> finish()
        }
    }

    private fun isHlsType(type: String?) = type != null && type.contains("mpegurl", true)

    // ============================================================================== VPN
    /** Was beim Verbinden des VPN passiert (zurückgehaltenes Web-Video) */
    private var vpnHold: (() -> Unit)? = null
    private var vpnWasOn: Boolean? = null

    /**
     * „Web-Videos nur mit VPN“: true = darf starten. Sonst steht der Hinweis „Wartet auf VPN“ da und [resume]
     * läuft, sobald das VPN verbunden ist. Dateien, NAS, Heimnetz und Mesh-VPN-Adressen sind ausgenommen.
     */
    private fun vpnAllows(src: String?, title: String?, resume: () -> Unit): Boolean {
        if (!prefs.vpnOnlyWeb || !com.hexotronic.fluxplayer.net.WebGuard.isWebSource(src)) { ui.vpnWait = null; return true }
        if (com.hexotronic.fluxplayer.net.VpnMonitor.refresh(this).on) { ui.vpnWait = null; return true }
        if (player.mediaItemCount > 0) {
            saveHistory()
            player.stop()
            player.clearMediaItems()
        }
        vpnHold = resume
        ui.loadingMessage = null
        ui.title = title ?: src.orEmpty()
        ui.vpnWait = "Kein VPN verbunden – Videos von Webseiten starten nur mit VPN (Einstellung „Web-Videos nur mit VPN“). Sobald das VPN verbunden ist, geht es von selbst los."
        showControls(autoHide = false)
        return false
    }

    /** Laufendes Web-Video anhalten und die Verbindung schließen; weiter an derselben Stelle, sobald das VPN da ist */
    private fun vpnPause(title: String?, message: String) {
        saveHistory()
        val idx = player.currentMediaItemIndex
        val pos = player.currentPosition.coerceAtLeast(0L)
        player.stop()
        vpnHold = { ui.error = null; player.seekTo(idx, pos); player.prepare(); player.play() }
        title?.let { ui.title = it }
        ui.error = null
        ui.vpnWait = message
        showControls(autoHide = false)
    }

    private fun onVpn(st: com.hexotronic.fluxplayer.net.VpnState) {
        ui.vpnOn = st.on
        val on = if (st.label == "VPN") "VPN" else "VPN · ${st.label}"
        ui.vpnBadge = when (prefs.vpnBadge) {
            "off" -> null
            "on" -> if (st.on) on else null
            else -> if (st.on) on else "Kein VPN"
        }
        val was = vpnWasOn
        vpnWasOn = st.on
        if (was == null || was == st.on) return
        if (st.on) {
            val h = vpnHold
            if (h != null) {
                vpnHold = null
                ui.vpnWait = null
                showFeedback(FeedbackKind.INFO, "VPN verbunden – es geht weiter", autoHideMs = 2500)
                h()
            } else {
                showFeedback(FeedbackKind.INFO, "VPN verbunden: ${st.label}", autoHideMs = 2500)
            }
            return
        }
        val item = player.currentMediaItem
        val web = item != null && player.mediaItemCount > 0 && com.hexotronic.fluxplayer.net.WebGuard.isWebSource(item.mediaId)
        if (web && prefs.vpnOnlyWeb) {
            vpnPause(null, "Das VPN wurde getrennt – das Web-Video ist angehalten. Sobald das VPN wieder verbunden ist, geht es an derselben Stelle weiter.")
        } else {
            showFeedback(FeedbackKind.INFO, if (web) "VPN getrennt – dieses Web-Video läuft jetzt ohne VPN" else "VPN getrennt", autoHideMs = 3500)
        }
    }

    override fun openVpnSettings() {
        val ok = runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }.isSuccess ||
            runCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.isSuccess
        if (!ok) Toast.makeText(this, "VPN-Einstellungen nicht gefunden – bitte die VPN-App öffnen", Toast.LENGTH_LONG).show()
    }

    private fun resolveAndPlay(url: String, headers: Map<String, String>) {
        if (url.isBlank()) {
            ui.error = "Keine Adresse übergeben."
            return
        }
        lastResolve = url to headers
        resolveJob?.cancel()
        ui.error = null
        if (!vpnAllows(url, com.hexotronic.fluxplayer.net.WebGuard.hostOf(url)) { resolveAndPlay(url, headers) }) return
        ui.title = url
        ui.loadingMessage = "Adresse wird analysiert…"
        resolveJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                StreamResolver(applicationContext, prefs.userAgent).resolve(url, headers)
            }
            ui.loadingMessage = null
            when (result) {
                is StreamResolver.Result.Play -> startPlayback(result.entries, result.startIndex)
                is StreamResolver.Result.Choose -> {
                    // dasselbe Video in mehreren Auflösungen: gleich die beste spielen, Rest in der Qualitäts-Schnellwahl
                    val variants = qualityVariants(result.entries, result.title)
                    if (variants != null) {
                        startPlayback(listOf(variants.first()), 0, variants)
                    } else {
                        ui.choicesTitle = result.title
                        ui.choices = result.entries
                    }
                }
                is StreamResolver.Result.Failed -> ui.error = result.message
            }
        }
    }

    private fun startPlayback(list: List<MediaEntry>, index: Int, variants: List<MediaEntry> = emptyList()) {
        if (list.isEmpty()) return
        val start = index.coerceIn(0, list.lastIndex)
        if (!vpnAllows(list[start].uri, pendingTitle ?: list[start].title) { startPlayback(list, index, variants) }) return
        sourceVariants = variants
        ui.qualities = emptyList()
        triedFfmpegExtractor.clear()
        triedSoftwareDecoder = false
        formatCheckedFor = null
        formatReason = null
        vlcTried.clear()
        vlcHandoff = false
        ui.errorVlc = false
        restoredFor = null
        ui.error = null
        ui.ended = false
        ui.abStart = null
        ui.abEnd = null
        ui.choices = null
        val named = pendingTitle
        pendingTitle = null
        val items = if (named != null && list.size == 1) listOf(list[0].copy(title = named)) else list
        ui.playlist = items.map { it.title }
        ui.currentIndex = start
        ui.title = items[start].title
        val entry = items[start]
        HeaderStore.headers = entry.headers
        val startAt = pendingStartMs
        pendingStartMs = 0L
        val resume = if (startAt > 0) startAt else if (prefs.resumePlayback) resumePositionFor(entry.uri) else 0L
        glView.renderer.markDiscontinuity()
        player.setMediaItems(items.map { PlayerHolder.buildMediaItem(it) }, start, resume)
        player.prepare()
        player.playWhenReady = true
        loadMediaExtras(entry.uri)
        showResumed(resume)
        showControls()
    }

    private fun restoreFromPlayer() {
        ui.playlist = List(player.mediaItemCount) { i ->
            player.getMediaItemAt(i).mediaMetadata.title?.toString() ?: "Titel ${i + 1}"
        }
        syncFromPlayer()
        loadMediaExtras(player.currentMediaItem?.mediaId)
        val vs = player.videoSize
        if (vs.width > 0) playerListener.onVideoSizeChanged(vs)
    }

    private fun syncFromPlayer() {
        ui.isPlaying = player.isPlaying
        ui.speed = player.playbackParameters.speed
        glView.renderer.playbackSpeed = ui.speed
        audioMutedForSlowMo = ui.speed < SLOWMO_AUDIO_LIMIT - 1e-4f &&
            player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
        ui.slowMoMuted = audioMutedForSlowMo
        ui.repeatMode = player.repeatMode
        ui.shuffle = player.shuffleModeEnabled
        ui.currentIndex = player.currentMediaItemIndex
        ui.title = player.currentMediaItem?.mediaMetadata?.title?.toString() ?: ui.title
        glView.renderer.realtime = player.isPlaying
        glView.setContinuous(player.isPlaying)
        updateSeekable()
    }

    private fun resumePositionFor(uri: String): Long {
        val h = history.get(uri) ?: return 0L
        if (h.position < 5000) return 0L
        if (h.duration > 0 && h.position > h.duration - 8000) return 0L
        return h.position
    }

    private fun saveHistory() {
        if (!::player.isInitialized || vlcHandoff) return
        val item = player.currentMediaItem ?: return
        // Video einer Runde (Gast): Adresse gilt nur für diese Runde
        if (com.hexotronic.fluxplayer.party.Party.guestUrl == item.mediaId) return
        val title = item.mediaMetadata.title?.toString() ?: item.mediaId
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        val pos = if (ui.ended) 0L else player.currentPosition
        val watched = ui.ended || (dur > 30000 && pos > dur - maxOf(10000L, dur / 25))
        history.save(item.mediaId, title, pos, dur, watched)
        lastHistorySave = System.currentTimeMillis()
    }

    private fun isLocalMedia(): Boolean {
        val s = player.currentMediaItem?.localConfiguration?.uri?.scheme?.lowercase()
        return s == "content" || s == "file" || s == null
    }

    // ============================================================================== Player-Callbacks

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ui.isPlaying = isPlaying
            glView.renderer.realtime = isPlaying
            glView.setContinuous(isPlaying)
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                scheduleHide()
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (!longPressActive) showControls(autoHide = false)
            }
            updatePipParams()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            ui.buffering = playbackState == Player.STATE_BUFFERING
            ui.ended = playbackState == Player.STATE_ENDED
            if (playbackState == Player.STATE_READY) { ui.error = null; offerClipRetry() }
            if (playbackState == Player.STATE_ENDED) {
                saveHistory()
                if (ui.sleepAtEnd) ui.sleepAtEnd = false
                if (prefs.closeAtEnd) finish() else showControls(autoHide = false)
            }
            updateSeekable()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            ui.qualityNow = player.videoFormat?.height?.takeIf { it > 0 } ?: videoSize.height
            val par = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
            glView.renderer.setVideoSize(videoSize.width, videoSize.height)
            updateContentFrameRate()
            zoom.setVideoSize(videoSize.width * par, videoSize.height.toFloat())
            applyZoom()
            ui.videoSize = "${videoSize.width}×${videoSize.height}" +
                if (abs(par - 1f) > 0.01f) String.format(Locale.GERMANY, " (PAR %.2f)", par) else ""
            applyOrientation()
            updatePipParams()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Tempo neuer Videos: fester Wert oder letztes beibehalten (Einstellung „Tempo beim Öffnen“)
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && !longPressActive) {
                applySpeed(if (prefs.keepSpeed) prefs.lastSpeed else prefs.defaultSpeed)
            }
            HeaderStore.headers = PlayerHolder.headersOf(mediaItem)
            formatCheckedFor = null
            // Countdown gilt je Video
            upNextArmed = false
            ui.upNext = null
            if (mediaItem?.mediaId != upNextCancelledFor) {
                upNextCancelledFor = null
                if (player.pauseAtEndOfMediaItems) player.pauseAtEndOfMediaItems = false
            }
            // Fassungen einer Webseite sind schon vor den Spuren bekannt -> Knopf gleich zeigen
            updateQualities()
            // nächstes Video der Liste kommt aus dem Internet und das VPN fehlt: anhalten, bis es da ist
            if (mediaItem != null && prefs.vpnOnlyWeb && com.hexotronic.fluxplayer.net.WebGuard.isWebSource(mediaItem.mediaId) &&
                !com.hexotronic.fluxplayer.net.VpnMonitor.refresh(this@PlayerActivity).on
            ) {
                vpnPause(mediaItem.mediaMetadata.title?.toString(), "Das nächste Video kommt von einer Webseite – es startet erst mit VPN.")
            }
            glView.renderer.resetContent() // neues Video: Anime oder Film neu erkennen
            ui.title = mediaItem?.mediaMetadata?.title?.toString() ?: ""
            ui.currentIndex = player.currentMediaItemIndex
            ui.abStart = null
            ui.abEnd = null
            ui.decoderName = null
            glView.renderer.markDiscontinuity()
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && ui.sleepAtEnd) {
                player.pause()
                ui.sleepAtEnd = false
                showFeedback(FeedbackKind.INFO, "Sleep-Timer: pausiert", autoHideMs = 2500)
            }
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && mediaItem != null && prefs.resumePlayback) {
                val pos = resumePositionFor(mediaItem.mediaId)
                if (pos > 0) player.seekTo(pos)
                showResumed(pos)
            } else if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) showResumed(0)
            loadMediaExtras(mediaItem?.mediaId)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            glView.renderer.markDiscontinuity()
        }

        override fun onPlayerError(error: PlaybackException) {
            handleError(error)
        }

        override fun onTracksChanged(tracks: Tracks) {
            ui.tracksVersion++
            ui.hasVideo = tracks.isEmpty || tracks.containsType(C.TRACK_TYPE_VIDEO)
            ui.subtitleDelaySupported = textOffsetRenderer() != null
            updateContentFrameRate()
            val id = player.currentMediaItem?.mediaId
            if (id != null && id != restoredFor && !tracks.isEmpty) {
                restoredFor = id
                restoreFileState(id)
            }
            updateQualities()
            // Bild oder Ton kann Android nicht dekodieren (schwarzes Bild / Stille): VLC-Engine bzw. klarer Hinweis
            if (id != null && id != formatCheckedFor && !tracks.isEmpty) {
                formatCheckedFor = id
                val v = com.hexotronic.fluxplayer.player.FormatSupport.verdict(com.hexotronic.fluxplayer.player.FormatSupport.groupsOf(tracks))
                if (v.unsupported) onUnsupportedFormat(v)
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            subtitleView.setCues(cueGroup.cues)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            effects.attach(audioSessionId)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            ui.repeatMode = repeatMode
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            ui.shuffle = shuffleModeEnabled
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // Gast einer Runde: Abgleich ändert das Tempo minimal – angezeigt wird das Tempo des Gastgebers
            val P = com.hexotronic.fluxplayer.party.Party
            ui.speed = if (P.isGuest && P.guestUrl == player.currentMediaItem?.mediaId) P.state?.rate?.toFloat() ?: playbackParameters.speed
            else playbackParameters.speed
            glView.renderer.playbackSpeed = playbackParameters.speed
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            updateSeekable()
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            ui.decoderName = decoderName
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            ui.audioDecoderName = decoderName
        }
    }

    private fun updateSeekable() {
        ui.seekable = player.isCurrentMediaItemSeekable
        ui.isLive = player.isCurrentMediaItemLive
    }

    private fun handleError(e: PlaybackException) {
        val item = player.currentMediaItem
        val index = player.currentMediaItemIndex
        val code = e.errorCode
        // Verbindung von der VPN-Sperre verweigert (z. B. nächstes Video der Liste): warten statt Fehler
        if (e.isVpnBlocked()) {
            vpnPause(item?.mediaMetadata?.title?.toString(), "Kein VPN verbunden – dieses Video kommt von einer Webseite und startet erst mit VPN. Sobald das VPN verbunden ist, geht es von selbst los.")
            return
        }
        if (code == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        val containerProblem = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        if (item != null && containerProblem && !PlayerHolder.usesFfmpeg(item) && triedFfmpegExtractor.add(item.mediaId)) {
            val pos = player.currentPosition
            player.replaceMediaItem(index, PlayerHolder.withFfmpeg(item))
            player.seekTo(index, pos)
            player.prepare()
            player.play()
            showFeedback(FeedbackKind.INFO, "Wechsle auf FFmpeg-Demuxer…", autoHideMs = 2000)
            return
        }
        val decoderProblem = code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
        if (decoderProblem && !triedSoftwareDecoder && ui.decoder != DecoderPreference.SOFTWARE) {
            triedSoftwareDecoder = true
            PlayerHolder.setDecoder(DecoderPreference.SOFTWARE)
            val pos = player.currentPosition
            player.prepare()
            player.seekTo(pos)
            player.play()
            showFeedback(FeedbackKind.INFO, "Wechsle auf Software-Decoder (FFmpeg)…", autoHideMs = 2000)
            return
        }
        // letzte Möglichkeit bei Format-/Decoder-Problemen: die eingebaute VLC-Engine
        if (item != null && (containerProblem || decoderProblem) && prefs.vlcFallback && vlcTried.add(item.mediaId) && canOpenVlc()) {
            openInVlc(if (containerProblem) "Dateiformat vom Standard-Player nicht unterstützt" else "Codec vom Standard-Player nicht unterstützt")
            return
        }
        ui.error = describeError(e)
        ui.errorVlc = item != null && (containerProblem || decoderProblem) && com.hexotronic.fluxplayer.vlc.VlcSupport.available()
        showControls(autoHide = false)
    }

    // ============================================================================== Qualität (Schnellwahl in der Steuerleiste)

    /**
     * Fassungen desselben Videos? (Adressen mit Auflösung, z. B. …_1080p.mp4 / …_720p.mp4). Dann absteigend
     * sortiert (Streams ohne Angabe hinten), sonst null.
     */
    private fun qualityVariants(entries: List<MediaEntry>, title: String?): List<MediaEntry>? {
        val q = com.hexotronic.fluxplayer.player.Quality
        val hinted = entries.mapNotNull { e -> q.heightHint(e.uri)?.let { e to it } }
        if (hinted.map { it.second }.distinct().size < 2) return null
        val sorted = hinted.sortedByDescending { it.second }.distinctBy { it.second }.map { it.first }
        val rest = entries.filter { e -> q.heightHint(e.uri) == null }
        val name = title?.takeIf { it.isNotBlank() }
        return (sorted + rest).map { if (name != null) it.copy(title = name) else it }
    }

    /** Stufen für die Schnellwahl: Fassungen der Webseite oder Videospuren des Streams (HLS/DASH) */
    @Suppress("UNCHECKED_CAST")
    private fun updateQualities() {
        val q = com.hexotronic.fluxplayer.player.Quality
        val id = player.currentMediaItem?.mediaId
        ui.qualityNow = player.videoFormat?.height?.takeIf { it > 0 } ?: ui.qualityNow
        if (sourceVariants.size >= 2 && id != null && sourceVariants.any { it.uri == id }) {
            ui.qualities = sourceVariants.map { e ->
                val h = q.heightHint(e.uri) ?: 0
                val kind = StreamResolver.extensionOf(e.uri).uppercase().ifEmpty { "Video" }
                QualityOption(if (h > 0) q.label(h) else "Andere Quelle ($kind)", if (h > 0) kind else null, h, e)
            }
            ui.qualityAuto = false
            ui.qualitySelected = sourceVariants.indexOfFirst { it.uri == id }
            return
        }
        val tracks = ArrayList<com.hexotronic.fluxplayer.player.Quality.Track>()
        for (g in player.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i, true)) continue
                val f = g.getTrackFormat(i)
                if (f.sampleMimeType?.startsWith("image/") == true) continue
                tracks += com.hexotronic.fluxplayer.player.Quality.Track(f.height, f.width, f.bitrate, f.frameRate, g.mediaTrackGroup to i)
            }
        }
        val levels = q.levels(tracks)
        ui.qualities = levels.map { QualityOption(q.label(it.height, it.fps), q.bitrate(it.bitrate), it.height, it.key) }
        val ov = player.trackSelectionParameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
        ui.qualityAuto = ov == null || levels.isEmpty()
        ui.qualitySelected = if (ov == null) -1 else levels.indexOfFirst { l ->
            val (g, i) = l.key as Pair<TrackGroup, Int>
            g == ov.mediaTrackGroup && i in ov.trackIndices
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun selectQuality(option: QualityOption?) {
        val entry = option?.key as? MediaEntry
        if (entry != null) {
            // andere Fassung derselben Seite: an derselben Stelle weiter
            val idx = player.currentMediaItemIndex
            val pos = player.currentPosition.coerceAtLeast(0L)
            val play = player.playWhenReady
            saveHistory()
            player.replaceMediaItem(idx, PlayerHolder.buildMediaItem(entry))
            player.seekTo(idx, pos)
            player.prepare()
            player.playWhenReady = play
            updateQualities()
            showFeedback(FeedbackKind.INFO, "Qualität: ${option.label}", autoHideMs = 1500)
            return
        }
        val b = player.trackSelectionParameters.buildUpon()
        if (option == null) b.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        else {
            val (g, i) = option.key as Pair<TrackGroup, Int>
            b.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).setOverrideForType(TrackSelectionOverride(g, i))
        }
        player.trackSelectionParameters = b.build()
        ui.tracksVersion++
        updateQualities()
        showFeedback(FeedbackKind.INFO, "Qualität: " + (option?.label ?: "Automatisch"), autoHideMs = 1500)
    }

    // ============================================================================== VLC-Engine (fremde Formate)

    /** VLC-Engine kann jetzt übernehmen (vorhanden, App sichtbar, nicht im Bild-in-Bild) */
    private fun canOpenVlc(): Boolean =
        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
            !(android.os.Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode) &&
            com.hexotronic.fluxplayer.vlc.VlcSupport.available()

    private fun onUnsupportedFormat(v: com.hexotronic.fluxplayer.player.FormatSupport.Verdict) {
        val what = v.describe()
        formatReason = what
        val item = player.currentMediaItem
        if (item != null && prefs.vlcFallback && vlcTried.add(item.mediaId) && canOpenVlc()) {
            openInVlc(what)
            return
        }
        val vlc = com.hexotronic.fluxplayer.vlc.VlcSupport.available()
        if (v.video == null) {
            // nur der Ton fehlt (VLC aus/nicht möglich): Bild weiterlaufen lassen, Hinweis zeigen
            showFeedback(FeedbackKind.INFO, "Kein Ton: $what wird auf diesem Gerät nicht unterstützt.", autoHideMs = 6000)
            return
        }
        // Bild geht nicht: anhalten (sonst schwarzes Bild mit Ton) und erklären
        saveHistory()
        player.stop()
        ui.error = "Android kann dieses Video nicht dekodieren: $what." +
            if (vlc) " Die eingebaute VLC-Engine kann es trotzdem abspielen." else " Bitte das Video umwandeln (z. B. mit FluxPlayer am PC)."
        ui.errorVlc = vlc
        showControls(autoHide = false)
    }

    /** Aktuelles Video in der VLC-Engine weiterspielen (eigene Activity, kommt nach Ende/Zurück hierher zurück) */
    private fun openInVlc(reason: String?) {
        val item = player.currentMediaItem ?: return
        vlcTried.add(item.mediaId)
        val pos = player.currentPosition.coerceAtLeast(0L)
        saveHistory()
        vlcHandoff = true
        player.pause()
        player.stop()
        ui.error = null
        ui.errorVlc = false
        ui.loadingMessage = null
        val intent = com.hexotronic.fluxplayer.vlc.VlcPlayerActivity.intent(
            this, item.mediaId, item.mediaMetadata.title?.toString() ?: ui.title, PlayerHolder.headersOf(item), pos, reason,
            item.localConfiguration?.subtitleConfigurations?.firstOrNull()?.uri?.toString(), item.localConfiguration?.mimeType,
            player.hasNextMediaItem()
        )
        runCatching { vlcLauncher.launch(intent) }.onFailure {
            vlcHandoff = false
            ui.error = "Die VLC-Engine ließ sich nicht starten: ${it.message ?: it.javaClass.simpleName}"
            showControls(autoHide = false)
        }
    }

    override fun openInVlc() {
        openInVlc(formatReason)
    }

    private fun onVlcResult(code: Int, data: Intent?) {
        if (!::player.isInitialized || player.mediaItemCount == 0) { vlcHandoff = false; finish(); return }
        val cur = player.currentMediaItemIndex
        val next = when (code) {
            com.hexotronic.fluxplayer.vlc.VlcPlayerActivity.RESULT_ENDED ->
                if (player.repeatMode == Player.REPEAT_MODE_ONE) cur else player.nextMediaItemIndex
            com.hexotronic.fluxplayer.vlc.VlcPlayerActivity.RESULT_NEXT -> player.nextMediaItemIndex
            else -> C.INDEX_UNSET
        }
        if (next == C.INDEX_UNSET) {
            // Zurück, Fehler oder Ende der Liste: der Standard-Player kann dieses Video ja nicht zeigen
            finish()
            return
        }
        vlcHandoff = false
        formatCheckedFor = null
        val id = player.getMediaItemAt(next).mediaId
        if (next == cur) vlcTried.remove(id)
        val start = if (next == cur) 0L else if (prefs.resumePlayback) resumePositionFor(id) else 0L
        HeaderStore.headers = PlayerHolder.headersOf(player.getMediaItemAt(next))
        player.seekTo(next, start)
        player.prepare()
        player.play()
    }

    private fun describeError(e: PlaybackException): String {
        val base = when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "Keine Verbindung zum Server möglich."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Zeitüberschreitung der Verbindung."
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Der Server hat die Anfrage abgelehnt (z. B. 403/404). Der Link ist evtl. abgelaufen oder geschützt."
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Datei nicht gefunden."
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "Keine Berechtigung für diese Datei."
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "Unverschlüsselte Verbindung blockiert."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "Dateiformat wird nicht unterstützt."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "Die Datei bzw. der Stream ist beschädigt."
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "Codec wird nicht unterstützt."
            PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED -> "DRM-geschützte Inhalte können nicht abgespielt werden."
            else -> "Fehler bei der Wiedergabe."
        }
        val detail = (e.cause?.message ?: e.message)?.take(200)
        return "$base\n(${e.errorCodeName}${if (detail != null) ": $detail" else ""})"
    }

    // ============================================================================== Renderer-Callbacks

    override fun onVideoSurfaceCreated(surface: Surface, previous: Surface?, previousTexture: SurfaceTexture?) {
        mainHandler.post {
            currentSurface = surface
            if (!keepPlayingInBackground) player.setVideoSurface(surface)
            previous?.release()
            previousTexture?.release()
        }
    }

    override fun onRenderStats(stats: RenderStats) {
        mainHandler.post { ui.stats = stats }
    }

    override fun onDirectMode(gpu: String, auto: Boolean) {
        if (!auto || directNoticeShown) return
        directNoticeShown = true
        mainHandler.post {
            Toast.makeText(
                this,
                "Direktanzeige für ${gpu.ifBlank { "diesen Grafikchip" }}: ohne Zwischenbilder und Upscaler, dafür ohne Bildfehler. " +
                    "Umstellbar unter Einstellungen → Wiedergabe → Bildaufbereitung.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onRendererError(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    // ============================================================================== Ticker

    private fun startTicker() {
        lifecycleScope.launch {
            while (isActive) {
                tick()
                delay(250)
            }
        }
    }

    private fun tick() {
        val pos = player.currentPosition
        if (seekTarget < 0) ui.position = pos
        ui.duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        ui.bufferedPosition = player.bufferedPosition
        ui.upscaleInfo = glView.renderer.upscaleInfo
        val a = ui.abStart
        val b = ui.abEnd
        if (a != null && b != null && pos >= b) player.seekTo(a)
        val sleep = ui.sleepEndsAt
        if (sleep != null && System.currentTimeMillis() >= sleep) {
            ui.sleepEndsAt = null
            player.pause()
            showFeedback(FeedbackKind.INFO, "Sleep-Timer: pausiert", autoHideMs = 2500)
        }
        if (player.isPlaying && System.currentTimeMillis() - lastHistorySave > 5000) saveHistory()
        updateChapter(if (seekTarget >= 0) seekTarget else pos)
        updateUpNext(if (seekTarget >= 0) seekTarget else pos)
        party.tick()
    }

    // ============================================================================== Countdown „Nächstes Video“

    /** Für dieses Video „Abbrechen“ gewählt (mediaId) */
    private var upNextCancelledFor: String? = null
    /** Countdown war zu sehen (nach Ablauf im Abspann weiter) */
    private var upNextArmed = false

    private fun updateUpNext(pos: Long) {
        val id = player.currentMediaItem?.mediaId
        val w = if (id == null || id == upNextCancelledFor || ui.inPip || ui.sleepAtEnd ||
            player.repeatMode == Player.REPEAT_MODE_ONE || !player.hasNextMediaItem()
        ) null else com.hexotronic.fluxplayer.player.UpNext.window(ui.duration, ui.chapters, prefs.nextCountdown)
        var card: com.hexotronic.fluxplayer.ui.player.UpNextCard? = null
        if (w != null && pos >= w.startMs && pos < w.endMs) {
            val next = runCatching { player.getMediaItemAt(player.nextMediaItemIndex) }.getOrNull()
            if (next != null) {
                upNextArmed = true
                val rem = w.endMs - pos
                card = com.hexotronic.fluxplayer.ui.player.UpNextCard(
                    next.mediaMetadata.title?.toString().orEmpty(),
                    ((rem + 999) / 1000).toInt(),
                    (1f - rem.toFloat() / (w.endMs - w.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                )
            }
        } else if (w != null && pos < w.startMs - 1000) {
            upNextArmed = false // zurückgespult
        }
        if (card != ui.upNext) ui.upNext = card
        // Abspann: nach dem Countdown gleich weiter; sonst wechselt der Player am Ende von selbst
        if (w != null && w.credits && upNextArmed && pos >= w.endMs && player.isPlaying) {
            upNextArmed = false
            ui.upNext = null
            player.seekToNextMediaItem()
        }
    }

    override fun upNextGo() {
        upNextArmed = false
        ui.upNext = null
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
    }

    override fun upNextCancel() {
        upNextCancelledFor = player.currentMediaItem?.mediaId
        upNextArmed = false
        ui.upNext = null
        // am Ende dieses Videos anhalten statt weiterzuspielen
        player.pauseAtEndOfMediaItems = true
        showFeedback(FeedbackKind.INFO, "Dieses Mal nicht automatisch weiter", autoHideMs = 1500)
    }

    // ============================================================================== Steuerelemente

    private fun showControls(autoHide: Boolean = true) {
        ui.controlsVisible = true
        if (autoHide) scheduleHide() else hideJob?.cancel()
    }

    private fun hideControls() {
        hideJob?.cancel()
        ui.controlsVisible = false
        hideSystemBars()
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = lifecycleScope.launch {
            delay(prefs.controlsHideMs.toLong())
            if (player.isPlaying && ui.dialog == null && ui.error == null) {
                ui.controlsVisible = false
                hideSystemBars()
            }
        }
    }

    private fun showFeedback(kind: FeedbackKind, text: String, progress: Float? = null, autoHideMs: Long = 900) {
        feedbackJob?.cancel()
        ui.feedback = GestureFeedback(kind, text, progress)
        if (autoHideMs > 0) {
            feedbackJob = lifecycleScope.launch {
                delay(autoHideMs)
                ui.feedback = null
            }
        }
    }

    private fun hideFeedbackSoon() {
        feedbackJob?.cancel()
        feedbackJob = lifecycleScope.launch {
            delay(450)
            ui.feedback = null
        }
    }

    private fun applyZoom() {
        glView.renderer.displayRect = zoom.normalizedRect()
        ui.zoomPercent = (zoom.scale * 100).roundToInt()
        ui.aspect = zoom.aspect
        glView.requestRender()
    }

    private fun applyOrientation() {
        requestedOrientation = when (ui.orientation) {
            OrientationMode.AUTO -> {
                val vs = player.videoSize
                if (vs.width > 0 && vs.height > 0) {
                    val w = vs.width * (if (vs.pixelWidthHeightRatio > 0) vs.pixelWidthHeightRatio else 1f)
                    if (vs.height > w * 1.05f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            OrientationMode.SENSOR -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun applySubtitleStyle() {
        val scale = ui.subtitleScale * (if (ui.inPip) 0.6f else 1f)
        subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        subtitleView.setApplyEmbeddedStyles(true)
        subtitleView.setApplyEmbeddedFontSizes(true)
        subtitleView.setBottomPaddingFraction(prefs.subtitlePosition.coerceIn(0, 40) / 100f)
        val fg = try {
            Color.parseColor(com.hexotronic.fluxplayer.ui.theme.ThemeSpec.normalizeHex(prefs.subtitleColor) ?: "#ffffff")
        } catch (_: IllegalArgumentException) {
            Color.WHITE
        }
        val bgAlpha = (prefs.subtitleBgOpacity.coerceIn(0, 100) * 255 / 100) shl 24
        subtitleView.setStyle(
            CaptionStyleCompat(
                fg,
                bgAlpha,
                Color.TRANSPARENT,
                when (prefs.subtitleEdge) {
                    "shadow" -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
                    "none" -> CaptionStyleCompat.EDGE_TYPE_NONE
                    else -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
                },
                Color.BLACK,
                null
            )
        )
    }

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val vs = player.videoSize
        if (vs.width > 0 && vs.height > 0) {
            val par = if (vs.pixelWidthHeightRatio > 0) vs.pixelWidthHeightRatio else 1f
            val ratio = (vs.width * par / vs.height).coerceIn(0.42f, 2.38f)
            builder.setAspectRatio(Rational((ratio * 1000).roundToInt(), 1000))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(prefs.autoPip && player.isPlaying && ui.hasVideo)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: Exception) {
        }
    }

    private fun textOffsetRenderer(): OffsetRenderer? {
        for (i in 0 until player.rendererCount) {
            val r = player.getRenderer(i)
            if (r is OffsetRenderer) return r
        }
        return null
    }

    // ============================================================================== Gesten

    override fun isControlsLocked(): Boolean = ui.locked
    override fun isVideoZoomed(): Boolean = zoom.isZoomed && prefs.gestureZoom

    override fun onSingleTap() {
        if (ui.controlsVisible) hideControls() else showControls()
    }

    override fun onDoubleTap(x: Float, width: Int) {
        if (!prefs.gestureDoubleTap) {
            togglePlay()
            return
        }
        val step = (prefs.doubleTapSeconds.takeIf { it > 0 } ?: ui.seekStepSeconds) * 1000L
        when {
            x < width / 3f && ui.seekable -> seekBy(-step)
            x > width * 2f / 3f && ui.seekable -> seekBy(step)
            else -> togglePlay()
        }
    }

    override fun onLongPressStart() {
        if (!prefs.longPressSpeed || !player.isPlaying) return
        longPressActive = true
        speedBeforeLongPress = player.playbackParameters.speed
        applySpeed(ui.longPressSpeed)
        showFeedback(FeedbackKind.SPEED, Format.speed(ui.longPressSpeed), autoHideMs = 0)
    }

    override fun onLongPressEnd() {
        if (!longPressActive) return
        longPressActive = false
        applySpeed(speedBeforeLongPress)
        hideFeedbackSoon()
    }

    override fun onSwipeStart(kind: VideoSurfaceView.SwipeKind) {
        swipeIgnored = false
        when (kind) {
            VideoSurfaceView.SwipeKind.SEEK -> {
                if (!prefs.gestureSeek || !ui.seekable) {
                    swipeIgnored = true
                    return
                }
                swipeStartPos = player.currentPosition
                seekTarget = swipeStartPos
                player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }
            VideoSurfaceView.SwipeKind.BRIGHTNESS -> {
                if (!prefs.gestureBrightness) swipeIgnored = true
                swipeStartBrightness = currentBrightness()
            }
            VideoSurfaceView.SwipeKind.VOLUME -> {
                if (!prefs.gestureVolume) swipeIgnored = true
                swipeStartVolume = currentVolumePercent()
            }
            VideoSurfaceView.SwipeKind.PAN -> Unit
        }
    }

    override fun onSwipe(kind: VideoSurfaceView.SwipeKind, totalDx: Float, totalDy: Float) {
        if (swipeIgnored) return
        val h = glView.height.coerceAtLeast(1) * 0.75f
        when (kind) {
            VideoSurfaceView.SwipeKind.SEEK -> {
                val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: return
                val range = min(dur, 120_000L).coerceAtLeast(30_000L)
                val delta = (totalDx / glView.width.coerceAtLeast(1) * range).toLong()
                val target = (swipeStartPos + delta).coerceIn(0L, dur)
                seekTarget = target
                ui.position = target
                showFeedback(
                    if (delta >= 0) FeedbackKind.SEEK_FORWARD else FeedbackKind.SEEK_BACK,
                    "${Format.signedTime(target - swipeStartPos)}\n${Format.time(target)} / ${Format.time(dur)}",
                    autoHideMs = 0
                )
                val now = System.currentTimeMillis()
                if (isLocalMedia() && now - lastLiveSeek > 120) {
                    lastLiveSeek = now
                    player.seekTo(target)
                }
            }
            VideoSurfaceView.SwipeKind.BRIGHTNESS -> {
                val v = (swipeStartBrightness - totalDy / h).coerceIn(0.01f, 1f)
                window.attributes = window.attributes.apply { screenBrightness = v }
                showFeedback(FeedbackKind.BRIGHTNESS, "${(v * 100).roundToInt()} %", v, autoHideMs = 0)
            }
            VideoSurfaceView.SwipeKind.VOLUME -> {
                val max = prefs.volumeBoostMax
                val p = (swipeStartVolume - totalDy / h * 100).roundToInt().coerceIn(0, max)
                setVolumePercent(p)
                val label = if (p > 100) "$p % (Boost)" else "$p %"
                showFeedback(FeedbackKind.VOLUME, label, p / 100f, autoHideMs = 0)
            }
            VideoSurfaceView.SwipeKind.PAN -> Unit
        }
    }

    override fun onSwipeEnd(kind: VideoSurfaceView.SwipeKind) {
        if (kind == VideoSurfaceView.SwipeKind.SEEK && !swipeIgnored && seekTarget >= 0) {
            player.setSeekParameters(SeekParameters.DEFAULT)
            player.seekTo(seekTarget)
        }
        seekTarget = -1
        swipeIgnored = false
        hideFeedbackSoon()
    }

    override fun onPan(dx: Float, dy: Float) {
        if (!prefs.gestureZoom) return
        zoom.panBy(dx, dy)
        applyZoom()
    }

    override fun onScaleStart() {}

    override fun onScale(factor: Float, focusX: Float, focusY: Float) {
        if (!prefs.gestureZoom) return
        zoom.zoomBy(factor, focusX, focusY)
        applyZoom()
        showFeedback(FeedbackKind.ZOOM, "${ui.zoomPercent} %", autoHideMs = 0)
    }

    override fun onScaleEnd() {
        hideFeedbackSoon()
    }

    private fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0f) return b
        return try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (_: Exception) {
            0.5f
        }
    }

    private fun currentVolumePercent(): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val base = cur * 100 / max
        return if (base >= 100) 100 + (effects.boostPercent - 100) else base
    }

    private fun setVolumePercent(percent: Int) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val vol = (min(percent, 100) * max / 100f).roundToInt()
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
        } catch (_: SecurityException) {
        }
        setBoost(if (percent > 100) percent else 100)
    }

    // ============================================================================== PlayerActions

    override fun userInteracted() {
        if (player.isPlaying) scheduleHide()
    }

    override fun togglePlay() {
        when {
            ui.error != null -> retry()
            ui.ended || player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
            }
            player.isPlaying -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
        }
        userInteracted()
    }

    override fun seekBy(ms: Long) {
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = (player.currentPosition + ms).coerceIn(0L, dur)
        player.seekTo(target)
        showFeedback(
            if (ms >= 0) FeedbackKind.SEEK_FORWARD else FeedbackKind.SEEK_BACK,
            "${if (ms >= 0) "+" else "−"}${abs(ms) / 1000} s"
        )
        userInteracted()
    }

    override fun scrubStart() {
        hideJob?.cancel()
        ui.previewImage = null
        ui.previewMs = -1L
        player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
    }

    override fun scrub(ms: Long) {
        if (prefs.seekPreview) player.currentMediaItem?.localConfiguration?.uri?.let { seekPreview?.request(it, ms) }
        val now = System.currentTimeMillis()
        if (isLocalMedia() && now - lastLiveSeek > 150) {
            lastLiveSeek = now
            player.seekTo(ms)
        }
    }

    override fun scrubEnd(ms: Long) {
        player.setSeekParameters(SeekParameters.DEFAULT)
        player.seekTo(ms)
        userInteracted()
    }

    override fun next() {
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
        userInteracted()
    }

    override fun previous() {
        if (player.currentPosition > 3000 || !player.hasPreviousMediaItem()) player.seekTo(0)
        else player.seekToPreviousMediaItem()
        userInteracted()
    }

    override fun close() {
        saveHistory()
        finish()
    }

    override fun toggleLock() {
        ui.locked = !ui.locked
        if (ui.locked) {
            ui.dialog = null
            showFeedback(FeedbackKind.INFO, "Bedienung gesperrt", autoHideMs = 1200)
        }
        showControls()
    }

    override fun openDialog(dialog: PlayerDialog?) {
        ui.dialog = dialog
        if (dialog == null && shaderOnlyLaunch && player.mediaItemCount == 0 && ui.catalogProgress.isEmpty()) {
            // nur zum Laden eines geteilten Upscalers geöffnet -> wieder schließen
            finish()
            return
        }
        if (dialog != null) hideJob?.cancel() else {
            hideSystemBars()
            userInteracted()
        }
    }

    override fun tracks(type: Int): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        for (group in player.currentTracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i, true)) continue
                val f = group.getTrackFormat(i)
                out += TrackOption(
                    trackLabel(f, type, out.size),
                    trackDetail(f, type),
                    group.isTrackSelected(i),
                    group.mediaTrackGroup to i
                )
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    override fun selectTrack(type: Int, option: TrackOption?) {
        val b = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            val (group, index) = option.key as Pair<TrackGroup, Int>
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group, index))
        }
        player.trackSelectionParameters = b.build()
        ui.tracksVersion++
        rememberTrack(type, option)
        if (type == C.TRACK_TYPE_VIDEO) updateQualities()
    }

    // ------------------------------------------------------------------ je Video merken (Tonspur, Untertitel, Versatz)
    @Suppress("UNCHECKED_CAST")
    private fun formatOf(o: TrackOption): MediaFormat = (o.key as Pair<TrackGroup, Int>).let { (g, i) -> g.getFormat(i) }

    private fun rememberTrack(type: Int, option: TrackOption?) {
        if (!prefs.rememberPerFile) return
        val id = player.currentMediaItem?.mediaId ?: return
        if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_TEXT) return
        val key = option?.let { o ->
            val f = formatOf(o)
            TrackKey.of(f.language, f.label, tracks(type).indexOfFirst { it.key == o.key })
        }
        fileStates.update(id) { st ->
            if (type == C.TRACK_TYPE_AUDIO) st.copy(audio = key) else st.copy(text = key, textOff = key == null)
        }
    }

    private fun restoreFileState(id: String) {
        if (!prefs.rememberPerFile) return
        val st = fileStates.get(id) ?: FileState()
        fun pick(type: Int, key: String?) {
            val list = tracks(type)
            val i = TrackKey.find(key, list.map { formatOf(it).let { f -> f.language to f.label } })
            if (i >= 0 && !list[i].selected) {
                @Suppress("UNCHECKED_CAST")
                val (group, index) = list[i].key as Pair<TrackGroup, Int>
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group, index)).build()
            }
        }
        pick(C.TRACK_TYPE_AUDIO, st.audio)
        if (st.textOff) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        } else pick(C.TRACK_TYPE_TEXT, st.text)
        textOffsetRenderer()?.let { r ->
            r.syncOffsetMilliseconds = st.subDelayMs
            ui.subtitleDelayMs = st.subDelayMs
        }
        ui.tracksVersion++
    }

    override fun autoTrack(type: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type)
            .setTrackTypeDisabled(type, false)
            .build()
        if (type == C.TRACK_TYPE_VIDEO) updateQualities()
    }

    private fun trackLabel(f: MediaFormat, type: Int, n: Int): String {
        val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }?.let {
            Locale.forLanguageTag(it).getDisplayLanguage(Locale.GERMAN).ifBlank { it }
        }
        return when (type) {
            C.TRACK_TYPE_VIDEO -> if (f.height > 0) "${f.height}p" else "Videospur ${n + 1}"
            else -> listOfNotNull(f.label, lang).distinct().joinToString(" · ").ifEmpty { "Spur ${n + 1}" }
        }
    }

    private fun trackDetail(f: MediaFormat, type: Int): String {
        val parts = ArrayList<String>()
        codecName(f.sampleMimeType ?: f.codecs)?.let { parts += it }
        when (type) {
            C.TRACK_TYPE_AUDIO -> {
                if (f.channelCount > 0) parts += when (f.channelCount) {
                    1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${f.channelCount} Kanäle"
                }
                if (f.sampleRate > 0) parts += "${f.sampleRate / 1000} kHz"
            }
            C.TRACK_TYPE_VIDEO -> {
                if (f.width > 0) parts += "${f.width}×${f.height}"
                if (f.frameRate > 0) parts += String.format(Locale.GERMANY, "%.3g fps", f.frameRate)
            }
        }
        if (f.bitrate > 0) parts += "${f.bitrate / 1000} kbit/s"
        return parts.joinToString(" · ")
    }

    private fun codecName(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.VIDEO_H264 -> "H.264"
        MimeTypes.VIDEO_H265 -> "H.265/HEVC"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_VP8 -> "VP8"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.APPLICATION_SUBRIP -> "SRT"
        MimeTypes.TEXT_VTT -> "WebVTT"
        MimeTypes.TEXT_SSA -> "ASS/SSA"
        MimeTypes.APPLICATION_TTML -> "TTML"
        MimeTypes.APPLICATION_PGS -> "PGS"
        MimeTypes.APPLICATION_VOBSUB -> "VobSub"
        else -> mime.substringAfter('/').uppercase()
    }

    override fun loadSubtitleFile() {
        ui.dialog = null
        try {
            subtitlePicker.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            Toast.makeText(this, "Kein Dateimanager verfügbar", Toast.LENGTH_SHORT).show()
        }
    }

    private fun addSubtitle(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
        val item = player.currentMediaItem ?: return
        val name = MediaRepository.displayName(this, uri)
        val mime = when (name.substringAfterLast('.', "").lowercase()) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val sub = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(mime)
            .setLabel(name)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val existing = item.localConfiguration?.subtitleConfigurations ?: emptyList()
        val index = player.currentMediaItemIndex
        val pos = player.currentPosition
        val wasPlaying = player.playWhenReady
        player.replaceMediaItem(index, item.buildUpon().setSubtitleConfigurations(existing + sub).build())
        player.seekTo(index, pos)
        player.prepare()
        player.playWhenReady = wasPlaying
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        showFeedback(FeedbackKind.INFO, "Untertitel geladen: $name", autoHideMs = 2000)
    }

    override fun setSubtitleDelay(ms: Long) {
        val r = textOffsetRenderer() ?: return
        r.syncOffsetMilliseconds = ms
        ui.subtitleDelayMs = ms
        if (prefs.rememberPerFile) player.currentMediaItem?.mediaId?.let { id -> fileStates.update(id) { it.copy(subDelayMs = ms) } }
    }

    override fun setSubtitleScale(scale: Float) {
        ui.subtitleScale = scale
        prefs.subtitleScale = scale
        applySubtitleStyle()
    }

    // ============================================================================== Gemeinsam schauen

    private val partyHost = object : com.hexotronic.fluxplayer.party.PartyBridge.Host {
        override fun partyRate(rate: Float) = applySpeed(rate)
        override fun partyFeedback(text: String, ms: Long) = showFeedback(FeedbackKind.INFO, text, autoHideMs = ms)
        override fun partyReload() = playPartyGuest(false)
        override fun partyEnded(reason: String) {
            player.pause()
            showFeedback(FeedbackKind.INFO, reason, autoHideMs = 4000)
        }
    }

    /** Video der Runde (Gast) an der Stelle des Gastgebers starten */
    private fun playPartyGuest(fromCreate: Boolean) {
        val P = com.hexotronic.fluxplayer.party.Party
        val entry = P.guestEntry()
        if (entry == null) {
            if (fromCreate && player.mediaItemCount == 0) finish() else showFeedback(FeedbackKind.INFO, "Keine Runde mehr", autoHideMs = 2000)
            return
        }
        party.guestLoaded()
        pendingTitle = null
        pendingStartMs = (P.guestStartSec() * 1000).toLong().coerceAtLeast(1L) // > 0: kein „Weiterschauen“ aus dem Verlauf
        startPlayback(listOf(entry), 0)
        player.playWhenReady = P.state?.playing ?: true
    }

    private fun partyJoin(text: String, fromCreate: Boolean) {
        val P = com.hexotronic.fluxplayer.party.Party
        ui.loadingMessage = "Trete der Runde bei …"
        P.join(this, text) { r ->
            ui.loadingMessage = null
            r.onSuccess { playPartyGuest(fromCreate) }.onFailure { e ->
                P.message = e.message ?: "Beitreten fehlgeschlagen"
                if (fromCreate && player.mediaItemCount == 0) {
                    Toast.makeText(this, P.message, Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    ui.dialog = PlayerDialog.PARTY
                }
            }
        }
    }

    override fun partyJoin(text: String) = partyJoin(text, false)

    override fun partyStart() {
        val P = com.hexotronic.fluxplayer.party.Party
        P.message = null
        party.startHost(this) { r ->
            r.onFailure { P.message = it.message ?: "Runde konnte nicht starten" }
            r.onSuccess { showFeedback(FeedbackKind.INFO, "Runde gestartet – Einladung teilen", autoHideMs = 2000) }
        }
    }

    override fun partyLeave() {
        val P = com.hexotronic.fluxplayer.party.Party
        if (P.isHost) {
            P.end()
            showFeedback(FeedbackKind.INFO, "Runde beendet", autoHideMs = 1500)
        } else if (P.isGuest) {
            P.leave()
            player.pause()
            showFeedback(FeedbackKind.INFO, "Runde verlassen", autoHideMs = 1500)
        }
        ui.dialog = null
    }

    override fun partyFeedback(text: String) = showFeedback(FeedbackKind.INFO, text, autoHideMs = 1500)

    override fun setSpeed(speed: Float) {
        applySpeed(speed)
        prefs.lastSpeed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
    }

    /**
     * Die Audio-Ausgabe von ExoPlayer unterstützt mindestens 0,1x. Darunter wird die Tonspur
     * deaktiviert, damit die Video-Uhr frei mit bis zu 0,05x laufen kann.
     */
    private fun applySpeed(speed: Float) {
        val s = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val mute = s < SLOWMO_AUDIO_LIMIT - 1e-4f
        if (mute != audioMutedForSlowMo) {
            audioMutedForSlowMo = mute
            ui.slowMoMuted = mute
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, mute)
                .build()
            showFeedback(
                FeedbackKind.INFO,
                if (mute) "Unter 0,1x ohne Ton" else "Ton wieder an",
                autoHideMs = 1500
            )
        }
        player.setPlaybackSpeed(s)
        glView.renderer.playbackSpeed = s
    }

    private fun updateContentFrameRate() {
        val fps = player.videoFormat?.frameRate ?: -1f
        glView.renderer.contentFrameRate = if (fps > 0f) fps else 0f
    }

    override fun setSlowMoBoost(enabled: Boolean) {
        ui.slowMoBoost = enabled
        prefs.slowMoBoost = enabled
        glView.renderer.slowMoBoost = enabled
    }

    override fun setUpscaler(mode: UpscalerMode) {
        if (mode == UpscalerMode.OFF) {
            setUpscalerEnabled(false)
            return
        }
        ui.upscaler = mode
        prefs.upscaler = mode
        if (ui.upscalerEnabled) glView.renderer.upscaler = mode
        glView.requestRender()
    }

    override fun setZoomUpscale(enabled: Boolean) {
        ui.zoomUpscale = enabled
        prefs.zoomUpscale = enabled
        glView.renderer.zoomUpscale = enabled
        glView.requestRender()
    }

    override fun setRenderScale(percent: Int) {
        ui.renderScale = percent
        prefs.renderScale = percent
        applyRenderScale()
        glView.requestRender()
    }

    override fun setDownscaleToDisplay(enabled: Boolean) {
        ui.downscaleToDisplay = enabled
        prefs.downscaleToDisplay = enabled
        glView.renderer.downscaleToDisplay = enabled
        glView.requestRender()
    }

    private var fixedSurface: Pair<Int, Int>? = null

    /** Downscaler: kleinere Render-Fläche, die Android beim Anzeigen hochskaliert (Hardware-Scaler). */
    private fun applyRenderScale() {
        val w = glView.width
        val h = glView.height
        if (w <= 0 || h <= 0) return
        val s = ui.renderScale.coerceIn(25, 100) / 100f
        if (s >= 0.999f) {
            if (fixedSurface != null) {
                glView.holder.setSizeFromLayout()
                fixedSurface = null
            }
            return
        }
        val size = Pair(maxOf(16, Math.round(w * s)), maxOf(16, Math.round(h * s)))
        if (size != fixedSurface) {
            glView.holder.setFixedSize(size.first, size.second)
            fixedSurface = size
        }
    }

    override fun setUpscalerEnabled(enabled: Boolean) {
        ui.upscalerEnabled = enabled
        prefs.upscalerEnabled = enabled
        glView.renderer.upscaler = if (enabled) ui.upscaler else UpscalerMode.OFF
        glView.requestRender()
        val what = if (ui.upscalerAuto) "automatisch" else ui.upscaler.label
        showFeedback(
            FeedbackKind.INFO,
            if (enabled) "Upscaler an ($what)" else "Upscaler aus",
            autoHideMs = 1500
        )
    }

    /** Startposition/Titel für das nächste Video (z. B. von einem anderen Gerät gesendet). */
    private var pendingStartMs = 0L
    private var pendingTitle: String? = null

    /** true, wenn die Activity nur für einen geteilten Upscaler-Link gestartet wurde (kein Video). */
    private var shaderOnlyLaunch = false

    override fun downloadUpscaler(id: String) {
        val entry = com.hexotronic.fluxplayer.data.UpscalerCatalog.byId(id) ?: return
        runUpscalerDownload(id, entry.url, entry.fileName, entry.name)
    }

    override fun downloadUpscalerFromUrl(url: String) {
        if (url.isBlank()) return
        runUpscalerDownload(com.hexotronic.fluxplayer.ui.player.CATALOG_URL_KEY, url, null, null)
    }

    private fun runUpscalerDownload(key: String, url: String, fileName: String?, label: String?) {
        if (key in ui.catalogProgress) return
        ui.catalogProgress = ui.catalogProgress + (key to -1f)
        ui.catalogMessage = null
        lifecycleScope.launch {
            var last = 0L
            val result = withContext(Dispatchers.IO) {
                com.hexotronic.fluxplayer.net.UpscalerDownloader.download(url, upscalerDir(), fileName) { p ->
                    val now = System.nanoTime()
                    if (now - last > 100_000_000L) {
                        last = now
                        runOnUiThread { if (key in ui.catalogProgress) ui.catalogProgress = ui.catalogProgress + (key to p) }
                    }
                }
            }
            ui.catalogProgress = ui.catalogProgress - key
            val file = result.fileName
            if (file != null) {
                refreshCustomUpscalers()
                val name = label ?: com.hexotronic.fluxplayer.data.UpscalerCatalog.displayName(file)
                val autoReal = ui.upscalerAuto && com.hexotronic.fluxplayer.data.UpscalerCatalog.AUTO_REAL
                    .any { com.hexotronic.fluxplayer.data.UpscalerCatalog.byId(it)?.fileName == file }
                if (autoReal) {
                    // Realfilm-Modell: Automatik bleibt an und nutzt es bei Filmen & Spielen
                    glView.requestRender()
                    ui.catalogMessage = "✓ $name geladen – die Automatik nutzt es bei Filmen & Spielen"
                } else {
                    selectCustomUpscaler(file)
                    ui.catalogMessage = "✓ $name geladen und aktiv"
                }
                showFeedback(FeedbackKind.INFO, "Upscaler: $name", autoHideMs = 2000)
            } else {
                ui.catalogMessage = (label?.let { "$it: " } ?: "") + (result.error ?: "Fehler")
            }
        }
    }

    // ------------------------------------------------------------------ FluxLink: an Gerät senden / fernsteuern

    private var remoteJob: Job? = null

    /** Fernsteuerung dieses Players von einem anderen Gerät. */
    private val lanControl: (String, Long, Double) -> Unit = { action, pos, value ->
        when (action) {
            "play" -> player.play()
            "pause" -> player.pause()
            "toggle" -> if (player.isPlaying) player.pause() else player.play()
            "seek" -> player.seekTo(pos.coerceAtLeast(0))
            "volume" -> if (!value.isNaN()) player.volume = value.toFloat().coerceIn(0f, 1f)
            "stop" -> {
                player.pause()
                close()
            }
        }
        showFeedback(
            FeedbackKind.INFO,
            "Fernbedienung: " + when (action) {
                "play" -> "Abspielen"; "pause" -> "Pause"; "toggle" -> "Pause/Abspielen"; "seek" -> "Springen"
                "volume" -> "Lautstärke"; else -> "Beenden"
            },
            autoHideMs = 1200
        )
    }

    private val lanStatus: () -> org.json.JSONObject = {
        val state = when {
            player.mediaItemCount == 0 -> "idle"
            player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) -> "playing"
            else -> "paused"
        }
        org.json.JSONObject().put("state", state).put("title", ui.title).put("position", player.currentPosition)
            .put("duration", player.duration.coerceAtLeast(0)).put("speed", player.playbackParameters.speed.toDouble())
    }

    override fun castTo(deviceId: String) {
        val d = com.hexotronic.fluxplayer.lan.LanManager.devices.firstOrNull { it.id == deviceId } ?: return
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        if (uri == null) {
            ui.castMessage = "Es läuft gerade kein Video."
            return
        }
        val title = ui.title
        val pos = player.currentPosition
        ui.castBusy = true
        ui.castMessage = null
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.hexotronic.fluxplayer.lan.LanManager.castTo(d.id, uri, title, pos) } }
            ui.castBusy = false
            r.onSuccess {
                player.pause()
                ui.remote = RemoteState(d.id, d.name, "loading", title, pos, player.duration.coerceAtLeast(0))
                ui.castMessage = "✓ Gesendet an ${d.name}"
                startRemotePolling()
            }.onFailure { ui.castMessage = it.message ?: "Senden fehlgeschlagen" }
        }
    }

    override fun pairAndCast(deviceId: String, code: String) {
        val d = com.hexotronic.fluxplayer.lan.LanManager.devices.firstOrNull { it.id == deviceId } ?: return
        ui.castBusy = true
        ui.castMessage = null
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.hexotronic.fluxplayer.lan.LanManager.pair(d, code) } }
            ui.castBusy = false
            r.onSuccess { castTo(deviceId) }.onFailure { ui.castMessage = it.message ?: "Koppeln fehlgeschlagen" }
        }
    }

    override fun remoteControl(action: String, positionMs: Long) {
        val r = ui.remote ?: return
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { com.hexotronic.fluxplayer.lan.LanManager.control(r.deviceId, action, positionMs) }
            }
            res.onFailure { ui.castMessage = it.message ?: "Fehler" }
            if (action == "seek") ui.remote = ui.remote?.copy(position = positionMs)
        }
    }

    override fun endRemote(takeBack: Boolean) {
        val r = ui.remote ?: return
        remoteJob?.cancel()
        ui.remote = null
        lifecycleScope.launch {
            val st = withContext(Dispatchers.IO) {
                runCatching {
                    val s = com.hexotronic.fluxplayer.lan.LanManager.status(r.deviceId)
                    com.hexotronic.fluxplayer.lan.LanManager.control(r.deviceId, "stop")
                    s
                }.getOrNull()
            }
            if (takeBack) {
                player.seekTo(st?.optLong("position", r.position) ?: r.position)
                player.play()
                ui.castMessage = "✓ Weiter auf diesem Gerät"
                openDialog(null)
            } else {
                ui.castMessage = "✓ Auf ${r.deviceName} beendet"
            }
        }
    }

    private fun startRemotePolling() {
        remoteJob?.cancel()
        remoteJob = lifecycleScope.launch {
            var failures = 0
            while (isActive && ui.remote != null) {
                val r = ui.remote ?: break
                val st = withContext(Dispatchers.IO) {
                    runCatching { com.hexotronic.fluxplayer.lan.LanManager.status(r.deviceId) }.getOrNull()
                }
                if (st == null) {
                    if (++failures >= 4) ui.castMessage = "Verbindung zu ${r.deviceName} unterbrochen"
                } else {
                    failures = 0
                    ui.remote = ui.remote?.copy(
                        state = st.optString("state", r.state),
                        title = st.optString("title", r.title).ifBlank { r.title },
                        position = st.optLong("position", r.position),
                        duration = st.optLong("duration", r.duration)
                    )
                }
                delay(1000)
            }
        }
    }

    override fun startMirror(deviceId: String) {
        val w = glView.width
        val h = glView.height
        val title = ui.title
        ui.castBusy = true
        ui.castMessage = null
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    com.hexotronic.fluxplayer.lan.LanManager.startMirror(glView.renderer, { glView.requestRender() }, w, h, title, deviceId)
                }
            }
            ui.castBusy = false
            ui.castMessage = r.fold({ "✓ Live-Spiegelung läuft" }, { it.message ?: "Spiegeln fehlgeschlagen" })
        }
    }

    override fun stopMirror() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { com.hexotronic.fluxplayer.lan.LanManager.stopMirror() }
            ui.castMessage = "Spiegelung beendet"
        }
    }

    override fun openWebsite(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: Exception) {
            Toast.makeText(this, "Kein Browser gefunden", Toast.LENGTH_SHORT).show()
        }
    }

    override fun loadCustomUpscaler() {
        try {
            upscalerPicker.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            Toast.makeText(this, "Kein Dateimanager verfügbar", Toast.LENGTH_SHORT).show()
        }
    }

    override fun selectCustomUpscaler(name: String) {
        prefs.customUpscaler = name
        refreshCustomUpscalers()
        if (ui.upscalerAuto) setUpscalerAuto(false)
        if (!ui.upscalerEnabled) setUpscalerEnabled(true)
        setUpscaler(UpscalerMode.CUSTOM)
    }

    override fun deleteCustomUpscaler(name: String) {
        java.io.File(upscalerDir(), name).delete()
        if (prefs.customUpscaler == name) {
            prefs.customUpscaler = null
            if (ui.upscaler == UpscalerMode.CUSTOM) setUpscaler(UpscalerMode.EDGE)
        }
        refreshCustomUpscalers()
    }

    override fun setArtifactMask(level: Int) {
        ui.artifactMask = level
        prefs.artifactMask = level
        glView.renderer.artifactMask = level
        glView.requestRender()
    }

    override fun setDeinterlace(on: Boolean) {
        ui.deinterlace = on
        prefs.deinterlace = on
        glView.renderer.deinterlace = on
        glView.requestRender()
    }

    override fun setUpscalerAuto(auto: Boolean) {
        ui.upscalerAuto = auto
        prefs.upscalerAuto = auto
        glView.renderer.upscalerAuto = auto
        glView.requestRender()
    }

    override fun setUpscaleAiFilm(on: Boolean) {
        ui.upscaleAiFilm = on
        prefs.upscaleAiFilm = on
        glView.renderer.aiForFilm = on
        glView.renderer.resetContent()
        glView.requestRender()
    }

    override fun setUpscaleContent(type: String) {
        ui.upscaleContent = type
        prefs.upscaleContent = type
        glView.renderer.contentType = type
        glView.renderer.resetContent()
        glView.requestRender()
    }

    override fun setUpscaleFactor(factor: Float) {
        ui.upscaleFactor = factor
        prefs.upscaleFactor = factor
        glView.renderer.upscaleFactor = factor
        glView.requestRender()
    }

    override fun setSharpness(value: Float) {
        ui.sharpness = value
        prefs.sharpness = value
        glView.renderer.sharpness = value
        glView.requestRender()
    }

    override fun setFrameGenMode(mode: FrameGenMode) {
        ui.frameGenMode = mode
        prefs.frameGenMode = mode
        glView.renderer.mode = mode
    }

    override fun setFrameGenQuality(quality: FrameGenQuality) {
        ui.frameGenQuality = quality
        prefs.frameGenQuality = quality
        glView.renderer.quality = quality
    }

    override fun setFrameGenFps(fps: Int) {
        ui.frameGenFps = fps
        prefs.frameGenFps = fps
        applyDisplayMode(fps)
    }

    override fun setCustomMotion(params: com.hexotronic.fluxplayer.data.MotionParams) {
        ui.customMotion = params
        prefs.customMotion = params
        glView.renderer.customMotion = params
        if (ui.frameGenQuality != FrameGenQuality.CUSTOM) setFrameGenQuality(FrameGenQuality.CUSTOM)
        glView.requestRender()
    }

    override fun setCustomAspect(ratio: Float) {
        ui.customAspect = ratio
        prefs.customAspect = ratio
        zoom.customRatio = ratio
        setAspect(AspectMode.CUSTOM)
    }

    override fun setShowStats(enabled: Boolean) {
        ui.showStats = enabled
        prefs.showStats = enabled
        glView.renderer.statsEnabled = enabled
    }

    override fun setAspect(mode: AspectMode) {
        zoom.setAspect(mode)
        applyZoom()
    }

    override fun setZoomPercent(percent: Int) {
        zoom.setScale(percent / 100f)
        applyZoom()
    }

    override fun resetZoom() {
        zoom.reset()
        applyZoom()
    }

    override fun setAdjustments(values: FloatArray) {
        ui.adjustments = values
        glView.renderer.adjustments = values
        glView.requestRender()
    }

    override fun audioEffects(): AudioEffects = effects

    override fun setBoost(percent: Int) {
        effects.setBoost(percent)
        ui.boostPercent = effects.boostPercent
    }

    override fun setSleepTimer(minutes: Int) {
        when {
            minutes == 0 -> {
                ui.sleepEndsAt = null
                ui.sleepAtEnd = false
                showFeedback(FeedbackKind.INFO, "Sleep-Timer aus")
            }
            minutes < 0 -> {
                ui.sleepEndsAt = null
                ui.sleepAtEnd = true
                showFeedback(FeedbackKind.INFO, "Pause am Ende des Videos", autoHideMs = 1500)
            }
            else -> {
                ui.sleepAtEnd = false
                ui.sleepEndsAt = System.currentTimeMillis() + minutes * 60_000L
                showFeedback(FeedbackKind.INFO, "Sleep-Timer: $minutes Min.", autoHideMs = 1500)
            }
        }
    }

    override fun cycleRepeat() {
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
    }

    override fun toggleShuffle() {
        player.shuffleModeEnabled = !player.shuffleModeEnabled
    }

    override fun abRepeat() {
        val pos = player.currentPosition
        when {
            ui.abStart == null -> {
                ui.abStart = pos
                showFeedback(FeedbackKind.INFO, "Punkt A: ${Format.time(pos)}", autoHideMs = 1500)
            }
            ui.abEnd == null -> {
                val a = ui.abStart ?: 0L
                if (pos > a + 500) {
                    ui.abEnd = pos
                    player.seekTo(a)
                    showFeedback(FeedbackKind.INFO, "A-B: ${Format.time(a)} – ${Format.time(pos)}", autoHideMs = 1500)
                } else {
                    showFeedback(FeedbackKind.INFO, "B muss nach A liegen", autoHideMs = 1500)
                }
            }
            else -> {
                ui.abStart = null
                ui.abEnd = null
                showFeedback(FeedbackKind.INFO, "A-B-Wiederholung aus")
            }
        }
    }

    override fun snapshot() {
        glView.renderer.requestSnapshot { bmp ->
            mainHandler.post {
                if (bmp == null) {
                    Toast.makeText(this, "Kein Bild verfügbar", Toast.LENGTH_SHORT).show()
                } else {
                    saveSnapshot(bmp)
                }
            }
        }
    }

    private fun saveSnapshot(raw: Bitmap) {
        val vs = player.videoSize
        val par = if (vs.pixelWidthHeightRatio > 0) vs.pixelWidthHeightRatio else 1f
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val bmp = if (abs(par - 1f) > 0.01f) {
                        Bitmap.createScaledBitmap(raw, (raw.width * par).roundToInt(), raw.height, true)
                    } else raw
                    val name = "FluxPlayer_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".png"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FluxPlayer")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: return@withContext null
                        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                        "Bilder/FluxPlayer/$name"
                    } else {
                        val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: return@withContext null
                        val file = java.io.File(dir, name)
                        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        file.absolutePath
                    }
                } catch (e: Exception) {
                    null
                }
            }
            Toast.makeText(
                this@PlayerActivity,
                if (result != null) "Schnappschuss gespeichert: $result" else "Speichern fehlgeschlagen",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun enterPip() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "Bild-in-Bild wird nicht unterstützt", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            enterPictureInPictureMode(pipParams())
        } catch (e: Exception) {
            Toast.makeText(this, "Bild-in-Bild nicht möglich", Toast.LENGTH_SHORT).show()
        }
    }

    override fun setOrientation(mode: OrientationMode) {
        ui.orientation = mode
        prefs.orientation = mode
        applyOrientation()
    }

    override fun toggleBackground() {
        val enabled = !ui.backgroundPlayback
        ui.backgroundPlayback = enabled
        prefs.backgroundPlayback = enabled
        if (enabled && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        showFeedback(FeedbackKind.INFO, if (enabled) "Hintergrundwiedergabe an" else "Hintergrundwiedergabe aus", autoHideMs = 1500)
    }

    override fun setDecoder(pref: DecoderPreference) {
        ui.decoder = pref
        prefs.decoder = pref
        PlayerHolder.setDecoder(pref)
        if (player.mediaItemCount > 0) {
            val pos = player.currentPosition
            val playing = player.playWhenReady
            player.stop()
            player.prepare()
            player.seekTo(pos)
            player.playWhenReady = playing
        }
    }

    override fun playIndex(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        val id = player.getMediaItemAt(index).mediaId
        player.seekTo(index, if (prefs.resumePlayback) resumePositionFor(id) else 0L)
        player.play()
    }

    override fun retry() {
        ui.error = null
        if (player.mediaItemCount == 0) {
            lastResolve?.let { (u, h) -> resolveAndPlay(u, h) }
            return
        }
        triedFfmpegExtractor.clear()
        triedSoftwareDecoder = false
        formatCheckedFor = null
        vlcTried.clear()
        ui.errorVlc = false
        player.prepare()
        player.play()
    }

    override fun chooseCandidate(entry: MediaEntry) {
        ui.choices = null
        startPlayback(listOf(entry), 0)
    }

    override fun dismissChoices() {
        ui.choices = null
        if (player.mediaItemCount == 0) finish()
    }

    override fun mediaInfo(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val item = player.currentMediaItem
        out += "Allgemein" to ""
        out += "Titel" to (item?.mediaMetadata?.title?.toString() ?: "–")
        out += "Adresse" to (item?.mediaId ?: "–")
        out += "Dauer" to if (ui.duration > 0) Format.time(ui.duration) else if (ui.isLive) "Live" else "–"
        player.videoFormat?.let { f ->
            out += "Video" to ""
            out += "Auflösung" to ui.videoSize
            out += "Codec" to (codecName(f.sampleMimeType) ?: "–") + (f.codecs?.let { " ($it)" } ?: "")
            if (f.frameRate > 0) out += "Bildrate" to String.format(Locale.GERMANY, "%.3f fps", f.frameRate)
            if (f.bitrate > 0) out += "Bitrate" to "${f.bitrate / 1000} kbit/s"
            out += "Decoder" to (ui.decoderName ?: "–")
        }
        player.audioFormat?.let { f ->
            out += "Audio" to ""
            out += "Codec" to (codecName(f.sampleMimeType) ?: "–")
            if (f.channelCount > 0) out += "Kanäle" to f.channelCount.toString()
            if (f.sampleRate > 0) out += "Abtastrate" to "${f.sampleRate} Hz"
            f.language?.let { out += "Sprache" to it }
            out += "Decoder" to (ui.audioDecoderName ?: "–")
        }
        out += "Frame-Generierung" to ""
        out += "Modus" to ui.frameGenMode.label + " · " + ui.frameGenQuality.label
        out += "Display" to String.format(Locale.GERMANY, "%.0f Hz", ui.displayHz)
        out += "Upscaler" to ui.upscaler.label + String.format(Locale.GERMANY, " · Schärfe %d %%", (ui.sharpness * 100).roundToInt())
        if (ui.upscaleInfo.isNotEmpty()) out += "Auflösung" to ui.upscaleInfo
        ui.stats?.let { s -> out += "Aktive Stufe" to s.qualityLabel + if (s.boosted) " (Zeitlupen-Boost)" else "" }
        ui.stats?.let { s ->
            out += "Quelle" to String.format(Locale.GERMANY, "%.2f fps", s.sourceFps)
            out += "Ausgabe" to String.format(Locale.GERMANY, "%.1f fps (%d %% generiert)", s.outputFps, s.generatedPercent)
        }
        return out
    }

    override fun frameStep(dir: Int) {
        if (!ui.seekable || player.mediaItemCount == 0) return
        player.pause()
        val fps = player.videoFormat?.frameRate?.takeIf { it > 1f } ?: 25f
        val step = (1000f / fps).roundToLong().coerceAtLeast(1L)
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.setSeekParameters(SeekParameters.EXACT)
        player.seekTo((player.currentPosition + dir * step).coerceIn(0L, dur))
        showFeedback(FeedbackKind.INFO, if (dir > 0) "Ein Bild vor" else "Ein Bild zurück", autoHideMs = 600)
        userInteracted()
    }

    override fun setNightMode(on: Boolean) {
        effects.nightMode = on
        ui.nightMode = on
        showFeedback(FeedbackKind.VOLUME, if (on) "Nachtmodus an" else "Nachtmodus aus", autoHideMs = 1000)
    }

    override fun setNormalize(on: Boolean) {
        effects.normalize = on
        ui.normalize = on
        showFeedback(FeedbackKind.VOLUME, if (on) "Lautstärke angleichen an" else "Lautstärke angleichen aus", autoHideMs = 1000)
    }

    override fun setDialog(level: String) {
        effects.dialog = level
        ui.dialogBoost = effects.dialog
        val lv = com.hexotronic.fluxplayer.player.DialogBoost.LEVELS.firstOrNull { it.id == ui.dialogBoost }
        showFeedback(FeedbackKind.VOLUME, "Dialog verstärken: ${lv?.label ?: "Aus"}", autoHideMs = 1000)
    }

    override fun setAudioDelay(ms: Int) {
        com.hexotronic.fluxplayer.player.AudioOutput.set(prefs, ms)
        syncAudioOut()
    }

    override fun resetAudioDelay() {
        com.hexotronic.fluxplayer.player.AudioOutput.resetDevice(prefs)
        syncAudioOut()
    }

    override fun toggleRemainingTime() {
        ui.showRemaining = !ui.showRemaining
    }

    // ============================================================================== Kapitel, Lesezeichen, Fortsetzen

    /** Kapitel (aus der Datei) und Lesezeichen des Videos laden – nur lokale Dateien bzw. content:// */
    private fun loadMediaExtras(id: String?) {
        if (id == extrasFor) return
        extrasFor = id
        extrasJob?.cancel()
        ui.chapters = emptyList()
        ui.chapterIndex = -1
        ui.skip = null
        ui.bookmarks = id?.let { fileStates.get(it)?.bookmarks }.orEmpty()
        ui.bookmarkThumbs = emptyMap()
        if (id == null) return
        val uri = Uri.parse(id)
        val scheme = uri.scheme?.lowercase()
        extrasJob = lifecycleScope.launch {
            val thumbs = withContext(Dispatchers.IO) { ui.bookmarks.mapNotNull { b -> loadBookmarkThumb(id, b.ms)?.let { b.ms to it } }.toMap() }
            if (extrasFor == id) ui.bookmarkThumbs = thumbs
            if (scheme != null && scheme != "content" && scheme != "file" && scheme != "nas" && scheme != "gdrive") return@launch
            val list = withContext(Dispatchers.IO) {
                try {
                    if (scheme == "nas" || scheme == "gdrive") {
                        // Kapitel stehen am Anfang (MP4 moov/MKV Chapters) – liest nur wenige Blöcke vom NAS / aus Drive
                        (if (scheme == "gdrive") com.hexotronic.fluxplayer.gdrive.GDrive.get(this@PlayerActivity).open(id)
                        else com.hexotronic.fluxplayer.nas.NasManager.get(this@PlayerActivity).open(id)).use { r ->
                            ChapterReader.read(object : ChapterReader.Source {
                                override val size: Long get() = r.size
                                override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = r.read(pos, buf, off, len)
                            })
                        }
                    } else if (scheme == "content") {
                        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            java.io.FileInputStream(pfd.fileDescriptor).use { ChapterReader.read(ChapterReader.ChannelSource(it.channel)) }
                        }.orEmpty()
                    } else {
                        java.io.File(uri.path ?: id).takeIf { it.isFile }?.let { ChapterReader.read(it) }.orEmpty()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Kapitel nicht lesbar", e)
                    emptyList()
                }
            }
            if (extrasFor == id) {
                ui.chapters = list
                updateChapter(player.currentPosition)
            }
        }
    }

    private fun updateChapter(pos: Long) {
        val list = ui.chapters
        if (list.isEmpty()) return
        val dur = ui.duration
        if (dur > 0 && list.last().endMs == Long.MAX_VALUE) ui.chapters = list.dropLast(1) + list.last().copy(endMs = dur)
        val i = ChapterReader.indexAt(ui.chapters, pos)
        if (i != ui.chapterIndex) ui.chapterIndex = i
        var skip: ChapterReader.Skip? = null
        if (i >= 0 && prefs.skipIntro) {
            val c = ui.chapters[i]
            val end = if (dur > 0) minOf(c.endMs, dur) else c.endMs
            val kind = ChapterReader.skipKind(c.title)
            if (kind != null && pos < end - 1500 && end - c.startMs < 600_000) skip = kind
        }
        // Countdown-Karte zeigt schon „Jetzt ansehen“
        if (skip == ChapterReader.Skip.CREDITS && ui.upNext != null) skip = null
        if (skip != ui.skip) ui.skip = skip
    }

    override fun seekTo(ms: Long) {
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(ms.coerceIn(0L, dur))
        ui.position = ms
        updateChapter(ms)
        userInteracted()
    }

    override fun chapterNav(dir: Int) {
        val list = ui.chapters
        if (list.isEmpty()) return
        val pos = player.currentPosition
        val i = ChapterReader.indexAt(list, pos)
        val k = if (dir > 0) i + 1 else if (i >= 0 && pos - list[i].startMs > 3000) i else i - 1
        val c = list.getOrNull(k.coerceAtLeast(0)) ?: return
        seekTo(c.startMs)
        showFeedback(FeedbackKind.INFO, "Kapitel: ${c.title}", autoHideMs = 1200)
    }

    override fun skipChapter() {
        val c = ui.chapters.getOrNull(ui.chapterIndex) ?: return
        val kind = ChapterReader.skipKind(c.title)
        if (kind == ChapterReader.Skip.CREDITS && player.hasNextMediaItem()) {
            next()
            return
        }
        val dur = ui.duration
        val end = if (dur > 0) minOf(c.endMs, dur) else c.endMs
        seekTo(end + 50)
        showFeedback(FeedbackKind.INFO, if (kind == ChapterReader.Skip.INTRO) "Intro übersprungen" else "Abspann übersprungen", autoHideMs = 1200)
    }

    override fun addBookmark() {
        val id = player.currentMediaItem?.mediaId ?: return
        if (ui.duration <= 0 || !ui.seekable) {
            showFeedback(FeedbackKind.INFO, "Lesezeichen gibt es für Videos mit fester Länge", autoHideMs = 1500)
            return
        }
        val t = player.currentPosition
        val list = ui.bookmarks
        if (list.any { abs(it.ms - t) < 1000 }) {
            showFeedback(FeedbackKind.INFO, "Hier ist schon ein Lesezeichen", autoHideMs = 1200)
            return
        }
        val name = ui.chapters.getOrNull(ChapterReader.indexAt(ui.chapters, t))?.title ?: "Lesezeichen ${list.size + 1}"
        setBookmarks(id, (list + Bookmark(t, name)).sortedBy { it.ms }.takeLast(100))
        showFeedback(FeedbackKind.INFO, "Lesezeichen bei ${Format.time(t)}", autoHideMs = 1400)
        // kleines Vorschaubild aus dem aktuellen Bild
        glView.renderer.requestSnapshot { bmp ->
            if (bmp == null) return@requestSnapshot
            lifecycleScope.launch {
                val img = withContext(Dispatchers.IO) { saveBookmarkThumb(id, t, bmp) }
                if (img != null && extrasFor == id) ui.bookmarkThumbs = ui.bookmarkThumbs + (t to img)
            }
        }
    }

    override fun removeBookmark(ms: Long) {
        val id = player.currentMediaItem?.mediaId ?: return
        setBookmarks(id, ui.bookmarks.filter { it.ms != ms })
        ui.bookmarkThumbs = ui.bookmarkThumbs - ms
        lifecycleScope.launch(Dispatchers.IO) { bookmarkThumbFile(id, ms).delete() }
    }

    override fun renameBookmark(ms: Long, name: String) {
        val id = player.currentMediaItem?.mediaId ?: return
        val n = name.trim().take(80)
        if (n.isEmpty()) return
        setBookmarks(id, ui.bookmarks.map { if (it.ms == ms) it.copy(name = n) else it })
    }

    private fun setBookmarks(id: String, list: List<Bookmark>) {
        ui.bookmarks = list
        fileStates.update(id) { it.copy(bookmarks = list) }
    }

    private fun bookmarkThumbFile(id: String, ms: Long): java.io.File {
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        return java.io.File(java.io.File(filesDir, "bookmarks"), "${h}_$ms.jpg")
    }

    private fun saveBookmarkThumb(id: String, ms: Long, bmp: Bitmap): androidx.compose.ui.graphics.ImageBitmap? = try {
        val w = 256
        val h = (w.toFloat() * bmp.height / bmp.width.coerceAtLeast(1)).toInt().coerceIn(1, 512)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val f = bookmarkThumbFile(id, ms)
        f.parentFile?.mkdirs()
        f.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        small.asImageBitmap()
    } catch (e: Exception) {
        Log.w(TAG, "Vorschaubild für Lesezeichen", e)
        null
    }

    private fun loadBookmarkThumb(id: String, ms: Long): androidx.compose.ui.graphics.ImageBitmap? {
        val f = bookmarkThumbFile(id, ms)
        if (!f.isFile) return null
        return android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap()
    }

    /** Hinweis „Fortgesetzt bei …“ mit „Von vorne“ für einige Sekunden */
    private fun showResumed(ms: Long) {
        resumeJob?.cancel()
        ui.resumedAt = ms.takeIf { it > 0 }
        if (ms > 0) resumeJob = lifecycleScope.launch {
            delay(9000)
            ui.resumedAt = null
        }
    }

    override fun resumeChoice(fromStart: Boolean) {
        resumeJob?.cancel()
        ui.resumedAt = null
        if (fromStart) {
            seekTo(0)
            showFeedback(FeedbackKind.INFO, "Von vorne", autoHideMs = 900)
        }
    }
    // ------------------------------------------------------------------ Ausschnitt speichern
    private var clipJob: Job? = null
    @Volatile private var clipCancelled = false
    private var clipSaved: Pair<Uri, String>? = null

    private fun clipSource(): Triple<Uri, Map<String, String>, String>? {
        val item = player.currentMediaItem ?: return null
        val uri = item.localConfiguration?.uri ?: Uri.parse(item.mediaId)
        return Triple(uri, PlayerHolder.headersOf(item), item.mediaMetadata.title?.toString() ?: ui.title)
    }

    private fun currentAudioLanguage(): String? = player.currentTracks.groups
        .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
        ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } }

    override fun clipOpen() {
        if (ui.clipProgress != null) { openDialog(PlayerDialog.CLIP); return }
        val dur = player.duration.takeIf { it > 0 } ?: ui.duration
        val a = ui.abStart
        val b = ui.abEnd
        if (a != null && b != null && b > a) {
            ui.clipStart = a
            ui.clipEnd = b
        } else {
            val p = player.currentPosition.coerceIn(0, dur)
            ui.clipStart = p
            ui.clipEnd = min(p + 30_000, dur).let { if (it <= p) dur else it }
        }
        ui.clipDone = null
        ui.clipError = null
        ui.clipNotes = emptyList()
        ui.clipInfo = null
        openDialog(PlayerDialog.CLIP)
        refreshClipPlan()
    }

    /** nach einem Absturz beim Speichern: unterbrochener Ausschnitt (halbe Datei schon gelöscht) */
    private var clipRetry: ClipExport.Pending? = null
    private var clipRetryNote: String? = null

    private fun recoverClip() {
        lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) { ClipExport.recover(this@PlayerActivity) } ?: return@launch
            clipRetry = p
            Toast.makeText(this@PlayerActivity, "„${p.name}“ wurde nicht fertig gespeichert – die halbe Datei ist gelöscht.", Toast.LENGTH_LONG).show()
            offerClipRetry()
        }
    }

    /** läuft gerade dasselbe Video? Dann den Ausschnitt-Dialog mit denselben Zeiten öffnen – ein Tippen speichert neu */
    private fun offerClipRetry() {
        val p = clipRetry ?: return
        val src = clipSource() ?: return
        if (src.first.toString() != p.source || ui.clipProgress != null) return
        clipRetry = null
        ui.clipStart = p.startMs
        ui.clipEnd = p.endMs
        ui.clipAudioOnly = p.audioOnly
        ui.clipDone = null
        ui.clipError = null
        ui.clipInfo = null
        clipRetryNote = "Beim letzten Mal nicht fertig gespeichert (App beendet oder abgestürzt) – „Speichern“ versucht es noch einmal."
        ui.clipNotes = listOf(clipRetryNote!!)
        openDialog(PlayerDialog.CLIP)
        refreshClipPlan()
    }

    private fun refreshClipPlan() {
        val (uri, headers, _) = clipSource() ?: return
        val lang = currentAudioLanguage()
        val audioOnly = ui.clipAudioOnly
        lifecycleScope.launch {
            val plan = withContext(Dispatchers.IO) { ClipExport.preview(this@PlayerActivity, uri, headers, audioOnly, lang) }
            if (audioOnly != ui.clipAudioOnly || ui.clipProgress != null) return@launch
            ui.clipError = plan.error
            ui.clipNotes = listOfNotNull(clipRetryNote) + plan.notes
            ui.clipInfo = plan.summary.ifBlank { null }
        }
    }

    override fun clipSet(startMs: Long, endMs: Long) {
        if (ui.clipProgress != null) return
        val dur = (player.duration.takeIf { it > 0 } ?: ui.duration).coerceAtLeast(0)
        val s = startMs.coerceIn(0, dur)
        val e = endMs.coerceIn(0, dur)
        ui.clipStart = s
        ui.clipEnd = e
        ui.clipDone = null
        if (ui.clipError == "„Bis“ muss nach „Von“ liegen.") ui.clipError = null
    }

    override fun clipAudioOnly(on: Boolean) {
        if (ui.clipProgress != null) return
        ui.clipAudioOnly = on
        ui.clipDone = null
        ui.clipInfo = null
        refreshClipPlan()
    }

    override fun clipSave() {
        if (ui.clipProgress != null) return
        val (uri, headers, title) = clipSource() ?: return
        val start = ui.clipStart
        val end = ui.clipEnd
        if (end <= start + 200) { ui.clipError = "„Bis“ muss nach „Von“ liegen."; return }
        val audioOnly = ui.clipAudioOnly
        val lang = currentAudioLanguage()
        clipCancelled = false
        clipRetryNote = null
        ui.clipError = null
        ui.clipDone = null
        ui.clipProgress = 0f
        clipJob = lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    ClipExport.save(this@PlayerActivity, uri, headers, title, start, end, audioOnly, lang, { clipCancelled }) { p ->
                        mainHandler.post { if (ui.clipProgress != null) ui.clipProgress = p }
                    }
                }
            }
            ui.clipProgress = null
            r.onSuccess { saved ->
                clipSaved = saved.uri to (if (audioOnly) "audio/*" else "video/*")
                ui.clipCanShare = saved.uri.scheme == "content"
                val realStart = saved.result.startUs / 1000
                ui.clipDone = "Gespeichert unter ${saved.location}:\n${saved.name}" +
                    if (realStart < start - 300) "\nBeginnt beim Schlüsselbild ${Format.time(realStart)}." else ""
                if (ui.dialog != PlayerDialog.CLIP) Toast.makeText(this@PlayerActivity, "Ausschnitt gespeichert: ${saved.name}", Toast.LENGTH_LONG).show()
            }.onFailure { e ->
                ui.clipError = if (e is java.util.concurrent.CancellationException) "Abgebrochen." else e.message ?: "Speichern fehlgeschlagen"
                if (ui.dialog != PlayerDialog.CLIP && e !is java.util.concurrent.CancellationException) {
                    Toast.makeText(this@PlayerActivity, ui.clipError, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun clipCancel() {
        clipCancelled = true
    }

    override fun clipShare() {
        val (uri, mime) = clipSaved ?: return
        if (uri.scheme != "content") return
        runCatching {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Ausschnitt teilen"
                )
            )
        }
    }
}
