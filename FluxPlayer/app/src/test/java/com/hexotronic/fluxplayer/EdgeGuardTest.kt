package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.render.EdgeGuard
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeGuardTest {
    private val w = 2400
    private val h = 1080

    @Test
    fun edgesAreReservedForSystemGestures() {
        // 40 dp bei Dichte 2,625 ≈ 105 px; Android meldet Zurück-Geste links/rechts mit 63 px, unten 63 px
        val z = EdgeGuard.zones(105, 84, intArrayOf(63, 0, 63, 63))
        assertArrayEquals(intArrayOf(105, 105, 105, 105), z)
        assertTrue(EdgeGuard.inEdge(20f, 500f, w, h, z))      // links: Zurück-Geste
        assertTrue(EdgeGuard.inEdge(2390f, 500f, w, h, z))    // rechts: Zurück-Geste
        assertTrue(EdgeGuard.inEdge(1200f, 10f, w, h, z))     // oben: Benachrichtigungen
        assertTrue(EdgeGuard.inEdge(1200f, 1075f, w, h, z))   // unten: Home/App-Wechsel
        assertFalse(EdgeGuard.inEdge(1200f, 540f, w, h, z))   // Mitte: Spulen erlaubt
        assertFalse(EdgeGuard.inEdge(300f, 540f, w, h, z))
    }

    @Test
    fun widerSystemZoneWins() {
        val z = EdgeGuard.zones(63, 84, intArrayOf(150, 0, 150, 0))
        assertTrue(EdgeGuard.inEdge(140f, 540f, w, h, z))
    }

    @Test
    fun canBeDisabled() {
        val z = EdgeGuard.zones(0, 84, intArrayOf(63, 63, 63, 63))
        assertFalse(EdgeGuard.inEdge(5f, 5f, w, h, z))
    }
}
