package com.hexotronic.fluxplayer.render

import kotlin.math.abs
import kotlin.math.max

/**
 * Anime/Zeichentrick oder Film/Spiel? Die KI-Upscaler (Anime4K) helfen nur bei flächigen Bildern mit klaren Linien –
 * bei Spielen, Filmen und natürlichen Texturen bringen sie nichts oder zeichnen weich (gemessen). Kennzahlen aus einem
 * kleinen Vorschaubild (128×72, Helligkeit): Anteil glatter Stellen und harter Kanten; geglättet über mehrere Proben,
 * mit Hysterese. Gleiche Regeln wie FluxPlayer für Windows (flux-renderer.js).
 */
class ContentDetector {
    companion object {
        const val MIN_SAMPLES = 3
        const val W = 128
        const val H = 72

        /** [Anteil glatt (Gradient ≤ 2), Anteil harte Kante (Gradient ≥ 24)]; luma 0..255. */
        fun stats(luma: IntArray, w: Int, h: Int): FloatArray {
            var flat = 0
            var edge = 0
            var n = 0
            for (y in 0 until h - 1) for (x in 0 until w - 1) {
                val i = y * w + x
                val g = max(abs(luma[i + 1] - luma[i]), abs(luma[i + w] - luma[i]))
                if (g <= 2) flat++
                if (g >= 24) edge++
                n++
            }
            return if (n == 0) floatArrayOf(0f, 0f) else floatArrayOf(flat.toFloat() / n, edge.toFloat() / n)
        }
    }

    var flat = 0f
        private set
    var edge = 0f
        private set
    var samples = 0
        private set
    @Volatile var anime = false
        private set
    val known: Boolean get() = samples >= MIN_SAMPLES

    fun reset() {
        flat = 0f; edge = 0f; samples = 0; anime = false
    }

    /** Neue Probe; liefert die aktuelle Einschätzung (true = Anime/Zeichentrick). */
    fun push(luma: IntArray, w: Int, h: Int): Boolean {
        val (f, e) = stats(luma, w, h).let { it[0] to it[1] }
        val a = if (samples == 0) 1f else 0.3f
        flat = flat * (1 - a) + f * a
        edge = edge * (1 - a) + e * a
        samples++
        if (samples >= MIN_SAMPLES) {
            if (!anime && flat >= 0.72f && edge >= 0.02f) anime = true
            else if (anime && (flat < 0.62f || edge < 0.01f)) anime = false
        }
        return anime
    }
}
