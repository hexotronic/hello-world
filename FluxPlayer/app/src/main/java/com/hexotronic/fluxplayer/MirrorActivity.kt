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
import android.view.KeyEvent
import android.view.MotionEvent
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
import com.hexotronic.fluxplayer.lan.InfoFormat
import com.hexotronic.fluxplayer.lan.InfoGroup
import com.hexotronic.fluxplayer.lan.InfoRow
import com.hexotronic.fluxplayer.lan.RateMeter
import com.hexotronic.fluxplayer.lan.StreamSettings
import com.hexotronic.fluxplayer.data.Prefs
import android.os.Handler
import android.os.Looper
import android.widget.TableLayout
import android.widget.TableRow
import kotlin.math.roundToInt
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
        const val BAR_HIDE_MS = 6000L
        private const val UNREACHABLE_TEXT = "Gerät nicht erreichbar – an einem Windows-PC dort unter „Netzwerk“ auf „Windows-Firewall freigeben“ klicken"

        private const val EXTRA_INPUT = "mirror.input"
        private const val EXTRA_KIND = "mirror.kind"
        private const val EXTRA_PLATFORM = "mirror.platform"

        /** input = Eingabekanal (geteilter Bildschirm mit erlaubter Steuerung), kind = "mirror" | "screen". */
        fun intent(context: Context, url: String, title: String, from: String, input: String? = null, kind: String = "mirror", platform: String = ""): Intent =
            Intent(context, MirrorActivity::class.java)
                .putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_FROM, from)
                .putExtra(EXTRA_INPUT, input).putExtra(EXTRA_KIND, kind).putExtra(EXTRA_PLATFORM, platform)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private lateinit var surfaceView: SurfaceView
    private lateinit var label: TextView
    private lateinit var state: TextView
    private lateinit var bar: View
    /** Kleiner Griff oben in der Mitte, holt die ausgeblendete Leiste zurück (Fernsteuern). */
    private lateinit var handle: TextView
    private lateinit var zoomBtn: Button
    /** Zoom/Verschieben der Ansicht (nur lokal). */
    private val zoomer = ViewZoom()
    private val hideBar = Runnable { setBarVisible(false) }
    @Volatile private var surfaceReady: android.view.Surface? = null
    @Volatile private var running = false
    private var worker: Thread? = null
    private var conn: HttpURLConnection? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    /** Übertragungs-Einstellungen (Empfangen); werden in onResume neu gelesen und live angewendet. */
    @Volatile private var st = StreamSettings()
    private var remote: RemoteViewer? = null
    @Volatile private var clockRef: PlayoutClock? = null
    @Volatile private var stats = RecvStats()
    private var videoW = 16
    private var videoH = 9
    /** Echte Videogröße bekannt (aus der Konfiguration des Streams). */
    private var haveSize = false
    private lateinit var infoBox: View
    private lateinit var infoTable: TableLayout
    private val handler = Handler(Looper.getMainLooper())
    private val infoTick = object : Runnable {
        override fun run() {
            if (infoBox.visibility == View.VISIBLE) renderInfo()
            handler.postDelayed(this, 500)
        }
    }

    /** Messwerte des Empfangs für das Info-Fenster. */
    private class RecvStats {
        val rx = RateMeter()
        val shown = RateMeter()
        val bytes = RateMeter()
        val audio = RateMeter()
        @Volatile var keyframes = 0
        @Volatile var lastKey = 0L
        @Volatile var skipped = 0
        @Volatile var late = 0
        @Volatile var discarded = 0
        @Volatile var resets = 0
        @Volatile var audioDropped = 0
        @Volatile var codec = ""
        @Volatile var width = 0
        @Volatile var height = 0
        @Volatile var fps = 0
        @Volatile var bitrate = 0
        @Volatile var audioRate = 0
        @Volatile var queue = 0
        @Volatile var connectedAt = 0L
        @Volatile var state = "Verbinde…"
        var keys: KeyRequester? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wifiLock = lowLatencyWifiLock(this, "FluxPlayer:Empfang") // kein WLAN-Energiesparen (Aussetzer)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val dp = resources.displayMetrics.density
        // Leiste: jede Berührung hält sie sichtbar (beim Fernsteuern blendet sie sich danach von selbst aus)
        bar = object : LinearLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) armBarHide()
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (8 * dp).toInt(), (5 * dp).toInt())
            setBackgroundColor(0xB3000000.toInt())
        }
        label = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        state = TextView(this).apply { setTextColor(0xFFB0B0B8.toInt()); textSize = 12f; setPadding((10 * dp).toInt(), 0, 0, 0); maxLines = 1 }
        val stop = barButton(this, "Beenden") { finish() }
        val infoBtn = barButton(this, "ⓘ Info") { toggleInfo() }
        val settingsBtn = barButton(this, "⚙") { startActivity(Intent(this@MirrorActivity, StreamSettingsActivity::class.java)) }
        settingsBtn.contentDescription = "Einstellungen"
        zoomBtn = barButton(this, "") { zoomer.reset(); applyZoom() }.apply { visibility = View.GONE; contentDescription = "Zoom zurücksetzen" }
        val hideBtn = barButton(this, "▴") { setBarVisible(false) }.apply { contentDescription = "Leiste ausblenden" }
        label.maxLines = 1
        label.ellipsize = android.text.TextUtils.TruncateAt.END
        (bar as LinearLayout).addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        (bar as LinearLayout).addView(state)
        // Knöpfe scrollbar (Hochformat: Fernsteuer-Knöpfe passen sonst nicht)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        buttons.addView(zoomBtn)
        buttons.addView(infoBtn)
        buttons.addView(settingsBtn)
        buttons.addView(stop)
        buttons.addView(hideBtn)
        (bar as LinearLayout).addView(android.widget.HorizontalScrollView(this).apply { addView(buttons); isHorizontalScrollBarEnabled = false })
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        handle = TextView(this).apply {
            text = "▾"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = 0.75f
            contentDescription = "Leiste einblenden"
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xB31D1D22.toInt()); cornerRadius = 13 * dp; setStroke((1 * dp).toInt().coerceAtLeast(1), 0x66FFFFFF) }
            setPadding((22 * dp).toInt(), 0, (22 * dp).toInt(), (2 * dp).toInt())
            visibility = View.GONE
            setOnClickListener { setBarVisible(true) }
        }
        root.addView(handle, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (26 * dp).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (2 * dp).toInt() })
        // Info-Fenster: Live-Werte der Übertragung
        infoTable = TableLayout(this).apply { setColumnStretchable(1, true); setColumnShrinkable(1, true) }
        infoBox = android.widget.ScrollView(this).apply {
            setBackgroundColor(0xE6121216.toInt())
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            addView(infoTable)
            visibility = View.GONE
            setOnClickListener { }
        }
        root.addView(infoBox, FrameLayout.LayoutParams((320 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = (64 * dp).toInt()
            marginEnd = (12 * dp).toInt()
            bottomMargin = (12 * dp).toInt()
        })
        val input = intent.getStringExtra(EXTRA_INPUT)
        if (input != null) {
            // Fernsteuerung: Touch/Tastatur/Maus gehen an das Gerät; Leiste blendet sich nach ein paar Sekunden aus
            remote = RemoteViewer(this, root, surfaceView, buttons, input, intent.getStringExtra(EXTRA_PLATFORM).orEmpty()).also { r ->
                r.onZoom = { f, fx, fy, dx, dy -> zoomer.scaleBy(f, fx, fy); zoomer.panBy(dx, dy); applyZoom() }
                // wer das Bild bedient, braucht die Leiste nicht: sofort weg (Griff „▾“ holt sie zurück)
                r.onTouchImage = { if (bar.visibility == View.VISIBLE) setBarVisible(false) }
            }
            armBarHide()
        } else {
            // Ansehen: Tippen = Leiste ein/aus, zwei Finger = Zoomen, gezoomt mit einem Finger verschieben
            val tap = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean { setBarVisible(bar.visibility != View.VISIBLE); return true }
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (zoomer.zoomed) zoomer.reset() else zoomer.scaleBy(2f, e.x, e.y)
                    applyZoom()
                    return true
                }
                override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                    if (!zoomer.zoomed || e2.pointerCount > 1) return false
                    zoomer.panBy(-dx, -dy); applyZoom(); return true
                }
            })
            val pinch = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private var lx = 0f
                private var ly = 0f
                override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean { lx = d.focusX; ly = d.focusY; return true }
                override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                    zoomer.scaleBy(d.scaleFactor, d.focusX, d.focusY)
                    zoomer.panBy(d.focusX - lx, d.focusY - ly)
                    lx = d.focusX; ly = d.focusY
                    applyZoom()
                    return true
                }
            })
            root.setOnTouchListener { _, e -> pinch.onTouchEvent(e); if (!pinch.isInProgress) tap.onTouchEvent(e); true }
        }
        setContentView(root)
        // Fenstergröße ändert sich (erstes Layout, Drehen, geteilter Bildschirm): Bildfläche neu einpassen
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (haveSize && (r - l != or - ol || b - t != ob - ot)) root.post { fitSurface(videoW, videoH) }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        showInfo(intent)
        st = Prefs(this).streamSettings
        handler.post(infoTick)
    }

    override fun onResume() {
        super.onResume()
        // Einstellungen können sich geändert haben (Einstellungen-Knopf): sofort übernehmen
        st = Prefs(this).streamSettings
        val (_, min, max) = st.clockOptions()
        clockRef?.setLimits(min, max)
        if (haveSize) fitSurface(videoW, videoH) // nur mit echter Videogröße (sonst Fläche 1×0 -> kein Empfang)
    }

    private fun toggleInfo() {
        infoBox.visibility = if (infoBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (infoBox.visibility == View.VISIBLE) renderInfo()
    }

    private fun renderInfo() {
        val dp = resources.displayMetrics.density
        infoTable.removeAllViews()
        for (g in receiveInfo()) {
            infoTable.addView(TextView(this).apply {
                text = g.title.uppercase()
                textSize = 11f
                setTextColor(0xFFA4A4AE.toInt())
                setPadding(0, (8 * dp).toInt(), 0, (2 * dp).toInt())
            })
            for (r in g.rows) {
                infoTable.addView(TableRow(this).apply {
                    addView(TextView(this@MirrorActivity).apply { text = r.label; textSize = 13f; setTextColor(0xFFA4A4AE.toInt()); setPadding(0, 0, (12 * dp).toInt(), 0) })
                    addView(TextView(this@MirrorActivity).apply { text = r.value; textSize = 13f; gravity = Gravity.END; setTextColor(if (r.warn) 0xFFFFB74D.toInt() else Color.WHITE) })
                })
            }
        }
    }

    /** Live-Werte der empfangenen Übertragung (gleiche Gruppen wie in FluxPlayer für Windows). */
    private fun receiveInfo(): List<InfoGroup> {
        val s = stats
        val now = SystemClock.elapsedRealtime()
        val rx = s.rx.rate(now)
        val shown = s.shown.rate(now)
        val clock = clockRef
        return listOf(
            InfoGroup("Verbindung", listOf(
                InfoRow("Von", intent.getStringExtra(EXTRA_FROM) ?: "Gerät"),
                InfoRow("Status", s.state.ifBlank { "Verbunden" }),
                InfoRow("Dauer", if (s.connectedAt > 0) InfoFormat.duration(now - s.connectedAt) else "–"),
                InfoRow("Adresse", (intent.getStringExtra(EXTRA_URL) ?: "").substringBefore("/mirror/"))
            )),
            InfoGroup("Video", listOf(
                InfoRow("Codec", if (s.codec == "vp8") "VP8" else if (s.codec.isNotEmpty()) "H.264" else "–"),
                InfoRow("Auflösung", if (s.width > 0) "${s.width}×${s.height}" else "–"),
                InfoRow("Sender-fps (Ziel)", if (s.fps > 0) s.fps.toString() else "–"),
                InfoRow("Empfangen", InfoFormat.fps(rx), s.fps > 0 && rx < s.fps * 0.8),
                InfoRow("Angezeigt", InfoFormat.fps(shown), s.fps > 0 && shown < s.fps * 0.8),
                InfoRow("Datenrate", InfoFormat.rate(s.bytes.rate(now) * 8)),
                InfoRow("Ziel-Bitrate (Sender)", if (s.bitrate > 0) InfoFormat.rate(s.bitrate.toDouble()) else "–"),
                InfoRow("Schlüsselbilder", "${s.keyframes}" + if (s.lastKey > 0) " (zuletzt vor ${(now - s.lastKey) / 1000} s)" else "")
            )),
            InfoGroup("Puffer", listOf(
                InfoRow("Modus", if (st.bufferMode == "fixed") "Fest ${st.bufferMs} ms" else "Automatisch ${st.bufferMin}–${st.bufferMax} ms"),
                InfoRow("Aktuell", clock?.let { "${it.delay.roundToInt()} ms" } ?: "–"),
                InfoRow("Wartende Bilder", s.queue.toString()),
                InfoRow("Verspätete Bilder", if (st.dropLate) "überspringen" else "trotzdem zeigen")
            )),
            InfoGroup("Aussetzer", listOf(
                InfoRow("Übersprungen (veraltet)", s.skipped.toString(), s.skipped > 0),
                InfoRow("Verspätet angezeigt", s.late.toString(), s.late > 0),
                InfoRow("Verworfen (Rückstand)", s.discarded.toString(), s.discarded > 0),
                InfoRow("Schlüsselbild angefordert", (s.keys?.count ?: 0).toString(), (s.keys?.count ?: 0) > 0),
                InfoRow("Decoder neu gestartet", s.resets.toString(), s.resets > 0)
            )),
            *(remote?.let { r -> arrayOf(InfoGroup("Fernsteuerung", listOf(InfoRow("Gesendete Eingaben", r.sentEvents.toString()), InfoRow("Eingabekanal", if (r.sender.connected) "verbunden" else "wartet")))) } ?: emptyArray()),
            InfoGroup("Ton", listOf(
                InfoRow("Format", if (s.audioRate > 0) "${s.audioRate / 1000.0} kHz, 2 Kanäle" else "kein Ton"),
                InfoRow("Pakete", "${s.audio.rate(now).roundToInt()} /s"),
                InfoRow("Wiedergabe", if (st.playAudio) "an" else "aus"),
                InfoRow("Ton-Versatz", (if (st.audioOffsetMs > 0) "+" else "") + "${st.audioOffsetMs} ms"),
                InfoRow("Ausgelassen", s.audioDropped.toString(), s.audioDropped > 0)
            ))
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = remote?.onKey(event) == true || super.dispatchKeyEvent(event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean = remote?.onGeneric(event) == true || super.onGenericMotionEvent(event)

    override fun onNewIntent(intent: Intent) {
        if ((intent.getStringExtra(EXTRA_INPUT) != null) != (remote != null)) {
            // Wechsel zwischen Ansehen und Fernsteuern: neu aufbauen
            setIntent(intent)
            recreate()
            return
        }
        super.onNewIntent(intent)
        setIntent(intent)
        showInfo(intent)
        restart()
    }

    private fun showInfo(i: Intent) {
        val title = i.getStringExtra(EXTRA_TITLE).orEmpty()
        val from = i.getStringExtra(EXTRA_FROM) ?: "Gerät"
        label.text = when {
            i.getStringExtra(EXTRA_INPUT) != null -> "● Fernsteuerung: $from"
            i.getStringExtra(EXTRA_KIND) == "screen" -> "● Bildschirm von $from"
            else -> "● Live von $from" + if (title.isNotBlank()) " – $title" else ""
        }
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
        handler.removeCallbacks(hideBar)
        remote?.close()
        remote = null
        handler.removeCallbacks(infoTick)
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

    private fun ui(text: String) {
        stats.state = text
        runOnUiThread {
            state.text = text
            if (text.isNotEmpty() && bar.visibility != View.VISIBLE) setBarVisible(true) // Probleme sichtbar machen
        }
    }

    /** Seitenverhältnis des Videos beibehalten (SurfaceView mittig einpassen). */
    private fun fitSurface(w: Int, h: Int) = runOnUiThread {
        if (w <= 0 || h <= 0) return@runOnUiThread
        videoW = w
        videoH = h
        haveSize = true
        val root = surfaceView.parent as View
        // Fenster noch nicht ausgemessen: Fläche bildschirmfüllend lassen, nach dem Layout anpassen (Layout-Beobachter).
        // Nie auf 0 Pixel schrumpfen – sonst legt Android keine Zeichenfläche an und der Empfang startet nie.
        if (root.width <= 1 || root.height <= 1) return@runOnUiThread
        val vw = root.width
        val vh = root.height
        // Einpassen (ganzes Bild) oder Füllen (Ränder abgeschnitten); beim Fernsteuern immer ganzes Bild
        val k = if (st.fit == "cover" && remote == null) maxOf(vw.toFloat() / w, vh.toFloat() / h) else minOf(vw.toFloat() / w, vh.toFloat() / h)
        val lw = (w * k).toInt().coerceAtLeast(2)
        val lh = (h * k).toInt().coerceAtLeast(2)
        zoomer.setBase(vw.toFloat(), vh.toFloat(), lw.toFloat(), lh.toFloat())
        applyZoom()
    }

    /** Bildfläche nach Zoom/Verschieben legen (größer als das Fenster = Ausschnitt). */
    private fun applyZoom() {
        if (!haveSize) return
        val lw = zoomer.width.roundToInt().coerceAtLeast(2)
        val lh = zoomer.height.roundToInt().coerceAtLeast(2)
        val l = zoomer.left.roundToInt()
        val t = zoomer.top.roundToInt()
        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != lw || lp.height != lh || lp.leftMargin != l || lp.topMargin != t || lp.gravity != (Gravity.TOP or Gravity.START)) {
            surfaceView.layoutParams = FrameLayout.LayoutParams(lw, lh, Gravity.TOP or Gravity.START).apply { leftMargin = l; topMargin = t }
        }
        zoomBtn.visibility = if (zoomer.zoomed) View.VISIBLE else View.GONE
        zoomBtn.text = "🔍 " + String.format(java.util.Locale.GERMANY, "%.1f×", zoomer.zoom) + " ✕"
    }

    /** Leiste zeigen/ausblenden; beim Fernsteuern erscheint dann der Griff „▾“ oben. */
    private fun setBarVisible(show: Boolean) {
        handler.removeCallbacks(hideBar)
        bar.visibility = if (show) View.VISIBLE else View.GONE
        handle.visibility = if (!show && remote != null) View.VISIBLE else View.GONE
        if (show) armBarHide()
    }

    /** Fernsteuern: Leiste nach 6 s ohne Berührung ausblenden (verdeckt sonst den oberen Bildrand). */
    private fun armBarHide() {
        handler.removeCallbacks(hideBar)
        if (remote != null) handler.postDelayed(hideBar, BAR_HIDE_MS)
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
        val (start, min, max) = st.clockOptions()
        val clock = PlayoutClock(min, max, start)
        clockRef = clock
        val queue = LinkedBlockingDeque<Item>()
        val alive = AtomicBoolean(true)
        val keys = KeyRequester(url)
        val s = RecvStats().also { it.keys = keys }
        stats = s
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
            s.connectedAt = SystemClock.elapsedRealtime()
            ui("")
            while (running) {
                val p = reader.next() ?: break
                s.bytes.add(SystemClock.elapsedRealtime(), p.data.size + 13L)
                s.queue = queue.size
                when (p.type) {
                    'C' -> {
                        val cfg = p.config ?: continue
                        val v = cfg.optJSONObject("video")
                        val w = v?.optInt("width", 1280) ?: 1280
                        val h = v?.optInt("height", 720) ?: 720
                        fitSurface(w, h)
                        s.codec = v?.optString("codec", "avc") ?: "avc"
                        s.width = w
                        s.height = h
                        s.fps = v?.optInt("fps", 0) ?: 0
                        s.bitrate = v?.optInt("bitrate", 0) ?: 0
                        queue.put(Item.Config(s.codec, w, h))
                        waitKey = true
                        val a = cfg.optJSONObject("audio")
                        val newRate = a?.optInt("rate", 0) ?: 0
                        s.audioRate = newRate
                        if (newRate != rate) {
                            audio?.let { t -> try { t.stop(); t.release() } catch (_: Exception) {} }
                            audio = null
                            written = 0
                            rate = newRate
                        }
                    }
                    'V' -> {
                        val now = SystemClock.elapsedRealtime()
                        s.rx.add(now)
                        if (p.key) {
                            s.keyframes++
                            s.lastKey = now
                        }
                        if (waitKey && !p.key) {
                            s.discarded++
                            continue
                        }
                        if (queue.size > 45) {
                            // Anzeige kommt nicht hinterher: Rückstand verwerfen und ab dem nächsten Schlüsselbild weiter
                            s.discarded += queue.count { it is Item.Video }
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
                        s.audio.add(SystemClock.elapsedRealtime())
                        if (!st.playAudio || rate <= 0) continue
                        val t = audio ?: createAudio(rate)?.also { audio = it; written = 0 } ?: continue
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
            if (clockRef === clock) clockRef = null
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
            val due = (clock.time(p.ts) ?: clock.arrive(p.ts, nowMs())) + st.audioOffsetMs
            val buffered = (written - head) * 1000.0 / rate
            val action = audioAlign(buffered, due - nowMs())
            if (action < 0) {
                stats.audioDropped++
                return 0
            }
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
        var lastShown = 0.0
        val info = MediaCodec.BufferInfo()
        val s = stats

        fun drain(d: MediaCodec) {
            while (true) {
                val out = d.dequeueOutputBuffer(info, 0)
                if (out >= 0) {
                    val now = nowMs()
                    var due = clock.time(info.presentationTimeUs) ?: now
                    if (st.dropLate) {
                        // veraltet und kurz zuvor schon ein Bild gezeigt -> auslassen (Verzögerung bleibt klein)
                        if (due < now - 50 && now - lastShown < 100) {
                            d.releaseOutputBuffer(out, false)
                            s.skipped++
                            continue
                        }
                    } else {
                        // jedes Bild zeigen: verspätete im Abstand eines Bildes nachholen
                        val gap = 1000.0 / (if (s.fps > 0) s.fps else 60) * 0.9
                        due = maxOf(due, lastShown + gap)
                    }
                    if (due < now - 34) s.late++
                    if (due <= now + 2 || due > now + 1000) {
                        d.releaseOutputBuffer(out, true)
                        lastShown = now
                    } else {
                        d.releaseOutputBuffer(out, (due * 1_000_000).toLong())
                        lastShown = due
                    }
                    s.shown.add(SystemClock.elapsedRealtime())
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
                    s.resets++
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
