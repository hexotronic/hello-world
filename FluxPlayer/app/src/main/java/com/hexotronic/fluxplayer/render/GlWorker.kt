package com.hexotronic.fluxplayer.render

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Hintergrund-Thread mit eigenem, geteiltem OpenGL-Kontext. Große Shader (KI-Upscaler) werden hier
 * kompiliert, damit die Wiedergabe nicht einfriert.
 */
class GlWorker private constructor(
    private val display: EGLDisplay,
    private val config: EGLConfig,
    private val share: EGLContext
) {
    private val queue = LinkedBlockingQueue<() -> Unit>()
    @Volatile private var running = true
    @Volatile var failed = false
        private set

    init {
        Thread({ loop() }, "FluxGlWorker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun loop() {
        var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        var surf: EGLSurface = EGL14.EGL_NO_SURFACE
        try {
            ctx = EGL14.eglCreateContext(
                display, config, share, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            ) ?: EGL14.EGL_NO_CONTEXT
            if (ctx == EGL14.EGL_NO_CONTEXT) throw IllegalStateException("eglCreateContext fehlgeschlagen")
            if (!EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, ctx)) {
                surf = EGL14.eglCreatePbufferSurface(
                    display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
                ) ?: EGL14.EGL_NO_SURFACE
                if (surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surf, surf, ctx)) {
                    throw IllegalStateException("eglMakeCurrent fehlgeschlagen")
                }
            }
            android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_DITHER)
            while (running) {
                val task = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                try {
                    task()
                } catch (e: Throwable) {
                    Log.w(TAG, "Aufgabe fehlgeschlagen", e)
                }
            }
        } catch (e: Throwable) {
            failed = true
            Log.w(TAG, "Hintergrund-Kontext nicht verfügbar – kompiliere im Render-Thread", e)
            // wartende Aufgaben trotzdem beantworten, damit niemand hängen bleibt
            while (true) {
                val task = queue.poll() ?: break
                try {
                    task()
                } catch (_: Throwable) {
                }
            }
        } finally {
            try {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, ctx)
                EGL14.eglReleaseThread()
            } catch (_: Throwable) {
            }
        }
    }

    /** Aufgabe im Hintergrund-Kontext ausführen. false = nicht möglich (dann selbst synchron arbeiten). */
    fun submit(task: () -> Unit): Boolean {
        if (failed || !running) return false
        queue.add(task)
        return true
    }

    fun release() {
        running = false
    }

    companion object {
        private const val TAG = "GlWorker"

        /** Auf dem GL-Thread aufrufen: teilt den aktuellen Kontext. */
        fun create(): GlWorker? = try {
            val display = EGL14.eglGetCurrentDisplay()
            val share = EGL14.eglGetCurrentContext()
            if (display == EGL14.EGL_NO_DISPLAY || share == EGL14.EGL_NO_CONTEXT) {
                null
            } else {
                val id = IntArray(1)
                EGL14.eglQueryContext(display, share, EGL14.EGL_CONFIG_ID, id, 0)
                val configs = arrayOfNulls<EGLConfig>(1)
                val num = IntArray(1)
                val ok = EGL14.eglChooseConfig(
                    display, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, num, 0
                )
                if (!ok || num[0] < 1 || configs[0] == null) null else GlWorker(display, configs[0]!!, share)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "GlWorker nicht verfügbar", e)
            null
        }
    }
}
