package com.hexotronic.fluxplayer.vlc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.net.VpnMonitor
import com.hexotronic.fluxplayer.net.WebGuard
import com.hexotronic.fluxplayer.player.HeaderStore
import com.hexotronic.fluxplayer.player.PlayerHolder
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import com.hexotronic.fluxplayer.util.Format
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Ausweich-Player mit der VLC-Engine: für Videos, deren Bild- oder Tonformat Android nicht dekodieren kann
 * (WMV/VC-1, DivX/Xvid ohne Systemdecoder, RealVideo, ProRes, …). Einfache Bedienung, Weiterschauen wie im
 * Haupt-Player, „Web-Videos nur mit VPN“ gilt auch hier.
 */
class VlcPlayerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_URI = "vlc.uri"
        const val EXTRA_TITLE = "vlc.title"
        const val EXTRA_HEADER_KEYS = "vlc.hk"
        const val EXTRA_HEADER_VALUES = "vlc.hv"
        const val EXTRA_START_MS = "vlc.start"
        const val EXTRA_REASON = "vlc.reason"
        const val EXTRA_SUBTITLE = "vlc.sub"
        const val EXTRA_MIME = "vlc.mime"
        const val EXTRA_HAS_NEXT = "vlc.next"
        /** Ergebnis: Position beim Verlassen (ms) */
        const val EXTRA_POSITION = "vlc.pos"
        /** Ergebnis: Fehlermeldung (bei [RESULT_FAILED]) */
        const val EXTRA_ERROR = "vlc.error"
        /** Video zu Ende gespielt */
        const val RESULT_ENDED = RESULT_FIRST_USER
        /** „Nächstes Video“ gedrückt */
        const val RESULT_NEXT = RESULT_FIRST_USER + 1
        /** Auch VLC konnte das Video nicht abspielen */
        const val RESULT_FAILED = RESULT_FIRST_USER + 2

        /** Tests: Engine ersetzen (Robolectric kann die native VLC-Bibliothek nicht laden) */
        @Volatile var engineFactory: (Context) -> VideoEngine = { VlcEngine(it) }

        fun intent(
            context: Context, uri: String, title: String, headers: Map<String, String> = emptyMap(), startMs: Long = 0L,
            reason: String? = null, subtitle: String? = null, mime: String? = null, hasNext: Boolean = false
        ): Intent = Intent(context, VlcPlayerActivity::class.java)
            .putExtra(EXTRA_URI, uri)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_HEADER_KEYS, headers.keys.toTypedArray())
            .putExtra(EXTRA_HEADER_VALUES, headers.values.toTypedArray())
            .putExtra(EXTRA_START_MS, startMs)
            .putExtra(EXTRA_REASON, reason)
            .putExtra(EXTRA_SUBTITLE, subtitle)
            .putExtra(EXTRA_MIME, mime)
            .putExtra(EXTRA_HAS_NEXT, hasNext)
    }

    /** Oberflächen-Zustand (Compose) */
    class State {
        var title by mutableStateOf("")
        var reason by mutableStateOf<String?>(null)
        var playing by mutableStateOf(false)
        var buffering by mutableStateOf(true)
        var timeMs by mutableLongStateOf(0L)
        var lengthMs by mutableLongStateOf(0L)
        var controls by mutableStateOf(true)
        var error by mutableStateOf<String?>(null)
        var vpnWait by mutableStateOf<String?>(null)
        var audio by mutableStateOf<List<VideoEngine.Track>>(emptyList())
        var audioSel by mutableIntStateOf(-1)
        var subs by mutableStateOf<List<VideoEngine.Track>>(emptyList())
        var subSel by mutableIntStateOf(-1)
        /** offenes Auswahlmenü: "audio", "subs", "speed" */
        var menu by mutableStateOf<String?>(null)
        var speed by mutableFloatStateOf(1f)
        var hasNext by mutableStateOf(false)
        var seeking by mutableStateOf<Float?>(null)
    }

    val state = State()
    private lateinit var prefs: Prefs
    private lateinit var history: HistoryStore
    private lateinit var container: FrameLayout
    private var engine: VideoEngine? = null
    private var bridge: MediaBridge? = null
    private var bridgedUrl: String? = null
    private var uri = ""
    private var headers: Map<String, String> = emptyMap()
    private var subtitle: String? = null
    private var mime: String? = null
    /** Engine hat eine Quelle geöffnet */
    private var opened = false
    /** Hier weitermachen, wenn wieder geöffnet wird (Rückkehr in die App, VPN wieder da, „Erneut versuchen“) */
    private var resumeAt = 0L
    private var resumePlaying = true
    private var ended = false
    private var lastSave = 0L
    private var hideJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        history = HistoryStore(this)
        val i = intent
        uri = i.getStringExtra(EXTRA_URI).orEmpty()
        val hk = i.getStringArrayExtra(EXTRA_HEADER_KEYS) ?: emptyArray()
        val hv = i.getStringArrayExtra(EXTRA_HEADER_VALUES) ?: emptyArray()
        headers = hk.indices.associate { hk[it] to (hv.getOrNull(it) ?: "") }
        subtitle = i.getStringExtra(EXTRA_SUBTITLE)
        mime = i.getStringExtra(EXTRA_MIME)
        state.title = i.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: Uri.parse(uri).lastPathSegment ?: uri
        state.reason = i.getStringExtra(EXTRA_REASON)
        state.hasNext = i.getBooleanExtra(EXTRA_HAS_NEXT, false)
        resumeAt = savedInstanceState?.getLong(EXTRA_POSITION) ?: i.getLongExtra(EXTRA_START_MS, 0L)
        resumePlaying = savedInstanceState?.getBoolean("vlc.playing") ?: true

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        container = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        setContent { FluxTheme { VlcScreen(state, container, this) } }

        if (uri.isBlank()) {
            state.error = "Keine Adresse übergeben."
            state.buffering = false
        } else if (!VlcSupport.available()) {
            state.error = "Die VLC-Engine ist auf diesem Gerät nicht verfügbar (Prozessor-Architektur wird nicht unterstützt)."
            state.buffering = false
        } else {
            val e = runCatching { engineFactory(this) }.getOrElse {
                state.error = "Die VLC-Engine ließ sich nicht starten: ${it.message ?: it.javaClass.simpleName}"
                state.buffering = false
                null
            }
            e?.listener = listener
            engine = e
            // Ton-Versatz je Ausgabegerät (Bluetooth) und Dialog verstärken – auch bei Gerätewechsel
            com.hexotronic.fluxplayer.player.AudioOutput.start(this)
            com.hexotronic.fluxplayer.player.AudioOutput.addListener(audioListener)
            applyAudio()
        }
        // VPN: Web-Videos nur mit VPN – bei Verlust anhalten, bei Rückkehr weiterspielen
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VpnMonitor.state.collect { onVpn() }
            }
        }
        // Weiterschauen regelmäßig sichern
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(5000)
                    if (opened && state.playing) saveHistory()
                }
            }
        }
        // Zurück: Position mitgeben
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
    }

    override fun onStart() {
        super.onStart()
        VpnMonitor.start(this)
        engine?.attach(container)
        if (state.error == null && !ended) openSource()
    }

    override fun onStop() {
        suspendPlayback()
        engine?.detach()
        VpnMonitor.stop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(EXTRA_POSITION, if (opened) engine?.timeMs ?: resumeAt else resumeAt)
        outState.putBoolean("vlc.playing", if (opened) state.playing else resumePlaying)
    }

    private val audioListener: () -> Unit = { runOnUiThread { applyAudio() } }
    private fun applyAudio() {
        val e = engine ?: return
        e.setAudioDelay(com.hexotronic.fluxplayer.player.AudioOutput.offsetMs)
        e.setDialog(com.hexotronic.fluxplayer.player.DialogBoost.level)
    }

    override fun onDestroy() {
        com.hexotronic.fluxplayer.player.AudioOutput.removeListener(audioListener)
        engine?.listener = null
        engine?.release()
        engine = null
        bridge?.stop()
        bridge = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ------------------------------------------------------------------ Quelle öffnen / anhalten

    private fun isWeb() = WebGuard.isWebSource(uri)

    /** Darf die Quelle jetzt geöffnet werden? Sonst Hinweis „wartet auf VPN“ */
    private fun vpnAllows(): Boolean {
        if (VpnMonitor.allowsConnection(this, uri)) { state.vpnWait = null; return true }
        state.vpnWait = "Kein VPN verbunden – Videos von Webseiten starten nur mit VPN (Einstellung „Web-Videos nur mit VPN“). Sobald das VPN verbunden ist, geht es von selbst los."
        state.buffering = false
        state.controls = true
        return false
    }

    private fun openSource() {
        val e = engine ?: return
        if (opened) return
        if (!vpnAllows()) return
        HeaderStore.headers = headers
        val plan = VlcSource.plan(uri, headers)
        val url = if (plan.bridged) {
            bridgedUrl?.let { bridge?.unregister(it) }
            val b = bridge ?: MediaBridge(PlayerHolder.dataSources(this)).also { bridge = it }
            b.register(Uri.parse(uri), nameOf(uri), mime ?: "application/octet-stream").also { bridgedUrl = it }
        } else plan.url
        state.error = null
        state.buffering = true
        val options = plan.options + listOfNotNull(if (!resumePlaying) ":start-paused" else null)
        runCatching { e.open(url, options, resumeAt, subtitle) }.onFailure {
            fail("VLC kann diese Quelle nicht öffnen: ${it.message ?: it.javaClass.simpleName}")
            return
        }
        applyAudio()
        if (state.speed != 1f) e.setRate(state.speed)
        opened = true
        scheduleHide()
    }

    /** Anhalten und Verbindung schließen; Stelle merken, um später dort weiterzumachen */
    private fun suspendPlayback() {
        val e = engine ?: return
        if (!opened) return
        resumeAt = e.timeMs.takeIf { it > 0 } ?: resumeAt
        resumePlaying = state.playing
        saveHistory()
        e.stop()
        opened = false
        state.playing = false
    }

    private fun onVpn() {
        if (!isWeb() || engine == null || ended) return
        if (!VpnMonitor.allowsConnection(this, uri)) {
            if (opened) {
                suspendPlayback()
                resumePlaying = true
            }
            vpnAllows()
        } else if (state.vpnWait != null) {
            state.vpnWait = null
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && state.error == null) openSource()
        }
    }

    private fun nameOf(u: String): String {
        val seg = Uri.parse(u).lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: return "video"
        return seg.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
    }

    private val listener = object : VideoEngine.Listener {
        override fun onPlaying(playing: Boolean) = runOnUiThread {
            state.playing = playing
            if (playing) { state.buffering = false; scheduleHide() } else state.controls = true
        }

        override fun onBuffering(percent: Float) = runOnUiThread { state.buffering = percent < 100f }

        override fun onTime(timeMs: Long, lengthMs: Long) = runOnUiThread {
            if (timeMs >= 0) state.timeMs = timeMs
            if (lengthMs > 0) state.lengthMs = lengthMs
            if (timeMs > 0) state.buffering = false
        }

        override fun onEnded() = runOnUiThread {
            ended = true
            state.playing = false
            resumeAt = 0L
            saveHistory(watched = true)
            opened = false
            setResult(RESULT_ENDED, Intent().putExtra(EXTRA_POSITION, 0L))
            finish()
        }

        override fun onError(message: String) = runOnUiThread {
            // VPN ging während des Ladens weg: warten statt Fehler
            if (isWeb() && !VpnMonitor.allowsConnection(this@VlcPlayerActivity, uri)) {
                suspendPlayback(); resumePlaying = true; vpnAllows(); return@runOnUiThread
            }
            fail(message)
        }

        override fun onTracksChanged() = runOnUiThread { refreshTracks() }
    }

    private fun fail(message: String) {
        val e = engine
        if (e != null && opened) {
            resumeAt = e.timeMs.takeIf { it > 0 } ?: resumeAt
            runCatching { e.stop() }
        }
        opened = false
        state.playing = false
        state.buffering = false
        state.controls = true
        state.error = message
    }

    private fun refreshTracks() {
        val e = engine ?: return
        state.audio = runCatching { e.audioTracks() }.getOrDefault(emptyList())
        state.audioSel = runCatching { e.audioTrack }.getOrDefault(-1)
        state.subs = runCatching { e.subtitleTracks() }.getOrDefault(emptyList())
        state.subSel = runCatching { e.subtitleTrack }.getOrDefault(-1)
    }

    private fun saveHistory(watched: Boolean = false) {
        val e = engine
        val pos = if (watched) 0L else if (opened && e != null) e.timeMs.coerceAtLeast(0L) else resumeAt
        val dur = state.lengthMs.takeIf { it > 0 } ?: (e?.lengthMs ?: 0L).coerceAtLeast(0L)
        val done = watched || (dur > 30000 && pos > dur - maxOf(10000L, dur / 25))
        if (pos <= 0 && dur <= 0 && !done) return
        history.save(uri, state.title, pos, dur, done)
        lastSave = System.currentTimeMillis()
    }

    // ------------------------------------------------------------------ Bedienung

    fun togglePlay() {
        val e = engine ?: return
        if (!opened) { resumePlaying = true; openSource(); return }
        if (state.playing) e.pause() else e.play()
        state.controls = true
        scheduleHide()
    }

    fun seekBy(deltaMs: Long) {
        val e = engine ?: return
        if (!opened) return
        val len = state.lengthMs
        val t = (e.timeMs + deltaMs).coerceAtLeast(0L).let { if (len > 0) it.coerceAtMost(len - 500) else it }
        e.seek(t)
        state.timeMs = t
        scheduleHide()
    }

    fun seekTo(ms: Long) {
        val e = engine ?: return
        if (!opened) return
        e.seek(ms.coerceAtLeast(0L))
        state.timeMs = ms
        scheduleHide()
    }

    fun selectAudio(id: Int) { engine?.selectAudio(id); state.audioSel = id; state.menu = null }
    fun selectSubtitle(id: Int) { engine?.selectSubtitle(id); state.subSel = id; state.menu = null }

    fun setSpeed(v: Float) {
        state.speed = v
        engine?.setRate(v)
        state.menu = null
    }

    fun next() {
        saveHistory()
        setResult(RESULT_NEXT, Intent().putExtra(EXTRA_POSITION, engine?.timeMs ?: resumeAt))
        finish()
    }

    fun retry() {
        state.error = null
        resumePlaying = true
        openSource()
    }

    fun close() {
        val err = state.error
        if (opened) saveHistory()
        val pos = if (opened) engine?.timeMs ?: resumeAt else resumeAt
        val data = Intent().putExtra(EXTRA_POSITION, pos)
        if (err != null) setResult(RESULT_FAILED, data.putExtra(EXTRA_ERROR, err)) else setResult(RESULT_CANCELED, data)
        finish()
    }

    fun toggleControls() {
        state.controls = !state.controls
        state.menu = null
        if (state.controls) scheduleHide()
    }

    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = lifecycleScope.launch {
            delay(3500)
            if (state.playing && state.menu == null && state.seeking == null && state.error == null && state.vpnWait == null) state.controls = false
        }
    }
}

// ====================================================================== Oberfläche

@Composable
private fun VlcScreen(s: VlcPlayerActivity.State, container: FrameLayout, a: VlcPlayerActivity) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { container }, modifier = Modifier.fillMaxSize())
        // Tippen: Bedienelemente ein/aus
        Box(Modifier.fillMaxSize().testTag("vlc-surface").clickable(remember { MutableInteractionSource() }, null) { a.toggleControls() })
        if (s.buffering && s.error == null && s.vpnWait == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(48.dp), color = Accent)
        }
        if (s.controls || s.error != null || s.vpnWait != null) Controls(s, a)
        s.vpnWait?.let { msg -> InfoCard("Wartet auf VPN", msg, Modifier.align(Alignment.Center)) { OutlinedButton(onClick = { a.close() }) { Text("Schließen") } } }
        s.error?.let { msg ->
            InfoCard("Wiedergabe nicht möglich", msg, Modifier.align(Alignment.Center).testTag("vlc-error")) {
                Button(onClick = { a.retry() }) { Text("Erneut versuchen") }
                OutlinedButton(onClick = { a.close() }) { Text("Schließen") }
            }
        }
        s.menu?.let { Menu(it, s, a, Modifier.align(Alignment.CenterEnd)) }
    }
}

@Composable
private fun Controls(s: VlcPlayerActivity.State, a: VlcPlayerActivity) {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        // oben: Zurück, Titel, Spuren, Tempo
        Row(
            Modifier.fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { a.close() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(s.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(
                    "VLC-Engine" + (s.reason?.let { " · $it" } ?: ""),
                    color = Color.White.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall
                )
            }
            if (s.audio.size > 1) IconButton(onClick = { s.menu = if (s.menu == "audio") null else "audio" }) { Icon(Icons.Rounded.Audiotrack, "Tonspur", tint = Color.White) }
            if (s.subs.isNotEmpty()) IconButton(onClick = { s.menu = if (s.menu == "subs") null else "subs" }) { Icon(Icons.Rounded.Subtitles, "Untertitel", tint = Color.White) }
            IconButton(onClick = { s.menu = if (s.menu == "speed") null else "speed" }) { Icon(Icons.Rounded.Speed, "Tempo", tint = if (s.speed != 1f) Accent else Color.White) }
        }
        // Mitte: zurück, Wiedergabe, vor
        if (s.error == null && s.vpnWait == null) {
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.Rounded.Replay10, "10 s zurück", 52) { a.seekBy(-10_000) }
                RoundButton(if (s.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (s.playing) "Pause" else "Abspielen", 68) { a.togglePlay() }
                RoundButton(Icons.Rounded.Forward10, "10 s vor", 52) { a.seekBy(10_000) }
            }
        }
        // unten: Zeitleiste
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 16.dp, vertical = 6.dp)) {
            val len = s.lengthMs
            val shown = s.seeking ?: if (len > 0) (s.timeMs.toFloat() / len).coerceIn(0f, 1f) else 0f
            Slider(
                value = shown,
                onValueChange = { s.seeking = it },
                onValueChangeFinished = { s.seeking?.let { f -> if (len > 0) a.seekTo((f * len).toLong()) }; s.seeking = null },
                enabled = len > 0,
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val t = s.seeking?.let { (it * len).toLong() } ?: s.timeMs
                Text(Format.time(t) + " / " + (if (len > 0) Format.time(len) else "--:--"), color = Color.White, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                if (s.hasNext) IconButton(onClick = { a.next() }) { Icon(Icons.Rounded.SkipNext, "Nächstes Video", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, size: Int, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = Color(0x66000000), modifier = Modifier.size(size.dp).clickable(onClick = onClick)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, tint = Color.White, modifier = Modifier.size((size * 0.6f).dp)) }
    }
}

@Composable
private fun InfoCard(title: String, message: String, modifier: Modifier, buttons: @Composable () -> Unit) {
    Surface(modifier.widthIn(max = 480.dp).padding(24.dp), shape = RoundedCornerShape(20.dp), color = Color(0xEE1B1D22)) {
        Column(Modifier.padding(22.dp)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(8.dp))
            Text(message, color = Color.White.copy(alpha = 0.85f), maxLines = 10, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.size(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
        }
    }
}

@Composable
private fun Menu(kind: String, s: VlcPlayerActivity.State, a: VlcPlayerActivity, modifier: Modifier) {
    Surface(modifier.padding(16.dp).widthIn(min = 200.dp, max = 320.dp), shape = RoundedCornerShape(16.dp), color = Color(0xEE1B1D22)) {
        Column(Modifier.padding(vertical = 8.dp).verticalScroll(rememberScrollState())) {
            val title = when (kind) { "audio" -> "Tonspur"; "subs" -> "Untertitel"; else -> "Tempo" }
            Text(title, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            @Composable fun item(text: String, selected: Boolean, onClick: () -> Unit) {
                Text(
                    (if (selected) "✓  " else "    ") + text,
                    color = if (selected) Accent else Color.White,
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
            when (kind) {
                "audio" -> s.audio.forEach { t -> item(t.name, t.id == s.audioSel) { a.selectAudio(t.id) } }
                "subs" -> s.subs.forEach { t -> item(t.name, t.id == s.subSel) { a.selectSubtitle(t.id) } }
                else -> listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v -> item(Format.speed(v), v == s.speed) { a.setSpeed(v) } }
            }
        }
    }
}
