package com.hexotronic.fluxplayer.render

import kotlin.math.max

/**
 * Randzonen, in denen Wischgesten Android gehören (Zurück-Geste links/rechts,
 * Benachrichtigungen oben, Home/App-Wechsel unten). Dort beginnende Wischer lösen
 * weder Spulen noch Helligkeit/Lautstärke aus.
 */
object EdgeGuard {

    /** Zonenbreiten in Pixeln: links, oben, rechts, unten. */
    fun zones(marginPx: Int, minTopBottomPx: Int, gesture: IntArray?): IntArray {
        if (marginPx <= 0) return intArrayOf(0, 0, 0, 0)
        val g = gesture ?: intArrayOf(0, 0, 0, 0)
        return intArrayOf(
            max(marginPx, g[0]),
            max(max(marginPx, minTopBottomPx), g[1]),
            max(marginPx, g[2]),
            max(max(marginPx, minTopBottomPx), g[3])
        )
    }

    fun inEdge(x: Float, y: Float, width: Int, height: Int, zones: IntArray): Boolean =
        x < zones[0] || y < zones[1] || x > width - zones[2] || y > height - zones[3]
}
