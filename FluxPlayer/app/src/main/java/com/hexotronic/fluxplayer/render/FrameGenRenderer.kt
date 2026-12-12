package com.hexotronic.fluxplayer.render

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.UpscalerMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Laufzeit-Statistik für das Overlay. */
data class RenderStats(
    val sourceFps: Float,
    val outputFps: Float,
    val generatedPercent: Int,
    val activeMode: String,
    val frameWidth: Int,
    val frameHeight: Int,
    val flowWidth: Int,
    val flowHeight: Int,
    val timestampMode: Boolean,
    val qualityLabel: String,
    val boosted: Boolean,
    val bidirectional: Boolean,
    val upscaler: String,
    val upscaleFactor: Float,
    val latencyMs: Int,
    val sourceWidth: Int = frameWidth,
    val sourceHeight: Int = frameHeight,
    /** Zeilensprung erkannt und Halbbilder getrennt. */
    val deinterlacing: Boolean = false
)

/**
 * OpenGL-ES-3-Renderer mit Frame-Generierung.
 *
 * Der Decoder (ExoPlayer/MediaCodec) schreibt in eine [SurfaceTexture]. Jedes neue Bild wird mit
 * seinem Präsentationszeitstempel in einen Ringpuffer kopiert. Bei jedem Bildschirm-Refresh wird
 * das zum aktuellen Zeitpunkt passende Bild angezeigt – liegt der Zeitpunkt zwischen zwei Bildern,
 * wird ein Zwischenbild erzeugt (Überblendung oder bewegungskompensiert).
 */
class FrameGenRenderer : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    interface Listener {
        /** Wird auf dem GL-Thread aufgerufen, sobald eine (neue) Video-Surface bereitsteht. */
        fun onVideoSurfaceCreated(surface: Surface, previous: Surface?, previousTexture: SurfaceTexture?)
        fun onRenderStats(stats: RenderStats)
        fun onRendererError(message: String)
        /** Direktanzeige wurde aktiv (auto = wegen des Grafikchips gewählt). */
        fun onDirectMode(gpu: String, auto: Boolean) {}
    }

    @Volatile var listener: Listener? = null
    @Volatile var renderRequester: (() -> Unit)? = null

    @Volatile var mode: FrameGenMode = FrameGenMode.MOTION
    @Volatile var quality: FrameGenQuality = FrameGenQuality.BALANCED
    /** Parameter für FrameGenQuality.CUSTOM. */
    @Volatile var customMotion: com.hexotronic.fluxplayer.data.MotionParams = FrameGenQuality.CUSTOM.params
    /** true während der Wiedergabe (Zeitstempel beachten), false bei Pause (neuestes Bild zeigen). */
    @Volatile var realtime: Boolean = true
    /** Videorechteck normiert auf die View: links, oben, rechts, unten. */
    @Volatile var displayRect: FloatArray = floatArrayOf(0f, 0f, 1f, 1f)
    /** Helligkeit, Kontrast, Sättigung, Gamma. */
    @Volatile var adjustments: FloatArray = floatArrayOf(0f, 1f, 1f, 1f)
    /** Volle Aufbereitung oder Direktanzeige (siehe [RenderPath]). */
    @Volatile var renderPath: com.hexotronic.fluxplayer.data.RenderPath = com.hexotronic.fluxplayer.data.RenderPath.AUTO
    /** Name des Grafikchips (GL_RENDERER), nach dem Start des Renderers bekannt. */
    @Volatile var gpuName: String = ""
        private set
    /** Gerade in der Direktanzeige? (für Statistik und Hinweise) */
    @Volatile var directActive: Boolean = false
        private set
    @Volatile var statsEnabled: Boolean = false
    @Volatile var nominalVsyncNs: Long = 16_666_667L
    /** Ziel-Ausgabebildrate (0 = jede Display-Aktualisierung). */
    @Volatile var targetFps: Int = 0
    @Volatile var upscaler: UpscalerMode = UpscalerMode.OFF
    /** Hochrechnen auf das Vielfache der Videoauflösung; 0 = automatisch (Displayauflösung). */
    @Volatile var upscaleFactor: Float = 0f
    /** Modell und Faktor automatisch wählen (mit Herunterschalten bei Rucklern). */
    @Volatile var upscalerAuto: Boolean = false
    /** Artefakt-Schutz: 0 = an unsicheren Stellen überblenden, 1 = nächstes Originalbild, 2 = stark. */
    @Volatile var artifactMask: Int = 1
    /** Inhalt für die Automatik: "auto" (erkennen), "film" (Film & Spiele), "anime" (Anime & Zeichentrick). */
    @Volatile var contentType: String = "auto"
    /** KI auch bei Filmen & Spielen (sonst nur bei Anime/Zeichentrick). */
    @Volatile var aiForFilm: Boolean = true
    /** Zeilensprung (alte Camcorder, DV, DVD, 1080i) erkennen und Halbbilder trennen. */
    @Volatile var deinterlace: Boolean = true
    @Volatile private var deintResetPending = true
    private val detector = ContentDetector()
    private var detectCount = 0
    @Volatile private var contentResetPending = false
    private var thumbTex = 0
    private var thumbFbo = 0
    private val thumbBuf: ByteBuffer by lazy {
        ByteBuffer.allocateDirect(ContentDetector.W * ContentDetector.H * 4).order(java.nio.ByteOrder.nativeOrder())
    }

    /** Neues Video: Inhalt neu erkennen. */
    fun resetContent() {
        contentResetPending = true
        deintResetPending = true
    }

    /** Anime/Zeichentrick (gewählt oder erkannt)? */
    private val contentAnime: Boolean get() = contentType == "anime" || (contentType == "auto" && detector.anime)
    /** Darf die Automatik die KI nehmen? Bei Anime immer, bei Filmen/Spielen nur mit „KI auch bei Filmen & Spielen“. */
    private val aiAllowed: Boolean get() = contentAnime || aiForFilm

    val contentLabel: String
        get() = when (contentType) {
            "anime" -> "Anime"
            "film" -> "Film/Spiel"
            else -> if (detector.known) (if (detector.anime) "erkannt: Anime" else "erkannt: Film/Spiel") else "Inhalt wird erkannt…"
        }
    /** Beim Zoomen nur den sichtbaren Ausschnitt hochrechnen. */
    @Volatile var zoomUpscale: Boolean = true
    /** Videos, die größer sind als ihre Anzeige, vorab verkleinern (spart Rechenleistung). */
    @Volatile var downscaleToDisplay: Boolean = true
    @Volatile private var resetAutoDowngrade = false
    /** Lädt Modell-Dateien: „upscalers/…“ aus den Assets, „file:…“ aus dem Dateisystem. */
    @Volatile var assetLoader: ((String) -> String?)? = null
    /** Pfad des eigenen Upscalers (für [UpscalerMode.CUSTOM]). */
    @Volatile var customModelPath: String? = null
    /** Geladenes Realfilm-Modell (Katalog), das die Automatik bei Filmen & Spielen nimmt; null = Anime4K. */
    @Volatile var realModelPath: String? = null
    private var realFailed: String? = null
    /** Schärfung 0..1 (nur mit Upscaler). */
    @Volatile var sharpness: Float = 0.3f
    /** Aktuelles Wiedergabetempo (für Zeitlupen-Timing). */
    @Volatile var playbackSpeed: Float = 1f
    /** Bildrate des Videos laut Container (0 = unbekannt). */
    @Volatile var contentFrameRate: Float = 0f
    /** In Zeitlupe automatisch stärkere Bewegungsschätzung verwenden. */
    @Volatile var slowMoBoost: Boolean = true

    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0

    private val discontinuity = AtomicBoolean(false)
    private val snapshotRequest = AtomicReference<((Bitmap?) -> Unit)?>(null)
    private val pendingFrames = AtomicInteger(0)

    // ------------------------------------------------------------------ GL-Zustand (nur GL-Thread)
    private var eglContext: EGLContext? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var oesTex = 0
    private var progCopy = 0
    private var progDisplay = 0
    private var progCoarse = 0
    private var progRefine = 0
    private var progMedian = 0
    private var progUpscale = 0
    private var progBoundary = 0
    private var progFill = 0
    private var progCut = 0
    private var progConf = 0
    // Deinterlacer: Rohbild (zwei im Wechsel, für den Bewegungsvergleich), Kamm-Anteil (Mipmap), Zustand (1×1, im Wechsel)
    private var progComb = 0
    private var progDeintState = 0
    private var progDeint = 0
    private val rawTex = IntArray(2)
    private val rawFbo = IntArray(2)
    private var rawIdx = 0
    private var rawW = 0
    private var rawH = 0
    private var rawPrevValid = false
    private var combTex = 0
    private var combFbo = 0
    private var deintOutTex = 0
    private var deintOutFbo = 0
    private val stateTex = IntArray(2)
    private val stateFbo = IntArray(2)
    private var stateIdx = 0
    private val statePx: ByteBuffer by lazy { ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder()) }
    private var cutLod = 0
    private var cutW = 1
    private var cutH = 1
    private var cutLevels = 1
    private var progBlit = 0
    private var progDirect = 0
    private var weakGpu = false
    private var directHasFrame = false
    private var directNew = false
    private var directLastTs = 0L
    private var directSnapTex = 0
    private var directSnapFbo = 0
    private var directSnapW = 0
    private var directSnapH = 0

    // Quellbild (Videoauflösung) – wird beim Eingang einmal hochgerechnet
    private var srcTex = 0
    private var srcFbo = 0
    private var srcW = 0
    private var srcH = 0
    private var srcValid = false
    private var srcVideoW = 0
    private var srcVideoH = 0
    private var srcTs = 0L
    private var meLodOffset = 0

    // KI-Upscaler
    private var ai: HookUpscaler? = null
    private var aiFor: String? = null
    private var aiFailed = false
    private var floatTargets: Boolean? = null
    private var aiOut1Tex = 0
    private var aiOut1Fbo = 0
    private var aiOut1W = 0
    private var aiOut1H = 0
    private var aiOut2Tex = 0
    private var aiOut2Fbo = 0
    private var aiOut2W = 0
    private var aiOut2H = 0
    private var appliedMode: UpscalerMode? = null
    private var appliedSharp = -1f
    private var appliedFactor: Float? = null
    private var appliedCustom: String? = null
    private var appliedRoi: FloatArray = ZoomRoi.FULL
    /** Aktueller Zoom-Ausschnitt für neue Bilder (Video-UV). */
    private var roi: FloatArray = ZoomRoi.FULL
    /** Arbeitsgröße der letzten Hochrechnung (für die Ruckel-Erkennung der Automatik). */
    private var lastWorkMp = 1f
    private var roiTex = 0
    private var roiFbo = 0
    private var roiW = 0
    private var roiH = 0
    private var lastUpscaleNote = ""
    private var autoChosen: UpscalerMode = UpscalerMode.EDGE
    private var autoDowngrade = 0
    private val calibrator = UpscaleCalibrator()
    private var measureCounter = 0
    private var worker: GlWorker? = null
    private var glGen = 0
    private val pendingAi = AtomicReference<Triple<Int, String, HookUpscaler?>?>(null)
    private var aiBuilding: String? = null
    private var reprocessPending = false
    private val slowWarned = HashSet<String>()
    private var paceWindowStart = 0L
    private var paceFrames = 0
    private var paceMissed = 0
    private var paceCooldownUntil = 0L

    private var motionSupported = false
    private var builtQuality: com.hexotronic.fluxplayer.data.MotionParams? = null
    private var quadVbo = 0
    private val texMatrix = FloatArray(16)
    private val uniformCache = HashMap<Long, Int>()
    private var surfW = 1
    private var surfH = 1

    private class Slot {
        var tex = 0
        var fbo = 0
        var flowTex = 0
        var flowFbo = 0
        var bwdTex = 0
        var bwdFbo = 0
        var bwdValid = false
        var cutTex = 0
        var cutFbo = 0
        var cutValid = false
        /** Güte des Bewegungsfelds zu diesem Bild (Mittelwert in der obersten Mipmap). */
        var confTex = 0
        var confFbo = 0
        var confValid = false
        var roi: FloatArray = ZoomRoi.FULL
        var valid = false
        var flowValid = false
        var linked = false
        var ts = 0L
        var seq = 0L
    }

    private val slots = Array(SLOT_COUNT) { Slot() }
    private var frameW = 0
    private var frameH = 0
    private var frameLevels = 1
    private var fineLod = 3
    private var coarseLod = 5
    private var fineW = 1
    private var fineH = 1
    private var coarseW = 1
    private var coarseH = 1
    private val levelTex = IntArray(MAX_LEVELS)
    private val levelFbo = IntArray(MAX_LEVELS)
    private var activeQuality: FrameGenQuality = FrameGenQuality.BALANCED
    private var activeParams: com.hexotronic.fluxplayer.data.MotionParams = FrameGenQuality.BALANCED.params
    private fun paramsFor(q: FrameGenQuality) = if (q == FrameGenQuality.CUSTOM) customMotion else q.params

    private class FlowJob(val a: Slot, val aSeq: Long, val b: Slot, val bSeq: Long) {
        val passes = ArrayDeque<() -> Unit>()
    }

    private val jobs = ArrayDeque<FlowJob>()

    private class Selection(val a: Slot, val b: Slot?, val t: Float)
    private var coarseTex = 0
    private var coarseFbo = 0
    private var fineTmpTex = 0
    private var fineTmpFbo = 0
    private var fineTmp2Tex = 0
    private var fineTmp2Fbo = 0
    private var flowAllocatedFor: com.hexotronic.fluxplayer.data.MotionParams? = null

    private var seqCounter = 0L
    private var lastIngest: Slot? = null
    private var displayedSlot: Slot? = null
    private var lastRawTs = Long.MIN_VALUE
    private var discontinuityPending = false
    private var intervalEmaNs = 0.0
    private var arrivalMode = false
    private var lastDrawNs = 0L
    private var drawIntervalEmaNs = 0.0

    // Statistik
    private var statsWindowStart = 0L
    private var statsDraws = 0
    private var statsGenerated = 0
    private var lastActiveMode = "–"
    private var vsyncCounter = 0L
    private var heldTargetNs = 0L
    private var statsUnique = 0
    private var lastShownSeq = -1L
    private var lastShownT = -1f
    private var lastUpscaleFactor = 1f
    private var lastLagNs = 0L

    /** Kurzinfo für die Oberfläche: Quelle -> Ziel. */
    @Volatile var upscaleInfo: String = ""
        private set

    fun setVideoSize(width: Int, height: Int) {
        if (width != videoWidth || height != videoHeight) {
            resetAutoDowngrade = true
            contentResetPending = true
        }
        videoWidth = width
        videoHeight = height
        renderRequester?.invoke()
    }

    /** Nach Sprüngen (Seek, Titelwechsel) aufrufen, damit nicht über den Schnitt interpoliert wird. */
    fun markDiscontinuity() {
        discontinuity.set(true)
    }

    fun requestSnapshot(callback: (Bitmap?) -> Unit) {
        snapshotRequest.set(callback)
        renderRequester?.invoke()
    }

    /** Gibt Surface/SurfaceTexture frei (Activity wird zerstört). */
    fun releaseSurface() {
        worker?.release()
        surface?.release()
        surfaceTexture?.release()
        surface = null
        surfaceTexture = null
    }

    override fun onFrameAvailable(st: SurfaceTexture) {
        pendingFrames.incrementAndGet()
        if (!realtime) renderRequester?.invoke()
    }

    // ------------------------------------------------------------------ Renderer-Callbacks

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        val ctx = EGL14.eglGetCurrentContext()
        if (ctx == eglContext && progDisplay != 0 && surfaceTexture != null) {
            // Gleicher Kontext: alle Ressourcen sind noch gültig.
            return
        }
        eglContext = ctx
        forgetGlObjects()
        // Mali (z. B. G52) rastert beim Schreiben in 8-Bit-Puffer standardmäßig mit Dithering – das verfälscht
        // gespeicherte Daten (Bewegungsfeld, Zustände) und erzeugt Streifen/Farbfehler. Adreno ignoriert es.
        GLES20.glDisable(GLES20.GL_DITHER)
        try {
            progCopy = GlUtil.buildProgram(Shaders.VS_COPY, Shaders.FS_COPY_OES)
            gpuName = GLES20.glGetString(GLES20.GL_RENDERER) ?: ""
            weakGpu = GpuProfile.isWeak(gpuName)
            progDirect = try {
                GlUtil.buildProgram(Shaders.VS_COPY, Shaders.FS_DIRECT_OES)
            } catch (e: Exception) {
                Log.w(TAG, "Direktanzeige nicht verfügbar", e)
                0
            }
            progDisplay = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.DISPLAY_FS)
            progUpscale = try {
                GlUtil.buildProgram(Shaders.VS_ES3, Shaders.UPSCALE_FS)
            } catch (e: Exception) {
                Log.w(TAG, "Upscaler nicht verfügbar", e)
                0
            }
            progBlit = try {
                GlUtil.buildProgram(Shaders.VS_ES3, Shaders.BLIT_FS)
            } catch (e: Exception) {
                0
            }
            try {
                progComb = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.COMB_FS)
                progDeintState = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.DEINT_STATE_FS)
                progDeint = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.DEINT_FS)
            } catch (e: Exception) {
                Log.w(TAG, "Deinterlacer nicht verfügbar", e)
                progComb = 0; progDeintState = 0; progDeint = 0
            }
        } catch (e: Exception) {
            Log.e(TAG, "Basis-Shader fehlgeschlagen", e)
            listener?.onRendererError("OpenGL-Fehler: ${e.message}")
            return
        }
        floatTargets = try {
            HookUpscaler.floatTargetsSupported()
        } catch (e: Exception) {
            false
        }
        worker?.release()
        worker = GlWorker.create()
        activeQuality = effectiveQuality()
        activeParams = paramsFor(activeQuality)
        buildMotionPrograms(activeParams)
        quadVbo = GlUtil.createQuadBuffer()
        oesTex = GlUtil.createExternalTexture()

        val previousSurface = surface
        val previousTexture = surfaceTexture
        val st = SurfaceTexture(oesTex)
        st.setOnFrameAvailableListener(this)
        val s = Surface(st)
        surfaceTexture = st
        surface = s
        pendingFrames.set(0)
        lastRawTs = Long.MIN_VALUE
        listener?.onVideoSurfaceCreated(s, previousSurface, previousTexture)
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        surfW = max(1, width)
        surfH = max(1, height)
        GLES20.glViewport(0, 0, surfW, surfH)
    }

    override fun onDrawFrame(unused: GL10?) {
        val st = surfaceTexture
        if (st == null || progDisplay == 0) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }
        val now = System.nanoTime()
        trackVsync(now)
        val direct = useDirect()
        if (direct != directActive) switchPath(direct)
        if (direct) {
            try {
                drawDirectFrame(st, now)
            } catch (e: Exception) {
                Log.e(TAG, "Renderfehler (Direktanzeige)", e)
            }
            if (statsEnabled) updateStats(now)
            return
        }
        try {
            val q = effectiveQuality()
            val qp = paramsFor(q)
            if (q != activeQuality || builtQuality != qp) {
                activeQuality = q
                activeParams = qp
                buildMotionPrograms(qp)
            }
            pollPendingAi()
            updateRoi()
            updateAutoChoice()
            ensureFrameTextures()
            if (flowAllocatedFor != activeParams) allocateFlowTextures()
            applyUpscaleSettingsIfChanged()
            if (discontinuity.getAndSet(false)) handleDiscontinuity(now)
            consumeFrames(st, now)
            val sel = select(now)
            if (sel?.b != null && sel.t > 0.02f && sel.t < 0.98f) finishJobFor(sel.b)
            runJobs(passBudget())
            if (sel != null) draw(sel) else clearScreen()
            drawMirror(sel, now)
            handleSnapshot()
        } catch (e: Exception) {
            Log.e(TAG, "Renderfehler", e)
        }
        if (statsEnabled) updateStats(now)
    }

    // ------------------------------------------------------------------ Aufbau

    private fun forgetGlObjects() {
        // Der alte Kontext ist weg – IDs sind ungültig und werden nur vergessen.
        progCopy = 0; progDisplay = 0; progCoarse = 0; progRefine = 0; progMedian = 0; progUpscale = 0; progBoundary = 0; progFill = 0
        progCut = 0
        progConf = 0
        progComb = 0; progDeintState = 0; progDeint = 0
        rawTex.fill(0); rawFbo.fill(0); rawW = 0; rawH = 0; rawPrevValid = false
        combTex = 0; combFbo = 0; deintOutTex = 0; deintOutFbo = 0; stateTex.fill(0); stateFbo.fill(0); deintResetPending = true
        progBlit = 0
        progDirect = 0; directHasFrame = false
        directSnapTex = 0; directSnapFbo = 0; directSnapW = 0; directSnapH = 0
        mirrorEgl = null // gehört zum alten Kontext; wird beim nächsten Bild neu angelegt
        mirrorFor = null
        srcTex = 0; srcFbo = 0; srcW = 0; srcH = 0; srcValid = false
        thumbTex = 0; thumbFbo = 0
        ai = null; aiFor = null; aiFailed = false; floatTargets = null
        glGen++
        aiBuilding = null
        pendingAi.set(null)
        aiOut1Tex = 0; aiOut1Fbo = 0; aiOut1W = 0; aiOut1H = 0
        roiTex = 0; roiFbo = 0; roiW = 0; roiH = 0
        aiOut2Tex = 0; aiOut2Fbo = 0; aiOut2W = 0; aiOut2H = 0
        appliedMode = null; appliedFactor = null; appliedSharp = -1f
        motionSupported = false
        builtQuality = null
        quadVbo = 0
        oesTex = 0
        uniformCache.clear()
        for (s in slots) {
            s.tex = 0; s.fbo = 0; s.flowTex = 0; s.flowFbo = 0; s.bwdTex = 0; s.bwdFbo = 0
            s.cutTex = 0; s.cutFbo = 0; s.cutValid = false
            s.confTex = 0; s.confFbo = 0; s.confValid = false
            s.valid = false; s.flowValid = false; s.bwdValid = false; s.linked = false
        }
        frameW = 0; frameH = 0
        coarseTex = 0; coarseFbo = 0; fineTmpTex = 0; fineTmpFbo = 0; fineTmp2Tex = 0; fineTmp2Fbo = 0
        levelTex.fill(0)
        levelFbo.fill(0)
        jobs.clear()
        flowAllocatedFor = null
        lastIngest = null
        displayedSlot = null
    }

    private fun buildMotionPrograms(q: com.hexotronic.fluxplayer.data.MotionParams) {
        GlUtil.deleteProgram(progCoarse)
        GlUtil.deleteProgram(progRefine)
        GlUtil.deleteProgram(progMedian)
        GlUtil.deleteProgram(progBoundary)
        GlUtil.deleteProgram(progFill)
        GlUtil.deleteProgram(progCut)
        progCoarse = 0; progRefine = 0; progMedian = 0; progBoundary = 0; progFill = 0; progCut = 0
        uniformCache.clear()
        builtQuality = q
        motionSupported = try {
            progCoarse = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.coarseFs(q.coarseRadius, 0.012f))
            progRefine = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.refineFs(q.fineRadius, 0.010f, 0.015f))
            progMedian = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.MEDIAN_FS)
            progBoundary = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.boundaryFs(0.02f))
            progFill = try {
                GlUtil.buildProgram(Shaders.VS_ES3, Shaders.FILL_FS)
            } catch (e: Exception) {
                Log.w(TAG, "Auffüllen aufgedeckter Flächen nicht verfügbar", e)
                0
            }
            progCut = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.CUT_FS)
            progConf = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.CONF_FS)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Bewegungsschätzung nicht verfügbar – Überblendung als Rückfall", e)
            listener?.onRendererError("Bewegungsinterpolation wird von der GPU nicht unterstützt – nutze Überblendung.")
            false
        }
        for (s in slots) {
            s.flowValid = false
            s.bwdValid = false
        }
        jobs.clear()
    }

    private fun effectiveQuality(): FrameGenQuality {
        // schwacher Grafikchip (z. B. Mali-G52 MC2): sparsamste Stufe, sonst schafft er keine 60/120 Bilder
        val weakAuto = weakGpu && renderPath == com.hexotronic.fluxplayer.data.RenderPath.AUTO && quality != FrameGenQuality.CUSTOM
        val q = if (weakAuto) FrameGenQuality.PERFORMANCE else quality
        if (!slowMoBoost || !mode.usesMotion || weakAuto) return q
        val sp = playbackSpeed
        return when {
            sp <= 0.3f -> FrameGenQuality.ULTRA
            sp <= 0.6f && q.ordinal < FrameGenQuality.QUALITY.ordinal -> FrameGenQuality.QUALITY
            else -> q
        }
    }

    /** Zielgröße der Einzelbilder nach dem Hochrechnen. */
    /** Tatsächlich verwendetes Modell (Schalter, Automatik oder eigene Wahl). */
    private fun effectiveUpscaler(): UpscalerMode = when {
        upscaler == UpscalerMode.OFF -> UpscalerMode.OFF
        upscalerAuto -> autoChosen
        else -> upscaler
    }

    /** Arbeitsgröße des Quellbilds: wie [baseSourceSize], ggf. auf die Anzeigegröße verkleinert (1,25er-Stufen). */
    private fun sourceSize(): IntArray {
        val base = baseSourceSize()
        if (!downscaleToDisplay || !ZoomRoi.isFull(roi)) return base
        val r = displayRect
        val onW = (r[2] - r[0]) * surfW
        val onH = (r[3] - r[1]) * surfH
        if (onW < 8f || onH < 8f) return base
        val ratio = min(base[0] / onW, base[1] / onH)
        if (ratio < DOWNSCALE_STEP) return base
        val k = kotlin.math.floor(ln(ratio.toDouble()) / ln(DOWNSCALE_STEP.toDouble())).toInt().coerceIn(0, 8)
        if (k == 0) return base
        val s = Math.pow(DOWNSCALE_STEP.toDouble(), -k.toDouble()).toFloat()
        return intArrayOf(max(16, (base[0] * s).roundToInt()), max(16, (base[1] * s).roundToInt()))
    }

    /** Volle Quellgröße (höchstens [MAX_FRAME_DIM]). */
    private fun baseSourceSize(): IntArray {
        var vw = videoWidth
        var vh = videoHeight
        if (vw <= 0 || vh <= 0) {
            vw = 1280; vh = 720
        }
        val scale = min(1f, MAX_FRAME_DIM.toFloat() / max(vw, vh))
        return intArrayOf(max(2, (vw * scale).roundToInt()), max(2, (vh * scale).roundToInt()))
    }

    private fun updateRoi() {
        val src = baseSourceSize()
        roi = if (zoomUpscale && upscaler != UpscalerMode.OFF && progUpscale != 0 &&
            !ZoomRoi.sourceSuffices(displayRect, src[0], src[1], surfW, surfH)
        ) {
            ZoomRoi.update(roi, displayRect, src[0], src[1])
        } else ZoomRoi.FULL
    }

    private fun updateAutoChoice() {
        if (resetAutoDowngrade) {
            resetAutoDowngrade = false
            autoDowngrade = 0
        }
        if (!upscalerAuto || upscaler == UpscalerMode.OFF) return
        val src = sourceSize()
        // Kosten sind pro Megapixel gespeichert – nur bei neuem Video neu messen, nicht bei Zoom/Downscaler
        calibrator.resetIfSizeChanged(videoWidth, videoHeight)
        val full = ZoomRoi.isFull(roi)
        val needs = if (full) targetSizeFor(src[0], src[1], 0f)[0] > src[0] else true
        val rs = ZoomRoi.sourceSize(roi, src[0], src[1])
        autoChosen = if (!needs) {
            UpscalerMode.EDGE // keine Vergrößerung nötig – nur Schärfe
        } else {
            val target = targetSize(src[0], src[1])
            // KI bei Anime immer; bei Filmen/Spielen nur, wenn erlaubt (schärfer, feine Naturtexturen wirken leicht gemalt)
            calibrator.choose(
                upscaleBudgetMs(), floatTargets == true && !aiFailed && aiAllowed, autoDowngrade, aiWorkMp(rs, target[0]),
                if (useReal) UpscaleCalibrator.LADDER_REAL else UpscaleCalibrator.LADDER
            )
        }
    }

    /**
     * Zeitbudget pro Videobild fürs Hochrechnen: höchstens 40 % des Bildabstands (max. 12 ms);
     * mit Frame-Generierung höchstens 60 % eines Display-Refreshs, damit keine Zwischenbilder ausfallen.
     */
    private fun upscaleBudgetMs(): Float {
        val fps = if (contentFrameRate > 1f) contentFrameRate else 30f
        val interval = 1000f / (fps * max(0.01f, playbackSpeed))
        var budget = min(0.4f * interval, 12f)
        if (mode != FrameGenMode.OFF && realtime) budget = min(budget, 0.6f * currentVsyncNs() / 1_000_000f)
        return max(budget, 2.5f)
    }

    /** Im Hintergrund kompiliertes Modell übernehmen. */
    private fun pollPendingAi() {
        val p = pendingAi.getAndSet(null) ?: return
        val (gen, source, net) = p
        if (gen != glGen) return // gehört zu einem alten Kontext – wird mit dessen Worker freigegeben
        if (source != aiFor) {
            net?.release()
            return
        }
        aiBuilding = null
        if (net == null || !net.ok) {
            net?.release()
            if (source.startsWith("file:")) {
                listener?.onRendererError("Eigener Upscaler läuft auf dieser GPU nicht – nutze Kantenadaptiv.")
            } else {
                if (!aiFailed) listener?.onRendererError("KI-Upscaler wird von dieser GPU nicht unterstützt – nutze Kantenadaptiv.")
                aiFailed = true
            }
            return
        }
        ai = net
        reprocessPending = true
    }

    /** Ruckelt die Anzeige im Automatik-Modus, eine Stufe leichter wählen. */
    private fun monitorPacing(now: Long, dt: Long) {
        if (!upscalerAuto || !realtime || upscaler == UpscalerMode.OFF) {
            paceWindowStart = now; paceFrames = 0; paceMissed = 0
            return
        }
        paceFrames++
        if (dt > nominalVsyncNs * 16 / 10) paceMissed++
        val elapsed = now - paceWindowStart
        if (elapsed < 1_500_000_000L) return
        // auch bei starkem Einbruch (wenige Bilder im Fenster) erkennen
        val avgDt = elapsed / max(1, paceFrames)
        val overloaded = paceFrames >= 3 && (paceMissed * 8 > paceFrames || avgDt > nominalVsyncNs * 2)
        if (overloaded && now > paceCooldownUntil && autoChosen != UpscalerMode.EDGE) {
            calibrator.markTooSlow(autoChosen, upscaleBudgetMs(), lastWorkMp)
            autoDowngrade++
            paceCooldownUntil = now + 3_000_000_000L
            Log.i(TAG, "Automatik: Upscaler wird leichter gewählt (Stufe $autoDowngrade)")
        }
        paceWindowStart = now
        paceFrames = 0
        paceMissed = 0
    }

    private fun targetSize(sw: Int, sh: Int): IntArray {
        if (effectiveUpscaler() == UpscalerMode.OFF) return intArrayOf(sw, sh)
        val factor = if (upscalerAuto) 0f else upscaleFactor
        if (ZoomRoi.isFull(roi)) return targetSizeFor(sw, sh, factor)
        // Zoom: nur der Ausschnitt in fester Größe nach dem Bildschirm (Ausschnitt ≈ 1,25x Bildschirm wegen Rand),
        // damit Zoomen und Verschieben keine Texturen neu anlegt.
        val rs = ZoomRoi.sourceSize(roi, sw, sh)
        var tw = min((surfW * ROI_SCREEN_SCALE).roundToInt(), MAX_UPSCALED_DIM)
        var th = min((surfH * ROI_SCREEN_SCALE).roundToInt(), MAX_UPSCALED_DIM)
        val cap = if (factor <= 0f) MAX_ROI_FACTOR else factor
        // höchstens cap-fach vergrößern – in festen 1,25er-Stufen kleiner
        var steps = 0
        while (steps < 16 && sqrt(tw.toFloat() * th / (rs[0].toFloat() * rs[1])) > cap * 1.001f) {
            tw = max(8, (tw / 1.25f).roundToInt())
            th = max(8, (th / 1.25f).roundToInt())
            steps++
        }
        return intArrayOf(tw, th)
    }

    private fun targetSizeFor(sw: Int, sh: Int, factor: Float): IntArray {
        var f = factor
        if (factor <= 0f) {
            // bis zur Displayauflösung (unabhängig von der Ausrichtung)
            val big = max(surfW, surfH).toFloat()
            val small = min(surfW, surfH).toFloat()
            f = min(big / max(sw, sh), small / min(sw, sh))
        }
        f = f.coerceIn(1f, 8f)
        if (f < 1.05f) return intArrayOf(sw, sh)
        var tw = (sw * f).roundToInt()
        var th = (sh * f).roundToInt()
        val m = max(tw, th)
        if (m > MAX_UPSCALED_DIM) {
            val k = MAX_UPSCALED_DIM.toFloat() / m
            tw = (tw * k).roundToInt()
            th = (th * k).roundToInt()
        }
        return intArrayOf(max(sw, tw), max(sh, th))
    }

    private fun ensureFrameTextures() {
        val srcSize = sourceSize()
        val sw = srcSize[0]
        val sh = srcSize[1]
        if (sw != srcW || sh != srcH || srcTex == 0) {
            // gleiches Video, nur andere Arbeitsgröße (Zoom/Downscaler): letztes Bild aus der Videotextur übernehmen
            val restore = srcValid && srcTex != 0 && oesTex != 0 && srcVideoW == videoWidth && srcVideoH == videoHeight
            GlUtil.deleteFramebuffer(srcFbo); GlUtil.deleteTexture(srcTex)
            srcTex = GlUtil.createStorageTexture(sw, sh, 1, mipmapped = false, linear = true)
            srcFbo = GlUtil.createFramebuffer(srcTex)
            srcW = sw
            srcH = sh
            srcValid = false
            srcVideoW = videoWidth
            srcVideoH = videoHeight
            if (restore) {
                copyOesToSource()
                srcValid = true
            }
            ai?.releaseTargets()
        }
        val target = targetSize(sw, sh)
        val w = target[0]
        val h = target[1]
        if (w == frameW && h == frameH && slots[0].tex != 0) return

        for (s in slots) {
            GlUtil.deleteFramebuffer(s.fbo); GlUtil.deleteTexture(s.tex)
            GlUtil.deleteFramebuffer(s.cutFbo); GlUtil.deleteTexture(s.cutTex)
            GlUtil.deleteFramebuffer(s.confFbo); GlUtil.deleteTexture(s.confTex)
            s.fbo = 0; s.tex = 0; s.valid = false; s.flowValid = false; s.bwdValid = false
            s.cutFbo = 0; s.cutTex = 0; s.cutValid = false
            s.confFbo = 0; s.confTex = 0; s.confValid = false
        }
        jobs.clear()
        frameW = w
        frameH = h
        frameLevels = levelsFor(max(w, h))
        // Bewegungsschätzung auf derselben absoluten Auflösung wie ohne Upscaling
        val ratio = frameW.toFloat() / ZoomRoi.sourceSize(roi, srcW, srcH)[0]
        meLodOffset = kotlin.math.floor(ln(ratio.toDouble()) / ln(2.0) + 0.25).toInt().coerceAtLeast(0)
        // Szenenschnitt-Vergleich auf einer Stufe mit ca. 48–96 px Breite
        cutLod = 0
        while ((w shr (cutLod + 1)) >= 48 && cutLod + 1 < frameLevels) cutLod++
        cutW = max(1, w shr cutLod)
        cutH = max(1, h shr cutLod)
        cutLevels = levelsFor(max(cutW, cutH))
        for (s in slots) {
            s.tex = GlUtil.createStorageTexture(w, h, frameLevels, mipmapped = true, linear = true)
            s.fbo = GlUtil.createFramebuffer(s.tex)
            s.cutTex = GlUtil.createStorageTexture(cutW, cutH, cutLevels, mipmapped = true, linear = true)
            s.cutFbo = GlUtil.createFramebuffer(s.cutTex)
            s.confTex = GlUtil.createStorageTexture(cutW, cutH, cutLevels, mipmapped = true, linear = true)
            s.confFbo = GlUtil.createFramebuffer(s.confTex)
        }
        lastIngest = null
        displayedSlot = null
        allocateFlowTextures()
        // aktuelles Bild mit neuer Größe wiederherstellen (wichtig bei Pause)
        if (srcValid) {
            val slot = pickSlot(null)
            processInto(slot)
            slot.ts = srcTs
            slot.seq = ++seqCounter
            slot.valid = true
            slot.linked = false
            lastIngest = slot
        }
        appliedMode = effectiveUpscaler()
        appliedSharp = sharpness
        appliedFactor = upscaleFactor
        appliedRoi = roi.copyOf()
    }

    /** Geänderte Upscaler-Einstellungen sofort auf das aktuelle Bild anwenden (auch in der Pause). */
    private fun applyUpscaleSettingsIfChanged() {
        val eff = effectiveUpscaler()
        val custom = "$customModelPath|$realModelPath"
        val roiChanged = !appliedRoi.contentEquals(roi)
        if (!reprocessPending && !roiChanged && appliedMode == eff && appliedSharp == sharpness &&
            appliedFactor == upscaleFactor && appliedCustom == custom
        ) return
        reprocessPending = false
        appliedRoi = roi.copyOf()
        appliedMode = eff
        appliedCustom = custom
        appliedSharp = sharpness
        appliedFactor = upscaleFactor
        val last = lastIngest
        if (srcValid && last != null && last.valid) {
            processInto(last)
            last.flowValid = false
            last.bwdValid = false
            if (roiChanged) {
                last.linked = false
                last.cutValid = false
            }
        }
    }

    private fun allocateFlowTextures() {
        jobs.clear()
        GlUtil.deleteFramebuffer(coarseFbo); GlUtil.deleteTexture(coarseTex)
        GlUtil.deleteFramebuffer(fineTmpFbo); GlUtil.deleteTexture(fineTmpTex)
        GlUtil.deleteFramebuffer(fineTmp2Fbo); GlUtil.deleteTexture(fineTmp2Tex)
        fineTmp2Fbo = 0; fineTmp2Tex = 0
        for (i in 0 until MAX_LEVELS) {
            GlUtil.deleteFramebuffer(levelFbo[i]); GlUtil.deleteTexture(levelTex[i])
            levelFbo[i] = 0; levelTex[i] = 0
        }
        for (s in slots) {
            GlUtil.deleteFramebuffer(s.flowFbo); GlUtil.deleteTexture(s.flowTex)
            GlUtil.deleteFramebuffer(s.bwdFbo); GlUtil.deleteTexture(s.bwdTex)
            s.flowFbo = 0; s.flowTex = 0; s.flowValid = false
            s.bwdFbo = 0; s.bwdTex = 0; s.bwdValid = false
        }
        val q = activeParams
        var cl = q.coarseLod + meLodOffset
        while (cl > 1 && (min(frameW, frameH) shr cl) < 4) cl--
        cl = min(cl, frameLevels - 1).coerceAtLeast(1)
        val fl = min(q.fineLod + meLodOffset, cl - 1).coerceAtLeast(0)
        coarseLod = cl
        fineLod = fl
        fineW = max(1, frameW shr fl)
        fineH = max(1, frameH shr fl)
        coarseW = max(1, frameW shr cl)
        coarseH = max(1, frameH shr cl)
        coarseTex = GlUtil.createStorageTexture(coarseW, coarseH, 1, mipmapped = false, linear = false)
        coarseFbo = GlUtil.createFramebuffer(coarseTex)
        for (lod in (cl - 1) downTo (fl + 1)) {
            levelTex[lod] = GlUtil.createStorageTexture(max(1, frameW shr lod), max(1, frameH shr lod), 1, mipmapped = false, linear = false)
            levelFbo[lod] = GlUtil.createFramebuffer(levelTex[lod])
        }
        fineTmpTex = GlUtil.createStorageTexture(fineW, fineH, 1, mipmapped = false, linear = false)
        fineTmpFbo = GlUtil.createFramebuffer(fineTmpTex)
        fineTmp2Tex = GlUtil.createStorageTexture(fineW, fineH, 1, mipmapped = false, linear = false)
        fineTmp2Fbo = GlUtil.createFramebuffer(fineTmp2Tex)
        for (s in slots) {
            s.flowTex = GlUtil.createStorageTexture(fineW, fineH, 1, mipmapped = false, linear = false)
            s.flowFbo = GlUtil.createFramebuffer(s.flowTex)
            if (q.bidirectional) {
                s.bwdTex = GlUtil.createStorageTexture(fineW, fineH, 1, mipmapped = false, linear = false)
                s.bwdFbo = GlUtil.createFramebuffer(s.bwdTex)
            }
        }
        flowAllocatedFor = q
    }

    // ------------------------------------------------------------------ Bildannahme

    private fun handleDiscontinuity(now: Long) {
        discontinuityPending = true
        val keep = displayedSlot
        for (s in slots) {
            if (s.valid && s !== keep && s.ts > now) s.valid = false
        }
    }

    private fun consumeFrames(st: SurfaceTexture, now: Long) {
        var n = pendingFrames.getAndSet(0)
        if (n <= 0) return
        if (n > 8) n = 8
        for (i in 0 until n) {
            try {
                st.updateTexImage()
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage fehlgeschlagen", e)
                return
            }
            val raw = st.timestamp
            val usable = raw != 0L && abs(raw - now) < TIMESTAMP_TOLERANCE_NS
            if (usable) {
                arrivalMode = false
                if (raw == lastRawTs) continue
                lastRawTs = raw
                st.getTransformMatrix(texMatrix)
                ingest(raw)
            } else {
                arrivalMode = true
                if (i == n - 1) {
                    st.getTransformMatrix(texMatrix)
                    ingest(now)
                }
            }
        }
    }

    private fun ingest(ts: Long) {
        val prev = lastIngest
        var linked = prev != null && prev.valid
        if (discontinuityPending) {
            linked = false
            discontinuityPending = false
        }
        if (prev != null && prev.valid) {
            val dt = ts - prev.ts
            if (dt <= 0L) {
                // Zeitstempel springen zurück -> veraltete Zukunftsbilder verwerfen
                for (s in slots) if (s.valid && s !== displayedSlot && s.ts >= ts) s.valid = false
                linked = false
            } else if (dt > maxLinkGapNs()) {
                linked = false
            }
        }
        if (prev != null && !prev.roi.contentEquals(roi)) linked = false
        val slot = pickSlot(prev)
        copySource()
        srcValid = true
        srcTs = ts
        if (contentResetPending) {
            contentResetPending = false
            detector.reset()
            detectCount = 0
        }
        if (upscalerAuto && upscaler != UpscalerMode.OFF && contentType == "auto" && (!aiForFilm || realModelPath != null) && progUpscale != 0) {
            val n = detectCount++
            if (if (n < 12) n % 4 == 1 else n % 60 == 0) detectContent()
        }
        processInto(slot)
        slot.ts = ts
        slot.seq = ++seqCounter
        slot.valid = true
        slot.linked = linked
        slot.flowValid = false
        slot.bwdValid = false
        slot.cutValid = false
        slot.confValid = false
        if (linked && prev != null) {
            val dt = (ts - prev.ts).toDouble()
            intervalEmaNs = if (intervalEmaNs == 0.0) dt else intervalEmaNs * 0.8 + dt * 0.2
            if (mode != FrameGenMode.OFF) computeCut(prev, slot)
            if (mode.usesMotion && motionSupported && prev.valid) {
                enqueueFlow(prev, slot)
            }
        }
        lastIngest = slot
    }

    private fun pickSlot(prev: Slot?): Slot {
        var best: Slot? = null
        val shown = displayedSlot
        val next = shown?.let { successor(it) }
        for (s in slots) {
            if (s === prev || s === shown || s === next) continue
            if (!s.valid) return s
            if (best == null || s.seq < best.seq) best = s
        }
        return best ?: slots.first { it !== prev }
    }

    /** Vorschaubild 128×72 aus dem Quellbild lesen und einordnen (am Anfang dicht, dann alle ~2 s). */
    private fun detectContent() {
        val w = ContentDetector.W
        val h = ContentDetector.H
        if (thumbTex == 0) {
            thumbTex = GlUtil.createStorageTexture(w, h, 1, mipmapped = false, linear = true)
            thumbFbo = GlUtil.createFramebuffer(thumbTex)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, thumbFbo)
        GLES20.glViewport(0, 0, w, h)
        upscalePass(srcTex, w, h, 0, 0f)
        thumbBuf.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, thumbBuf)
        val luma = IntArray(w * h) { i ->
            val r = thumbBuf.get(i * 4).toInt() and 0xff
            val g = thumbBuf.get(i * 4 + 1).toInt() and 0xff
            val b = thumbBuf.get(i * 4 + 2).toInt() and 0xff
            (77 * r + 150 * g + 29 * b) shr 8
        }
        detector.push(luma, w, h)
    }

    /** Deinterlacer anwendbar? (eingeschaltet, Shader da, Videohöhe wie bei Halbbild-Formaten bis 1080i) */
    private fun deintPossible(): Boolean =
        deinterlace && progDeint != 0 && progComb != 0 && progDeintState != 0 && videoHeight in 1..1100

    /**
     * Neues Videobild in die Quelltextur: direkt oder über den Deinterlacer. Halbbilder lassen sich nur in voller
     * Zeilenzahl trennen – ist die Quelle auf Anzeigegröße verkleinert, wird erst in voller Größe getrennt, dann verkleinert.
     */
    private fun copySource() {
        val base = baseSourceSize()
        val direct = srcW == base[0] && srcH == base[1]
        if (!deintPossible() || !direct && progUpscale == 0) {
            copyOesToSource()
            if (rawTex[0] != 0 && !deintPossible()) releaseDeintTextures()
            rawPrevValid = false
            return
        }
        val bw = base[0]
        val bh = base[1]
        ensureDeintTextures(bw, bh, !direct)
        val cur = rawIdx
        val prev = 1 - cur
        copyOesToSource(rawFbo[cur], bw, bh)
        // 1) Kamm-Anteil (je zwei Zeilen ein Wert, nur bewegte), Mittelwert per Mipmap
        val ch = max(1, bh / 2)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, combFbo)
        GLES20.glViewport(0, 0, bw, ch)
        GLES20.glUseProgram(progComb)
        bindTexture(0, rawTex[cur])
        bindTexture(1, rawTex[prev])
        GLES20.glUniform1i(uniform(progComb, "uCur"), 0)
        GLES20.glUniform1i(uniform(progComb, "uPrev"), 1)
        GLES20.glUniform1i(uniform(progComb, "uPrevOn"), if (rawPrevValid) 1 else 0)
        drawQuad()
        bindTexture(0, combTex)
        GLES30.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        // 2) Zustand mit Nachlauf (1×1, Wechselpuffer)
        val next = 1 - stateIdx
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, stateFbo[next])
        GLES20.glViewport(0, 0, 1, 1)
        GLES20.glUseProgram(progDeintState)
        bindTexture(0, combTex)
        bindTexture(1, stateTex[stateIdx])
        GLES20.glUniform1i(uniform(progDeintState, "uComb"), 0)
        GLES20.glUniform1i(uniform(progDeintState, "uState"), 1)
        GLES20.glUniform1i(uniform(progDeintState, "uReset"), if (deintResetPending) 1 else 0)
        deintResetPending = false
        drawQuad()
        stateIdx = next
        // 3) Halbbilder trennen -> Quelltextur (bzw. Zwischentextur in voller Größe)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, if (direct) srcFbo else deintOutFbo)
        GLES20.glViewport(0, 0, bw, bh)
        GLES20.glUseProgram(progDeint)
        bindTexture(0, rawTex[cur])
        bindTexture(1, rawTex[prev])
        bindTexture(2, stateTex[stateIdx])
        GLES20.glUniform1i(uniform(progDeint, "uCur"), 0)
        GLES20.glUniform1i(uniform(progDeint, "uPrev"), 1)
        GLES20.glUniform1i(uniform(progDeint, "uState"), 2)
        GLES20.glUniform1i(uniform(progDeint, "uPrevOn"), if (rawPrevValid) 1 else 0)
        drawQuad()
        if (!direct) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, srcFbo)
            GLES20.glViewport(0, 0, srcW, srcH)
            upscalePass(deintOutTex, srcW, srcH, 0, 0f)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        rawPrevValid = true
        rawIdx = prev
    }

    private fun ensureDeintTextures(w: Int, h: Int, needOut: Boolean) {
        if (rawW != w || rawH != h || rawTex[0] == 0) {
            releaseDeintTextures()
            for (i in 0..1) {
                rawTex[i] = GlUtil.createStorageTexture(w, h, 1, mipmapped = false, linear = false)
                rawFbo[i] = GlUtil.createFramebuffer(rawTex[i])
                stateTex[i] = GlUtil.createStorageTexture(1, 1, 1, mipmapped = false, linear = false)
                stateFbo[i] = GlUtil.createFramebuffer(stateTex[i])
            }
            val ch = max(1, h / 2)
            combTex = GlUtil.createStorageTexture(w, ch, levelsFor(max(w, ch)), mipmapped = true, linear = true)
            combFbo = GlUtil.createFramebuffer(combTex)
            rawW = w
            rawH = h
            rawPrevValid = false
            deintResetPending = true
        }
        if (needOut && deintOutTex == 0) {
            deintOutTex = GlUtil.createStorageTexture(w, h, 1, mipmapped = false, linear = true)
            deintOutFbo = GlUtil.createFramebuffer(deintOutTex)
        }
    }

    private fun releaseDeintTextures() {
        for (i in 0..1) {
            GlUtil.deleteFramebuffer(rawFbo[i]); GlUtil.deleteTexture(rawTex[i])
            GlUtil.deleteFramebuffer(stateFbo[i]); GlUtil.deleteTexture(stateTex[i])
        }
        rawTex.fill(0); rawFbo.fill(0); stateTex.fill(0); stateFbo.fill(0)
        GlUtil.deleteFramebuffer(combFbo); GlUtil.deleteTexture(combTex)
        GlUtil.deleteFramebuffer(deintOutFbo); GlUtil.deleteTexture(deintOutTex)
        combTex = 0; combFbo = 0; deintOutTex = 0; deintOutFbo = 0; rawW = 0; rawH = 0
    }

    /** Nur für die Statistik: Zustand des Deinterlacers lesen (1 Pixel). */
    private fun readDeintState(): Boolean {
        if (!deintPossible() || stateFbo[stateIdx] == 0 || !rawPrevValid) return false
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, stateFbo[stateIdx])
        statePx.clear()
        GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, statePx)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return (statePx.get(0).toInt() and 0xff) > 32
    }

    private fun copyOesToSource(fbo: Int = srcFbo, w: Int = srcW, h: Int = srcH) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(progCopy)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glUniform1i(uniform(progCopy, "uTex"), 0)
        GLES20.glUniformMatrix4fv(uniform(progCopy, "uTexMatrix"), 1, false, texMatrix, 0)
        val vw = videoWidth
        val downscale = vw > 0 && vw > w * 1.3f
        if (downscale) {
            GLES20.glUniform2f(uniform(progCopy, "uOff"), 0.25f / w, 0.25f / h)
        } else {
            GLES20.glUniform2f(uniform(progCopy, "uOff"), 0f, 0f)
        }
        drawQuad()
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    /** Quellbild -> Einzelbild-Slot: Hochrechnen (klassisch oder KI) bzw. Schärfen, dann Mipmaps. */
    private fun processInto(slot: Slot) {
        val mode = effectiveUpscaler()
        val sharp = sharpness.coerceIn(0f, 1f)
        val sroi = roi.copyOf()
        slot.roi = sroi
        val fullRoi = ZoomRoi.isFull(sroi)
        val rs = ZoomRoi.sourceSize(sroi, srcW, srcH)
        val upscaling = !fullRoi || frameW != srcW || frameH != srcH
        val workMp = if (mode.isAi) aiWorkMp(rs, frameW) else frameW * frameH / 1e6f
        lastWorkMp = workMp
        var note = ""
        var done = false
        val measure = mode != UpscalerMode.OFF && (upscaling || sharp > 0f) &&
            (calibrator.needsSamples(mode) || ++measureCounter % 90 == 0)
        if (measure) GLES20.glFinish()
        val t0 = System.nanoTime()
        if (mode.isAi && upscaling) {
            val net = ensureAi(mode)
            if (net != null) {
                done = try {
                    runAi(net, slot, sharp, sroi)
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "KI-Upscaler-Lauf fehlgeschlagen", e)
                    net.release()
                    ai = null
                    if (mode != UpscalerMode.CUSTOM) aiFailed = true
                    false
                }
                if (!done) note = "KI-Fehler → Kantenadaptiv"
            } else {
                note = if (aiBuilding != null) "KI wird geladen…" else "KI nicht verfügbar → Kantenadaptiv"
            }
        }
        if (!done) {
            if (mode == UpscalerMode.OFF || (!upscaling && sharp <= 0f) || progUpscale == 0) {
                blit(srcTex, slot.fbo, frameW, frameH)
            } else {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.fbo)
                GLES20.glViewport(0, 0, frameW, frameH)
                upscalePass(srcTex, frameW, frameH, if (mode == UpscalerMode.BICUBIC) 0 else 1, sharp, sroi)
            }
        }
        if (measure && (done || !mode.isAi || !upscaling)) {
            GLES20.glFinish()
            calibrator.record(mode, (System.nanoTime() - t0) / 1_000_000f, workMp)
            // Hinweis bei manueller Wahl eines viel zu schweren Modells (einmal je Modell und Auflösung)
            val c = calibrator.cost(mode, workMp)
            val b = upscaleBudgetMs()
            val key = "${mode.name}@${srcW}x$srcH"
            if (!upscalerAuto && c != null && calibrator.isCalibrated(mode) && c > b * 2f && slowWarned.add(key)) {
                listener?.onRendererError(
                    String.format(
                        java.util.Locale.GERMANY,
                        "%s braucht auf diesem Gerät %.0f ms pro Bild (Budget %.0f ms) – das ruckelt. " +
                            "Tipp: Upscaler auf „Automatisch“ stellen.",
                        mode.label, c, b
                    )
                )
            }
        }
        lastUpscaleNote = note
        val budget = upscaleBudgetMs()
        val cost = if (done || !mode.isAi) calibrator.cost(mode, workMp) else null
        upscaleInfo = buildString {
            if (upscalerAuto && mode != UpscalerMode.OFF) append(if (aiForFilm && contentType == "auto") "Automatisch: ${mode.label} · " else "Automatisch ($contentLabel): ${mode.label} · ")
            if (mode == UpscalerMode.CUSTOM) customModelPath?.let {
                append(com.hexotronic.fluxplayer.data.UpscalerCatalog.displayName(java.io.File(it).name)).append(" · ")
            }
            if (mode == UpscalerMode.REAL) realModelPath?.let {
                append(com.hexotronic.fluxplayer.data.UpscalerCatalog.displayName(java.io.File(it).name)).append(" · ")
            }
            if (!fullRoi) append("Zoom-Ausschnitt ")
            append("${rs[0]}×${rs[1]} → ${frameW}×${frameH}")
            if (frameW != rs[0]) append(String.format(java.util.Locale.GERMANY, " (×%.2f)", frameW.toFloat() / rs[0]))
            if (cost != null) {
                append(String.format(java.util.Locale.GERMANY, " · %.1f ms/Bild", cost))
                if (cost > budget) append(String.format(java.util.Locale.GERMANY, " – zu langsam (Budget %.0f ms)", budget))
            }
            if (note.isNotEmpty()) append(" · ").append(note)
        }
        bindTexture(0, slot.tex)
        GLES30.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
    }

    /** KI-Arbeit in Megapixeln Eingabe: ein 2x-Durchgang, oder zwei (zweiter auf 4-facher Fläche) für größere Ziele. */
    private fun aiWorkMp(input: IntArray, targetW: Int): Float {
        val mp = input[0] * input[1] / 1e6f
        val twoPasses = targetW > input[0] * 2 * 1.15f && max(input[0], input[1]) * 4 <= MAX_AI_DIM
        return if (twoPasses) mp * 5f else mp
    }

    private fun runAi(net: HookUpscaler, slot: Slot, sharp: Float, sroi: FloatArray) {
        var input = srcTex
        val full = ZoomRoi.isFull(sroi)
        val rs = if (full) intArrayOf(srcW, srcH) else ZoomRoi.sourceSize(sroi, srcW, srcH)
        var iw = rs[0]
        var ih = rs[1]
        // 3x/4x-Modelle auf großen Videos: Eingabe so verkleinern, dass das Ergebnis nicht unnötig riesig wird
        // (Speicher und Rechenzeit); Obergrenze 1,5x der Slot-Größe bzw. MAX_AI_DIM
        var o1 = net.outputSize(iw, ih, frameW, frameH)
        val cap = min(MAX_AI_DIM.toFloat(), max(frameW, frameH) * 1.5f)
        val big = max(o1[0], o1[1])
        if (big > cap) {
            val k = cap / big
            iw = max(8, (iw * k).toInt())
            ih = max(8, (ih * k).toInt())
        }
        if (!full || iw != rs[0] || ih != rs[1]) {
            // nur den sichtbaren Ausschnitt (1:1 ausgeschnitten) bzw. verkleinerte Eingabe ins Netz schicken
            if (roiTex == 0 || roiW != iw || roiH != ih) {
                GlUtil.deleteFramebuffer(roiFbo); GlUtil.deleteTexture(roiTex)
                roiTex = GlUtil.createStorageTexture(iw, ih, 1, mipmapped = false, linear = true)
                roiFbo = GlUtil.createFramebuffer(roiTex)
                roiW = iw; roiH = ih
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, roiFbo)
            GLES20.glViewport(0, 0, iw, ih)
            upscalePass(srcTex, iw, ih, 0, 0f, if (full) null else sroi)
            input = roiTex
            o1 = net.outputSize(iw, ih, frameW, frameH)
        }
        if (aiOut1Tex == 0 || aiOut1W != o1[0] || aiOut1H != o1[1]) {
            GlUtil.deleteFramebuffer(aiOut1Fbo); GlUtil.deleteTexture(aiOut1Tex)
            aiOut1Tex = GlUtil.createStorageTexture(o1[0], o1[1], 1, mipmapped = false, linear = true)
            aiOut1Fbo = GlUtil.createFramebuffer(aiOut1Tex)
            aiOut1W = o1[0]; aiOut1H = o1[1]
        }
        net.run(input, iw, ih, aiOut1Fbo, frameW, frameH)
        var offX = net.outputOffset[0]
        var offY = net.outputOffset[1]
        var cur = aiOut1Tex
        var cw = o1[0]
        var ch = o1[1]
        // Zweiter Durchlauf (4x), wenn das Ziel deutlich größer ist als 2x
        if (frameW > cw * 1.15f) {
            val o2 = net.outputSize(cw, ch, frameW, frameH)
            if (max(o2[0], o2[1]) <= MAX_AI_DIM) {
                if (aiOut2Tex == 0 || aiOut2W != o2[0] || aiOut2H != o2[1]) {
                    GlUtil.deleteFramebuffer(aiOut2Fbo); GlUtil.deleteTexture(aiOut2Tex)
                    aiOut2Tex = GlUtil.createStorageTexture(o2[0], o2[1], 1, mipmapped = false, linear = true)
                    aiOut2Fbo = GlUtil.createFramebuffer(aiOut2Tex)
                    aiOut2W = o2[0]; aiOut2H = o2[1]
                }
                net.run(aiOut1Tex, cw, ch, aiOut2Fbo, frameW, frameH)
                offX += net.outputOffset[0]
                offY += net.outputOffset[1]
                cur = aiOut2Tex
                cw = o2[0]
                ch = o2[1]
            }
        }
        val shifted = offX != 0f || offY != 0f
        if (cw == frameW && ch == frameH && sharp <= 0f && !shifted) {
            blit(cur, slot.fbo, frameW, frameH)
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.fbo)
            GLES20.glViewport(0, 0, frameW, frameH)
            // Pixelversatz des Netzes (mpv //!OFFSET) beim Abtasten ausgleichen
            upscalePass(cur, frameW, frameH, 0, sharp, if (shifted) floatArrayOf(offX, offY, 1f, 1f) else null)
        }
    }

    private fun modelSource(mode: UpscalerMode): String? = when (mode) {
        UpscalerMode.CUSTOM -> customModelPath?.let { "file:$it" }
        UpscalerMode.REAL -> realModelPath?.let { "file:$it" }
        else -> mode.asset
    }

    /** Filme & Spiele mit geladenem (und funktionierendem) Realfilm-Modell -> RAVU & Co. statt Anime4K. */
    private val useReal: Boolean get() = realModelPath != null && realFailed != realModelPath && !contentAnime

    private fun ensureAi(mode: UpscalerMode): HookUpscaler? {
        val source = modelSource(mode) ?: return null
        if (aiFor == source) return ai
        ai?.release()
        ai = null
        aiFor = source
        val supported = floatTargets ?: HookUpscaler.floatTargetsSupported().also { floatTargets = it }
        if (!supported) return null
        val text = try {
            assetLoader?.invoke(source)
        } catch (e: Exception) {
            null
        } ?: return null
        // im Hintergrund kompilieren, solange läuft Kantenadaptiv
        val w = worker
        if (w != null) {
            val gen = glGen
            aiBuilding = source
            val submitted = w.submit {
                val built = try {
                    HookUpscaler(MpvHook.parseShader(text)) { drawQuad() }
                } catch (e: Throwable) {
                    null
                }
                GLES20.glFinish()
                pendingAi.set(Triple(gen, source, built))
                renderRequester?.invoke()
            }
            if (submitted) return null
            aiBuilding = null
        }
        val net = try {
            HookUpscaler(MpvHook.parseShader(text)) { drawQuad() }
        } catch (e: Exception) {
            Log.w(TAG, "KI-Upscaler fehlgeschlagen", e)
            null
        }
        if (net == null || !net.ok) {
            net?.release()
            if (mode == UpscalerMode.CUSTOM) {
                listener?.onRendererError("Eigener Upscaler läuft auf dieser GPU nicht – nutze Kantenadaptiv.")
            } else if (mode == UpscalerMode.REAL) {
                realFailed = realModelPath // Automatik nimmt dann wieder Anime4K
            } else {
                if (!aiFailed) listener?.onRendererError("KI-Upscaler wird von dieser GPU nicht unterstützt – nutze Kantenadaptiv.")
                aiFailed = true
            }
            return null
        }
        ai = net
        return net
    }

    private fun blit(src: Int, fbo: Int, w: Int, h: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
        if (progBlit != 0) {
            GLES20.glUseProgram(progBlit)
            bindTexture(0, src)
            GLES20.glUniform1i(uniform(progBlit, "uTex"), 0)
            drawQuad()
        } else {
            upscalePass(src, w, h, 0, 0f)
        }
    }

    /** Szenenwechsel-Wert des Paares (a, b): kleiner Pass + Mipmap, die Anzeige liest den Mittelwert. */
    /** Nach der Vorwärts-Schätzung: wie gut passt das Bewegungsfeld? (für die Notbremse in der Anzeige) */
    private fun computeConf(a: Slot, b: Slot) {
        if (progConf == 0 || b.confFbo == 0 || b.flowTex == 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, b.confFbo)
        GLES20.glViewport(0, 0, cutW, cutH)
        GLES20.glUseProgram(progConf)
        bindTexture(0, a.tex); bindTexture(1, b.tex); bindTexture(2, b.flowTex)
        GLES20.glUniform1i(uniform(progConf, "uA"), 0)
        GLES20.glUniform1i(uniform(progConf, "uB"), 1)
        GLES20.glUniform1i(uniform(progConf, "uFlow"), 2)
        GLES20.glUniform1i(uniform(progConf, "uLod"), cutLod)
        drawQuad()
        bindTexture(0, b.confTex)
        GLES30.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        b.confValid = true
    }

    private fun computeCut(a: Slot, b: Slot) {
        if (progCut == 0 || b.cutFbo == 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, b.cutFbo)
        GLES20.glViewport(0, 0, cutW, cutH)
        GLES20.glUseProgram(progCut)
        bindTexture(0, a.tex); bindTexture(1, b.tex)
        GLES20.glUniform1i(uniform(progCut, "uA"), 0)
        GLES20.glUniform1i(uniform(progCut, "uB"), 1)
        GLES20.glUniform1i(uniform(progCut, "uLod"), cutLod)
        drawQuad()
        bindTexture(0, b.cutTex)
        GLES30.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        b.cutValid = true
    }

    // ------------------------------------------------------------------ Bewegungsschätzung (Jobs)

    /**
     * Legt die Render-Passes für ein Bildpaar an. Bei normaler Geschwindigkeit laufen alle sofort,
     * in Zeitlupe werden sie auf mehrere Display-Refreshes verteilt (kein Ruckeln durch Lastspitzen).
     */
    private fun enqueueFlow(a: Slot, b: Slot) {
        while (jobs.size >= 4) jobs.removeFirst()
        val job = FlowJob(a, a.seq, b, b.seq)
        addFlowPasses(job, forward = true)
        if (activeParams.bidirectional) addFlowPasses(job, forward = false)
        jobs.addLast(job)
    }

    private fun addFlowPasses(job: FlowJob, forward: Boolean) {
        val a = job.a
        val b = job.b
        // vorwärts: Raster von B, gesucht in A (A(x+F) = B(x)); rückwärts: Raster von A, gesucht in B
        val searchIn = if (forward) a else b
        val grid = if (forward) b else a
        val cl = coarseLod
        val fl = fineLod
        job.passes.addLast {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, coarseFbo)
            GLES20.glViewport(0, 0, coarseW, coarseH)
            GLES20.glUseProgram(progCoarse)
            bindTexture(0, searchIn.tex); bindTexture(1, grid.tex)
            GLES20.glUniform1i(uniform(progCoarse, "uPrev"), 0)
            GLES20.glUniform1i(uniform(progCoarse, "uCurr"), 1)
            GLES20.glUniform1i(uniform(progCoarse, "uLod"), cl)
            drawQuad()
        }
        var predTex = coarseTex
        for (lod in (cl - 1) downTo fl) {
            val outFbo = if (lod == fl) fineTmpFbo else levelFbo[lod]
            val outTex = if (lod == fl) fineTmpTex else levelTex[lod]
            val w = max(1, frameW shr lod)
            val h = max(1, frameH shr lod)
            val pred = predTex
            job.passes.addLast {
                val temporal = forward && a.flowValid && a.flowTex != 0
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
                GLES20.glViewport(0, 0, w, h)
                GLES20.glUseProgram(progRefine)
                bindTexture(0, searchIn.tex); bindTexture(1, grid.tex); bindTexture(2, pred)
                bindTexture(3, if (temporal) a.flowTex else pred)
                GLES20.glUniform1i(uniform(progRefine, "uPrev"), 0)
                GLES20.glUniform1i(uniform(progRefine, "uCurr"), 1)
                GLES20.glUniform1i(uniform(progRefine, "uPred"), 2)
                GLES20.glUniform1i(uniform(progRefine, "uTemporal"), 3)
                GLES20.glUniform1i(uniform(progRefine, "uUseTemporal"), if (temporal) 1 else 0)
                GLES20.glUniform1i(uniform(progRefine, "uLod"), lod)
                drawQuad()
            }
            predTex = outTex
        }
        val boundary = progBoundary != 0 && fineTmp2Fbo != 0 &&
            (activeParams.bidirectional || mode == FrameGenMode.MOTION_PRO)
        // Aufgedeckte Flächen hinter schnell bewegten Objekten auffüllen (gegen Flecken), nur mit Artefaktschutz
        val fill = progFill != 0 && fineTmp2Fbo != 0 && artifactMask > 0
        val target = { if (forward) b.flowFbo else b.bwdFbo }
        val finish = {
            if (forward) b.flowValid = true else b.bwdValid = true
            if (forward && artifactMask > 0) computeConf(a, b)
        }
        // Median -> [Grenzen] -> [Auffüllen, 2 Durchgänge] -> Ziel; Zwischenstände wechseln zwischen fineTmp2 und fineTmp
        job.passes.addLast {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, if (boundary || fill) fineTmp2Fbo else target())
            GLES20.glViewport(0, 0, fineW, fineH)
            GLES20.glUseProgram(progMedian)
            bindTexture(0, fineTmpTex)
            GLES20.glUniform1i(uniform(progMedian, "uFlow"), 0)
            drawQuad()
            if (!boundary && !fill) finish()
        }
        if (boundary) {
            job.passes.addLast {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, if (fill) fineTmpFbo else target())
                GLES20.glViewport(0, 0, fineW, fineH)
                GLES20.glUseProgram(progBoundary)
                bindTexture(0, searchIn.tex); bindTexture(1, grid.tex); bindTexture(2, fineTmp2Tex)
                GLES20.glUniform1i(uniform(progBoundary, "uPrev"), 0)
                GLES20.glUniform1i(uniform(progBoundary, "uCurr"), 1)
                GLES20.glUniform1i(uniform(progBoundary, "uPred"), 2)
                GLES20.glUniform1i(uniform(progBoundary, "uLod"), fl)
                drawQuad()
                if (!fill) finish()
            }
        }
        if (fill) {
            // erster Durchgang -> anderer Zwischenspeicher, zweiter (reicht frisch gesetzte Vektoren weiter) -> Ziel
            val firstIn = if (boundary) fineTmpTex else fineTmp2Tex
            val midTex = if (boundary) fineTmp2Tex else fineTmpTex
            val midFbo = if (boundary) fineTmp2Fbo else fineTmpFbo
            job.passes.addLast {
                GLES20.glViewport(0, 0, fineW, fineH)
                GLES20.glUseProgram(progFill)
                GLES20.glUniform1i(uniform(progFill, "uPrev"), 0)
                GLES20.glUniform1i(uniform(progFill, "uCurr"), 1)
                GLES20.glUniform1i(uniform(progFill, "uFlow"), 2)
                GLES20.glUniform1i(uniform(progFill, "uLod"), fl)
                bindTexture(0, searchIn.tex); bindTexture(1, grid.tex)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, midFbo)
                bindTexture(2, firstIn)
                drawQuad()
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target())
                bindTexture(2, midTex)
                drawQuad()
                finish()
            }
        }
    }

    private fun jobAlive(job: FlowJob): Boolean =
        job.a.seq == job.aSeq && job.b.seq == job.bSeq && job.a.valid && job.b.valid

    private fun runJobs(budget: Int) {
        var left = budget
        while (left > 0) {
            val job = jobs.firstOrNull() ?: return
            if (!jobAlive(job)) {
                jobs.removeFirst()
                continue
            }
            val pass = job.passes.removeFirstOrNull()
            if (pass == null) {
                jobs.removeFirst()
                continue
            }
            pass()
            left--
        }
    }

    /** Wird ein Bewegungsfeld jetzt gebraucht, aber ist noch nicht fertig, sofort fertigrechnen. */
    private fun finishJobFor(b: Slot) {
        if (jobs.none { it.b === b && it.bSeq == b.seq }) return
        var guard = 0
        while (jobs.isNotEmpty() && guard++ < 64) {
            val head = jobs.first()
            val isTarget = head.b === b && head.bSeq == b.seq
            runJobs(1)
            if (isTarget && (jobs.isEmpty() || jobs.first() !== head)) return
        }
    }

    private fun passBudget(): Int = if (playbackSpeed < SLOWMO_SPEED) SLOWMO_PASSES_PER_FRAME else Int.MAX_VALUE

    // ------------------------------------------------------------------ Anzeige

    private fun expectedIntervalNs(): Double {
        val fps = contentFrameRate
        val sp = playbackSpeed.coerceAtLeast(0.01f)
        return if (fps > 1f && fps < 400f) 1e9 / (fps * sp) else intervalEmaNs
    }

    private fun maxLinkGapNs(): Long {
        val iv = expectedIntervalNs()
        return max(MAX_LINK_GAP_NS, min(5e9, iv * 2.5).toLong())
    }

    /**
     * Anzeigeverzögerung, damit das nächste Bild schon vorliegt, wenn interpoliert wird.
     * ExoPlayer gibt Bilder ca. 40–50 ms vor ihrem Zeitpunkt frei – bei normaler Geschwindigkeit
     * reicht das (Verzögerung ≈ 0). In Zeitlupe liegen die Bilder weiter auseinander.
     */
    private fun displayLagNs(): Long {
        if (mode == FrameGenMode.OFF || !realtime) return 0L
        val iv = expectedIntervalNs()
        if (iv <= 0.0) return 0L
        if (arrivalMode) return iv.toLong()
        var lag = max(0.0, iv - EARLY_RELEASE_NS)
        if (playbackSpeed < SLOWMO_SPEED) lag += min(iv * 0.5, 150e6)
        return lag.toLong()
    }

    private fun slotWithSeq(seq: Long): Slot? {
        for (s in slots) if (s.valid && s.seq == seq) return s
        return null
    }

    private fun successor(s: Slot): Slot? {
        val n = slotWithSeq(s.seq + 1) ?: return null
        return if (n.linked) n else null
    }

    private fun select(now: Long): Selection? {
        val vsync = currentVsyncNs()
        var a: Slot? = null
        if (!realtime) {
            for (s in slots) if (s.valid && (a == null || s.seq > a.seq)) a = s
            a ?: return null
            displayedSlot = a
            return Selection(a, null, 0f)
        }
        val targetReal = pacedTarget(now + vsync / 2, vsync)
        // 1) aktuelle Kette = Kette des neuesten fälligen Bildes
        var real: Slot? = null
        for (s in slots) {
            if (!s.valid || s.ts > targetReal) continue
            if (real == null || s.seq > real.seq) real = s
        }
        if (real == null) {
            for (s in slots) if (s.valid && (a == null || s.ts < a.ts)) a = s
            a ?: return null
            displayedSlot = a
            return Selection(a, null, 0f)
        }
        var start: Slot = real
        while (start.linked) start = slotWithSeq(start.seq - 1) ?: break
        // 2) innerhalb der Kette um die Anzeigeverzögerung zurück
        val lag = displayLagNs()
        lastLagNs = lag
        val target = targetReal - lag
        a = start
        var cur: Slot? = start
        while (cur != null) {
            if (cur.ts <= target) a = cur
            if (cur.ts > target) break
            cur = successor(cur)
        }
        val chosen = a ?: return null
        displayedSlot = chosen
        val b = successor(chosen)
        var t = 0f
        if (mode != FrameGenMode.OFF && b != null && b.ts > target && chosen.ts <= target) {
            val dt = b.ts - chosen.ts
            if (dt in MIN_INTERP_NS..maxLinkGapNs() && dt > vsync * 1.15) {
                t = ((target - chosen.ts).toDouble() / dt.toDouble()).toFloat().coerceIn(0f, 1f)
            }
        }
        return Selection(chosen, b, t)
    }

    /**
     * Ziel-fps: Bei ganzzahligem Verhältnis (z. B. 60 fps auf 120 Hz) wird nur jedes N-te Refresh ein neues
     * Bild berechnet – gleichmäßige Taktung. Sonst Raster auf der Zeitachse.
     */
    private fun pacedTarget(t: Long, vsync: Long): Long {
        val fps = targetFps
        vsyncCounter++
        if (fps <= 0 || vsync <= 0) {
            heldTargetNs = t
            return t
        }
        val displayHz = 1e9 / vsync
        if (displayHz <= fps * 1.05) {
            heldTargetNs = t
            return t
        }
        val ratio = displayHz / fps
        val n = Math.round(ratio).toInt()
        return if (n >= 2 && kotlin.math.abs(ratio - n) < 0.08) {
            if (vsyncCounter % n == 0L || heldTargetNs == 0L || t - heldTargetNs > 4 * n * vsync) heldTargetNs = t
            heldTargetNs
        } else {
            val step = (1e9 / fps).toLong()
            (t / step) * step
        }
    }

    // ------------------------------------------------------------------ Direktanzeige

    private fun useDirect(): Boolean {
        if (progDirect == 0) return false
        return when (renderPath) {
            com.hexotronic.fluxplayer.data.RenderPath.DIRECT -> true
            com.hexotronic.fluxplayer.data.RenderPath.FULL -> false
            com.hexotronic.fluxplayer.data.RenderPath.AUTO -> false
        }
    }

    /** Wechsel zwischen voller Aufbereitung und Direktanzeige: alte Einzelbilder gelten nicht mehr. */
    private fun switchPath(direct: Boolean) {
        directActive = direct
        directHasFrame = false
        for (s in slots) s.valid = false
        displayedSlot = null
        lastIngest = null
        lastDrawn = null
        discontinuityPending = true
        rawPrevValid = false
        statsWindowStart = 0L
        if (direct) listener?.onDirectMode(gpuName, renderPath == com.hexotronic.fluxplayer.data.RenderPath.AUTO)
    }

    /** Neuestes Decoder-Bild übernehmen und ohne Zwischenpuffer anzeigen. */
    private fun drawDirectFrame(st: SurfaceTexture, now: Long) {
        var n = pendingFrames.getAndSet(0)
        if (n > 8) n = 8
        var got = false
        for (i in 0 until n) {
            try {
                st.updateTexImage()
                got = true
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage fehlgeschlagen", e)
                break
            }
        }
        if (got) {
            val ts = st.timestamp
            if (directLastTs != 0L && ts > directLastTs && ts - directLastTs < 500_000_000L) {
                val dt = (ts - directLastTs).toDouble()
                intervalEmaNs = if (intervalEmaNs == 0.0) dt else intervalEmaNs * 0.8 + dt * 0.2
            }
            directLastTs = ts
            st.getTransformMatrix(texMatrix)
            directHasFrame = true
            directNew = true
            statsUnique++
        }
        clearScreen()
        if (directHasFrame) directPass(screenRect())
        statsDraws++
        drawMirror(null, now)
        handleSnapshot()
        directNew = false
    }

    private fun directPass(rect: FloatArray) {
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(progDirect)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glUniform1i(uniform(progDirect, "uTex"), 0)
        GLES20.glUniformMatrix4fv(uniform(progDirect, "uTexMatrix"), 1, false, texMatrix, 0)
        GLES20.glUniform4f(uniform(progDirect, "uRect"), rect[0], rect[1], rect[2], rect[3])
        val adj = adjustments
        GLES20.glUniform4f(uniform(progDirect, "uAdj"), adj[0], adj[1], adj[2], max(0.1f, adj[3]))
        GLES20.glUniform1i(uniform(progDirect, "uAdjOn"), if (adjustmentsActive()) 1 else 0)
        drawQuad()
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    /** Schnappschuss in der Direktanzeige: Decoder-Bild in Videogröße kopieren und lesen. */
    private fun directSnapshot(): Bitmap? {
        val w = (if (videoWidth > 0) videoWidth else surfW).coerceIn(1, 4096)
        val h = (if (videoHeight > 0) videoHeight else surfH).coerceIn(1, 4096)
        if (directSnapTex == 0 || directSnapW != w || directSnapH != h) {
            GlUtil.deleteFramebuffer(directSnapFbo); GlUtil.deleteTexture(directSnapTex)
            directSnapTex = GlUtil.createStorageTexture(w, h, 1, mipmapped = false, linear = true)
            directSnapFbo = GlUtil.createFramebuffer(directSnapTex)
            directSnapW = w; directSnapH = h
        }
        copyOesToSource(directSnapFbo, w, h)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        buf.rewind()
        val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buf)
        val flipped = Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { preScale(1f, -1f) }, false)
        if (flipped !== raw) raw.recycle()
        return flipped
    }

    private fun clearScreen() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, surfW, surfH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun screenRect(): FloatArray {
        val r = displayRect
        val x = r[0] * surfW
        val yTop = r[1] * surfH
        val w = max(1f, (r[2] - r[0]) * surfW)
        val h = max(1f, (r[3] - r[1]) * surfH)
        return floatArrayOf(x, surfH - (yTop + h), w, h)
    }

    private fun adjustmentsActive(): Boolean {
        val adj = adjustments
        return adj[0] != 0f || adj[1] != 1f || adj[2] != 1f || adj[3] != 1f
    }

    private fun draw(sel: Selection) {
        val a = sel.a
        val b = sel.b
        val t = sel.t
        val generated = b != null && t > 0.02f && t < 0.98f
        val shown = if (b != null && t >= 0.98f) b else a
        lastDrawn = Triple(sel, shown, generated)
        lastUpscaleFactor = frameW.toFloat() / max(1, srcW)
        clearScreen()
        displayPass(sel, shown, generated, screenRect())
        val key = if (generated) t else -1f
        if (shown.seq != lastShownSeq || key != lastShownT) {
            statsUnique++
            lastShownSeq = shown.seq
            lastShownT = key
        }
        statsDraws++
        if (generated) statsGenerated++
    }

    // ------------------------------------------------------------------ Live-Spiegelung

    /** Ziel der Live-Spiegelung: Eingabefläche des Hardware-Encoders. */
    class MirrorTarget(val surface: android.view.Surface, val width: Int, val height: Int, val maxFps: Int = 60) {
        /** Wird gesetzt, sobald der GL-Thread die Fläche nicht mehr benutzt. */
        val released = java.util.concurrent.CountDownLatch(1)
        @Volatile var frames = 0
    }

    @Volatile var mirrorTarget: MirrorTarget? = null
    private var mirrorFor: MirrorTarget? = null
    private var mirrorEgl: android.opengl.EGLSurface? = null
    private var lastMirrorNs = 0L
    private var mirrorTick = 0
    private var lastDrawn: Triple<Selection, Slot, Boolean>? = null

    /** Zeichnet das gerade angezeigte Bild (inkl. Zwischenbild, Upscaler, Zoom) zusätzlich in den Encoder. */
    private fun drawMirror(sel: Selection?, now: Long) {
        val t = mirrorTarget
        if (t !== mirrorFor) releaseMirrorSurface()
        if (t == null) return
        val display = EGL14.eglGetCurrentDisplay()
        val ctx = EGL14.eglGetCurrentContext()
        if (mirrorEgl == null) {
            mirrorFor = t
            mirrorEgl = try {
                val id = IntArray(1)
                EGL14.eglQueryContext(display, ctx, EGL14.EGL_CONFIG_ID, id, 0)
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val n = IntArray(1)
                EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
                EGL14.eglCreateWindowSurface(display, configs[0], t.surface, intArrayOf(EGL14.EGL_NONE), 0)
                    ?.takeIf { it != EGL14.EGL_NO_SURFACE }
            } catch (e: Exception) {
                Log.w(TAG, "Spiegel-Fläche konnte nicht angelegt werden", e)
                null
            }
            if (mirrorEgl == null) {
                listener?.onRendererError("Live-Spiegelung: Der Grafiktreiber kann nicht in den Video-Encoder zeichnen.")
                mirrorTarget = null
                t.released.countDown()
                mirrorFor = null
                return
            }
        }
        val last = lastDrawn
        if (directActive) {
            if (!directHasFrame) return
        } else if (sel == null || last == null || last.first !== sel) return
        // gleichmäßiger Takt: jedes N-te angezeigte Bild (120 Hz -> jedes 2. = 60 fps) statt zeitbasiert,
        // sonst wechseln sich bei 90/120/144 Hz kurze und lange Abstände ab (Ruckeln beim Empfänger)
        val idle = now - lastMirrorNs > 100_000_000L // Standbild/Pause: jedes Bild nehmen
        val stride = if (idle) 1 else com.hexotronic.fluxplayer.lan.mirrorStride(1e9 / currentVsyncNs(), t.maxFps)
        if (++mirrorTick % stride != 0 && !idle) return
        mirrorTick = 0
        lastMirrorNs = now
        val drawS = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val readS = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        val surface = mirrorEgl ?: return
        if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) return
        try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, t.width, t.height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val r = screenRect()
            val sx = t.width.toFloat() / surfW
            val sy = t.height.toFloat() / surfH
            val mr = floatArrayOf(r[0] * sx, r[1] * sy, r[2] * sx, r[3] * sy)
            if (directActive) directPass(mr) else if (last != null) displayPass(last.first, last.second, last.third, mr)
            android.opengl.EGLExt.eglPresentationTimeANDROID(display, surface, now)
            EGL14.eglSwapBuffers(display, surface)
            t.frames++
        } finally {
            EGL14.eglMakeCurrent(display, drawS, readS, ctx)
        }
    }

    private fun releaseMirrorSurface() {
        val s = mirrorEgl
        if (s != null) {
            try {
                EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), s)
            } catch (_: Exception) {
            }
        }
        mirrorEgl = null
        mirrorFor?.released?.countDown()
        mirrorFor = null
    }

    private fun upscalePass(src: Int, w: Int, h: Int, kernel: Int, sharp: Float, srcRect: FloatArray? = null) {
        GLES20.glUseProgram(progUpscale)
        bindTexture(0, src)
        GLES20.glUniform1i(uniform(progUpscale, "uSrc"), 0)
        GLES20.glUniform4f(uniform(progUpscale, "uRect"), 0f, 0f, w.toFloat(), h.toFloat())
        val sr = srcRect ?: FULL_RECT
        GLES20.glUniform4f(uniform(progUpscale, "uSrcRect"), sr[0], sr[1], sr[2], sr[3])
        GLES20.glUniform1i(uniform(progUpscale, "uKernel"), kernel)
        GLES20.glUniform1f(uniform(progUpscale, "uSharp"), sharp)
        drawQuad()
    }

    private fun displayPass(sel: Selection, shownIn: Slot, generatedIn: Boolean, rect: FloatArray) {
        var shown = shownIn
        var generated = generatedIn
        val nb = sel.b
        if (generated && nb != null && mode.usesMotion && motionSupported && !nb.flowValid && artifactMask > 0) {
            // Bewegungsfeld fehlt gerade (z. B. Upscaler eben umgestellt): lieber das nähere Originalbild als
            // eine Überblendung – die sieht wie ein Geisterbild aus
            shown = if (sel.t < 0.5f) sel.a else nb
            generated = false
        }
        GLES20.glUseProgram(progDisplay)
        GLES20.glUniform4f(uniform(progDisplay, "uRect"), rect[0], rect[1], rect[2], rect[3])
        val sroi = if (generated) sel.a.roi else shown.roi
        GLES20.glUniform4f(uniform(progDisplay, "uRoi"), sroi[0], sroi[1], max(1e-4f, sroi[2]), max(1e-4f, sroi[3]))
        val adj = adjustments
        GLES20.glUniform4f(uniform(progDisplay, "uAdj"), adj[0], adj[1], adj[2], max(0.1f, adj[3]))
        GLES20.glUniform1i(uniform(progDisplay, "uAdjOn"), if (adjustmentsActive()) 1 else 0)
        GLES20.glUniform1i(uniform(progDisplay, "uA"), 0)
        GLES20.glUniform1i(uniform(progDisplay, "uB"), 1)
        GLES20.glUniform1i(uniform(progDisplay, "uFlow"), 2)
        GLES20.glUniform1i(uniform(progDisplay, "uFlowB"), 3)
        GLES20.glUniform1i(uniform(progDisplay, "uCut"), 4)
        GLES20.glUniform1i(uniform(progDisplay, "uPro"), if (mode == FrameGenMode.MOTION_PRO) 1 else 0)
        GLES20.glUniform1i(uniform(progDisplay, "uMask"), artifactMask)
        GLES20.glUniform1i(uniform(progDisplay, "uConf"), 5)
        val b = sel.b
        val confOn = generated && b != null && b.confValid && b.confTex != 0
        bindTexture(5, if (confOn) b!!.confTex else shown.tex)
        GLES20.glUniform1i(uniform(progDisplay, "uConfOn"), if (confOn) 1 else 0)
        val cutOn = generated && b != null && b.cutValid && b.cutTex != 0
        bindTexture(4, if (cutOn) b!!.cutTex else shown.tex)
        GLES20.glUniform1i(uniform(progDisplay, "uCutOn"), if (cutOn) 1 else 0)
        if (!generated || b == null) {
            bindTexture(0, shown.tex); bindTexture(1, shown.tex)
            bindTexture(2, shown.flowTex); bindTexture(3, shown.flowTex)
            GLES20.glUniform1i(uniform(progDisplay, "uMode"), 0)
            GLES20.glUniform1i(uniform(progDisplay, "uDual"), 0)
            GLES20.glUniform1f(uniform(progDisplay, "uT"), 0f)
        } else {
            val motion = mode.usesMotion && motionSupported && b.flowValid
            val dual = motion && activeParams.bidirectional && b.bwdValid && b.bwdTex != 0
            bindTexture(0, sel.a.tex); bindTexture(1, b.tex)
            bindTexture(2, b.flowTex); bindTexture(3, if (dual) b.bwdTex else b.flowTex)
            GLES20.glUniform1i(uniform(progDisplay, "uMode"), if (motion) 2 else 1)
            GLES20.glUniform1i(uniform(progDisplay, "uDual"), if (dual) 1 else 0)
            GLES20.glUniform1f(uniform(progDisplay, "uT"), sel.t)
            lastActiveMode = when {
                dual -> "Bewegung (bidirektional)"
                motion && mode == FrameGenMode.MOTION_PRO -> "Bewegung Pro"
                motion -> "Bewegung"
                !mode.usesMotion -> "Überblendung"
                !motionSupported -> "Überblendung (Bewegung von GPU nicht unterstützt)"
                !b.linked -> "Überblendung (Bildpaar ohne Bezug)"
                else -> "Überblendung (Bewegungsfeld nicht fertig)"
            }
        }
        drawQuad()
    }

    private fun handleSnapshot() {
        val cb = snapshotRequest.getAndSet(null) ?: return
        if (directActive) {
            cb(if (directHasFrame) try { directSnapshot() } catch (e: Throwable) { Log.e(TAG, "Schnappschuss fehlgeschlagen", e); null } else null)
            return
        }
        val slot = displayedSlot
        if (slot == null || !slot.valid) {
            cb(null)
            return
        }
        try {
            val buf = ByteBuffer.allocateDirect(frameW * frameH * 4).order(ByteOrder.nativeOrder())
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, slot.fbo)
            GLES20.glReadPixels(0, 0, frameW, frameH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            buf.rewind()
            val raw = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(buf)
            val flipped = Bitmap.createBitmap(raw, 0, 0, frameW, frameH, Matrix().apply { preScale(1f, -1f) }, false)
            if (flipped !== raw) raw.recycle()
            cb(if (ZoomRoi.isFull(slot.roi)) flipped else cropToVisible(flipped, slot.roi))
        } catch (e: Throwable) {
            Log.e(TAG, "Schnappschuss fehlgeschlagen", e)
            cb(null)
        }
    }

    /** Gezoomter Schnappschuss: genau der sichtbare Bereich, mit richtigem Seitenverhältnis. */
    private fun cropToVisible(bmp: Bitmap, sroi: FloatArray): Bitmap {
        val vis = ZoomRoi.visible(displayRect)
        val bw = bmp.width
        val bh = bmp.height
        // sichtbarer Bereich relativ zum Ausschnitt (GL: v nach oben, Bitmap: y nach unten)
        val rx0 = ((vis[0] - sroi[0]) / sroi[2]).coerceIn(0f, 1f)
        val rx1 = ((vis[0] + vis[2] - sroi[0]) / sroi[2]).coerceIn(0f, 1f)
        val ry0 = ((vis[1] - sroi[1]) / sroi[3]).coerceIn(0f, 1f)
        val ry1 = ((vis[1] + vis[3] - sroi[1]) / sroi[3]).coerceIn(0f, 1f)
        val x = (rx0 * bw).roundToInt().coerceIn(0, bw - 1)
        val y = ((1f - ry1) * bh).roundToInt().coerceIn(0, bh - 1)
        val w = ((rx1 - rx0) * bw).roundToInt().coerceIn(1, bw - x)
        val h = ((ry1 - ry0) * bh).roundToInt().coerceIn(1, bh - y)
        // Slot-Textur ist evtl. anders gestreckt als der Ausschnitt: auf echtes Seitenverhältnis bringen
        // wie auf dem Bildschirm (berücksichtigt Pixel-Seitenverhältnis und Bildformat-Einstellung)
        val r = displayRect
        val aspect = (vis[2] * (r[2] - r[0]) * surfW) / max(1e-6f, vis[3] * (r[3] - r[1]) * surfH)
        var ow = w
        var oh = (w / aspect).roundToInt()
        if (oh > h) {
            oh = h
            ow = (h * aspect).roundToInt()
        }
        val cropped = Bitmap.createBitmap(bmp, x, y, w, h)
        val out = if (ow != w || oh != h) Bitmap.createScaledBitmap(cropped, max(1, ow), max(1, oh), true) else cropped
        if (cropped !== bmp && cropped !== out) cropped.recycle()
        if (out !== bmp) bmp.recycle()
        return out
    }

    // ------------------------------------------------------------------ Hilfen

    private fun trackVsync(now: Long) {
        if (lastDrawNs != 0L) monitorPacing(now, now - lastDrawNs)
        if (realtime && lastDrawNs != 0L) {
            val dt = (now - lastDrawNs).toDouble()
            if (dt > 4_000_000.0 && dt < 50_000_000.0) {
                drawIntervalEmaNs = if (drawIntervalEmaNs == 0.0) dt else drawIntervalEmaNs * 0.95 + dt * 0.05
            }
        }
        lastDrawNs = now
    }

    private fun currentVsyncNs(): Long {
        val measured = drawIntervalEmaNs
        return if (measured > 0.0) measured.toLong() else nominalVsyncNs
    }

    private fun updateStats(now: Long) {
        if (statsWindowStart == 0L) {
            statsWindowStart = now
            return
        }
        val elapsed = now - statsWindowStart
        if (elapsed < 500_000_000L) return
        val out = statsUnique * 1e9f / elapsed
        val src = if (intervalEmaNs > 0.0 && realtime) (1e9 / intervalEmaNs).toFloat() else 0f
        val pct = if (statsDraws > 0) statsGenerated * 100 / statsDraws else 0
        if (directActive) {
            listener?.onRenderStats(
                RenderStats(
                    src, out, 0, "Direktanzeige", videoWidth, videoHeight, 0, 0, !arrivalMode, "–", false, false,
                    "Aus (Direktanzeige)", 1f, 0, videoWidth, videoHeight, false
                )
            )
            statsWindowStart = now; statsUnique = 0; statsDraws = 0; statsGenerated = 0
            return
        }
        val active = when {
            mode == FrameGenMode.OFF -> "Aus"
            pct == 0 -> "Bereit"
            else -> lastActiveMode
        }
        val q = activeQuality
        listener?.onRenderStats(
            RenderStats(
                src, out, pct, active, frameW, frameH, fineW, fineH, !arrivalMode,
                activeParams.label, q != quality, activeParams.bidirectional,
                when {
                    progUpscale == 0 -> "nicht verfügbar"
                    lastUpscaleNote.isNotEmpty() -> lastUpscaleNote
                    upscaler == UpscalerMode.OFF -> "Aus"
                    upscalerAuto && frameW != srcW -> "Auto: " + effectiveUpscaler().label
                    frameW == srcW -> effectiveUpscaler().label + (if (sharpness > 0f) " (nur Schärfe)" else " (keine Vergrößerung nötig)")
                    else -> effectiveUpscaler().label
                },
                lastUpscaleFactor, (lastLagNs / 1_000_000L).toInt(), srcW, srcH, readDeintState()
            )
        )
        statsWindowStart = now
        statsDraws = 0
        statsUnique = 0
        statsGenerated = 0
    }

    private fun bindTexture(unit: Int, tex: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
    }

    private fun drawQuad() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun uniform(program: Int, name: String): Int {
        val key = (program.toLong() shl 32) or (name.hashCode().toLong() and 0xffffffffL)
        return uniformCache.getOrPut(key) { GLES20.glGetUniformLocation(program, name) }
    }

    private fun levelsFor(size: Int): Int {
        var levels = 1
        var s = size
        while (s > 1) {
            s = s shr 1
            levels++
        }
        return levels
    }

    companion object {
        private const val TAG = "FrameGenRenderer"
        private const val SLOT_COUNT = 6
        private const val MAX_FRAME_DIM = 1920
        private const val MAX_UPSCALED_DIM = 2560
        private const val MAX_ROI_FACTOR = 8f
        private const val ROI_SCREEN_SCALE = 1.25f
        private const val DOWNSCALE_STEP = 1.25f
        private val FULL_RECT = floatArrayOf(0f, 0f, 1f, 1f)
        private const val MAX_AI_DIM = 4096
        private const val MAX_LINK_GAP_NS = 150_000_000L
        private const val EARLY_RELEASE_NS = 38_000_000.0
        private const val SLOWMO_SPEED = 0.75f
        private const val SLOWMO_PASSES_PER_FRAME = 3
        private const val MAX_LEVELS = 16
        private const val MIN_INTERP_NS = 3_000_000L
        private const val TIMESTAMP_TOLERANCE_NS = 2_000_000_000L
    }
}
