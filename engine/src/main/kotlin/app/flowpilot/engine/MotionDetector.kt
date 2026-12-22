package app.flowpilot.engine

import kotlin.math.abs
import kotlin.math.sqrt

/** Movements Motion gesture recognises without a recording (FlowPilot's own addition, RESEARCH §58). */
enum class Movement(val id: String, val label: String) {
    SHAKE_SIDEWAYS("shake_sideways", "Shake sideways"),
    SHAKE_UP_DOWN("shake_up_down", "Shake up and down"),
    SHAKE_FORWARD_BACK("shake_forward_back", "Shake forward and back"),
    TWIST("twist", "Twist the wrist"),
    FACE_DOWN("face_down", "Turn face down"),
    FACE_UP("face_up", "Turn face up"),
    TILT_LEFT("tilt_left", "Turn onto the left edge"),
    TILT_RIGHT("tilt_right", "Turn onto the right edge"),
    UPRIGHT("upright", "Hold upright"),
    UPSIDE_DOWN("upside_down", "Turn upside down"),
    PICK_UP("pick_up", "Pick up from the table"),
    FREE_FALL("free_fall", "Free fall"),
    ;

    companion object {
        fun of(id: String): Movement? = entries.firstOrNull { it.id == id }
    }
}

/**
 * How strongly the device must be moved: [acceleration] of each swing of a shake in m/s² and
 * [rotation] of each swing of a twist in rad/s (⚠ own values).
 */
enum class MotionSensitivity(val id: String, val label: String, val acceleration: Float, val rotation: Float) {
    LOW("low", "Low (strong movements)", 12f, 6f),
    MEDIUM("medium", "Medium", 8f, 4f),
    HIGH("high", "High (gentle movements)", 5f, 2.5f),
}

/**
 * Recognises [Movement]s in samples at [MotionGesture.RATE_HZ]: acceleration including gravity
 * ([acceleration]) and, for the twist, rotation speed ([rotation]). Axes as Android defines them for
 * the device in portrait: x to the right, y up, z out of the screen.
 *
 * - Shakes: [SHAKE_SWINGS] swings in alternating directions within a second; the axis with the most
 *   energy gives the direction. After a shake, and at the start, the device must be calm for
 *   [CALM] samples, so one shake counts once, also when a flow waits again at once.
 * - Poses: a side that stays down for [STEADY] samples, when it differs from the one before.
 */
class MotionDetector(private val sensitivity: MotionSensitivity = MotionSensitivity.MEDIUM) {
    /** Swings of one signal: counts peaks of alternating sign and the energy per axis. */
    private class Swings(private val threshold: Float) {
        private val window = ArrayDeque<FloatArray>()

        fun add(v: FloatArray) {
            window.addLast(v)
            if (window.size > MotionGesture.RATE_HZ) window.removeFirst()
        }

        fun clear() = window.clear()

        fun mainAxis(): Int = (0..2).maxBy { a -> window.sumOf { (it[a] * it[a]).toDouble() } }

        fun count(axis: Int): Int {
            var sign = 0
            var swings = 0
            for (v in window) {
                val s = if (v[axis] >= threshold) 1 else if (v[axis] <= -threshold) -1 else 0
                if (s != 0 && s != sign) {
                    swings++
                    sign = s
                }
            }
            return swings
        }
    }

    private val shaking = Swings(sensitivity.acceleration)
    private val turning = Swings(sensitivity.rotation)
    private var gravity: FloatArray? = null
    private var calm = 0
    private var falling = 0
    private var pose: Movement? = null
    private var candidate: Movement? = null
    private var steady = 0
    /** Samples lying flat and still, and samples since that ended. */
    private var flat = 0
    private var sinceFlat = Int.MAX_VALUE
    private var raised = 0
    private var lastTurn = 0f

    /** A rotation speed sample (rad/s). */
    fun rotation(v: FloatArray) {
        lastTurn = magnitude(v)
        turning.add(v.copyOf())
    }

    /** An acceleration sample (m/s², with gravity); the movements it completes. */
    fun acceleration(v: FloatArray): List<Movement> {
        val g = gravity ?: v.copyOf().also { gravity = it }
        val linear = FloatArray(3) { v[it] - g[it] }
        for (i in 0..2) g[i] += GRAVITY_SHARE * linear[i]
        val found = ArrayList<Movement>()
        swings(linear)?.let { found += it }
        if (fell(v)) found += Movement.FREE_FALL
        pose(g, magnitude(linear))?.let { found += it }
        if (pickedUp(g, magnitude(linear))) found += Movement.PICK_UP
        return found
    }

    private fun swings(linear: FloatArray): Movement? {
        val moving = magnitude(linear) >= sensitivity.acceleration * 0.6f || lastTurn >= sensitivity.rotation * 0.6f
        if (calm < CALM) {
            calm = if (moving) 0 else calm + 1
            shaking.clear()
            turning.clear()
            return null
        }
        shaking.add(linear)
        // a twist also swings gravity from side to side, which would look like a sideways shake
        val twisting = turning.mainAxis() == 1 && turning.count(1) >= 2
        val movement = when {
            twisting -> if (turning.count(1) >= TWIST_SWINGS) Movement.TWIST else null
            else -> shaking.mainAxis().takeIf { shaking.count(it) >= SHAKE_SWINGS }?.let { SHAKES[it] }
        }
        if (movement != null) calm = 0
        return movement
    }

    private fun fell(v: FloatArray): Boolean {
        falling = if (magnitude(v) < 2f) falling + 1 else 0
        return falling == FALL
    }

    private fun pose(g: FloatArray, motion: Float): Movement? {
        val now = if (motion > 3f) null else when {
            g[2] > SIDE -> Movement.FACE_UP
            g[2] < -SIDE -> Movement.FACE_DOWN
            g[0] > SIDE -> Movement.TILT_LEFT
            g[0] < -SIDE -> Movement.TILT_RIGHT
            g[1] > SIDE -> Movement.UPRIGHT
            g[1] < -SIDE -> Movement.UPSIDE_DOWN
            else -> null
        }
        steady = if (now != null && now == candidate) steady + 1 else 0
        candidate = now
        if (now == null || steady < STEADY || now == pose) return null
        val first = pose == null
        pose = now
        return now.takeUnless { first }
    }

    private fun pickedUp(g: FloatArray, motion: Float): Boolean {
        if (abs(g[2]) > 9f && motion < 0.6f) {
            flat++
            sinceFlat = if (flat >= MotionGesture.RATE_HZ) 0 else Int.MAX_VALUE
            return false
        }
        flat = 0
        if (sinceFlat > PICK_UP_TIME) return false
        sinceFlat++
        // held up for a moment: shaking a phone that lay flat also swings it up briefly
        raised = if (g[1] >= 3.5f) raised + 1 else 0
        if (raised < RAISED) return false
        raised = 0
        sinceFlat = Int.MAX_VALUE
        return true
    }

    companion object {
        const val SHAKE_SWINGS = 4
        const val TWIST_SWINGS = 3
        const val CALM = MotionGesture.RATE_HZ * 3 / 10
        const val STEADY = MotionGesture.RATE_HZ * 3 / 10
        private const val FALL = MotionGesture.RATE_HZ * 16 / 100
        private const val PICK_UP_TIME = MotionGesture.RATE_HZ * 3 / 2
        private const val RAISED = MotionGesture.RATE_HZ / 5
        private const val SIDE = 7.5f
        private const val GRAVITY_SHARE = 0.08f
        private val SHAKES = listOf(Movement.SHAKE_SIDEWAYS, Movement.SHAKE_UP_DOWN, Movement.SHAKE_FORWARD_BACK)

        private fun magnitude(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    }
}
