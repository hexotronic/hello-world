package com.hexotronic.fluxplayer.render

import com.hexotronic.fluxplayer.data.UpscalerMode
import kotlin.math.max

/**
 * Automatische Upscaler-Wahl auf Basis gemessener Rechenzeiten auf dem Gerät (gespeichert als ms pro Megapixel,
 * damit Messungen auch bei wechselnder Ausschnittgröße – z. B. beim Zoomen – gültig bleiben):
 * Es wird vom leichtesten zum schwersten Modell probiert und das stärkste gewählt,
 * dessen Zeit pro Videobild ins Budget passt. Schwerere Modelle werden nur probiert,
 * wenn das nächstleichtere genug Luft lässt (vermeidet Ruckler auf schwachen GPUs).
 */
class UpscaleCalibrator {

    companion object {
        /** Leicht -> schwer. */
        val LADDER = listOf(UpscalerMode.EDGE, UpscalerMode.AI_S, UpscalerMode.AI_M, UpscalerMode.AI_VL)
        /** Filme & Spiele mit geladenem Realfilm-Modell. */
        val LADDER_REAL = listOf(UpscalerMode.EDGE, UpscalerMode.REAL)
        /** Erste Messung je Modell verwerfen (Aufwärmen), danach zwei gültige. */
        const val SAMPLES_NEEDED = 3
    }

    private val costs = HashMap<UpscalerMode, Float>()
    private val samples = HashMap<UpscalerMode, Int>()
    private var key = ""

    fun resetIfSizeChanged(w: Int, h: Int) {
        val k = "${w}x$h"
        if (k != key) {
            key = k
            costs.clear()
            samples.clear()
        }
    }

    /** Geschätzte Zeit in ms für [megapixels]. */
    fun cost(mode: UpscalerMode, megapixels: Float = 1f): Float? = costs[mode]?.let { it * megapixels }

    fun isCalibrated(mode: UpscalerMode): Boolean = (samples[mode] ?: 0) >= SAMPLES_NEEDED

    fun needsSamples(mode: UpscalerMode): Boolean = !isCalibrated(mode)

    /** [megapixels] = Arbeitsgröße (Eingabe bei KI, Ausgabe bei klassischen Verfahren). */
    fun record(mode: UpscalerMode, ms: Float, megapixels: Float = 1f) {
        val n = samples[mode] ?: 0
        samples[mode] = n + 1
        if (n == 0) return
        val perMp = ms / max(0.01f, megapixels)
        val old = costs[mode]
        costs[mode] = if (old == null) perMp else old * 0.7f + perMp * 0.3f
    }

    /** Modell als zu langsam markieren (z. B. nach Rucklern), ohne weitere Probe. */
    fun markTooSlow(mode: UpscalerMode, budgetMs: Float, megapixels: Float = 1f) {
        samples[mode] = SAMPLES_NEEDED
        costs[mode] = max(costs[mode] ?: 0f, budgetMs * 2f / max(0.01f, megapixels))
    }

    /** [aiMegapixels] = Eingabegröße der KI (Quelle bzw. Zoom-Ausschnitt). */
    fun choose(
        budgetMs: Float, aiSupported: Boolean, downgrade: Int, aiMegapixels: Float = 1f,
        ladder: List<UpscalerMode> = LADDER
    ): UpscalerMode {
        var best = UpscalerMode.EDGE
        for (m in ladder.drop(1)) {
            if (!aiSupported) break
            val c = costs[m]?.let { it * aiMegapixels }
            if (c == null || !isCalibrated(m)) {
                if (downgrade > 0) break
                val prevCost = if (best == UpscalerMode.EDGE) 0f else (costs[best] ?: 0f) * aiMegapixels
                val growth = if (m == UpscalerMode.AI_VL) 3.5f else if (m == UpscalerMode.AI_M) 2.2f else 1f
                if (best != UpscalerMode.EDGE && prevCost * growth > budgetMs * 1.2f) break
                return m // probieren
            }
            if (c <= budgetMs) best = m else break
        }
        val idx = ladder.indexOf(best) - max(0, downgrade)
        return ladder[max(0, idx)]
    }
}
