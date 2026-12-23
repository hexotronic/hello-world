package app.flowpilot.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

/** Motion gesture recording and matching (decision E24). */
class MotionGestureTest {
    /** A shake along one axis: [cycles] sine periods of [amplitude] m/s² over [samples] samples. */
    private fun shake(axis: Int, samples: Int = 40, amplitude: Float = 8f, cycles: Double = 2.0) = List(samples) { i ->
        FloatArray(3).also { it[axis] = amplitude * sin(2 * PI * cycles * i / samples).toFloat() + if (i == 0) amplitude else 0f }
    }

    private fun calm(samples: Int) = List(samples) { floatArrayOf(0.05f, -0.03f, 0.02f) }

    private fun segment(samples: List<FloatArray>): List<List<FloatArray>> {
        val segmenter = GestureSegmenter()
        return samples.mapNotNull { segmenter.add(it) }
    }

    @Test
    fun `encode and decode keep the samples`() {
        val gesture = MotionGesture(shake(0))
        val decoded = MotionGesture.decode(gesture.encode())
        assertNotNull(decoded)
        assertEquals(40, decoded!!.samples.size)
        assertEquals(gesture.samples[5][0], decoded.samples[5][0], 0.01f)
        assertEquals(0.8, decoded.durationSeconds, 1e-9)
        assertNull(MotionGesture.decode("g1:1,2,3"))
        assertNull(MotionGesture.decode("x"))
        assertNull(MotionGesture.decode(null))
    }

    @Test
    fun `segmenter cuts a gesture after half a second of calm`() {
        val gestures = segment(calm(10) + shake(0) + calm(GestureSegmenter.STILL_SAMPLES) + calm(5))
        assertEquals(1, gestures.size)
        // without the calm tail; the gesture may end a few samples early where the sine is small
        assertTrue(gestures[0].size in 30..40)
        assertTrue(segment(calm(100)).isEmpty())
        // two gestures need the calm between them
        assertEquals(2, segment(shake(0) + calm(30) + shake(1) + calm(30)).size)
    }

    @Test
    fun `matcher accepts a similar gesture and rejects another`() {
        val recorded = MotionGesture(segment(shake(0) + calm(30)).single())
        val faster = segment(shake(0, samples = 34, amplitude = 9f) + calm(30)).single()
        val otherAxis = segment(shake(2) + calm(30)).single()
        val longer = segment(shake(0, samples = 120, cycles = 6.0) + calm(30)).single()
        assertTrue(GestureMatcher.matches(recorded, recorded.samples))
        assertEquals(0.0, GestureMatcher.distance(recorded.samples, recorded.samples), 1e-9)
        assertTrue(GestureMatcher.matches(recorded, faster))
        assertFalse(GestureMatcher.matches(recorded, otherAxis))
        assertFalse(GestureMatcher.matches(recorded, longer))
    }

    @Test
    fun `accuracy is 100 for the same gesture and decides at the needed value`() {
        val recorded = MotionGesture(shake(0))
        assertEquals(100, GestureMatcher.accuracy(recorded, shake(0)))
        val similar = shake(0, samples = 36, amplitude = 7f)
        val accuracy = GestureMatcher.accuracy(recorded, similar)
        assertTrue(accuracy in GestureMatcher.DEFAULT_ACCURACY..99, "$accuracy")
        assertTrue(GestureMatcher.matches(recorded, similar, accuracy))
        assertFalse(GestureMatcher.matches(recorded, similar, accuracy + 1))
        // far too long, and another direction
        assertEquals(0, GestureMatcher.accuracy(recorded, shake(0, samples = 120)))
        assertTrue(GestureMatcher.accuracy(recorded, shake(2)) < GestureMatcher.DEFAULT_ACCURACY)
    }
}
