package com.hexotronic.fluxplayer

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.hexotronic.fluxplayer.lan.AnnexB
import com.hexotronic.fluxplayer.lan.MirrorProtocol
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/**
 * Zeigt die Live-Spiegelung eines anderen Geräts (H.264/VP8 über Hardware-Decoder, Ton per AudioTrack).
 * Geringe Verzögerung statt Puffern: Bilder werden sofort angezeigt, bei Rückstand bis zum nächsten
 * Schlüsselbild übersprungen.
 */
class MirrorActivity : ComponentActivity(), SurfaceHolder.Callback {

    companion object {
        private const val EXTRA_URL = "mirror.url"
        private const val EXTRA_TITLE = "mirror.title"
        private const val EXTRA_FROM = "mirror.from"

        fun intent(context: Context, url: String, title: String, from: String): Intent =
            Intent(context, MirrorActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_FROM, from)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private lateinit var surfaceView: SurfaceView
    private lateinit var label: TextView
    private lateinit var state: TextView
    private lateinit var bar: View
    @Volatile private var surfaceReady: android.view.Surface? = null
    @Volatile private var running = false
    private var worker: Thread? = null
    private var conn: HttpURLConnection? = null
    private var videoW = 16
    private var videoH = 9

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val dp = resources.displayMetrics.density
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            setBackgroundColor(0x99000000.toInt())
        }
        label = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f }
        state = TextView(this).apply { setTextColor(0xFFB0B0B8.toInt()); textSize = 13f; setPadding((12 * dp).toInt(), 0, 0, 0) }
        val stop = Button(this).apply { text = "Beenden"; setOnClickListener { finish() } }
        (bar as LinearLayout).addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        (bar as LinearLayout).addView(state)
        (bar as LinearLayout).addView(stop)
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.setOnClickListener { bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        setContentView(root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        showInfo(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showInfo(intent)
        restart()
    }

    private fun showInfo(i: Intent) {
        val title = i.getStringExtra(EXTRA_TITLE).orEmpty()
        label.text = "● Live von ${i.getStringExtra(EXTRA_FROM) ?: "Gerät"}" + if (title.isNotBlank()) " – $title" else ""
        state.text = "Verbinde…"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = holder.surface
        restart()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = null
        stopWorker()
    }

    override fun onDestroy() {
        stopWorker()
        super.onDestroy()
    }

    private fun restart() {
        stopWorker()
        val surface = surfaceReady ?: return
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        running = true
        worker = Thread({ receive(url, surface) }, "FluxLink-Spiegel-Empfang").apply { start() }
    }

    private fun stopWorker() {
        running = false
        try {
            conn?.disconnect()
        } catch (_: Exception) {
        }
        worker?.join(1500)
        worker = null
    }

    private fun ui(text: String) = runOnUiThread { state.text = text }

    /** Seitenverhältnis des Videos beibehalten (SurfaceView mittig einpassen). */
    private fun fitSurface(w: Int, h: Int) = runOnUiThread {
        val root = surfaceView.parent as View
        val vw = root.width.coerceAtLeast(1)
        val vh = root.height.coerceAtLeast(1)
        val k = minOf(vw.toFloat() / w, vh.toFloat() / h)
        surfaceView.layoutParams = FrameLayout.LayoutParams((w * k).toInt(), (h * k).toInt(), Gravity.CENTER)
    }

    private fun receive(url: String, surface: android.view.Surface) {
        var decoder: MediaCodec? = null
        var audio: AudioTrack? = null
        var codecName = "avc"
        var rate = 0
        var frames = 0
        val info = MediaCodec.BufferInfo()
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = 5000
            c.readTimeout = 15000
            if (c.responseCode != 200) {
                ui(if (c.responseCode == 404) "Spiegelung ist schon beendet" else "Fehler ${c.responseCode}")
                return
            }
            val reader = MirrorProtocol.Reader(c.inputStream)
            while (running) {
                val p = reader.next() ?: break
                when (p.type) {
                    'C' -> {
                        val cfg = p.config ?: continue
                        val v = cfg.optJSONObject("video")
                        codecName = v?.optString("codec", "avc") ?: "avc"
                        videoW = v?.optInt("width", 1280) ?: 1280
                        videoH = v?.optInt("height", 720) ?: 720
                        fitSurface(videoW, videoH)
                        decoder?.let { d -> try { d.stop(); d.release() } catch (_: Exception) {} }
                        decoder = null
                        val a = cfg.optJSONObject("audio")
                        val newRate = a?.optInt("rate", 0) ?: 0
                        if (newRate != rate) {
                            audio?.let { t -> try { t.stop(); t.release() } catch (_: Exception) {} }
                            audio = null
                            rate = newRate
                            if (rate > 0) audio = createAudio(rate)
                        }
                    }
                    'V' -> {
                        if (decoder == null) {
                            if (!p.key) continue
                            decoder = createDecoder(codecName, p.frame, surface) ?: run {
                                ui("Dieses Videoformat kann das Handy nicht dekodieren")
                                null
                            }
                            if (decoder == null) continue
                        }
                        val d = decoder!!
                        val frame = p.frame
                        val idx = d.dequeueInputBuffer(if (p.key) 50_000 else 8_000)
                        if (idx >= 0) {
                            val buf: ByteBuffer = d.getInputBuffer(idx) ?: continue
                            buf.clear()
                            if (frame.size <= buf.capacity()) {
                                buf.put(frame)
                                d.queueInputBuffer(idx, 0, frame.size, p.ts, if (p.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                            } else {
                                d.queueInputBuffer(idx, 0, 0, p.ts, 0)
                            }
                        }
                        // fertige Bilder sofort anzeigen
                        while (true) {
                            val out = d.dequeueOutputBuffer(info, 0)
                            if (out >= 0) {
                                d.releaseOutputBuffer(out, true)
                                if (++frames == 1) ui("")
                            } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                val f = d.outputFormat
                                val w = f.getInteger(MediaFormat.KEY_WIDTH)
                                val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                                if (w > 0 && h > 0) fitSurface(w, h)
                            } else break
                        }
                    }
                    'A' -> {
                        val t = audio ?: continue
                        // nicht blockieren: lieber ein Stück auslassen als das Bild aufhalten
                        if (Build.VERSION.SDK_INT >= 23) t.write(p.data, 0, p.data.size, AudioTrack.WRITE_NON_BLOCKING) else t.write(p.data, 0, p.data.size)
                    }
                    'E' -> {
                        ui("Spiegelung beendet")
                        runOnUiThread { surfaceView.postDelayed({ finish() }, 1500) }
                        break
                    }
                }
            }
        } catch (e: Exception) {
            if (running) ui("Verbindung unterbrochen")
        } finally {
            decoder?.let { d -> try { d.stop(); d.release() } catch (_: Exception) {} }
            audio?.let { t -> try { t.stop(); t.release() } catch (_: Exception) {} }
        }
    }

    private fun createDecoder(codec: String, keyFrame: ByteArray, surface: android.view.Surface): MediaCodec? {
        val mime = if (codec == "vp8") MediaFormat.MIMETYPE_VIDEO_VP8 else MediaFormat.MIMETYPE_VIDEO_AVC
        return try {
            val format = MediaFormat.createVideoFormat(mime, videoW, videoH)
            if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) {
                AnnexB.spsPps(keyFrame)?.let { (sps, pps) ->
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                    format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                }
            }
            if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            val d = MediaCodec.createDecoderByType(mime)
            try {
                d.configure(format, surface, null, 0)
            } catch (e: Exception) {
                format.removeKey(MediaFormat.KEY_LOW_LATENCY)
                d.configure(format, surface, null, 0)
            }
            d.start()
            d
        } catch (e: Exception) {
            null
        }
    }

    private fun createAudio(rate: Int): AudioTrack? = try {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, rate * 4 / 6)) // ca. 170 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also { it.play() }
    } catch (_: Exception) {
        null
    }
}
