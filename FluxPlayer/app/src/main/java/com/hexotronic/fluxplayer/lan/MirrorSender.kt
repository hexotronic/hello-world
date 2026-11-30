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
    private val title: String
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

    init {
        val size = mirrorEncodeSize(surfaceWidth, surfaceHeight)
        width = size[0]
        height = size[1]
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (width * height > 1_500_000) 12_000_000 else 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            // große Schlüsselbilder sind Lastspitzen im WLAN: nur alle 10 s (plus auf Anfrage neuer Empfänger)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // Echtzeit
            // bei Standbild trotzdem regelmäßig Bilder ausgeben (spät verbundene Empfänger)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
        }
        maxBitrate = format.getInteger(MediaFormat.KEY_BIT_RATE)
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // manche Encoder mögen die Zusatzoptionen nicht -> schlicht versuchen
            format.removeKey(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER)
            format.removeKey(MediaFormat.KEY_PRIORITY)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val input = codec.createInputSurface()
        codec.start()
        val (k, h) = server.createMirror { requestKeyFrame() }
        key = k
        hub = h
        hub.onClients = { n -> onClients(n) }
        target = FrameGenRenderer.MirrorTarget(input, width, height, 60)
        renderer.mirrorTarget = target
        sendConfig(MirrorAudio.sampleRate)
        MirrorAudio.sink = { rate, ts, pcm ->
            if (rate != audioRate) sendConfig(rate)
            hub.audio(ts, pcm)
        }
        governor = BitrateGovernor(maxBitrate)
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
                .put("video", JSONObject().put("codec", "avc").put("width", width).put("height", height).put("fps", 60))
                .put("audio", JSONObject().put("rate", rate).put("channels", 2).put("format", "s16le"))
                .put("title", title)
        )
    }

    /** Stau beim Empfänger: Bitrate senken statt Bilder zu verwerfen; bei ruhiger Leitung wieder anheben. */
    private fun adaptBitrate() {
        val rate = governor.update(hub.backlog(), android.os.SystemClock.elapsedRealtime()) ?: return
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
