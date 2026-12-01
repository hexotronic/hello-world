package com.hexotronic.fluxplayer.render

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Sichtbarer Bildausschnitt beim Zoomen („Region of Interest“) in Video-UV-Koordinaten
 * (OpenGL-Orientierung: Ursprung unten links) als [x, y, Breite, Höhe].
 * Beim Zoomen wird nur dieser Ausschnitt (plus Rand) hochgerechnet – schärfer und günstiger.
 */
object ZoomRoi {
    val FULL: FloatArray get() = floatArrayOf(0f, 0f, 1f, 1f)

    /** Rand rund um den sichtbaren Bereich (Anteil), damit kleine Verschiebungen keine Neuberechnung brauchen. */
    const val MARGIN = 0.12f
    /**
     * Wie viel größer als nötig der alte Ausschnitt sein darf, bevor neu berechnet wird. Klein halten: der Ausschnitt
     * wird in fester Größe (Bildschirm × 1,25) gerechnet – ist er viel größer als der sichtbare Teil, wird das
     * Ergebnis in der Anzeige wieder weich vergrößert (früher 1,3 -> bis 1,3× unscharf).
     */
    const val KEEP = 1.08f

    fun isFull(r: FloatArray): Boolean = r[0] <= 1e-4f && r[1] <= 1e-4f && r[2] >= 0.9999f && r[3] >= 0.9999f

    /** Sichtbarer Videobereich für das auf die View normierte Videorechteck [links, oben, rechts, unten]. */
    fun visible(rect: FloatArray): FloatArray {
        val rw = rect[2] - rect[0]
        val rh = rect[3] - rect[1]
        if (rw <= 0f || rh <= 0f) return FULL
        val u0 = ((0f - rect[0]) / rw).coerceIn(0f, 1f)
        val u1 = ((1f - rect[0]) / rw).coerceIn(0f, 1f)
        val v0 = ((rect[3] - 1f) / rh).coerceIn(0f, 1f)
        val v1 = (rect[3] / rh).coerceIn(0f, 1f)
        return floatArrayOf(u0, v0, u1 - u0, v1 - v0)
    }

    /**
     * Hat die Quelle schon (fast) so viele Pixel wie der Bildschirm für das gezoomte Bild? Dann wird das Original
     * direkt 1:1 gezeigt – ein Ausschnitt würde nur minimal umgerechnet und dabei weicher (z. B. 4K-Video, Zoom 2×).
     */
    fun sourceSuffices(rect: FloatArray, srcW: Int, srcH: Int, viewW: Int, viewH: Int): Boolean {
        val onW = (rect[2] - rect[0]) * viewW
        val onH = (rect[3] - rect[1]) * viewH
        return srcW >= onW * 0.95f && srcH >= onH * 0.95f
    }

    fun contains(r: FloatArray, v: FloatArray): Boolean =
        v[0] >= r[0] - 1e-4f && v[1] >= r[1] - 1e-4f &&
            v[0] + v[2] <= r[0] + r[2] + 1e-4f && v[1] + v[3] <= r[1] + r[3] + 1e-4f

    /**
     * Neuer Ausschnitt mit Rand und Hysterese. Fast das ganze Bild sichtbar -> ganzes Bild.
     * Der bisherige Ausschnitt bleibt, solange er den sichtbaren Bereich enthält und nicht viel zu groß ist.
     */
    fun update(current: FloatArray, rect: FloatArray, srcW: Int, srcH: Int): FloatArray {
        val vis = visible(rect)
        if (vis[2] >= 0.8f && vis[3] >= 0.8f) return FULL
        if (!isFull(current) && contains(current, vis) &&
            current[2] <= vis[2] * (1f + 2f * MARGIN) * KEEP && current[3] <= vis[3] * (1f + 2f * MARGIN) * KEEP
        ) {
            return current
        }
        val x0 = max(0f, vis[0] - vis[2] * MARGIN)
        val y0 = max(0f, vis[1] - vis[3] * MARGIN)
        val x1 = min(1f, vis[0] + vis[2] * (1f + MARGIN))
        val y1 = min(1f, vis[1] + vis[3] * (1f + MARGIN))
        // an Quellpixel ausrichten (verlustfreies Ausschneiden)
        val ax0 = floor(x0 * srcW) / srcW
        val ay0 = floor(y0 * srcH) / srcH
        val ax1 = ceil(x1 * srcW) / srcW
        val ay1 = ceil(y1 * srcH) / srcH
        return floatArrayOf(ax0, ay0, max(ax1 - ax0, 1f / srcW), max(ay1 - ay0, 1f / srcH))
    }

    /** Größe des Ausschnitts in Quellpixeln. */
    fun sourceSize(roi: FloatArray, srcW: Int, srcH: Int): IntArray =
        intArrayOf(max(8, Math.round(roi[2] * srcW)), max(8, Math.round(roi[3] * srcH)))
}
