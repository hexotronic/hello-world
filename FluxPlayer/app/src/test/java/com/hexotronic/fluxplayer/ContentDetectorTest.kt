package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.render.ContentDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inhaltserkennung für die Upscaler-Automatik (gleiche Bilder und Werte wie desktop/test/upscale.test.js). */
class ContentDetectorTest {
    private val w = ContentDetector.W
    private val h = ContentDetector.H

    /** Flächen mit dunklen Umrisslinien (Anime/Zeichentrick). */
    private fun anime() = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val inBox = x in 20..60 && y in 10..40 || x in 80..110 && y in 30..60
        val outline = (x == 20 || x == 60) && y in 10..40 || (y == 10 || y == 40) && x in 20..60 || (x == 80 || x == 110) && y in 30..60
        when { outline -> 20; inBox -> 120; else -> 200 }
    }

    /** Textur überall (Film/Spiel). */
    private fun film() = IntArray(w * h) { i -> 80 + (i * 7919 % 97) }

    /** Dunkle Szene mit leichtem Rauschen, kaum Kanten (Film/Spiel, nicht Anime). */
    private fun dark() = IntArray(w * h) { i -> 10 + (i * 31 % 3) }

    @Test
    fun kennzahlen() {
        val a = ContentDetector.stats(anime(), w, h)
        val f = ContentDetector.stats(film(), w, h)
        val d = ContentDetector.stats(dark(), w, h)
        assertEquals(0.9489f, a[0], 1e-4f); assertEquals(0.0511f, a[1], 1e-4f)
        assertEquals(0f, f[0], 1e-4f); assertEquals(1f, f[1], 1e-4f)
        assertEquals(1f, d[0], 1e-4f); assertEquals(0f, d[1], 1e-4f)
    }

    @Test
    fun entscheidungMitHystereseUndMindestproben() {
        val c = ContentDetector()
        assertFalse(c.push(anime(), w, h))
        assertFalse("erst nach 3 Proben", c.push(anime(), w, h))
        assertTrue(c.push(anime(), w, h))
        assertTrue(c.known)
        // ein einzelnes Texturbild kippt die Einschätzung nicht sofort
        assertTrue(c.push(film(), w, h))
        assertFalse(c.push(film(), w, h))
        c.reset()
        repeat(4) { assertFalse("dunkle Szene ist kein Anime", c.push(dark(), w, h)) }
        c.reset()
        repeat(4) { assertFalse(c.push(film(), w, h)) }
    }
}
