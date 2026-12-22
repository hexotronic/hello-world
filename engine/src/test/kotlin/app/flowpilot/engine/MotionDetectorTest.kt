package app.flowpilot.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Ready-made movements of Motion gesture with simulated, randomly varied sensor data (RESEARCH §58). */
class MotionDetectorTest {
    private val random = Random(5)
    private fun between(a: Double, b: Double) = a + random.nextDouble() * (b - a)
    private fun noise(s: Double) = random.nextGaussian() * s

    /** A phone whose acceleration (with gravity) and rotation speed are fed at 50 Hz. */
    private inner class Phone(sensitivity: MotionSensitivity = MotionSensitivity.MEDIUM, private val gyroscope: Boolean = true) {
        val detector = MotionDetector(sensitivity)
        val seen = ArrayList<Movement>()

        fun sample(a: DoubleArray, turn: DoubleArray = DoubleArray(3), shaky: Double = 0.1) {
            if (gyroscope) detector.rotation(FloatArray(3) { (turn[it] + noise(shaky / 2)).toFloat() })
            seen += detector.acceleration(FloatArray(3) { (a[it] + noise(shaky)).toFloat() })
        }

        fun rest(g: DoubleArray, seconds: Double = 1.2) = repeat((seconds * 50).toInt()) { sample(g) }

        fun shake(g: DoubleArray, axis: Int, hz: Double, strength: Double, cycles: Double, phase: Double) =
            repeat((50 * cycles / hz).toInt()) { i ->
                val swing = strength * sin(2 * PI * hz * i / 50 + phase)
                val side = (axis + 1) % 3
                sample(DoubleArray(3) { g[it] + (if (it == axis) swing else if (it == side) swing * 0.35 else 0.0) },
                    doubleArrayOf(swing * 0.03, swing * 0.04, swing * 0.12), shaky = 1.2)
            }
    }

    private val poses = listOf(FLAT, UP, READING)

    @Test
    fun `shakes are told apart by direction, whatever way they start`() {
        for ((axis, movement) in listOf(Movement.SHAKE_SIDEWAYS, Movement.SHAKE_UP_DOWN, Movement.SHAKE_FORWARD_BACK).withIndex()) {
            val right = (1..200).count {
                val phone = Phone(gyroscope = it % 4 != 0)
                val g = poses[it % 3]
                phone.rest(g)
                phone.shake(g, axis, between(2.5, 5.5), between(12.0, 28.0), between(2.7, 5.0), between(0.0, 2 * PI))
                phone.rest(g)
                phone.seen == listOf(movement)
            }
            assertTrue(right >= 180, "$movement: $right of 200")
        }
    }

    @Test
    fun `turning the wrist to and fro is a twist, not a shake`() {
        val right = (1..200).count {
            val phone = Phone()
            phone.rest(READING)
            val hz = between(2.0, 3.5)
            val angle = between(0.5, 1.0)
            val phase = if (it % 2 == 0) 0.0 else PI
            repeat((50 * between(2.0, 3.5) / hz).toInt()) { i ->
                val w = 2 * PI * hz
                val a = angle * sin(w * i / 50 + phase)
                phone.sample(doubleArrayOf(-7 * sin(a), 6.9, 7 * cos(a)), doubleArrayOf(0.4, angle * w * cos(w * i / 50 + phase), 0.5), shaky = 0.6)
            }
            phone.rest(READING)
            phone.seen == listOf(Movement.TWIST)
        }
        assertTrue(right >= 180, "$right of 200")
    }

    private fun turn(phone: Phone, from: DoubleArray, to: DoubleArray, seconds: Double) = repeat((seconds * 50).toInt()) { i ->
        val t = i / (seconds * 50)
        val v = DoubleArray(3) { from[it] * cos(t * PI / 2) + to[it] * sin(t * PI / 2) }
        phone.sample(v, shaky = 0.3)
    }

    @Test
    fun `turning the device onto a side is reported once`() {
        val sides = mapOf(
            Movement.FACE_UP to FLAT, Movement.FACE_DOWN to doubleArrayOf(0.0, 0.0, -G), Movement.TILT_LEFT to doubleArrayOf(G, 0.0, 0.0),
            Movement.TILT_RIGHT to doubleArrayOf(-G, 0.0, 0.0), Movement.UPRIGHT to UP, Movement.UPSIDE_DOWN to doubleArrayOf(0.0, -G, 0.0),
        )
        for ((movement, side) in sides) {
            val start = if (abs(side[1]) > 1) doubleArrayOf(G, 0.0, 0.0) else UP
            repeat(20) {
                val phone = Phone()
                phone.rest(start)
                turn(phone, start, side, between(0.3, 1.0))
                phone.rest(side)
                assertEquals(listOf(movement), phone.seen)
            }
        }
    }

    @Test
    fun `picking up and free fall`() {
        val table = Phone()
        table.rest(FLAT, 2.0)
        turn(table, FLAT, UP, 0.6)
        table.rest(READING, 0.3)
        assertEquals(listOf(Movement.PICK_UP), table.seen)
        val dropped = Phone()
        dropped.rest(READING)
        repeat(15) { dropped.sample(DoubleArray(3)) }
        assertEquals(listOf(Movement.FREE_FALL), dropped.seen)
    }

    @Test
    fun `everyday motion isn't a shake or twist`() {
        val shakes = setOf(Movement.SHAKE_SIDEWAYS, Movement.SHAKE_UP_DOWN, Movement.SHAKE_FORWARD_BACK, Movement.TWIST, Movement.FREE_FALL)
        for (sensitivity in listOf(MotionSensitivity.LOW, MotionSensitivity.MEDIUM)) {
            val phone = Phone(sensitivity)
            phone.rest(UP)
            // two minutes of walking with the phone in a pocket, then typing, then one bump
            repeat(6000) { i ->
                val step = sin(2 * PI * 1.9 * i / 50)
                phone.sample(doubleArrayOf(1.5 * step, G + 4.5 * step, 2.0 * step), doubleArrayOf(1.2 * step, 0.8 * step, 0.4), shaky = 0.8)
            }
            repeat(1500) { phone.sample(READING, shaky = 0.6) }
            phone.sample(doubleArrayOf(20.0, 6.9, 7.0))
            phone.sample(doubleArrayOf(-20.0, 6.9, 7.0))
            phone.rest(READING)
            assertEquals(emptyList<Movement>(), phone.seen.filter { it in shakes })
        }
    }

    @Test
    fun `a shake that is already going on when the block starts doesn't count again`() {
        val phone = Phone()
        phone.shake(UP, 0, 4.0, 18.0, 6.0, 0.0)
        phone.rest(UP)
        assertEquals(emptyList<Movement>(), phone.seen)
        phone.shake(UP, 0, 4.0, 18.0, 4.0, 0.0)
        phone.rest(UP)
        assertEquals(listOf(Movement.SHAKE_SIDEWAYS), phone.seen)
    }

    @Test
    fun `high sensitivity takes gentle shakes, low doesn't`() {
        for ((sensitivity, expected) in mapOf(MotionSensitivity.HIGH to 1, MotionSensitivity.LOW to 0)) {
            val phone = Phone(sensitivity)
            phone.rest(UP)
            phone.shake(UP, 0, 4.0, 8.0, 4.0, 0.0)
            phone.rest(UP)
            assertEquals(expected, phone.seen.size, "$sensitivity")
        }
    }

    private companion object {
        const val G = 9.81
        val FLAT = doubleArrayOf(0.0, 0.0, G)
        val UP = doubleArrayOf(0.0, G, 0.0)
        val READING = doubleArrayOf(0.0, 6.9, 7.0)
    }
}
