package com.hexotronic.fluxplayer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.hexotronic.fluxplayer.player.Loudness
import com.hexotronic.fluxplayer.player.LoudnessProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** „Lautstärke angleichen“ am Handy: gleiche Regelung wie am PC, Ton-Prozessor im Player */
class LoudnessTest {
    @After
    fun tearDown() { Loudness.enabled = false }

    @Test
    fun sameCurveAsDesktop() {
        // Werte wie PlayerFeatures.agcGain (desktop/test/features.test.js)
        assertEquals(1.0, Loudness.agcGain(1.0, -70.0, 0.1), 1e-12) // Stille hält
        assertEquals(1.0, Loudness.agcGain(1.0, Double.NaN, 0.1), 1e-12)
        // leise (−40 dB) -> lauter, langsam (τ 3 s), höchstens 4
        var g = 1.0
        repeat(300) { g = Loudness.agcGain(g, -40.0, 0.1) }
        assertEquals(4.0, g, 0.01)
        assertTrue(Loudness.agcGain(1.0, -40.0, 1.0) < 2.0)
        // laut (−6 dB) -> schnell leiser (τ 0,4 s)
        g = Loudness.agcGain(1.0, -6.0, 0.4)
        assertEquals(0.526, g, 0.001) // ein Schritt: 1 − 0,75·(1 − e⁻¹)
        g = 1.0
        repeat(50) { g = Loudness.agcGain(g, -6.0, 0.1) }
        assertEquals(0.25, g, 0.01)
        // Ziel −20 dB: bleibt bei 1
        assertEquals(1.0, Loudness.agcGain(1.0, -20.0, 1.0), 1e-9)
        // Begrenzer: nie über 1, unter −1 dBFS unverändert
        assertEquals(0.5f, Loudness.limit(0.5f), 0f)
        assertTrue(Loudness.limit(3f) <= 1f && Loudness.limit(3f) > 0.95f && Loudness.limit(0.95f) < 0.95f)
        assertTrue(Loudness.limit(-3f) >= -1f && Loudness.limit(-3f) < -0.95f)
    }

    private fun sine(amp: Double, seconds: Double, rate: Int, ch: Int, float: Boolean): ByteBuffer {
        val frames = (seconds * rate).toInt()
        val b = ByteBuffer.allocateDirect(frames * ch * (if (float) 4 else 2)).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val v = amp * sin(2 * PI * 440 * i / rate)
            repeat(ch) { if (float) b.putFloat(v.toFloat()) else b.putShort((v * 32767).toInt().toShort()) }
        }
        b.flip()
        return b
    }

    /** Pegel (dBFS RMS) der letzten Sekunde, die der Prozessor ausgibt */
    private fun run(p: LoudnessProcessor, amp: Double, seconds: Double, float: Boolean, rate: Int = 48000, ch: Int = 2): Double {
        val input = sine(amp, seconds, rate, ch, float)
        val out = ArrayList<Float>()
        val chunk = 4096
        while (input.hasRemaining()) {
            val n = minOf(chunk, input.remaining())
            val slice = input.slice().order(ByteOrder.nativeOrder()).limit(n) as ByteBuffer
            input.position(input.position() + n)
            p.queueInput(slice)
            val o = p.output.order(ByteOrder.nativeOrder())
            while (o.hasRemaining()) out += if (float) o.float else o.short / 32768f
        }
        val last = out.takeLast(rate * ch)
        assertTrue(last.all { abs(it) <= 1f })
        return 10 * log10(last.sumOf { it.toDouble() * it } / last.size)
    }

    private fun processor(float: Boolean, rate: Int = 48000, ch: Int = 2) = LoudnessProcessor().apply {
        configure(AudioProcessor.AudioFormat(rate, ch, if (float) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT))
        flush()
    }

    @Test
    fun quietAndLoudEndUpSimilar() {
        Loudness.enabled = true
        for (float in listOf(false, true)) {
            // leise: Sinus mit 0,02 (≈ −37 dB RMS) -> +12 dB (Grenze) nach ~10 s
            val quiet = run(processor(float), 0.02, 12.0, float)
            // laut: 0,9 (≈ −4 dB RMS) -> nahe −16 dB (Verstärkung ≥ 0,25)
            val loud = run(processor(float), 0.9, 6.0, float)
            val rawQuiet = 20 * log10(0.02 / sqrt(2.0))
            val rawLoud = 20 * log10(0.9 / sqrt(2.0))
            assertTrue("leise $quiet", quiet > rawQuiet + 11)
            assertTrue("laut $loud", loud < rawLoud - 9)
            // Abstand vorher 33 dB, nachher deutlich kleiner
            assertTrue("Abstand ${loud - quiet}", loud - quiet < 13)
        }
    }

    @Test
    fun otherFormatsAreLeftAlone() {
        val p = LoudnessProcessor()
        p.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_24BIT))
        assertTrue(!p.isActive)
    }

    @Test
    fun offPassesThroughUnchanged() {
        Loudness.enabled = false
        val p = processor(false)
        val input = sine(0.3, 0.5, 48000, 2, false)
        val copy = ByteBuffer.allocate(input.remaining()).put(input.duplicate())
        copy.flip()
        p.queueInput(input)
        val out = p.output
        assertEquals(copy.remaining(), out.remaining())
        assertEquals(copy, out)
        // nach dem Ausschalten geht die Verstärkung zurück auf 1
        Loudness.enabled = true
        run(p, 0.02, 3.0, false)
        assertTrue(Loudness.gain > 1.5)
        Loudness.enabled = false
        run(p, 0.02, 3.0, false)
        assertEquals(1.0, Loudness.gain, 1e-9)
    }
}
