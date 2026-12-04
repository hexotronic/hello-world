package com.hexotronic.fluxplayer.lan

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.hexotronic.fluxplayer.render.FrameGenRenderer
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Live-Spiegelung vom Handy: Der Renderer zeichnet das fertige Bild in die Eingabefläche eines
 * Hardware-H.264-Encoders, der Ton kommt aus [MirrorAudio]; alles geht über einen [MirrorHub] an die Empfänger.
 */
class MirrorSender(
    private val server: FluxServer,
    private val renderer: FrameGenRenderer,
    private val requestRender: () -> Unit,
    surfaceWidth: Int,
    surfaceHeight: Int,
    private val title: String,
    val settings: StreamSettings = StreamSettings()
) {
    val key: String
    private val hub: MirrorHub
    private val codec: MediaCodec
    private val target: FrameGenRenderer.MirrorTarget
    val width: Int
    val height: Int
    @Volatile private var running = true
    private var csd: ByteArray? = null
    private var audioRate = 0
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "FluxLink-Spiegel").apply { isDaemon = true } }
    @Volatile var frames = 0
        private set
    private val maxBitrate: Int
    private val governor: BitrateGovernor
    @Volatile var bitrate = 0
        private set
    val clients: Int get() = hub.count
    var onClients: (Int) -> Unit = {}

    // Messwerte für die Info-Anzeige
    private val started = android.os.SystemClock.elapsedRealtime()
    private val encMeter = RateMeter()
    private val byteMeter = RateMeter()
    @Volatile private var keyframes = 0
    @Volatile private var backlog = 0L

    init {
        // gewünschte Auflösung; kann der Encoder sie nicht, 1080p bzw. 720p
        var made: Pair<MediaCodec, IntArray>? = null
        for (res in listOf(settings.resolution, 1080, 720).distinct()) {
            val size = StreamSettings.encodeSize(surfaceWidth, surfaceHeight, res, 16)
            made = configureAvcEncoder(size[0], size[1], settings)?.let { it to size }
            if (made != null) break
        }
        val (c, size) = made ?: throw IllegalStateException("Der Video-Encoder dieses Handys lässt sich nicht starten.")
        codec = c
        width = size[0]
        height = size[1]
        maxBitrate = settings.targetBitrate(width, height)
        bitrate = maxBitrate
        val input = codec.createInputSurface()
        codec.start()
        val (k, h) = server.createMirror { requestKeyFrame() }
        key = k
        hub = h
        hub.onClients = { n -> onClients(n) }
        target = FrameGenRenderer.MirrorTarget(input, width, height, settings.fps)
        renderer.mirrorTarget = target
        sendConfig(if (settings.sendAudio) MirrorAudio.sampleRate else 0)
        if (settings.sendAudio) {
            MirrorAudio.sink = { rate, ts, pcm ->
                if (rate != audioRate) sendConfig(rate)
                hub.audio(ts, pcm)
            }
        }
        governor = BitrateGovernor(maxBitrate, minOf(2_000_000, maxBitrate))
        Thread({ drain() }, "FluxLink-Encoder").apply { isDaemon = true }.start()
        // Standbild/Pause: weiter zeichnen lassen, damit Empfänger Bilder (und Schlüsselbilder) bekommen
        timer.scheduleWithFixedDelay({
            if (running) {
                requestRender()
                adaptBitrate()
            }
        }, 0, 500, TimeUnit.MILLISECONDS)
    }

    private fun sendConfig(rate: Int) {
        audioRate = rate
        hub.setConfig(
            JSONObject()
                .put("video", JSONObject().put("codec", "avc").put("width", width).put("height", height).put("fps", settings.fps).put("bitrate", maxBitrate))
                .put("audio", if (rate > 0) JSONObject().put("rate", rate).put("channels", 2).put("format", "s16le") else JSONObject.NULL)
                .put("title", title)
        )
    }

    /** Live-Werte für die Info-Anzeige beim Sender. */
    fun info(): List<InfoGroup> {
        val now = android.os.SystemClock.elapsedRealtime()
        val enc = encMeter.rate(now)
        return listOf(
            InfoGroup(
                "Senden", listOf(
                    InfoRow("Profil", StreamSettings.PRESET_NAMES[settings.preset] ?: settings.preset),
                    InfoRow("Empfänger", clients.toString()),
                    InfoRow("Dauer", InfoFormat.duration(now - started)),
                    InfoRow("Codec", "H.264 (Hardware), " + if (settings.encoderMode == "quality") "Qualität" else "Echtzeit"),
                    InfoRow("Auflösung", "$width×$height"),
                    InfoRow("Bildrate", "${InfoFormat.fps(enc)} / ${settings.fps}", enc > 0 && enc < settings.fps * 0.7),
                    InfoRow("Bitrate Ziel", InfoFormat.rate(bitrate.toDouble()) + if (settings.adaptive) " (automatisch)" else ""),
                    InfoRow("Bitrate tatsächlich", InfoFormat.rate(byteMeter.rate(now) * 8)),
                    InfoRow("Schlüsselbilder", "$keyframes (alle ${settings.keyframeSec} s + auf Anfrage)"),
                    InfoRow("Stau im Netz", "${backlog / 1024} KB", backlog > 400_000),
                    InfoRow("Ton", if (settings.sendAudio) "${audioRate / 1000.0} kHz" else "aus")
                )
            )
        )
    }

    /** Stau beim Empfänger: Bitrate senken statt Bilder zu verwerfen; bei ruhiger Leitung wieder anheben. */
    private fun adaptBitrate() {
        backlog = hub.backlog()
        if (!settings.adaptive) return
        val rate = governor.update(backlog, android.os.SystemClock.elapsedRealtime()) ?: return
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) })
            bitrate = rate
        } catch (_: Exception) {
        }
    }

    private fun requestKeyFrame() {
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {
        }
        requestRender()
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val idx = try {
                codec.dequeueOutputBuffer(info, 20_000)
            } catch (_: Exception) {
                break
            }
            if (idx < 0) continue
            try {
                val buf = codec.getOutputBuffer(idx)
                if (buf != null && info.size > 0) {
                    val data = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(data, 0, info.size)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        csd = data // SPS/PPS
                    } else {
                        val keyFrame = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val c = csd
                        // Schlüsselbilder immer mit SPS/PPS, damit später verbundene Empfänger starten können
                        val frame = if (keyFrame && c != null && !AnnexB.startsWithSps(data)) c + data else data
                        hub.video(info.presentationTimeUs, keyFrame, frame)
                        frames++
                        val now = android.os.SystemClock.elapsedRealtime()
                        encMeter.add(now)
                        byteMeter.add(now, frame.size.toLong())
                        if (keyFrame) keyframes++
                    }
                }
            } finally {
                try {
                    codec.releaseOutputBuffer(idx, false)
                } catch (_: Exception) {
                }
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    fun url(peerHost: String): String = server.mirrorUrl(key, Discovery.addressFor(peerHost))

    fun stop() {
        if (!running) return
        running = false
        timer.shutdownNow()
        MirrorAudio.sink = null
        renderer.mirrorTarget = null
        requestRender()
        // warten, bis der GL-Thread die Encoder-Fläche losgelassen hat
        target.released.await(1500, TimeUnit.MILLISECONDS)
        server.endMirror(key)
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (e: Exception) {
            Log.w("FluxLink", "Encoder-Freigabe", e)
        }
    }
}

/** H.264-Encoder (Eingabe per Surface) für w×h anlegen; erst mit Echtzeit-Optionen, sonst ohne (manche Encoder lehnen sie ab). */
fun configureAvcEncoder(w: Int, h: Int, settings: StreamSettings): MediaCodec? {
    val c = try {
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    } catch (_: Exception) {
        return null
    }
    // Stufe 2: alles; 1: ohne Echtzeit-Schalter (manche Encoder lehnen die ab); 0: nur das Nötigste
    for (tier in listOf(2, 1, 0)) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, settings.targetBitrate(w, h))
            setInteger(MediaFormat.KEY_FRAME_RATE, settings.fps)
            // große Schlüsselbilder sind Lastspitzen im WLAN: nur im eingestellten Abstand (plus auf Anfrage)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, settings.keyframeSec)
            if (tier == 2 && settings.encoderMode == "realtime") {
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Echtzeit
                if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
            }
            if (tier >= 1) {
                // bei Standbild trotzdem regelmäßig Bilder ausgeben – sonst sieht ein spät verbundener Empfänger
                // (z. B. der PC beim Fernsteuern eines ruhenden Handy-Bildschirms) nur Schwarz
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000)
                if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
            }
        }
        try {
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return c
        } catch (_: Exception) {
            try {
                c.reset()
            } catch (_: Exception) {
            }
        }
    }
    c.release()
    return null
}
