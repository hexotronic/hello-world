package com.hexotronic.fluxplayer

import android.media.AudioDeviceInfo
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.player.AudioOutput
import com.hexotronic.fluxplayer.player.DialogBoost
import com.hexotronic.fluxplayer.player.DialogProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** „Dialog verstärken“ und Ton-Versatz je Ausgabegerät */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DialogTest {
    private val rate = 48000
    private val n = rate

    @After
    fun tearDown() { DialogBoost.level = "off"; AudioOutput.offsetMs = 0; AudioOutput.setDeviceForTest("", false) }

    private fun amp(f: Double, sig: (Int) -> Double): Double {
        val k = 2 * cos(2 * PI * f / rate); var s1 = 0.0; var s2 = 0.0
        for (i in n / 2 until n) { val s0 = sig(i) + k * s1 - s2; s2 = s1; s1 = s0 }
        return sqrt(s1 * s1 + s2 * s2 - k * s1 * s2) / (n / 4)
    }

    /** Stimme 1,8 kHz in der Mitte, Musik 400 Hz an den Seiten; Ergebnis: Stimme gegenüber Musik in dB */
    private fun run(level: String, channels: Int): Triple<Double, Double, Double> {
        val s = FloatArray(n * channels)
        for (i in 0 until n) {
            val v = 0.25 * sin(2 * PI * 1800 * i / rate); val m = 0.25 * sin(2 * PI * 400 * i / rate)
            if (channels == 2) { s[i * 2] = (v + m).toFloat(); s[i * 2 + 1] = (v - m).toFloat() } else {
                s[i * channels] = m.toFloat(); s[i * channels + 1] = (-m).toFloat(); s[i * channels + 2] = v.toFloat()
            }
        }
        val p = DialogProcessor()
        DialogBoost.level = level
        p.process(s, n, channels, rate, DialogBoost.of(level))
        val (voice, music) = if (channels == 2) {
            amp(1800.0) { (s[it * 2] + s[it * 2 + 1]) / 2.0 } to amp(400.0) { (s[it * 2] - s[it * 2 + 1]) / 2.0 }
        } else {
            amp(1800.0) { s[it * channels + 2].toDouble() } to amp(400.0) { (s[it * channels] - s[it * channels + 1]) / 2.0 }
        }
        return Triple(voice, music, 20 * log10(voice / music))
    }

    @Test
    fun stimmeWirdDeutlicherWieAmPc() {
        val off = run("off", 2); val light = run("light", 2); val strong = run("strong", 2)
        println("Dialog Android: aus ${"%.1f".format(off.third)} dB, leicht ${"%.1f".format(light.third)} dB, stark ${"%.1f".format(strong.third)} dB")
        assertEquals(0.0, off.third, 0.5)
        // dieselben Filter wie am PC (WebAudio: leicht +6,3 dB, stark +13,6 dB)
        assertEquals(6.3, light.third - off.third, 0.8)
        assertEquals(13.6, strong.third - off.third, 0.8)
        // 5.1: Center wird angehoben, Seiten zurückgenommen
        val off6 = run("off", 6); val strong6 = run("strong", 6)
        assertTrue("5.1: ${strong6.third - off6.third} dB", strong6.third - off6.third > 6)
    }

    @Test
    fun ausschaltenBlendetWeichUeberUndUebersteuertNicht() {
        val p = DialogProcessor()
        val ch = 2
        val s = FloatArray(n * ch) { if (it % 2 == 0) 0.9f else 0.9f } // laute Mitte
        p.process(s, n, ch, rate, DialogBoost.of("strong"))
        assertTrue("begrenzt", s.all { abs(it) <= 1f })
        // danach aus: ~60 ms überblenden, dann wieder unverändert
        val t = FloatArray(n * ch) { 0.3f }
        p.process(t, n, ch, rate, null)
        assertTrue("Anfang noch verändert", abs(t[0] - 0.3f) > 1e-3)
        assertEquals(0.3f, t[t.size - 1], 1e-4f)
    }

    @Test
    fun tonVersatzJeGeraet() {
        val prefs = Prefs(ApplicationProvider.getApplicationContext())
        prefs.audioDelays = emptyMap(); prefs.audioDelayMs = 40
        assertEquals("WH-1000XM4 (Bluetooth)", AudioOutput.label(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, " WH-1000XM4 "))
        assertEquals("Lautsprecher", AudioOutput.label(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Pixel 8"))
        assertEquals("Kopfhörer (Kabel)", AudioOutput.label(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, ""))
        // Kopfhörer: eigener Wert; Lautsprecher: allgemeiner
        AudioOutput.setDeviceForTest("WH-1000XM4 (Bluetooth)", true)
        AudioOutput.set(prefs, -230)
        assertEquals(-230, AudioOutput.offsetMs)
        assertEquals(mapOf("WH-1000XM4 (Bluetooth)" to -230), prefs.audioDelays)
        assertEquals(40, prefs.audioDelayMs)
        AudioOutput.setDeviceForTest("Lautsprecher", false)
        AudioOutput.apply(prefs)
        assertEquals(40, AudioOutput.offsetMs)
        AudioOutput.setDeviceForTest("WH-1000XM4 (Bluetooth)", true)
        AudioOutput.apply(prefs)
        assertEquals(-230, AudioOutput.offsetMs)
        assertTrue(AudioOutput.hasOwn(prefs))
        // Uhr fürs Bild: Ton früher -> Bild-Uhr 230 ms zurück (bei 2× doppelte Medienzeit)
        assertEquals(-230_000L, AudioOutput.clockShiftUs(1f))
        assertEquals(-460_000L, AudioOutput.clockShiftUs(2f))
        AudioOutput.resetDevice(prefs)
        assertEquals(40, AudioOutput.offsetMs)
        assertTrue(prefs.audioDelays.isEmpty())
        // Grenzen und höchstens 30 Geräte
        assertEquals(1000, AudioOutput.clamp(5000))
        var m = emptyMap<String, Int>()
        for (i in 0 until 35) m = AudioOutput.withDelay(m, "Gerät $i", -i)
        assertEquals(30, m.size)
        assertTrue("Gerät 34" in m && "Gerät 0" !in m)
        prefs.audioDelayMs = 0
    }
}
