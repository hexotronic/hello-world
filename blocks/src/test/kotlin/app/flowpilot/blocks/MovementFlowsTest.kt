package app.flowpilot.blocks

import app.flowpilot.engine.ClaudeFlows
import app.flowpilot.engine.FlowEngine
import app.flowpilot.model.FlowJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** The example flows with Motion gesture's Movements: pasted, checked and run (RESEARCH §58). */
@OptIn(ExperimentalCoroutinesApi::class)
class MovementFlowsTest {
    private val fakes = Fakes()

    private suspend fun TestScope.start(name: String): FlowEngine {
        val flow = FlowJson.decode(ClaudeFlows.normalize(File("../docs/flows/$name.json").readText())).flow
        val engine = engineWith(fakes)
        assertEquals(emptyList<String>(), ClaudeFlows.check(flow, engine.registry))
        engine.start(flow)
        runCurrent()
        return engine
    }

    private fun TestScope.rest(x: Float = 0f, y: Float = 9.81f, z: Float = 0f) {
        repeat(50) { fakes.sensors.emit(SensorKind.ACCELEROMETER, x, y, z) }
        runCurrent()
    }

    private fun TestScope.shake(axis: Int) {
        rest()
        repeat(60) { i ->
            val v = floatArrayOf(0f, 9.81f, 0f)
            v[axis] += (16 * sin(2 * PI * 4 * i / 50)).toFloat()
            fakes.sensors.emit(SensorKind.ACCELEROMETER, *v)
            runCurrent()
        }
        rest()
    }

    @Test
    fun `shake flashlight toggles once per sideways shake only`() = runTest {
        val engine = start("shake_flashlight")
        for (expected in listOf(true, false, true)) {
            shake(0)
            assertEquals(expected, fakes.audio.torch["0"])
            shake(1)
            assertEquals(expected, fakes.audio.torch["0"])
        }
        engine.stopAll()
        advanceUntilIdle()
    }

    @Test
    fun `all movements routes each movement to its action`() = runTest {
        val engine = start("all_movements")
        shake(0)
        assertEquals(true, fakes.audio.torch["0"])
        shake(1)
        shake(2)
        rest(z = -9.81f, y = 0f)
        rest(z = -9.81f, y = 0f)
        val spoken = fakes.audio.spoken.map { it.toString() }
        assertEquals(2, spoken.size)
        assertTrue(Regex("\\d\\d:\\d\\d").containsMatchIn(spoken[0]), spoken[0])
        assertTrue(spoken[1].contains("50 %"), spoken[1])
        assertTrue(fakes.toasts.shown.toString().contains("face_down"), fakes.toasts.shown.toString())
        engine.stopAll()
        advanceUntilIdle()
    }
}
