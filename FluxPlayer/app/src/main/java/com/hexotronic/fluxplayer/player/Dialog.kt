package com.hexotronic.fluxplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * „Dialog verstärken“: Stimmen liegen fast immer in der Mitte (links = rechts bzw. im Center-Kanal). Die Mitte wird im
 * Sprachbereich angehoben, die Seiten (Musik, Effekte, Hall) zurückgenommen – dieselben Stufen und Filter wie am PC
 * (WebAudio-Peaking-Filter, gleiche Formeln).
 */
object DialogBoost {
    data class Level(val id: String, val label: String, val low: Double, val high: Double, val side: Double, val makeup: Double)

    val LEVELS = listOf(
        Level("off", "Aus", 0.0, 0.0, 1.0, 1.0),
        Level("light", "Leicht", 4.0, 2.5, 0.8, 0.86),
        Level("strong", "Stark", 8.0, 4.0, 0.55, 0.72)
    )

    fun of(id: String?): Level? = LEVELS.firstOrNull { it.id == id && it.id != "off" }

    /** Aktuelle Stufe (der Prozessor liest sie für jeden Block) */
    @Volatile var level: String = "off"

    /** Equalizer-Werte für die VLC-Engine (Bänder 60 Hz … 16 kHz, dB) – dort gibt es keine Mitte/Seite-Trennung */
    fun vlcBands(id: String?): FloatArray? = when (of(id)?.id) {
        "light" -> floatArrayOf(-1f, -1f, 0f, 1.5f, 3f, 3f, 1.5f, 0f, 0f, 0f)
        "strong" -> floatArrayOf(-3f, -3f, -1f, 3f, 6f, 6f, 3f, 0f, -1f, -1f)
        else -> null
    }
}

/** Peaking-Filter nach RBJ (wie BiquadFilterNode „peaking“ in WebAudio) */
internal class Peaking(private val f0: Double, private val q: Double) {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    private var rate = 0; private var db = Double.NaN

    fun set(sampleRate: Int, gainDb: Double) {
        if (sampleRate == rate && gainDb == db) return
        rate = sampleRate; db = gainDb
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f0.coerceAtMost(sampleRate / 2.0 - 1) / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        b0 = (1.0 + alpha * a) / a0
        b1 = -2.0 * cos(w0) / a0
        b2 = (1.0 - alpha * a) / a0
        a1 = -2.0 * cos(w0) / a0
        a2 = (1.0 - alpha / a) / a0
    }

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }
}

/**
 * Ton-Prozessor „Dialog verstärken“ (16 Bit oder Float). Stereo: Mitte/Seite; ab 3 Kanälen (5.1, 7.1): Center
 * (Kanal 3) anheben, übrige Kanäle außer LFE zurücknehmen; Mono: nur der Sprachbereich. Ein-/Ausschalten blendet
 * über ~60 ms über.
 */
@OptIn(UnstableApi::class)
class DialogProcessor : BaseAudioProcessor() {
    private val low = Peaking(1500.0, 0.7)
    private val high = Peaking(3500.0, 1.2)
    private var mix = 0.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val fmt = inputAudioFormat
        val lv = DialogBoost.of(DialogBoost.level)
        if (lv == null && mix == 0.0) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val float = fmt.encoding == C.ENCODING_PCM_FLOAT
        val bytes = if (float) 4 else 2
        val channels = maxOf(1, fmt.channelCount)
        val frames = remaining / (bytes * channels)
        val s = FloatArray(frames * channels)
        val src = inputBuffer.order(ByteOrder.nativeOrder())
        for (i in s.indices) s[i] = if (float) src.float else src.short / 32768f
        process(s, frames, channels, fmt.sampleRate.coerceAtLeast(1), lv)
        val dst = out.order(ByteOrder.nativeOrder())
        if (float) for (v in s) dst.putFloat(v)
        else for (v in s) dst.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        while (inputBuffer.hasRemaining()) dst.put(inputBuffer.get())
        out.flip()
    }

    // zuletzt aktive Stufe: beim Ausblenden weiter mit ihren Werten rechnen
    private var last: DialogBoost.Level = DialogBoost.LEVELS[2]

    internal fun process(s: FloatArray, frames: Int, channels: Int, rate: Int, level: DialogBoost.Level?) {
        if (level != null) last = level
        val p = last
        low.set(rate, p.low)
        high.set(rate, p.high)
        val target = if (level != null) 1.0 else 0.0
        val k = 1.0 - exp(-1.0 / (0.02 * rate)) // ~60 ms bis ganz über-/ausgeblendet
        for (f in 0 until frames) {
            mix += (target - mix) * k
            if (target == 0.0 && mix < 1e-4) mix = 0.0
            val b = f * channels
            when {
                channels == 1 -> {
                    val x = s[b].toDouble()
                    val wet = high.process(low.process(x)) * p.makeup
                    s[b] = Loudness.limit((x + (wet - x) * mix).toFloat())
                }
                channels == 2 -> {
                    val l = s[b].toDouble(); val r = s[b + 1].toDouble()
                    val m = high.process(low.process((l + r) * 0.5))
                    val sd = (l - r) * 0.5 * p.side
                    val wl = (m + sd) * p.makeup; val wr = (m - sd) * p.makeup
                    s[b] = Loudness.limit((l + (wl - l) * mix).toFloat())
                    s[b + 1] = Loudness.limit((r + (wr - r) * mix).toFloat())
                }
                else -> {
                    // Center = Kanal 3 (Android-Reihenfolge FL, FR, FC, LFE, …); LFE (Kanal 4) bleibt
                    for (c in 0 until channels) {
                        val x = s[b + c].toDouble()
                        val wet = when (c) {
                            2 -> high.process(low.process(x)) * p.makeup
                            3 -> x * p.makeup
                            else -> x * p.side * p.makeup
                        }
                        s[b + c] = Loudness.limit((x + (wet - x) * mix).toFloat())
                    }
                }
            }
        }
    }

    override fun onReset() {
        low.reset(); high.reset()
        mix = if (DialogBoost.of(DialogBoost.level) != null) 1.0 else 0.0
    }

    override fun onFlush() {
        low.reset(); high.reset()
    }
}
