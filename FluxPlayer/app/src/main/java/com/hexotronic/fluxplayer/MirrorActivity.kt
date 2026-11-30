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
import com.hexotronic.fluxplayer.lan.PlayoutClock
import com.hexotronic.fluxplayer.lan.audioAlign
import com.hexotronic.fluxplayer.lan.lowLatencyWifiLock
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/**
 * Zeigt die Live-Spiegelung eines anderen Geräts (H.264/VP8 über Hardware-Decoder, Ton per AudioTrack).
 * Ein kleiner, selbstregelnder Ausgleichspuffer (50–250 ms) sorgt für gleichmäßige Bildabstände; bei Rückstand
 * wird bis zum nächsten Schlüsselbild übersprungen und sofort eines angefordert.
 */
class MirrorActivity : ComponentActivity(), SurfaceHolder.Callback {

    companion object {
        private const val EXTRA_URL = "mirror.url"
        private const val EXTRA_TITLE = "mirror.title"
        private const val EXTRA_FROM = "mirror.from"
        /** So viele ms vor der Anzeigezeit bekommt der Decoder ein Bild. */
        private const val DECODE_LEAD_MS = 45.0
        private const val UNREACHABLE_TEXT = "Gerät nicht erreichbar – an einem Windows-PC dort unter „Netzwerk“ auf „Windows-Firewall freigeben“ klicken"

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
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wifiLock = lowLatencyWifiLock(this, "FluxPlayer:Empfang") // kein WLAN-Energiesparen (Aussetzer)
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
        try {
            wifiLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun restart() {
        stopWorker()
        val surface = surfaceReady ?: return
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        running = true
        worker = Thread({ receiveLoop(url, surface) }, "FluxLink-Spiegel-Empfang").apply { start() }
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

    private enum class Outcome { ENDED, GONE, UNREACHABLE, DROPPED }

    /** Verbindet (und bei Abbruch neu), bis die Spiegelung endet oder der Nutzer beendet. */
    private fun receiveLoop(url: String, surface: android.view.Surface) {
        var attempts = 0
        while (running) {
            val outcome = receive(url, surface)
            if (!running || outcome == Outcome.ENDED || outcome == Outcome.GONE) return
            attempts++
            if (attempts > 20) {
                ui(if (outcome == Outcome.UNREACHABLE) UNREACHABLE_TEXT else "Verbindung verloren")
                return
            }
            ui(if (outcome == Outcome.UNREACHABLE) "$UNREACHABLE_TEXT – neuer Versuch …" else "Verbindung unterbrochen – verbinde neu …")
            var waited = 0
            while (running && waited < 2000) {
                Thread.sleep(100)
                waited += 100
            }
        }
    }

    /** Vom Netz-Thread an den Anzeige-Thread (Reihenfolge bleibt erhalten). */
    private sealed class Item {
        class Config(val codec: String, val width: Int, val height: Int) : Item()
        class Video(val ts: Long, val key: Boolean, val frame: ByteArray) : Item()
    }

    /** Fordert beim Sender ein Schlüsselbild an (nach verworfenen Bildern), höchstens alle 500 ms. */
    private class KeyRequester(url: String) {
        private val keyUrl = "$url/key"
        @Volatile private var last = 0L
        @Volatile var count = 0
            private set

        fun request() {
            val now = SystemClock.elapsedRealtime()
            if (now - last < 500) return
            last = now
            count++
            Thread {
                try {
                    (URL(keyUrl).openConnection() as HttpURLConnection).run {
                        requestMethod = "POST"
                        connectTimeout = 2000
                        readTimeout = 2000
                        doOutput = true
                        outputStream.close()
                        responseCode
                        disconnect()
                    }
                } catch (_: Exception) {
                    // ältere Sender kennen das nicht – dann eben bis zum nächsten regulären Schlüsselbild
                }
            }.apply { isDaemon = true }.start()
        }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000.0

    private fun receive(url: String, surface: android.view.Surface): Outcome {
        var audio: AudioTrack? = null
        var rate = 0
        var written = 0L
        var waitKey = true
        // Ausgleichspuffer: Bilder und Ton nach Sender-Zeitstempel gleichmäßig ausgeben statt sofort (WLAN-Schwankungen)
        val clock = PlayoutClock(start = 70.0)
        val queue = LinkedBlockingDeque<Item>()
        val alive = AtomicBoolean(true)
        val keys = KeyRequester(url)
        val presenter = Thread({ present(queue, surface, clock, alive, keys) }, "FluxLink-Spiegel-Anzeige").apply { start() }
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            conn = c
            c.connectTimeout = 5000
            c.readTimeout = 15000
            val code = try {
                c.responseCode
            } catch (e: java.net.ConnectException) {
                return Outcome.UNREACHABLE
            } catch (e: java.net.SocketTimeoutException) {
                return Outcome.UNREACHABLE
            } catch (e: java.net.NoRouteToHostException) {
                return Outcome.UNREACHABLE
            }
            if (code != 200) {
                ui(if (code == 404) "Spiegelung ist schon beendet" else "Fehler $code")
                return Outcome.GONE
            }
            val reader = MirrorProtocol.Reader(c.inputStream)
            while (running) {
                val p = reader.next() ?: break
                when (p.type) {
                    'C' -> {
                        val cfg = p.config ?: continue
                        val v = cfg.optJSONObject("video")
                        val w = v?.optInt("width", 1280) ?: 1280
                        val h = v?.optInt("height", 720) ?: 720
                        fitSurface(w, h)
                        queue.put(Item.Config(v?.optString("codec", "avc") ?: "avc", w, h))
                        waitKey = true
                        val a = cfg.optJSONObject("audio")
                        val newRate = a?.optInt("rate", 0) ?: 0
                        if (newRate != rate) {
                            audio?.let { t -> try { t.stop(); t.release() } catch (_: Exception) {} }
                            audio = null
                            written = 0
                            rate = newRate
                            if (rate > 0) audio = createAudio(rate)
                        }
                    }
                    'V' -> {
                        if (waitKey && !p.key) continue
                        if (queue.size > 45) {
                            // Anzeige kommt nicht hinterher: Rückstand verwerfen und ab dem nächsten Schlüsselbild weiter
                            queue.removeIf { it is Item.Video }
                            keys.request()
                            if (!p.key) {
                                waitKey = true
                                continue
                            }
                        }
                        waitKey = false
                        clock.arrive(p.ts, nowMs())
                        queue.put(Item.Video(p.ts, p.key, p.frame))
                    }
                    'A' -> {
                        val t = audio ?: continue
                        written += playAudio(t, rate, written, p, clock)
                    }
                    'E' -> {
                        ui("Spiegelung beendet")
                        runOnUiThread { surfaceView.postDelayed({ finish() }, 1500) }
                        return Outcome.ENDED
                    }
                }
            }
            return if (running) Outcome.DROPPED else Outcome.ENDED
        } catch (e: java.net.ConnectException) {
            return Outcome.UNREACHABLE
        } catch (e: java.net.NoRouteToHostException) {
            return Outcome.UNREACHABLE
        } catch (e: Exception) {
            return Outcome.DROPPED
        } finally {
            alive.set(false)
            presenter.join(1500)
            audio?.let { t -> try { t.stop(); t.release() } catch (_: Exception) {} }
        }
    }

    /**
     * Schreibt ein Tonstück so in den AudioTrack, dass es zur selben Zeit wie das passende Bild hörbar wird
     * (Stille davor, wenn es zu früh ist; auslassen, wenn zu viel Ton vorgemerkt ist). Liefert geschriebene Frames.
     */
    private fun playAudio(t: AudioTrack, rate: Int, written: Long, p: MirrorProtocol.Packet, clock: PlayoutClock): Long {
        var added = 0L
        val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        if (head > 0) { // erst ausrichten, wenn der AudioTrack wirklich spielt
            val due = clock.time(p.ts) ?: clock.arrive(p.ts, nowMs())
            val buffered = (written - head) * 1000.0 / rate
            val action = audioAlign(buffered, due - nowMs())
            if (action < 0) return 0
            if (action > 0) {
                val silence = ByteArray((action * rate / 1000).toInt() * 4)
                val n = t.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
                if (n > 0) added += n / 4
            }
        }
        // nicht blockieren: lieber ein Stück auslassen als das Bild aufhalten
        val n = t.write(p.data, 0, p.data.size, AudioTrack.WRITE_NON_BLOCKING)
        if (n > 0) added += n / 4
        return added
    }

    /**
     * Anzeige-Thread: gibt jedes Bild kurz vor seiner Anzeigezeit an den Decoder und lässt es genau zu dieser
     * Zeit anzeigen (releaseOutputBuffer mit Zeitpunkt) – gleichmäßige Abstände trotz schwankendem WLAN.
     */
    private fun present(queue: LinkedBlockingDeque<Item>, surface: android.view.Surface, clock: PlayoutClock, alive: AtomicBoolean, keys: KeyRequester) {
        var decoder: MediaCodec? = null
        var codecName = "avc"
        var w = 1280
        var h = 720
        var waitKey = true
        var frames = 0
        val info = MediaCodec.BufferInfo()

        fun drain(d: MediaCodec) {
            while (true) {
                val out = d.dequeueOutputBuffer(info, 0)
                if (out >= 0) {
                    val now = nowMs()
                    val due = clock.time(info.presentationTimeUs) ?: now
                    if (due <= now + 2 || due > now + 1000) d.releaseOutputBuffer(out, true)
                    else d.releaseOutputBuffer(out, (due * 1_000_000).toLong())
                    if (++frames == 1) ui("")
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = d.outputFormat
                    val fw = f.getInteger(MediaFormat.KEY_WIDTH)
                    val fh = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fw > 0 && fh > 0) fitSurface(fw, fh)
                } else break
            }
        }

        fun feed(d: MediaCodec, item: Item.Video): Boolean {
            val until = nowMs() + 80
            while (alive.get()) {
                val idx = d.dequeueInputBuffer(4_000)
                if (idx >= 0) {
                    val buf: ByteBuffer = d.getInputBuffer(idx) ?: return false
                    buf.clear()
                    if (item.frame.size > buf.capacity()) {
                        d.queueInputBuffer(idx, 0, 0, item.ts, 0)
                        return false
                    }
                    buf.put(item.frame)
                    d.queueInputBuffer(idx, 0, item.frame.size, item.ts, if (item.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    return true
                }
                drain(d)
                if (nowMs() > until) return false // Decoder hängt: Bild auslassen
            }
            return false
        }

        fun reset() {
            decoder?.let { d ->
                try { d.stop() } catch (_: Exception) {}
                try { d.release() } catch (_: Exception) {}
            }
            decoder = null
            waitKey = true
        }

        try {
            while (alive.get()) {
                try {
                    decoder?.let { drain(it) }
                    val item = queue.pollFirst(4, TimeUnit.MILLISECONDS) ?: continue
                    if (item is Item.Video) {
                        // erst kurz vor der Anzeigezeit dekodieren (Decoder braucht ein paar ms)
                        val wait = (clock.time(item.ts) ?: 0.0) - DECODE_LEAD_MS - nowMs()
                        if (wait > 1) {
                            queue.offerFirst(item)
                            Thread.sleep(wait.coerceIn(1.0, 4.0).toLong())
                            continue
                        }
                    }
                    when (item) {
                        is Item.Config -> {
                            reset()
                            codecName = item.codec
                            w = item.width
                            h = item.height
                        }
                        is Item.Video -> {
                            if (waitKey && !item.key) continue
                            val d = decoder ?: createDecoder(codecName, w, h, item.frame, surface)
                            if (d == null) {
                                ui("Dieses Videoformat kann das Handy nicht dekodieren")
                                continue
                            }
                            decoder = d
                            if (feed(d, item)) {
                                waitKey = false
                            } else {
                                // ein fehlendes Bild verdirbt alle folgenden bis zum nächsten Schlüsselbild -> gleich eins anfordern
                                waitKey = true
                                keys.request()
                            }
                        }
                    }
                } catch (e: IllegalStateException) {
                    // Decoder-Fehler: neu anlegen und beim nächsten Schlüsselbild weitermachen
                    reset()
                    keys.request()
                    ui("Video-Decoder neu gestartet")
                } catch (_: InterruptedException) {
                    break
                }
            }
        } finally {
            reset()
        }
    }

    private fun createDecoder(codec: String, width: Int, height: Int, keyFrame: ByteArray, surface: android.view.Surface): MediaCodec? {
        val mime = if (codec == "vp8") MediaFormat.MIMETYPE_VIDEO_VP8 else MediaFormat.MIMETYPE_VIDEO_AVC
        return try {
            val format = MediaFormat.createVideoFormat(mime, width, height)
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
            .setBufferSizeInBytes(maxOf(min, rate * 4 * 2 / 5)) // ca. 400 ms Platz für den Ausgleichspuffer
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also { t ->
                // schnell loslegen statt erst den ganzen Puffer zu füllen
                if (Build.VERSION.SDK_INT >= 31) try { t.setStartThresholdInFrames(rate / 25) } catch (_: Exception) {}
                t.play()
            }
    } catch (_: Exception) {
        null
    }
}
