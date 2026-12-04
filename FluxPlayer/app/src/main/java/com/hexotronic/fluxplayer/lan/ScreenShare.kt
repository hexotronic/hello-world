package com.hexotronic.fluxplayer.lan

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.MediaCodec
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.hexotronic.fluxplayer.R
import com.hexotronic.fluxplayer.data.Prefs
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Größe des ganzen Bildschirms in Pixeln (inkl. System-Leisten) und dpi. */
fun realScreen(context: Context): Triple<Int, Int, Int> {
    val dpi = context.resources.displayMetrics.densityDpi
    // Aufnahme-Dienst und Bedienungshilfe haben keinen Fenster-Kontext: Größe direkt vom Bildschirm holen
    // (dreht mit, unabhängig von Fenstern/Splitscreen)
    try {
        val d = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        if (d != null) {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(dm)
            if (dm.widthPixels > 0 && dm.heightPixels > 0) return Triple(dm.widthPixels, dm.heightPixels, if (dm.densityDpi > 0) dm.densityDpi else dpi)
        }
    } catch (_: Exception) {
    }
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    return if (Build.VERSION.SDK_INT >= 30) {
        val b: Rect = wm.maximumWindowMetrics.bounds
        Triple(b.width(), b.height(), dpi)
    } else {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        Triple(dm.widthPixels, dm.heightPixels, dpi)
    }
}

/**
 * Ganzer Handy-Bildschirm (auch außerhalb von FluxPlayer) als Live-Stream: MediaProjection -> VirtualDisplay ->
 * Hardware-H.264-Encoder -> [MirrorHub]. Dreht sich das Handy, wird mit neuer Größe weiterkodiert.
 */
class ScreenSender(
    private val server: FluxServer,
    private val projection: MediaProjection,
    private val context: Context,
    val settings: StreamSettings,
    val title: String,
    val control: Boolean
) {
    val key: String
    val hub: MirrorHub
    @Volatile private var codec: MediaCodec
    private var display: VirtualDisplay
    @Volatile var width = 0
        private set
    @Volatile var height = 0
        private set
    private var screenW = 0
    private var screenH = 0
    @Volatile private var running = true
    @Volatile private var csd: ByteArray? = null
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "FluxLink-Bildschirm").apply { isDaemon = true } }
    private val governor: BitrateGovernor
    private val maxBitrate: Int
    @Volatile var bitrate = 0
        private set
    private val started = SystemClock.elapsedRealtime()
    private val encMeter = RateMeter()
    private val byteMeter = RateMeter()
    @Volatile private var keyframes = 0
    @Volatile private var backlog = 0L
    @Volatile var events = 0
        private set
    var onEnd: () -> Unit = {}
    /** Steuerung angefragt, aber die Bedienungshilfe ist (noch) nicht verbunden -> Eingaben verworfen */
    @Volatile var missed = 0
        private set
    /** Steuerung möglich (angefragt und Bedienungshilfe verbunden); ändert sich live, z. B. nach dem Einschalten. */
    @Volatile var ready = false
        private set
    var onReady: (Boolean) -> Unit = {}
    private var hadViewer = false
    private var idleSince = SystemClock.elapsedRealtime()

    init {
        val (sw, sh, dpi) = realScreen(context)
        screenW = sw
        screenH = sh
        val (c, size) = makeEncoder(sw, sh) ?: throw IllegalStateException("Der Video-Encoder dieses Handys lässt sich nicht starten.")
        codec = c
        width = size[0]
        height = size[1]
        maxBitrate = settings.targetBitrate(width, height)
        bitrate = maxBitrate
        governor = BitrateGovernor(maxBitrate, minOf(2_000_000, maxBitrate))
        val surface = codec.createInputSurface()
        codec.start()
        display = projection.createVirtualDisplay("FluxPlayer-Bildschirm", width, height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
            ?: throw IllegalStateException("Bildschirmaufnahme nicht möglich.")
        val (k, h) = server.createMirror { requestKeyFrame() }
        key = k
        hub = h
        ready = control && FluxAccessibilityService.enabled
        // Eingaben immer annehmen, wenn Steuerung erlaubt ist – wird die Bedienungshilfe erst später eingeschaltet,
        // geht es ohne neue Sitzung los
        if (control) hub.onInput = { ev ->
            events++
            if (!FluxAccessibilityService.handle(ev)) missed++
        }
        sendConfig()
        Thread({ drain() }, "FluxLink-Bildschirm-Encoder").apply { isDaemon = true }.start()
        timer.scheduleWithFixedDelay({ if (running) tick() }, 500, 500, TimeUnit.MILLISECONDS)
    }

    private fun makeEncoder(sw: Int, sh: Int): Pair<MediaCodec, IntArray>? {
        for (res in listOf(settings.resolution, 1080, 720).distinct()) {
            val size = StreamSettings.encodeSize(sw, sh, res, 16)
            configureAvcEncoder(size[0], size[1], settings)?.let { return it to size }
        }
        return null
    }

    private fun sendConfig() {
        hub.setConfig(
            JSONObject()
                .put("video", JSONObject().put("codec", "avc").put("width", width).put("height", height).put("fps", settings.fps).put("bitrate", maxBitrate))
                .put("audio", JSONObject.NULL)
                .put("title", title)
                .put("remote", JSONObject().put("control", control).put("ready", ready).put("note", if (control && !ready) NOTE_NOT_READY else ""))
        )
    }

    companion object {
        const val NOTE_NOT_READY = "Steuerung am Handy noch aus: dort die Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten " +
            "(Einstellungen → Bedienungshilfen). Danach geht es ohne Neustart los."
    }

    private fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {
        }
    }

    /** Alle 0,5 s: Bitrate anpassen, Drehung erkennen, ohne Zuschauer beenden. */
    private fun tick() {
        backlog = hub.backlog()
        if (settings.adaptive) {
            governor.update(backlog, SystemClock.elapsedRealtime())?.let { rate ->
                try {
                    codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) })
                    bitrate = rate
                } catch (_: Exception) {
                }
            }
        }
        val (sw, sh, dpi) = realScreen(context)
        if ((sw > sh) != (screenW > screenH)) rotate(sw, sh, dpi)
        val r = control && FluxAccessibilityService.enabled
        if (r != ready) {
            ready = r
            sendConfig() // Empfänger zeigen „Steuerung aktiv“ bzw. den Hinweis
            onReady(r)
        }
        val now = SystemClock.elapsedRealtime()
        if (hub.count > 0) {
            hadViewer = true
            idleSince = now
        } else if (now - idleSince > if (hadViewer) 4000 else 30_000) {
            onEnd() // niemand schaut (mehr) zu
        }
    }

    /** Handy gedreht: neuer Encoder in der neuen Größe, gleiche Sitzung. */
    @Synchronized
    private fun rotate(sw: Int, sh: Int, dpi: Int) {
        val (c, size) = makeEncoder(sw, sh) ?: return
        val surface = c.createInputSurface()
        c.start()
        val old = codec
        screenW = sw
        screenH = sh
        width = size[0]
        height = size[1]
        csd = null
        codec = c
        try {
            display.resize(width, height, dpi)
            display.surface = surface
        } catch (e: Exception) {
            Log.w("FluxLink", "Bildschirm-Größe", e)
        }
        try {
            old.stop()
            old.release()
        } catch (_: Exception) {
        }
        sendConfig() // Empfänger legen den Decoder neu an
        requestKeyFrame()
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val c = codec
            val idx = try {
                c.dequeueOutputBuffer(info, 20_000)
            } catch (_: Exception) {
                if (c !== codec) continue // Encoder wurde gerade gewechselt (Drehung)
                break
            }
            if (idx < 0) continue
            try {
                val buf = c.getOutputBuffer(idx)
                if (buf != null && info.size > 0) {
                    val data = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(data, 0, info.size)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        csd = data
                    } else {
                        val keyFrame = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val s = csd
                        val frame = if (keyFrame && s != null && !AnnexB.startsWithSps(data)) s + data else data
                        hub.video(info.presentationTimeUs, keyFrame, frame)
                        val now = SystemClock.elapsedRealtime()
                        encMeter.add(now)
                        byteMeter.add(now, frame.size.toLong())
                        if (keyFrame) keyframes++
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    c.releaseOutputBuffer(idx, false)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun url(peerHost: String): String = server.mirrorUrl(key, Discovery.addressFor(peerHost))
    fun inputUrl(peerHost: String): String = "http://${Discovery.addressFor(peerHost)}:${server.port}/remote/$key/input"

    fun info(): List<InfoGroup> {
        val now = SystemClock.elapsedRealtime()
        val enc = encMeter.rate(now)
        return listOf(
            InfoGroup(
                "Bildschirm teilen", listOf(
                    InfoRow("Zuschauer", hub.count.toString()),
                    InfoRow("Dauer", InfoFormat.duration(now - started)),
                    InfoRow(
                        "Steuerung",
                        if (!control) "aus" else if (ready) "aktiv ($events Eingaben)" else "Bedienungshilfe aus ($missed Eingaben verworfen)",
                        control && !ready
                    ),
                    InfoRow("Auflösung", "$width×$height"),
                    InfoRow("Bildrate", "${InfoFormat.fps(enc)} / ${settings.fps}"),
                    InfoRow("Bitrate", InfoFormat.rate(byteMeter.rate(now) * 8) + " (Ziel " + InfoFormat.rate(bitrate.toDouble()) + ")"),
                    InfoRow("Schlüsselbilder", keyframes.toString()),
                    InfoRow("Stau im Netz", "${backlog / 1024} KB", backlog > 400_000)
                )
            )
        )
    }

    fun stop() {
        if (!running) return
        running = false
        timer.shutdownNow()
        hub.onInput = null
        server.endMirror(key)
        try {
            display.release()
        } catch (_: Exception) {
        }
        try {
            codec.stop()
            codec.release()
        } catch (_: Exception) {
        }
    }
}

/** Ablauf „Bildschirm teilen“ und „wird ferngesteuert“ auf dem Handy (Zustimmung, Dienst, Einladung). */
object ScreenShare {
    data class State(val from: String, val control: Boolean, val viewers: Int, val ready: Boolean = control)

    var state by mutableStateOf<State?>(null)
        private set
    @Volatile var sender: ScreenSender? = null
        private set
    private var pending: CompletableFuture<FluxServer.RemoteGrant>? = null
    private val main = Handler(Looper.getMainLooper())
    /** Erreicht eine Frage den Nutzer? (in Tests austauschbar) */
    internal var canAskUser: () -> Boolean = { LanManager.canAskUser() }

    /** Ein anderes Gerät möchte dieses Handy sehen und steuern (FluxLink-Thread, blockiert bis zu 60 s). */
    fun request(context: Context, from: String): FluxServer.RemoteGrant {
        // Android verlangt für jede Bildschirmaufnahme eine Bestätigung am Handy: Kommt die Frage dort nicht an,
        // gleich ehrlich absagen statt 60 s zu warten
        if (!canAskUser()) throw FluxServer.RemoteRefused(409, NOT_DELIVERABLE)
        val f = synchronized(this) {
            if (sender != null || pending != null) throw FluxServer.RemoteRefused(409, "Dieses Handy wird gerade schon geteilt.")
            CompletableFuture<FluxServer.RemoteGrant>().also { pending = it }
        }
        main.post {
            LanManager.openOrNotify(
                com.hexotronic.fluxplayer.RemoteConsentActivity.request(context, from), "$from möchte dieses Handy steuern",
                "Tippen zum Erlauben oder Ablehnen", remote = true
            )
        }
        try {
            return f.get(60, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            throw FluxServer.RemoteRefused(408, "Am Handy hat niemand geantwortet (60 s).")
        } catch (e: ExecutionException) {
            throw e.cause as? FluxServer.RemoteRefused ?: FluxServer.RemoteRefused(500, e.cause?.message ?: "Fehler")
        } finally {
            synchronized(this) { if (pending === f) pending = null }
        }
    }

    const val NOT_DELIVERABLE = "Die Anfrage kommt am Handy nicht an: FluxPlayer ist dort nicht geöffnet und darf keine " +
        "Benachrichtigungen zeigen. Am Handy FluxPlayer öffnen (Tab „Geräte“) und erneut auf „Fernsteuern“ klicken – " +
        "oder am Handy Benachrichtigungen für FluxPlayer erlauben bzw. „Im Hintergrund erreichbar“ einschalten."

    fun deny(message: String = "Die Fernsteuerung wurde am Handy abgelehnt.") {
        pending?.completeExceptionally(FluxServer.RemoteRefused(403, message))
    }

    /** Zustimmung samt MediaProjection erteilt: Dienst starten (der meldet sich mit [started]). */
    fun consented(context: Context, resultCode: Int, data: Intent, from: String, control: Boolean, deviceId: String?) {
        val i = Intent(context, RemoteScreenService::class.java)
            .putExtra(RemoteScreenService.EXTRA_CODE, resultCode).putExtra(RemoteScreenService.EXTRA_DATA, data)
            .putExtra(RemoteScreenService.EXTRA_FROM, from).putExtra(RemoteScreenService.EXTRA_CONTROL, control)
            .putExtra(RemoteScreenService.EXTRA_DEVICE, deviceId)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
    }

    /** Vom Dienst: Aufnahme läuft. */
    internal fun started(s: ScreenSender, from: String, deviceId: String?) {
        sender = s
        main.post { state = State(from, s.control, 0, s.ready) }
        s.hub.onClients = { n -> main.post { state = state?.copy(viewers = n) } }
        val prev = s.onReady
        s.onReady = { r ->
            prev(r)
            main.post { state = state?.copy(ready = r) }
        }
        val p = pending
        if (p != null) {
            p.complete(FluxServer.RemoteGrant(s.key, s.control, s.title, if (s.control && !s.ready) ScreenSender.NOTE_NOT_READY else "", s.ready))
        } else if (deviceId != null) {
            Thread({
                try {
                    LanManager.inviteScreen(deviceId, s)
                } catch (e: Exception) {
                    main.post { LanManager.reportError("Bildschirm teilen: " + (e.message ?: "Fehler")) }
                    stop(LanManager.appContext)
                }
            }, "FluxLink-Einladung").start()
        }
    }

    internal fun failed(message: String) {
        pending?.completeExceptionally(FluxServer.RemoteRefused(500, "Bildschirm-Aufnahme nicht möglich: $message"))
        main.post { LanManager.reportError("Bildschirm teilen: $message") }
    }

    internal fun stopped() {
        sender = null
        main.post { state = null }
    }

    fun stop(context: Context) {
        context.startService(Intent(context, RemoteScreenService::class.java).setAction(RemoteScreenService.ACTION_STOP))
    }
}

/** Vordergrunddienst für die Bildschirm-Aufnahme (Android verlangt ihn für MediaProjection). */
class RemoteScreenService : Service() {
    companion object {
        const val ACTION_STOP = "com.hexotronic.fluxplayer.SCREEN_STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_FROM = "from"
        const val EXTRA_CONTROL = "control"
        const val EXTRA_DEVICE = "device"
        private const val CHANNEL = "screenshare"
        private const val ID = 31
    }

    private var projection: MediaProjection? = null
    private var sender: ScreenSender? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (sender != null) return START_NOT_STICKY
        val from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        val control = intent.getBooleanExtra(EXTRA_CONTROL, false)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bildschirm teilen", NotificationManager.IMPORTANCE_LOW))
        val n = notification(from, control, control && FluxAccessibilityService.enabled)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(ID, n)
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            val data: Intent = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_DATA))
                ?: throw IllegalStateException("Keine Freigabe")
            val mp = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data) ?: throw IllegalStateException("Keine Freigabe")
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post { stopSelf() }
                }
            }, handler)
            val server = LanManager.activeServer ?: throw IllegalStateException("FluxLink ist ausgeschaltet.")
            val s = ScreenSender(server, mp, this, Prefs(this).streamSettings, "Bildschirm von " + Prefs(this).deviceName, control)
            s.onEnd = { handler.post { stopSelf() } }
            s.onReady = { r -> handler.post { if (sender === s) nm.notify(ID, notification(from, control, r)) } }
            sender = s
            ScreenShare.started(s, from, intent.getStringExtra(EXTRA_DEVICE))
        } catch (e: Exception) {
            Log.w("FluxLink", "Bildschirm teilen", e)
            ScreenShare.failed(e.message ?: "Fehler")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(from: String, control: Boolean, ready: Boolean): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, RemoteScreenService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(if (!control) "Bildschirm wird geteilt" else if (ready) "Bildschirm geteilt – Steuerung aktiv" else "Bildschirm geteilt – Steuerung wartet")
            .setContentText(
                (if (from.isNotBlank()) "mit $from" else "FluxLink") +
                    if (control && !ready) " · Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten" else ""
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Beenden", stop)
        if (control && !ready) {
            val acc = PendingIntent.getActivity(
                this, 2, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
            )
            b.setContentIntent(acc).addAction(0, "Bedienungshilfe", acc)
        }
        return b.build()
    }

    override fun onDestroy() {
        sender?.stop()
        sender = null
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        ScreenShare.stopped()
        super.onDestroy()
    }
}

/**
 * Bedienungshilfe „FluxPlayer Fernsteuerung“: führt Eingaben vom anderen Gerät aus (Tippen, Wischen,
 * Zurück/Home, Text). Muss vom Nutzer einmalig in den Einstellungen eingeschaltet werden.
 */
class FluxAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile private var instance: FluxAccessibilityService? = null
        val enabled: Boolean get() = instance != null

        /** Führt die Eingabe aus; false = Bedienungshilfe nicht verbunden (Eingabe verworfen). */
        fun handle(ev: RemoteEvent): Boolean {
            val s = instance ?: return false
            s.handler.post { s.run(ev) }
            return true
        }

        /** In den Einstellungen eingeschaltet, aber vom System (noch) nicht verbunden – z. B. nach einem App-Absturz. */
        fun enabledButNotConnected(context: Context): Boolean = instance == null && isEnabled(context)

        /** App-Infos (dort bei Android 13+ ⋮ → „Eingeschränkte Einstellungen zulassen“ für installierte APKs). */
        fun openAppInfo(context: Context) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }

        /** In den Einstellungen eingeschaltet (auch wenn der Dienst gerade nicht verbunden ist). */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, FluxAccessibilityService::class.java).flattenToString()
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val planner = GesturePlanner()

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun run(ev: RemoteEvent) {
        val (w, h, _) = realScreen(this)
        planner.width = w
        planner.height = h
        for (a in planner.handle(ev, SystemClock.uptimeMillis())) {
            try {
                exec(a, w, h)
            } catch (e: Exception) {
                Log.w("FluxLink", "Fernsteuerung", e)
            }
        }
    }

    private fun exec(a: GesturePlanner.Action, w: Int, h: Int) {
        when (a) {
            is GesturePlanner.Action.Gesture -> {
                val path = Path()
                a.points.forEachIndexed { i, (x, y) ->
                    val px = x.coerceIn(0f, (w - 1).toFloat())
                    val py = y.coerceIn(0f, (h - 1).toFloat())
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                val dur = a.durationMs.coerceIn(1, GestureDescription.getMaxGestureDuration())
                dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, dur)).build(), null, null)
            }
            is GesturePlanner.Action.Global -> performGlobalAction(
                when (a.action) {
                    "home" -> GLOBAL_ACTION_HOME
                    "recents" -> GLOBAL_ACTION_RECENTS
                    "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                    else -> GLOBAL_ACTION_BACK
                }
            )
            is GesturePlanner.Action.Text -> edit(null, a.s)
            is GesturePlanner.Action.Edit -> edit(a.key, null)
            is GesturePlanner.Action.Volume -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    when (a.up) { true -> AudioManager.ADJUST_RAISE; false -> AudioManager.ADJUST_LOWER; null -> AudioManager.ADJUST_TOGGLE_MUTE },
                    AudioManager.FLAG_SHOW_UI
                )
            }
        }
    }

    /** Text ins fokussierte Eingabefeld einfügen bzw. bearbeiten (die Bedienungshilfe setzt immer den ganzen Text). */
    private fun edit(key: String?, insert: String?) {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!node.isEditable) return
        when (key) {
            "ctrl+c" -> { node.performAction(AccessibilityNodeInfo.ACTION_COPY); return }
            "ctrl+v" -> { node.performAction(AccessibilityNodeInfo.ACTION_PASTE); return }
            "ctrl+x" -> { node.performAction(AccessibilityNodeInfo.ACTION_CUT); return }
            "Enter" -> {
                if (Build.VERSION.SDK_INT >= 30 && node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return
                if (!node.isMultiLine) return
            }
        }
        val showingHint = Build.VERSION.SDK_INT >= 26 && node.isShowingHintText
        val text = if (showingHint) "" else node.text?.toString().orEmpty()
        if (key == "ctrl+a") {
            setSelection(node, 0, text.length)
            return
        }
        val r = TextEdit.apply(text, node.textSelectionStart, node.textSelectionEnd, if (key == "Enter") null else key, if (key == "Enter") "\n" else insert) ?: return
        if (r.text != text) {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, r.text) })
        }
        setSelection(node, r.cursor, r.cursor)
    }

    private fun setSelection(node: AccessibilityNodeInfo, start: Int, end: Int) {
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        })
    }
}
