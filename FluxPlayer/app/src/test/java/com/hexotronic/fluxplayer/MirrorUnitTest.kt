package com.hexotronic.fluxplayer

import androidx.media3.common.C
import com.hexotronic.fluxplayer.lan.AnnexB
import com.hexotronic.fluxplayer.lan.MirrorAudio
import com.hexotronic.fluxplayer.lan.BitrateGovernor
import com.hexotronic.fluxplayer.lan.PlayoutClock
import com.hexotronic.fluxplayer.lan.audioAlign
import com.hexotronic.fluxplayer.lan.mirrorEncodeSize
import com.hexotronic.fluxplayer.lan.mirrorStride
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MirrorUnitTest {

    @Test
    fun gleichmaessigerTaktUndAusgleichspuffer() {
        assertEquals(1, mirrorStride(60.0))
        assertEquals(2, mirrorStride(90.0))
        assertEquals(2, mirrorStride(120.0))
        assertEquals(3, mirrorStride(144.0)) // 48 fps statt 2/3-Wechsel
        assertEquals(1, mirrorStride(0.0))

        // gleiche Folge wie im Windows-Test: Pakete alle 16,7 ms mit ±20 ms WLAN-Schwankung
        val clock = PlayoutClock(start = 80.0)
        var seed = 7L
        fun rnd(): Double {
            seed = (seed * 1103515245 + 12345) % 2147483648
            return seed / 2147483648.0
        }
        val due = ArrayList<Double>()
        var late = 0
        for (i in 0 until 600) {
            val ts = 1_000_000L + i * 16_667L
            val arrival = 5000 + i * 16.667 + rnd() * 40
            val d = clock.arrive(ts, arrival)
            if (d < arrival) late++
            due += d
        }
        val gaps = (1 until due.size).map { due[it] - due[it - 1] }
        val outliers = gaps.drop(50).count { kotlin.math.abs(it - 16.667) > 0.01 }
        assertTrue("gleichmäßige Abstände (Ausreißer: $outliers)", outliers < 5)
        assertTrue("kaum verspätete Bilder: $late", late < 10)
        assertTrue(clock.delay in 50.0..250.0)
        assertEquals(due.last(), clock.time(1_000_000L + 599 * 16_667L)!!, 1e-6)

        // Bitrate: Stau -> runter, ruhige Leitung -> langsam wieder hoch
        val g = BitrateGovernor(12_000_000)
        assertEquals(8_400_000, g.update(1_000_000, 10_000))
        assertNull("nicht zu oft", g.update(1_000_000, 10_500))
        assertEquals(5_880_000, g.update(1_000_000, 12_000))
        var r: Int? = null
        var t = 13_000L
        while (t < 40_000 && r == null) {
            r = g.update(0, t)
            t += 500
        }
        assertTrue(r!! > 5_880_000 && r <= 12_000_000)

        // Ton-Ausrichtung
        assertEquals(80.0, audioAlign(20.0, 100.0), 1e-9) // zu früh -> Stille davor
        assertEquals(0.0, audioAlign(90.0, 100.0), 1e-9)
        assertTrue(audioAlign(250.0, 100.0) < 0) // zu viel vorgemerkt -> auslassen
        assertEquals("verspäteter Ton läuft weiter", 0.0, audioAlign(50.0, -30.0), 1e-9)
    }

    @Test
    fun tonLatenzMessung() {
        val l = MirrorAudio.OutputLatency()
        l.input(1_000_000, 0, 1f)
        assertEquals("ohne Position keine Schätzung", 0L, l.us)
        l.position(800_000, 10_000_000) // hörbar: 0,8 s
        l.input(1_000_000, 10_000_000, 1f) // verarbeitet: 1,0 s
        assertEquals(200_000L, l.us)
        val l2 = MirrorAudio.OutputLatency()
        l2.position(800_000, 10_000_000)
        l2.input(1_000_000, 10_000_000, 2f) // doppeltes Tempo: 0,2 s Medienzeit = 0,1 s
        assertEquals(100_000L, l2.us)
    }

    private fun shorts(b: ByteArray): ShortArray {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(b.size / 2) { bb.getShort() }
    }

    @Test
    fun audioToStereoS16() {
        // Mono 16 Bit -> beide Kanäle
        val mono = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putShort(1000).putShort(-2000).flip() as ByteBuffer
        assertArrayEquals(shortArrayOf(1000, 1000, -2000, -2000), shorts(MirrorAudio.toStereoS16(mono, 1, C.ENCODING_PCM_16BIT)!!))
        // Float Stereo -> s16
        val fl = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putFloat(0.5f).putFloat(-1.5f).flip() as ByteBuffer
        val s = shorts(MirrorAudio.toStereoS16(fl, 2, C.ENCODING_PCM_FLOAT)!!)
        assertEquals(16384, s[0].toInt())
        assertEquals(-32767, s[1].toInt()) // begrenzt
        // 5.1: Mitte landet links und rechts, Surround nur auf seiner Seite
        val six = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder())
        for (v in shortArrayOf(0, 0, 10000, 0, 0, 0)) six.putShort(v)
        six.flip()
        val d = shorts(MirrorAudio.toStereoS16(six, 6, C.ENCODING_PCM_16BIT)!!)
        assertTrue(d[0] > 3000 && d[0] == d[1])
        assertNull(MirrorAudio.toStereoS16(ByteBuffer.allocate(4), 2, C.ENCODING_PCM_24BIT))
    }

    @Test
    fun annexBSplitsSpsPpsForDecoder() {
        val key = byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0x11, 0, 0, 0, 1, 0x68, 0x22, 0, 0, 1, 0x65, 0x33, 0x44)
        val units = AnnexB.units(key)
        assertEquals(listOf(7, 8, 5), units.map { it.first })
        val (sps, pps) = AnnexB.spsPps(key)!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0x11), sps)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x68, 0x22), pps)
        assertTrue(AnnexB.startsWithSps(key))
        val delta = byteArrayOf(0, 0, 0, 1, 0x41, 0x55)
        assertFalse(AnnexB.startsWithSps(delta))
        assertNull(AnnexB.spsPps(delta))
        assertNotNull(AnnexB.spsPps(byteArrayOf(0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2)))
    }

    @Test
    fun encodeSizeFitsH264Limits() {
        assertArrayEquals(intArrayOf(1920, 864), mirrorEncodeSize(2400, 1080))
        assertArrayEquals(intArrayOf(480, 1072), mirrorEncodeSize(1080, 2400))
        assertArrayEquals(intArrayOf(1280, 720), mirrorEncodeSize(1280, 720))
        val s = mirrorEncodeSize(3840, 2160)
        assertTrue(s[0] <= 1920 && s[1] <= 1080 && s[0] % 16 == 0 && s[1] % 16 == 0)
    }
}
