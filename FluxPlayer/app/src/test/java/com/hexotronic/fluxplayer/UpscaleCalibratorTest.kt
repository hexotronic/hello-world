package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.render.UpscaleCalibrator
import org.junit.Assert.assertEquals
import org.junit.Test

class UpscaleCalibratorTest {

    private fun measure(c: UpscaleCalibrator, mode: UpscalerMode, ms: Float) {
        repeat(UpscaleCalibrator.SAMPLES_NEEDED) { c.record(mode, ms) }
    }

    @Test
    fun weakGpuStaysOnEdge() {
        // z. B. Mali-G68 (Galaxy A53): KI S braucht 14 ms, Budget bei 120 Hz ≈ 5 ms
        val c = UpscaleCalibrator().apply { resetIfSizeChanged(1280, 720) }
        assertEquals(UpscalerMode.AI_S, c.choose(5f, true, 0)) // erst probieren
        measure(c, UpscalerMode.AI_S, 14f)
        assertEquals(UpscalerMode.EDGE, c.choose(5f, true, 0))
        // M wird gar nicht erst probiert
        assertEquals(UpscalerMode.EDGE, c.choose(5f, true, 0))
    }

    @Test
    fun strongGpuClimbsLadder() {
        val c = UpscaleCalibrator().apply { resetIfSizeChanged(854, 480) }
        measure(c, UpscalerMode.AI_S, 1.5f)
        assertEquals(UpscalerMode.AI_M, c.choose(10f, true, 0))
        measure(c, UpscalerMode.AI_M, 2.5f)
        assertEquals(UpscalerMode.AI_VL, c.choose(10f, true, 0))
        measure(c, UpscalerMode.AI_VL, 9f)
        assertEquals(UpscalerMode.AI_VL, c.choose(10f, true, 0))
        // kleineres Budget (z. B. 120-Hz-Display) -> M
        assertEquals(UpscalerMode.AI_M, c.choose(5f, true, 0))
    }

    @Test
    fun vlNotProbedWhenMIsTight() {
        val c = UpscaleCalibrator().apply { resetIfSizeChanged(854, 480) }
        measure(c, UpscalerMode.AI_S, 2f)
        measure(c, UpscalerMode.AI_M, 4.5f)
        assertEquals(UpscalerMode.AI_M, c.choose(5f, true, 0))
    }

    @Test
    fun downgradeAndGpuWithoutAi() {
        val c = UpscaleCalibrator().apply { resetIfSizeChanged(854, 480) }
        assertEquals(UpscalerMode.EDGE, c.choose(10f, false, 0))
        measure(c, UpscalerMode.AI_S, 2f)
        measure(c, UpscalerMode.AI_M, 3f)
        measure(c, UpscalerMode.AI_VL, 20f)
        assertEquals(UpscalerMode.AI_M, c.choose(10f, true, 0))
        assertEquals(UpscalerMode.AI_S, c.choose(10f, true, 1))
        assertEquals(UpscalerMode.EDGE, c.choose(10f, true, 5))
    }

    @Test
    fun resolutionChangeResetsMeasurements() {
        val c = UpscaleCalibrator().apply { resetIfSizeChanged(854, 480) }
        measure(c, UpscalerMode.AI_S, 30f)
        assertEquals(UpscalerMode.EDGE, c.choose(5f, true, 0))
        c.resetIfSizeChanged(640, 360)
        assertEquals(UpscalerMode.AI_S, c.choose(5f, true, 0))
    }
}
