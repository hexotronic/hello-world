package com.hexotronic.fluxplayer.vlc

import android.content.Context
import android.net.Uri
import android.widget.FrameLayout
import com.hexotronic.fluxplayer.net.StreamResolver
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Wiedergabe-Engine für den Ausweich-Player. Schnittstelle, damit die Oberfläche ohne die native VLC-Bibliothek
 * testbar ist (Robolectric kann keine .so laden).
 */
interface VideoEngine {
    interface Listener {
        fun onPlaying(playing: Boolean) {}
        fun onBuffering(percent: Float) {}
        fun onTime(timeMs: Long, lengthMs: Long) {}
        fun onEnded() {}
        fun onError(message: String) {}
        fun onTracksChanged() {}
    }

    data class Track(val id: Int, val name: String)

    var listener: Listener?
    fun attach(container: FrameLayout)
    /** [subtitle]: zusätzliche Untertitel-Datei (z. B. vom Medienserver) */
    fun open(url: String, options: List<String>, startMs: Long, subtitle: String? = null)
    fun play()
    fun pause()
    fun stop()
    fun seek(ms: Long)
    fun setRate(rate: Float)
    val timeMs: Long
    val lengthMs: Long
    val isPlaying: Boolean
    fun audioTracks(): List<Track>
    val audioTrack: Int
    fun selectAudio(id: Int)
    fun subtitleTracks(): List<Track>
    val subtitleTrack: Int
    fun selectSubtitle(id: Int)
    /** Ton-Versatz in ms (positiv = Ton später) */
    fun setAudioDelay(ms: Int) {}
    /** Dialog verstärken (off, light, strong) */
    fun setDialog(level: String) {}
    fun detach()
    fun release()
}

/** Ist die VLC-Engine auf diesem Gerät nutzbar? (native Bibliothek für die Prozessor-Architektur vorhanden) */
object VlcSupport {
    @Volatile private var ok: Boolean? = null
    /** Tests: Verfügbarkeit vorgeben */
    @Volatile var forTest: Boolean? = null

    @Synchronized
    fun available(): Boolean {
        forTest?.let { return it }
        ok?.let { return it }
        // Erst selbst laden: LibVLC.loadLibraries() beendet bei fehlender Bibliothek die ganze App (System.exit).
        // Bereits geladene Bibliotheken lädt Android danach nicht noch einmal.
        val r = runCatching {
            runCatching { System.loadLibrary("c++_shared") }
            System.loadLibrary("vlc")
            System.loadLibrary("vlcjni")
            LibVLC.loadLibraries()
            true
        }.getOrElse { false }
        ok = r
        return r
    }
}

/** Welche Adresse bekommt VLC? Was nur FluxPlayer öffnen kann, läuft über die lokale Brücke. */
object VlcSource {
    /** [bridged]: über [MediaBridge]; sonst öffnet VLC [url] selbst (mit [options]) */
    data class Plan(val bridged: Boolean, val url: String, val options: List<String>)

    fun plan(uri: String, headers: Map<String, String>): Plan {
        val scheme = Uri.parse(uri).scheme?.lowercase()
        // HLS/DASH: VLC lädt die Teilstücke selbst (relative Adressen) – direkt, nur User-Agent/Referer
        val manifest = StreamResolver.extensionOf(uri) in setOf("m3u8", "mpd") || uri.contains(".ism/manifest", ignoreCase = true)
        return when {
            scheme == "nas" || scheme == "gdrive" || scheme == "content" -> Plan(true, uri, emptyList())
            (scheme == "http" || scheme == "https") && !manifest -> Plan(true, uri, emptyList())
            // Pfad ohne Schema -> file://
            scheme == null && uri.startsWith("/") -> Plan(false, Uri.fromFile(java.io.File(uri)).toString(), emptyList())
            else -> Plan(false, uri, listOfNotNull(
                headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.let { ":http-user-agent=${it.value}" },
                headers.entries.firstOrNull { it.key.equals("Referer", true) }?.let { ":http-referrer=${it.value}" }
            ))
        }
    }
}

class VlcEngine(context: Context) : VideoEngine {
    private val libVlc = LibVLC(context.applicationContext, arrayListOf("--audio-time-stretch", "--network-caching=1500", "--file-caching=800", "--http-reconnect").apply {
        // „Lautstärke angleichen“: VLC-eigener Filter (fehlt er, spielt VLC ohne ihn)
        if (com.hexotronic.fluxplayer.data.Prefs(context).loudnessNormalize) addAll(listOf("--audio-filter=normvol", "--norm-max-level=4.0"))
    })
    private val mp = MediaPlayer(libVlc)
    private var layout: VLCVideoLayout? = null
    override var listener: VideoEngine.Listener? = null

    init {
        mp.setEventListener { ev ->
            val l = listener ?: return@setEventListener
            when (ev.type) {
                MediaPlayer.Event.Playing -> l.onPlaying(true)
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> l.onPlaying(false)
                MediaPlayer.Event.Buffering -> l.onBuffering(ev.buffering)
                MediaPlayer.Event.TimeChanged -> l.onTime(ev.timeChanged, mp.length)
                MediaPlayer.Event.LengthChanged -> l.onTime(mp.time, ev.lengthChanged)
                MediaPlayer.Event.EndReached -> l.onEnded()
                MediaPlayer.Event.EncounteredError -> l.onError("VLC kann diese Quelle nicht öffnen.")
                MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> l.onTracksChanged()
            }
        }
    }

    override fun attach(container: FrameLayout) {
        val v = layout?.takeIf { it.parent === container } ?: VLCVideoLayout(container.context).also {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            container.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            layout = it
        }
        mp.attachViews(v, null, true, false)
        mp.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    override fun open(url: String, options: List<String>, startMs: Long, subtitle: String?) {
        val media = Media(libVlc, Uri.parse(url))
        // Hardware-Dekodierung, wo möglich; sonst Software (VLC entscheidet je Spur)
        media.setHWDecoderEnabled(true, false)
        options.forEach { media.addOption(it) }
        if (startMs > 0) media.addOption(":start-time=" + "%.3f".format(java.util.Locale.ROOT, startMs / 1000.0))
        mp.media = media
        media.release()
        subtitle?.takeIf { it.isNotBlank() }?.let { runCatching { mp.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(it), true) } }
        mp.play()
    }

    override fun play() = mp.play()
    override fun pause() = mp.pause()
    override fun stop() = mp.stop()
    override fun seek(ms: Long) { mp.setTime(ms, false) }
    override fun setRate(rate: Float) = mp.setRate(rate)
    override val timeMs: Long get() = mp.time
    override val lengthMs: Long get() = mp.length
    override val isPlaying: Boolean get() = mp.isPlaying
    override fun audioTracks() = (mp.audioTracks ?: emptyArray()).filter { it.id >= 0 }.map { VideoEngine.Track(it.id, it.name ?: "Spur ${it.id}") }
    override val audioTrack: Int get() = mp.audioTrack
    override fun selectAudio(id: Int) { mp.setAudioTrack(id) }
    override fun subtitleTracks() = (mp.spuTracks ?: emptyArray()).map { VideoEngine.Track(it.id, if (it.id < 0) "Aus" else it.name ?: "Untertitel ${it.id}") }
    override val subtitleTrack: Int get() = mp.spuTrack
    override fun selectSubtitle(id: Int) { mp.setSpuTrack(id) }
    override fun setAudioDelay(ms: Int) { runCatching { mp.setAudioDelay(ms * 1000L) } }
    override fun setDialog(level: String) {
        // VLC hat keine Mitte/Seite-Trennung: Sprachbereich per Equalizer anheben
        runCatching {
            val bands = com.hexotronic.fluxplayer.player.DialogBoost.vlcBands(level)
            if (bands == null) mp.setEqualizer(null) else {
                val eq = MediaPlayer.Equalizer.create()
                val n = minOf(bands.size, MediaPlayer.Equalizer.getBandCount())
                for (i in 0 until n) eq.setAmp(i, bands[i])
                eq.setPreAmp(if (level == "strong") -4f else -2f)
                mp.setEqualizer(eq)
            }
        }
    }

    override fun detach() {
        mp.detachViews()
    }

    override fun release() {
        mp.setEventListener(null)
        mp.stop()
        mp.detachViews()
        mp.release()
        libVlc.release()
    }
}
