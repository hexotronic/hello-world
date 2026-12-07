package com.hexotronic.fluxplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh

/**
 * „Lautstärke angleichen“: leise und laute Videos (oder leise Dialoge und laute Werbung) auf eine ähnliche
 * Lautstärke bringen. Dieselbe Regelung wie am PC (PlayerFeatures.agcGain): Ziel −20 dBFS (RMS), Verstärkung
 * 0,25–4 (±12 dB), leiser werden schnell (0,4 s), lauter langsam (3 s), Stille hält die Verstärkung.
 */
object Loudness {
    const val TARGET_DB = -20.0
    const val MIN_GAIN = 0.25
    const val MAX_GAIN = 4.0

    /** Ein: der Prozessor regelt; aus: er geht sanft auf 1 zurück und reicht dann nur durch */
    @Volatile var enabled = false

    /** Aktuelle Verstärkung (zur Anzeige) */
    @Volatile var gain = 1.0
        internal set

    fun agcGain(gain: Double, rmsDb: Double, dt: Double, target: Double = TARGET_DB): Double {
        if (!rmsDb.isFinite() || rmsDb < -55.0) return gain
        val want = 10.0.pow((target - rmsDb) / 20.0).coerceIn(MIN_GAIN, MAX_GAIN)
        val tau = if (want < gain) 0.4 else 3.0
        val k = 1.0 - exp(-maxOf(0.0, dt) / tau)
        return (gain + (want - gain) * k).coerceIn(MIN_GAIN, MAX_GAIN)
    }

    /** Weiche Begrenzung ab −1 dBFS: keine Übersteuerung, wenn die Verstärkung zu Spitzen trifft */
    fun limit(x: Float): Float {
        val a = abs(x)
        if (a <= KNEE) return x
        return sign(x) * (KNEE + (1f - KNEE) * tanh((a - KNEE) / (1f - KNEE)))
    }

    private const val KNEE = 0.89f
}

/** Audio-Prozessor im Ton-Weg des Players (16 Bit oder Float, beliebige Kanalzahl) */
@OptIn(UnstableApi::class)
class LoudnessProcessor : BaseAudioProcessor() {
    private var gain = 1.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // andere Formate: Prozessor aus (durchreichen), statt die Wiedergabe abzubrechen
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
        val on = Loudness.enabled
        if (!on && gain == 1.0) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val float = fmt.encoding == C.ENCODING_PCM_FLOAT
        val bytes = if (float) 4 else 2
        val channels = maxOf(1, fmt.channelCount)
        val frames = remaining / (bytes * channels)
        val samples = FloatArray(frames * channels)
        val src = inputBuffer.order(ByteOrder.nativeOrder())
        for (i in samples.indices) samples[i] = if (float) src.float else src.short / 32768f
        process(samples, frames, channels, fmt.sampleRate.coerceAtLeast(1), on)
        val dst = out.order(ByteOrder.nativeOrder())
        if (float) for (s in samples) dst.putFloat(s)
        else for (s in samples) dst.putShort((s * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        // Rest (unvollständiger Frame) unverändert
        while (inputBuffer.hasRemaining()) dst.put(inputBuffer.get())
        out.flip()
    }

    /** In Blöcken zu ~20 ms messen und regeln; innerhalb des Blocks die Verstärkung gleitend ändern */
    internal fun process(s: FloatArray, frames: Int, channels: Int, rate: Int, on: Boolean) {
        val block = maxOf(64, rate / 50)
        var f = 0
        while (f < frames) {
            val n = minOf(block, frames - f)
            val dt = n.toDouble() / rate
            val next = if (on) {
                var sum = 0.0
                for (i in f * channels until (f + n) * channels) sum += s[i].toDouble() * s[i]
                val ms = sum / (n * channels)
                Loudness.agcGain(gain, if (ms > 0) 10.0 * log10(ms) else Double.NEGATIVE_INFINITY, dt)
            } else {
                // ausgeschaltet: in ~0,3 s zurück auf 1
                val g = gain + (1.0 - gain) * (1.0 - exp(-dt / 0.3))
                if (abs(g - 1.0) < 0.002) 1.0 else g
            }
            for (k in 0 until n) {
                val g = (gain + (next - gain) * (k + 1) / n).toFloat()
                val base = (f + k) * channels
                for (c in 0 until channels) s[base + c] = Loudness.limit(s[base + c] * g)
            }
            gain = next
            f += n
        }
        Loudness.gain = gain
    }

    override fun onReset() {
        gain = 1.0
        Loudness.gain = 1.0
    }
}
