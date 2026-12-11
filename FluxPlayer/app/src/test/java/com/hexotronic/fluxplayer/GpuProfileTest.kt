package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.render.GpuProfile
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
}
