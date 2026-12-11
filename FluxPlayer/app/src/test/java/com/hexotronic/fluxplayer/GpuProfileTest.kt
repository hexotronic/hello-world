package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.render.GpuProfile
import com.hexotronic.fluxplayer.render.VideoSurfaceView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuProfileTest {
    @Test
    fun schwacheChipsDirekt() {
        for (n in listOf("Mali-G52 MC2", "Mali-G57 MC2", "Mali-G51", "Mali-T830", "Mali-G31 MP2", "Mali-G72 MP3", "PowerVR Rogue GE8320", "PowerVR GE8322")) {
            assertTrue(n, GpuProfile.isWeak(n))
        }
    }

    @Test
    fun starkeChipsVoll() {
        for (n in listOf("Adreno (TM) 740", "Adreno (TM) 610", "Mali-G610 MC6", "Mali-G615 MC2", "Mali-G710 MC10", "Mali-G77 MC9",
            "Mali-G68 MC4", "Mali-G720-Immortalis MC12", "Xclipse 940", "PowerVR B-Series BXM-8-256", "")) {
            assertFalse(n, GpuProfile.isWeak(n))
        }
    }

    /** POCO C95 Pro: gepacktes RGB_888 (HAL 3) wird schief angezeigt – 32-Bit-Formate müssen gewinnen */
    @Test
    fun egl32BitVorGepacktemRgb() {
        val rgb888 = VideoSurfaceView.configScore(8, 8, 8, 0, 24, 3, 0, 0)
        val rgbx = VideoSurfaceView.configScore(8, 8, 8, 0, 32, 2, 0, 0)
        val rgba = VideoSurfaceView.configScore(8, 8, 8, 8, 32, 1, 0, 0)
        val rgbaDepth = VideoSurfaceView.configScore(8, 8, 8, 8, 32, 1, 24, 8)
        val rgb10 = VideoSurfaceView.configScore(10, 10, 10, 2, 32, 43, 0, 0)
        assertTrue(rgbx < rgba && rgba < rgbaDepth)
        assertTrue("RGBA + Tiefe schlägt RGB_888 (auch ohne Aufnahme-Bonus +1000)", rgbaDepth + 1_000 < rgb888)
        assertTrue(rgb888 < rgb10)
    }
}
