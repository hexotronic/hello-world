package app.flowpilot.blocks

import app.flowpilot.engine.ClaudeFlows
import app.flowpilot.model.FlowJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** docs/flows/shake_flashlight.json: pasted, checked and run against the fake sensors. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShakeFlashlightFlowTest {
    private val fakes = Fakes()
    private val flow = FlowJson.decode(ClaudeFlows.normalize(File("../docs/flows/shake_flashlight.json").readText())).flow

    /** [axis] 0 = sideways, 1 = along the phone, 2 = through the screen. */
    private fun shake(hz: Double, strength: Double, cycles: Double, axis: Int = 0, sign: Int = 1) =
        List((50 * cycles / hz).toInt()) { i ->
            FloatArray(3) { a -> (if (a == axis) sign * strength * sin(2 * PI * hz * (i + 0.7) / 50) else 0.8 * sin(i * 0.9 + a)).toFloat() }
        }

    @Test
    fun `sideways shakes toggle the flashlight, other movements don't`() = runTest {
        val engine = engineWith(fakes)
        assertEquals(emptyList<String>(), ClaudeFlows.check(flow, engine.registry))
        engine.start(flow)
        runCurrent()
        fun perform(samples: List<FloatArray>) {
            samples.forEach { fakes.sensors.emit(SensorKind.LINEAR_ACCELERATION, *it) }
            repeat(30) { fakes.sensors.emit(SensorKind.LINEAR_ACCELERATION, 0f, 0f, 0f) }
            runCurrent()
        }
        perform(shake(4.0, 14.0, 3.0))
        assertEquals(true, fakes.audio.torch["0"])
        perform(shake(4.0, 14.0, 3.0, axis = 1))
        assertEquals(true, fakes.audio.torch["0"])
        perform(shake(4.0, 14.0, 3.0))
        assertEquals(false, fakes.audio.torch["0"])
        engine.stopAll()
        advanceUntilIdle()
    }
}
