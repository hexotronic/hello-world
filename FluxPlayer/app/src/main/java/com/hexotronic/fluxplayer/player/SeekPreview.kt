package com.hexotronic.fluxplayer.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

/**
 * Vorschaubilder für die Zeitleiste (beim Ziehen): ein eigener MediaMetadataRetriever im Hintergrund,
 * immer nur die zuletzt gewünschte Stelle (ältere Anfragen verfallen). Nur für lokale Dateien –
 * bei Streams würde jedes Bild eine eigene Netzwerkanfrage kosten.
 */
class SeekPreview(context: Context, private val onFrame: (positionMs: Long, bitmap: Bitmap?) -> Unit) {
    private val app = context.applicationContext
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "flux-seek-preview").apply { priority = Thread.MIN_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())
    private var retriever: MediaMetadataRetriever? = null
    private var source: Uri? = null
    @Volatile private var wantUri: Uri? = null
    @Volatile private var wantMs = -1L
    @Volatile private var running = false
    @Volatile private var failedFor: Uri? = null

    fun supports(uri: Uri?): Boolean {
        val s = uri?.scheme?.lowercase()
        return uri != null && (s == "content" || s == "file" || s == null) && uri != failedFor
    }

    fun request(uri: Uri, positionMs: Long) {
        if (!supports(uri)) return
        wantUri = uri
        wantMs = positionMs.coerceAtLeast(0)
        if (running) return
        running = true
        exec.execute { work() }
    }

    private fun work() {
        try {
            while (true) {
                val ms = wantMs
                val uri = wantUri ?: break
                if (ms < 0) break
                wantMs = -1
                val bmp = frameAt(uri, ms)
                main.post { onFrame(ms, bmp) }
            }
        } finally {
            running = false
            if (wantMs >= 0) request(wantUri ?: return, wantMs)
        }
    }

    private fun frameAt(uri: Uri, ms: Long): Bitmap? = try {
        if (source != uri) {
            retriever?.release()
            retriever = MediaMetadataRetriever().also { it.setDataSource(app, uri) }
            source = uri
        }
        val r = retriever!!
        val us = ms * 1000
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, WIDTH)
        } else {
            r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { b ->
                val h = (WIDTH.toFloat() * b.height / b.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(b, WIDTH, h, true).also { if (it != b) b.recycle() }
            }
        }
    } catch (e: Throwable) {
        Log.w(TAG, "Kein Vorschaubild", e)
        failedFor = uri
        null
    }

    fun release() {
        wantMs = -1
        exec.execute {
            try { retriever?.release() } catch (_: Throwable) { }
            retriever = null
            source = null
        }
        exec.shutdown()
    }

    private companion object {
        const val TAG = "SeekPreview"
        const val WIDTH = 256
    }
}
