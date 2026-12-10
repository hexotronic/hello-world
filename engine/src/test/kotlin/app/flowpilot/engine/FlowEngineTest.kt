package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.model.FlowJson
import app.flowpilot.model.Port
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

fun CoroutineScope.launchCollect(engine: FlowEngine, into: MutableList<EngineEvent>) =
    launch { engine.events.collect { into += it } }

@OptIn(ExperimentalCoroutinesApi::class)
class FlowEngineTest {
    private val examples = File(System.getProperty("flowpilot.examples") ?: "../docs/examples")

    @Test
    fun `refuses flows with unknown blocks or broken expressions`() = runTest {
        val engine = testEngine()
        val example = FlowJson.decode(File(examples, "driving_notifier.flow.json").readText()).flow
        val e = assertThrows<FlowStartException> { engine.start(example) }
        assertTrue(e.message!!.contains("Unknown block type 'telephony.call_incoming'"), e.message)

        val broken = testFlow(
            begin(1, 2),
            block(2, "general.variable_set", Port.YES to 1, params = mapOf("value" to expr("1 +")), proceed = "later"),
        )
        val issues = engine.compile(broken).issues.map { it.message }
        assertTrue(issues.any { it.startsWith("Value: Unexpected end of expression") }, issues.toString())
        assertTrue("Variable set has no 'yes' port" in issues)
        assertTrue("Variable set has no proceed mode 'later'" in issues)
        assertThrows<FlowStartException> { engine.start(broken) }
        assertThrows<FlowStartException> { engine.start(testFlow(logLine(1, "x"))) }
    }

    @Test
    fun `events describe the run`() = runTest {
        val engine = testEngine()
        val events = mutableListOf<EngineEvent>()
        backgroundScope.launchCollect(engine, events)
        runCurrent()
        engine.start(testFlow(begin(1, 2), setVar(2, "x", "41 + 1")))
        advanceUntilIdle()
        assertEquals(
            listOf(
                EngineEvent.FlowStarted("flow-1"),
                EngineEvent.FiberStarted("flow-1", 1, null, 1),
                EngineEvent.BlockEntered("flow-1", 1, 1),
                EngineEvent.BlockEntered("flow-1", 1, 2),
                EngineEvent.VariableChanged("flow-1", 1, "x", Value.of(42)),
                EngineEvent.FiberStopped("flow-1", 1, 2, StopReason.Completed),
                EngineEvent.FlowStopped("flow-1"),
            ),
            events.filter { it !is EngineEvent.Logged },
        )
    }

    @Test
    fun `stop by user`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), block(2, "date_time.delay", params = mapOf("duration" to fixed(60)))))
        runCurrent()
        assertTrue(engine.isRunning("flow-1"))
        engine.stop("flow-1")
        runCurrent()
        assertFalse(engine.isRunning("flow-1"))
        assertEquals("Stopped by user", engine.log.entries().last().message)
    }

    @Test
    fun `parallel starts add fibers and other versions are refused`() = runTest {
        val engine = testEngine()
        val flow = testFlow(begin(1, 2, parallel = true), block(2, "date_time.delay", params = mapOf("duration" to fixed(60))))
        engine.start(flow)
        engine.start(flow)
        runCurrent()
        assertEquals(mapOf("flow-1" to 2), engine.running.value)
        assertThrows<FlowStartException> { engine.start(flow.copy(title = "changed")) }
        engine.stopAll()
        runCurrent()
        assertEquals(emptyMap<String, Int>(), engine.running.value)
    }

    @Test
    fun `without parallel launch a second start is refused while running`() = runTest {
        val engine = testEngine()
        val flow = testFlow(begin(1, 2), block(2, "date_time.delay", params = mapOf("duration" to fixed(60))))
        engine.start(flow)
        runCurrent()
        val e = assertThrows<FlowStartException> { engine.start(flow) }
        assertTrue(e.message!!.contains("parallel launches are disabled"), e.message)
        engine.stopAll()
        runCurrent()
        engine.start(flow) // allowed again once stopped
        runCurrent()
        assertEquals(mapOf("flow-1" to 1), engine.running.value)
        engine.stopAll()
    }

    @Test
    fun `block entries are logged with the block name`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), logLine(2, "hello")))
        advanceUntilIdle()
        val lines = engine.log.entries().map { it.format(java.time.ZoneOffset.UTC).substringAfter(' ').substringAfter(' ') }
        assertEquals(listOf("I 1@1: Flow beginning", "I 1@2: Log append", "I 1@2: hello", "I 1@2: Fiber stopped"), lines)
        assertTrue(engine.log.entries()[0].entered)
    }

    @Test
    fun `log level and block entry switch filter the log`() = runTest {
        val engine = testEngine(EngineSettings(logLevel = LogLevel.WARNING, logBlockEntries = false))
        engine.start(testFlow(begin(1, 2), logLine(2, "hello", 3), setVar(3, "x", "1n + 1")))
        advanceUntilIdle()
        assertEquals(listOf(LogLevel.FAILURE, LogLevel.FAILURE), engine.log.entries().map { it.level })
    }

    @Test
    fun `step mode halts before every block and steps one at a time`() = runTest {
        val engine = testEngine()
        val events = mutableListOf<EngineEvent>()
        backgroundScope.launchCollect(engine, events)
        engine.setStepMode("flow-1", true)
        val uri = engine.start(testFlow(begin(1, 2), setVar(2, "x", "1", 3), setVar(3, "x", "x + 1")))
        runCurrent()
        assertEquals(1, engine.fibers("flow-1").single().blockId)
        assertTrue(engine.fibers("flow-1").single().paused)

        assertTrue(engine.step(uri))
        runCurrent()
        val atTwo = engine.fibers("flow-1").single()
        assertEquals(2, atTwo.blockId)
        assertTrue(atTwo.paused)
        assertEquals(null, atTwo.variables["x"])

        engine.step(uri)
        runCurrent()
        assertEquals(Value.of(1), engine.fibers("flow-1").single().variables["x"])

        engine.resumeDebug("flow-1")
        advanceUntilIdle()
        assertFalse(engine.isRunning("flow-1"))
        assertEquals(3, events.filterIsInstance<EngineEvent.FiberPaused>().size)
    }

    @Test
    fun `breakpoints halt before the block and step continues one block`() = runTest {
        val engine = testEngine()
        engine.setBreakpoints("flow-1", setOf(3))
        val uri = engine.start(testFlow(begin(1, 2), setVar(2, "x", "1", 3), setVar(3, "x", "x + 1", 4), setVar(4, "x", "x * 10")))
        runCurrent()
        val halted = engine.fibers("flow-1").single()
        assertEquals(3, halted.blockId)
        assertTrue(halted.paused)
        assertEquals(Value.of(1), halted.variables["x"])

        engine.step(uri) // executes 3, halts before 4
        runCurrent()
        assertEquals(4, engine.fibers("flow-1").single().blockId)
        assertEquals(Value.of(2), engine.fibers("flow-1").single().variables["x"])

        engine.resumeDebug("flow-1")
        advanceUntilIdle()
        assertFalse(engine.isRunning("flow-1"))
        assertFalse(engine.step(uri))
    }

    @Test
    fun `stopping a paused fiber works`() = runTest {
        val engine = testEngine()
        engine.setStepMode("flow-1", true)
        engine.start(testFlow(begin(1, 2), setVar(2, "x", "1")))
        runCurrent()
        engine.stop("flow-1")
        runCurrent()
        assertFalse(engine.isRunning("flow-1"))
        assertEquals("Stopped by user", engine.log.entries().last().message)
    }

    @Test
    fun `connections into a flow beginning are errors`() = runTest {
        val engine = testEngine()
        val issues = engine.compile(testFlow(begin(1, 2), setVar(2, "x", "1", 1))).issues.map { it.message }
        assertTrue("Block 1 (Flow beginning) has no IN port" in issues, issues.toString())
    }

    @Test
    fun `endless loops are throttled`() = runTest {
        val engine = testEngine(EngineSettings(maxStepsPerSecond = 100))
        val flow = testFlow(begin(1, 2), setVar(2, "i", "i + 1", 2))
        engine.start(flow)
        advanceTimeBy(2_500)
        val i = engine.fibers("flow-1").single().variables.getValue("i")
        assertTrue((i as Value.Num).value in 200.0..400.0, "i=$i")
        assertEquals(1, engine.log.entries().count { it.message.startsWith("Throttled") })
        engine.stop("flow-1")
        runCurrent()
    }

    @Test
    fun `snapshot and resume continue a waiting fiber`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "big", "[2n, {\"k\": NaN}]", 3),
            block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(30))),
            logLine(4, "resumed with {jsonEncode(big[1])} {type(big[0])}"),
        )
        val first = testEngine()
        first.start(flow)
        advanceTimeBy(10_000)
        val json = first.snapshot("flow-1").map { it.toJson() }
        assertEquals(3, json.single()["blockId"].toString().toInt())
        assertEquals(1, json.single()["originBlockId"].toString().toInt())
        first.stop("flow-1")
        runCurrent()

        val second = testEngine()
        second.resume(flow, json.map { FiberSnapshot.fromJson(it) })
        advanceUntilIdle()
        assertEquals(listOf("resumed with {\"k\":null} bigint"), second.appended())
        assertTrue(second.log.entries().any { it.message == "Resumed after app restart" })
    }

    @Test
    fun `fiber uris round trip`() {
        val uri = FiberUris.of("a/b", 12)
        assertEquals("a/b" to 12L, FiberUris.parse(uri))
        assertEquals(null, FiberUris.parse("content://x"))
    }

    @Test
    fun `log line format`() {
        val entry = LogEntry(1_796_846_400_123, LogLevel.FAILURE, "f", 3, 14, "Stopped by failure")
        assertEquals("12-09 20:00:00.123 F 3@14: Stopped by failure", entry.format(java.time.ZoneOffset.UTC))
    }
}
