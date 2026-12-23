package app.flowpilot.engine

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A recorded motion gesture of Motion gesture (decision E24): linear acceleration samples
 * (x, y, z in m/s², gravity removed) at [RATE_HZ]. Recording happens in the block editor, matching
 * in the block; both use [GestureSegmenter] to cut a gesture out of the sample stream.
 */
class MotionGesture(val samples: List<FloatArray>) {
    val durationSeconds: Double get() = samples.size.toDouble() / RATE_HZ

    /** Compact text form stored in the flow ("g1:" then "x,y,z" per sample, separated by ";"). */
    fun encode(): String = PREFIX + samples.joinToString(";") { s ->
        s.joinToString(",") { String.format(Locale.ROOT, "%.2f", it) }
    }

    companion object {
        const val RATE_HZ = 50
        /** Sampling period for SensorManager in microseconds. */
        const val PERIOD_MICROS = 1_000_000 / RATE_HZ
        private const val PREFIX = "g1:"

        fun decode(text: String?): MotionGesture? {
            if (text == null || !text.startsWith(PREFIX)) return null
            val samples = text.removePrefix(PREFIX).split(';').filter { it.isNotBlank() }.map { part ->
                val values = part.split(',').map { it.trim().toFloatOrNull() ?: return null }
                if (values.size != 3) return null
                values.toFloatArray()
            }
            return if (samples.size >= GestureSegmenter.MIN_SAMPLES) MotionGesture(samples) else null
        }
    }
}

/**
 * Cuts gestures out of a stream of linear acceleration samples: a gesture starts when the
 * acceleration exceeds [START] and ends after [STILL_SAMPLES] calm samples (0.5 s, as Automate
 * needs between gestures). Too long movements are dropped.
 */
class GestureSegmenter {
    private val current = ArrayList<FloatArray>()
    private var calm = 0

    /** Adds one sample; returns a finished gesture (without the calm tail) or null. */
    fun add(sample: FloatArray): List<FloatArray>? {
        val strength = magnitude(sample)
        if (current.isEmpty()) {
            if (strength >= START) current += sample.copyOf()
            return null
        }
        current += sample.copyOf()
        calm = if (strength < STILL) calm + 1 else 0
        if (calm >= STILL_SAMPLES) {
            val gesture = current.subList(0, current.size - calm).toList()
            reset()
            return gesture.takeIf { it.size >= MIN_SAMPLES }
        }
        if (current.size > MAX_SAMPLES) reset()
        return null
    }

    fun reset() {
        current.clear()
        calm = 0
    }

    companion object {
        const val START = 2.5f
        const val STILL = 0.8f
        const val STILL_SAMPLES = MotionGesture.RATE_HZ / 2
        const val MIN_SAMPLES = 5
        const val MAX_SAMPLES = MotionGesture.RATE_HZ * 4

        fun magnitude(s: FloatArray) = sqrt(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])
    }
}

/** Compares gestures with dynamic time warping (⚠ own method; Automate's is unknown). */
object GestureMatcher {
    /** Accuracy in percent a performed gesture needs unless the block says otherwise (⚠ own value). */
    const val DEFAULT_ACCURACY = 55

    /**
     * Mean distance along the best warping path, relative to the mean strength of [recorded];
     * infinite if the lengths differ by more than a factor of 2.
     */
    fun distance(recorded: List<FloatArray>, performed: List<FloatArray>): Double {
        val n = recorded.size
        val m = performed.size
        if (n == 0 || m == 0 || max(n, m) > 2 * min(n, m)) return Double.POSITIVE_INFINITY
        val window = max(abs(n - m), max(n, m) / 4)
        val inf = Double.POSITIVE_INFINITY
        var prev = DoubleArray(m + 1) { inf }
        var prevLen = IntArray(m + 1)
        prev[0] = 0.0
        for (i in 1..n) {
            val cur = DoubleArray(m + 1) { inf }
            val curLen = IntArray(m + 1)
            for (j in max(1, i - window)..min(m, i + window)) {
                val cost = diff(recorded[i - 1], performed[j - 1])
                // predecessors: match, insertion, deletion
                var best = prev[j - 1]
                var len = prevLen[j - 1]
                if (prev[j] < best) { best = prev[j]; len = prevLen[j] }
                if (cur[j - 1] < best) { best = cur[j - 1]; len = curLen[j - 1] }
                if (best < inf) {
                    cur[j] = best + cost
                    curLen[j] = len + 1
                }
            }
            prev = cur
            prevLen = curLen
        }
        if (prev[m] == inf) return inf
        val mean = prev[m] / prevLen[m]
        val strength = recorded.sumOf { GestureSegmenter.magnitude(it).toDouble() } / n
        return mean / max(strength, 0.1)
    }

    /** How well [performed] fits [recorded]: 100 = identical, 0 = something else, or much shorter or longer. */
    fun accuracy(recorded: MotionGesture, performed: List<FloatArray>): Int {
        val distance = distance(recorded.samples, performed)
        return if (distance >= 1) 0 else ((1 - distance) * 100 + 1e-9).toInt()
    }

    fun matches(recorded: MotionGesture, performed: List<FloatArray>, accuracy: Int = DEFAULT_ACCURACY): Boolean =
        accuracy(recorded, performed) >= accuracy

    private fun diff(a: FloatArray, b: FloatArray): Double {
        val dx = (a[0] - b[0]).toDouble()
        val dy = (a[1] - b[1]).toDouble()
        val dz = (a[2] - b[2]).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
