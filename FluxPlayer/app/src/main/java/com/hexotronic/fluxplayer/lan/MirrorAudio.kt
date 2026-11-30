package com.hexotronic.fluxplayer.lan

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Greift den Ton des Players für die Live-Spiegelung ab (nach Tempo-Anpassung) und liefert
 * PCM s16le Stereo in ca. 20-ms-Stücken an [sink].
 */
@OptIn(UnstableApi::class)
object MirrorAudio : TeeAudioProcessor.AudioBufferSink {

    /** Empfänger (null = keine Spiegelung aktiv): (Abtastrate, PCM s16le Stereo). */
    @Volatile var sink: ((Int, ByteArray) -> Unit)? = null
    @Volatile var sampleRate = 48000
        private set
    @Volatile private var channels = 2
    @Volatile private var encoding = C.ENCODING_PCM_16BIT
    private val pending = ByteArrayOutputStream()

    val tee: TeeAudioProcessor by lazy { TeeAudioProcessor(this) }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        sampleRate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        synchronized(pending) { pending.reset() }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val s = sink ?: return
        val pcm = toStereoS16(buffer.duplicate().order(ByteOrder.nativeOrder()), channels, encoding) ?: return
        val chunk = sampleRate / 50 * 4 // 20 ms Stereo s16
        val out = ArrayList<ByteArray>()
        synchronized(pending) {
            pending.write(pcm)
            if (pending.size() >= chunk) {
                out += pending.toByteArray()
                pending.reset()
            }
        }
        for (b in out) s(sampleRate, b)
    }

    /**
     * Wandelt PCM (16 Bit oder Float, 1–8 Kanäle) in s16le Stereo um.
     * Mehrkanal wird heruntergemischt (Mitte und Surround anteilig auf links/rechts).
     */
    fun toStereoS16(buf: ByteBuffer, channels: Int, encoding: Int): ByteArray? {
        if (channels < 1) return null
        val float = encoding == C.ENCODING_PCM_FLOAT
        if (!float && encoding != C.ENCODING_PCM_16BIT) return null
        val bytesPerSample = if (float) 4 else 2
        val frames = buf.remaining() / (bytesPerSample * channels)
        val out = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        if (!float && channels <= 2) {
            // 16 Bit Mono/Stereo: verlustfrei kopieren
            for (f in 0 until frames) {
                val l = buf.getShort()
                val r = if (channels == 2) buf.getShort() else l
                out.putShort(l)
                out.putShort(r)
            }
            return out.array()
        }
        val v = FloatArray(channels)
        for (f in 0 until frames) {
            for (c in 0 until channels) v[c] = if (float) buf.getFloat() else buf.getShort() / 32768f
            val l: Float
            val r: Float
            when {
                channels == 1 -> { l = v[0]; r = v[0] }
                channels == 2 -> { l = v[0]; r = v[1] }
                else -> {
                    // Reihenfolge: FL, FR, FC, LFE, BL/SL, BR/SR, …
                    val c = if (channels > 2) v[2] * 0.707f else 0f
                    val bl = if (channels > 4) v[4] * 0.707f else 0f
                    val br = if (channels > 5) v[5] * 0.707f else 0f
                    l = (v[0] + c + bl) / 1.7f
                    r = (v[1] + c + br) / 1.7f
                }
            }
            out.putShort(Math.round(l.coerceIn(-1f, 1f) * 32767f).toShort())
            out.putShort(Math.round(r.coerceIn(-1f, 1f) * 32767f).toShort())
        }
        return out.array()
    }
}

/** Hilfen für H.264-Rohdaten (Annex B). */
object AnnexB {
    /** NAL-Einheiten als (Typ, Anfang inkl. Startcode, Ende). */
    fun units(data: ByteArray, offset: Int = 0, length: Int = data.size): List<Triple<Int, Int, Int>> {
        val end = offset + length
        val starts = ArrayList<Pair<Int, Int>>() // (Startcode-Anfang, Nutzdaten-Anfang)
        var i = offset
        while (i + 3 <= end) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    starts += i to i + 3; i += 3; continue
                }
                if (i + 4 <= end && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    starts += i to i + 4; i += 4; continue
                }
            }
            i++
        }
        return starts.mapIndexed { k, (s, p) ->
            val e = if (k + 1 < starts.size) starts[k + 1].first else end
            Triple(if (p < end) data[p].toInt() and 0x1f else -1, s, e)
        }
    }

    /** SPS (7) und PPS (8) eines Schlüsselbilds als csd-0/csd-1 (mit Startcode), sonst null. */
    fun spsPps(frame: ByteArray): Pair<ByteArray, ByteArray>? {
        val u = units(frame)
        val sps = u.firstOrNull { it.first == 7 } ?: return null
        val pps = u.firstOrNull { it.first == 8 } ?: return null
        return frame.copyOfRange(sps.second, sps.third) to frame.copyOfRange(pps.second, pps.third)
    }

    fun startsWithSps(frame: ByteArray, offset: Int = 0, length: Int = frame.size): Boolean =
        units(frame, offset, minOf(length, 64)).firstOrNull()?.first == 7
}

/** Kodiergröße für die Spiegelung: Seitenverhältnis der Anzeige, höchstens 1920×1080, Vielfache von 16. */
fun mirrorEncodeSize(surfW: Int, surfH: Int, maxW: Int = 1920, maxH: Int = 1080): IntArray {
    val k = minOf(1f, maxW.toFloat() / surfW, maxH.toFloat() / surfH)
    val w = maxOf(160, (surfW * k / 16f).toInt() * 16)
    val h = maxOf(96, (surfH * k / 16f).toInt() * 16)
    return intArrayOf(w, h)
}
