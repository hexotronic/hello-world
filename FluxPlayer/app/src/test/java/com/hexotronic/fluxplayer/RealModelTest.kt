package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.render.UpscaleCalibrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Automatik: bei Filmen & Spielen geladenes Realfilm-Modell (RAVU-Lite AR …) statt Anime4K. */
class RealModelTest {
    @Test
    fun vorrangDerRealfilmModelle() {
        val ravuAr = UpscalerCatalog.byId("ravu-lite-ar-r4")!!.fileName
        val ravu3 = UpscalerCatalog.byId("ravu-lite-r3")!!.fileName
        val fsr8 = UpscalerCatalog.byId("fsrcnnx-8")!!.fileName
        assertNull(UpscalerCatalog.autoRealFile(emptyList()))
        assertNull("Anime-Modelle zählen nicht", UpscalerCatalog.autoRealFile(listOf("a4k_cnn_UL.glsl", "eigener.glsl")))
        assertEquals(fsr8, UpscalerCatalog.autoRealFile(listOf(fsr8)))
        assertEquals(ravu3, UpscalerCatalog.autoRealFile(listOf(fsr8, ravu3)))
        assertEquals(ravuAr, UpscalerCatalog.autoRealFile(listOf(fsr8, ravu3, ravuAr)))
    }

    @Test
    fun leiterMitRealfilmModell() {
        val c = UpscaleCalibrator()
        c.resetIfSizeChanged(1920, 1080)
        // noch nicht gemessen -> probieren
        assertEquals(UpscalerMode.REAL, c.choose(10f, true, 0, 1f, UpscaleCalibrator.LADDER_REAL))
        repeat(3) { c.record(UpscalerMode.REAL, 4f) }
        assertEquals(UpscalerMode.REAL, c.choose(10f, true, 0, 1f, UpscaleCalibrator.LADDER_REAL))
        // zu langsam -> Kantenadaptiv; heruntergeschaltet -> Kantenadaptiv
        assertEquals(UpscalerMode.EDGE, c.choose(2f, true, 0, 1f, UpscaleCalibrator.LADDER_REAL))
        assertEquals(UpscalerMode.EDGE, c.choose(10f, true, 1, 1f, UpscaleCalibrator.LADDER_REAL))
        // ohne KI-Unterstützung nie das Netz
        assertEquals(UpscalerMode.EDGE, c.choose(10f, false, 0, 1f, UpscaleCalibrator.LADDER_REAL))
        // nicht in der manuellen Auswahl
        assertFalse(UpscalerMode.REAL.manual)
    }
}
