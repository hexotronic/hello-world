package com.hexotronic.fluxplayer

import androidx.media3.common.C
import com.hexotronic.fluxplayer.lan.AnnexB
import com.hexotronic.fluxplayer.lan.MirrorAudio
import com.hexotronic.fluxplayer.lan.mirrorEncodeSize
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
