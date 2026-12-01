package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.render.ZoomRoi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomRoiTest {
    private val eps = 1e-4f

    @Test
    fun noZoomIsFullFrame() {
        val r = ZoomRoi.update(ZoomRoi.FULL, floatArrayOf(0f, 0f, 1f, 1f), 1920, 1080)
        assertTrue(ZoomRoi.isFull(r))
        // leichter Zoom (1,2x): fast alles sichtbar -> weiterhin ganzes Bild
        assertTrue(ZoomRoi.isFull(ZoomRoi.update(ZoomRoi.FULL, floatArrayOf(-0.1f, -0.1f, 1.1f, 1.1f), 1920, 1080)))
    }

    @Test
    fun visibleAreaInGlCoordinates() {
        // 4x Zoom, Ausschnitt oben links: Video-Rechteck [0, 0, 4, 4] in View-Koordinaten (y nach unten)
        val v = ZoomRoi.visible(floatArrayOf(0f, 0f, 4f, 4f))
        assertArrayEquals(floatArrayOf(0f, 0.75f, 0.25f, 0.25f), v, eps) // GL: oben = großes v
        val c = ZoomRoi.visible(floatArrayOf(-1.5f, -1.5f, 2.5f, 2.5f))
        assertArrayEquals(floatArrayOf(0.375f, 0.375f, 0.25f, 0.25f), c, eps)
    }

    @Test
    fun roiHasMarginAndIsPixelAligned() {
        val rect = floatArrayOf(-1.5f, -1.5f, 2.5f, 2.5f) // 4x, Mitte
        val r = ZoomRoi.update(ZoomRoi.FULL, rect, 1920, 1080)
        val vis = ZoomRoi.visible(rect)
        assertTrue(ZoomRoi.contains(r, vis))
        assertTrue("Rand vorhanden", r[2] > vis[2] * 1.2f && r[3] > vis[3] * 1.2f)
        // an Quellpixel ausgerichtet
        assertEquals(0f, (r[0] * 1920) - Math.round(r[0] * 1920), 1e-2f)
        assertEquals(0f, (r[1] * 1080) - Math.round(r[1] * 1080), 1e-2f)
        val size = ZoomRoi.sourceSize(r, 1920, 1080)
        assertTrue(size[0] in 580..620 && size[1] in 320..350)
    }

    @Test
    fun smallPanKeepsRoiLargeMoveUpdates() {
        val rect = floatArrayOf(-1.5f, -1.5f, 2.5f, 2.5f)
        val r = ZoomRoi.update(ZoomRoi.FULL, rect, 1920, 1080)
        // 2 % des Videos verschoben -> derselbe Ausschnitt (keine Neuberechnung)
        val panned = floatArrayOf(rect[0] - 0.08f, rect[1], rect[2] - 0.08f, rect[3])
        assertSame(r, ZoomRoi.update(r, panned, 1920, 1080))
        // weit verschoben -> neuer Ausschnitt
        val far = floatArrayOf(rect[0] - 1f, rect[1], rect[2] - 1f, rect[3])
        val r2 = ZoomRoi.update(r, far, 1920, 1080)
        assertTrue(r2 !== r)
        assertTrue(ZoomRoi.contains(r2, ZoomRoi.visible(far)))
        // weiter hineingezoomt -> kleinerer Ausschnitt, damit nicht unnötig viel gerechnet wird
        val deeper = floatArrayOf(-3.5f, -3.5f, 4.5f, 4.5f) // 8x
        val r3 = ZoomRoi.update(r, deeper, 1920, 1080)
        assertTrue(r3[2] < r[2] * 0.7f)
    }

    @Test
    fun hystereseKleinUndQuelleReicht() {
        // leicht weiter hineingezoomt: alter Ausschnitt höchstens ~8 % zu groß, sonst neu (sonst weich vergrößert)
        val rect = floatArrayOf(-0.5f, -0.5f, 1.5f, 1.5f) // 2x
        val r = ZoomRoi.update(ZoomRoi.FULL, rect, 1920, 1080)
        val bit = floatArrayOf(-0.53f, -0.53f, 1.53f, 1.53f) // 2,06x
        assertSame(r, ZoomRoi.update(r, bit, 1920, 1080))
        val more = floatArrayOf(-0.65f, -0.65f, 1.65f, 1.65f) // 2,3x
        assertTrue(ZoomRoi.update(r, more, 1920, 1080) !== r)
        // 4K-Video, 1080p-Bildschirm, Zoom 2x: Quelle hat genug Pixel -> kein Ausschnitt nötig
        assertTrue(ZoomRoi.sourceSuffices(rect, 3840, 2160, 1920, 1080))
        // 1080p-Video, Zoom 2x: Quelle zu klein -> Ausschnitt hochrechnen
        assertTrue(!ZoomRoi.sourceSuffices(rect, 1920, 1080, 1920, 1080))
    }

    @Test
    fun roiClampsAtVideoEdges() {
        val r = ZoomRoi.update(ZoomRoi.FULL, floatArrayOf(0f, 0f, 4f, 4f), 1280, 720)
        assertEquals(0f, r[0], eps)
        assertEquals(1f, r[1] + r[3], eps)
    }
}
