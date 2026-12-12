package com.hexotronic.fluxplayer.render

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * GLSurfaceView mit dem Frame-Generierungs-Renderer und der kompletten Gestensteuerung
 * (Tippen, Doppeltippen, Wischen für Spulen/Helligkeit/Lautstärke, Pinch-Zoom, Verschieben, langes Drücken).
 */
@SuppressLint("ViewConstructor")
class VideoSurfaceView(context: Context) : GLSurfaceView(context) {

    enum class SwipeKind { SEEK, BRIGHTNESS, VOLUME, PAN }

    interface GestureListener {
        fun isControlsLocked(): Boolean
        fun isVideoZoomed(): Boolean
        fun onSingleTap()
        fun onDoubleTap(x: Float, width: Int)
        fun onLongPressStart()
        fun onLongPressEnd()
        fun onSwipeStart(kind: SwipeKind)
        fun onSwipe(kind: SwipeKind, totalDx: Float, totalDy: Float)
        fun onSwipeEnd(kind: SwipeKind)
        fun onPan(dx: Float, dy: Float)
        fun onScaleStart()
        fun onScale(factor: Float, focusX: Float, focusY: Float)
        fun onScaleEnd()
    }

    val renderer = FrameGenRenderer()
    var gestureListener: GestureListener? = null
    /** Mindestbreite der Randzonen für Android-Gesten in dp (0 = aus). */
    var edgeMarginDp: Int = 40

    private var swipeKind: SwipeKind? = null
    private var multiTouch = false
    private var longPressing = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            gestureListener?.onSingleTap()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val l = gestureListener ?: return false
            if (l.isControlsLocked()) return false
            l.onDoubleTap(e.x, width)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val l = gestureListener ?: return
            if (l.isControlsLocked() || multiTouch || swipeKind != null) return
            longPressing = true
            l.onLongPressStart()
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val l = gestureListener ?: return false
            if (l.isControlsLocked() || multiTouch || scaleDetector.isInProgress || e2.pointerCount > 1) return false
            val start = e1 ?: return false
            val totalDx = e2.x - start.x
            val totalDy = e2.y - start.y
            var kind = swipeKind
            if (kind == null) {
                // Wischen vom Rand gehört Android (Zurück, Benachrichtigungen, Home)
                if (EdgeGuard.inEdge(start.x, start.y, width, height, edgeZones())) return false
                kind = when {
                    l.isVideoZoomed() -> SwipeKind.PAN
                    abs(totalDx) > abs(totalDy) -> SwipeKind.SEEK
                    start.x < width / 2f -> SwipeKind.BRIGHTNESS
                    else -> SwipeKind.VOLUME
                }
                swipeKind = kind
                l.onSwipeStart(kind)
            }
            if (kind == SwipeKind.PAN) {
                l.onPan(-distanceX, -distanceY)
            } else {
                l.onSwipe(kind, totalDx, totalDy)
            }
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            val l = gestureListener ?: return false
            if (l.isControlsLocked()) return false
            endSwipe()
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            l.onScaleStart()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val l = gestureListener ?: return false
            l.onScale(detector.scaleFactor, detector.focusX, detector.focusY)
            l.onPan(detector.focusX - lastFocusX, detector.focusY - lastFocusY)
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            gestureListener?.onScaleEnd()
        }
    }).apply {
        isQuickScaleEnabled = false
    }

    init {
        setEGLContextClientVersion(3)
        // „aufnahmefähig“ (EGL_RECORDABLE_ANDROID), damit die Live-Spiegelung direkt in den Hardware-Encoder zeichnen kann
        setEGLConfigChooser(RecordableConfigChooser())
        preserveEGLContextOnPause = true
        renderer.renderRequester = { requestRender() }
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    /**
     * Gewünschte Bildwiederholrate dieser Fläche (0 = System entscheidet). Zusätzlich zum Display-Modus des
     * Fensters: Manche Systeme (z. B. HyperOS/MediaTek) folgen nur der Stimme der Fläche selbst.
     */
    var desiredFrameRate: Float = 0f
        set(v) {
            field = v
            post { applyFrameRate() }
        }

    private fun applyFrameRate() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        val s = holder.surface ?: return
        if (!s.isValid) return
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                s.setFrameRate(desiredFrameRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    android.view.Surface.CHANGE_FRAME_RATE_ALWAYS)
            } else {
                s.setFrameRate(desiredFrameRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        } catch (_: Exception) {
        }
    }

    override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, w: Int, h: Int) {
        super.surfaceChanged(holder, format, w, h)
        applyFrameRate()
    }

    private fun edgeZones(): IntArray {
        val density = resources.displayMetrics.density
        val gesture = try {
            ViewCompat.getRootWindowInsets(this)
                ?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemGestures())
                ?.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
        } catch (_: Exception) {
            null
        }
        return EdgeGuard.zones((edgeMarginDp * density).roundToInt(), (32 * density).roundToInt(), gesture)
    }

    /** RGB888, ES 3, bevorzugt mit EGL_RECORDABLE_ANDROID; sonst wie bisher. */
    companion object {
        private const val HAL_RGB_888 = 3

        /**
         * Rangfolge der EGL-Konfigurationen (kleiner = besser): erst ein Format, das jeder Display-Chip richtig zeigt
         * (32 Bit je Pixel, kein gepacktes RGB_888, genau 8 Bit je Farbe), dann wenig Alpha/Tiefe/Schablone.
         */
        internal fun configScore(r: Int, g: Int, b: Int, a: Int, bufferSize: Int, visual: Int, depth: Int, stencil: Int): Int {
            var score = 0
            if (r != 8 || g != 8 || b != 8) score += 100_000
            if (visual == HAL_RGB_888) score += 10_000
            if (bufferSize != 32) score += 5_000
            score += maxOf(0, a) + maxOf(0, depth) + maxOf(0, stencil)
            return score
        }
    }

    private class RecordableConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: javax.microedition.khronos.egl.EGL10, display: javax.microedition.khronos.egl.EGLDisplay): javax.microedition.khronos.egl.EGLConfig {
            val es3 = 0x40 // EGL_OPENGL_ES3_BIT_KHR
            val recordable = 0x3142 // EGL_RECORDABLE_ANDROID
            fun choose(withRecordable: Boolean): Pair<javax.microedition.khronos.egl.EGLConfig, Int>? {
                val attrs = mutableListOf(
                    javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE, 8,
                    javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE, 8,
                    javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE, 8,
                    javax.microedition.khronos.egl.EGL10.EGL_RENDERABLE_TYPE, es3
                )
                if (withRecordable) { attrs += recordable; attrs += 1 }
                attrs += javax.microedition.khronos.egl.EGL10.EGL_NONE
                val configs = arrayOfNulls<javax.microedition.khronos.egl.EGLConfig>(64)
                val n = IntArray(1)
                if (!egl.eglChooseConfig(display, attrs.toIntArray(), configs, configs.size, n) || n[0] == 0) return null
                // Pixelformat zählt am meisten: 24-Bit-gepacktes RGB_888 (ohne Füllbyte) zeigt der Display-Chip mancher
                // MediaTek-Geräte (z. B. POCO C95 Pro) schief an – grüne Streifen, verschobenes Bild; die Bildschirm-
                // aufnahme sieht dabei normal aus. Darum 32-Bit (RGBX/RGBA_8888) mit genau 8 Bit je Farbe.
                val v = IntArray(1)
                fun attr(c: javax.microedition.khronos.egl.EGLConfig, a: Int): Int =
                    if (egl.eglGetConfigAttrib(display, c, a, v)) v[0] else -1
                return configs.take(n[0]).filterNotNull().map { c -> c to configScore(
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_ALPHA_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_BUFFER_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_NATIVE_VISUAL_ID),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_DEPTH_SIZE),
                    attr(c, javax.microedition.khronos.egl.EGL10.EGL_STENCIL_SIZE)
                ) + (if (withRecordable) 0 else 1_000) }.minByOrNull { it.second }
            }
            // aufnahmefähig bevorzugt (Spiegelung), ein sauber angezeigtes Format ist aber wichtiger
            return listOfNotNull(choose(true), choose(false)).minByOrNull { it.second }?.first
                ?: throw IllegalArgumentException("Keine passende EGL-Konfiguration")
        }
    }

    fun setContinuous(continuous: Boolean) {
        val mode = if (continuous) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        if (renderMode != mode) renderMode = mode
        requestRender()
    }

    private fun endSwipe() {
        val k = swipeKind
        if (k != null) {
            swipeKind = null
            gestureListener?.onSwipeEnd(k)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                swipeKind = null
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                endSwipe()
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                endSwipe()
                if (longPressing) {
                    longPressing = false
                    gestureListener?.onLongPressEnd()
                }
            }
        }
        return true
    }
}
