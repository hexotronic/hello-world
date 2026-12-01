package com.hexotronic.fluxplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zoom der Live-Ansicht: Punkt unter den Fingern bleibt stehen, Bild bleibt randlos, Zurücksetzen. */
class ViewZoomTest {
    @Test
    fun zoomUmDenFingerpunktUndGrenzen() {
        val z = ViewZoom()
        // Handy quer 2400×1080, PC-Bild 16:9 eingepasst: 1920×1080, mittig
        z.setBase(2400f, 1080f, 1920f, 1080f)
        assertEquals(240f, z.left, 0.01f)
        assertEquals(0f, z.top, 0.01f)
        assertFalse(z.zoomed)
        // Zoom 2× um (600, 300): dieser Bildpunkt bleibt unter dem Finger
        val before = z.toImage(600f, 300f)
        z.scaleBy(2f, 600f, 300f)
        assertEquals(2f, z.zoom, 1e-4f)
        val after = z.toImage(600f, 300f)
        assertEquals(before.first, after.first, 1e-4)
        assertEquals(before.second, after.second, 1e-4)
        assertEquals(3840f, z.width, 0.01f)
        // Verschieben endet am Bildrand (kein schwarzer Rand innerhalb des Bilds)
        z.panBy(10_000f, 10_000f)
        assertEquals(0f, z.left, 0.01f)
        assertEquals(0f, z.top, 0.01f)
        z.panBy(-10_000f, -10_000f)
        assertEquals(2400f - 3840f, z.left, 0.01f)
        assertEquals(1080f - 2160f, z.top, 0.01f)
        // Grenzen: höchstens 5×, nie kleiner als eingepasst; knapp über 1 rastet ein
        z.scaleBy(100f, 0f, 0f)
        assertEquals(5f, z.zoom, 1e-4f)
        z.scaleBy(0.001f, 0f, 0f)
        assertEquals(1f, z.zoom, 1e-4f)
        assertEquals(240f, z.left, 0.01f)
        z.scaleBy(1.02f, 100f, 100f)
        assertFalse("1,02× rastet auf 1× ein", z.zoomed)
        // Drehen: gleicher Bildpunkt bleibt in der Mitte
        z.scaleBy(3f, 1200f, 540f)
        val mid = z.toImage(1200f, 540f)
        z.setBase(1080f, 2400f, 1080f, 607.5f)
        val mid2 = z.toImage(540f, 1200f)
        assertEquals(mid.first, mid2.first, 1e-3)
        assertEquals(mid.second, mid2.second, 1e-3)
        assertTrue(z.zoomed)
        z.reset()
        assertEquals(0f, z.left, 0.01f)
        assertEquals((2400f - 607.5f) / 2, z.top, 0.01f)
    }
}
