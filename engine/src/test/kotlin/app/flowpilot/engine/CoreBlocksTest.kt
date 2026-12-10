package app.flowpilot.engine

import app.flowpilot.engine.blocks.CoreBlocks
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoreBlocksTest {
    @Test
    fun `registry holds the ten core blocks`() {
        val registry = BlockRegistry.core()
        assertEquals(10, CoreBlocks.all.size)
        assertEquals(
            setOf(
                "flow.flow_beginning", "general.variable_set", "general.expression_decision", "date_time.delay",
                "flow.fork", "flow.fiber_stop", "flow.fiber_stopped", "flow.failure_catch", "general.for_each",
                "flow.log_append",
            ),
            registry.all.map { it.typeId }.toSet(),
        )
        assertEquals(
            listOf("Failure catch", "Fiber stop", "Fiber stopped?", "Flow beginning", "Fork", "Log append"),
            registry.byCategory()[BlockCategory.FLOW]!!.map { it.displayName },
        )
    }

    @Test
    fun `variable set, expression decision and log append`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "valActivity", "0x100", 3),
            block(3, "general.expression_decision", Port.YES to 4, Port.NO to 5, params = mapOf("formula" to expr("valActivity = 1"))),
            logLine(4, "Riding"),
            block(5, "general.expression_decision", Port.YES to 6, Port.NO to 7, params = mapOf("formula" to expr("valActivity = 0x100"))),
            logLine(6, "Running ({valActivity})"),
            logLine(7, "Other"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("Running (256)"), engine.appended())
        assertFalse(engine.isRunning(flow.id))
    }

    @Test
    fun `flow beginning outputs payload and fiber uri`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            block(1, "flow.flow_beginning", Port.GO to 2, outputs = mapOf("payload" to "p", "fiberUri" to "me")),
            logLine(2, "{p[\"x\"]} {me}"),
        )
        val uri = engine.start(flow, payload = app.flowpilot.expression.Value.dictOf("x" to app.flowpilot.expression.Value.of(7)))
        advanceUntilIdle()
        assertEquals(listOf("7 $uri"), engine.appended())
    }

    @Test
    fun `delay waits in virtual time`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "date_time.delay", Port.OK to 3, params = mapOf("duration" to expr("2.5"))),
            logLine(3, "done {dateFormat(Now, \"HH:mm:ss.SSS\")}"),
        )
        engine.start(flow)
        advanceTimeBy(2_400)
        assertTrue(engine.isRunning(flow.id))
        assertEquals(true, engine.fibers(flow.id).single().waiting)
        advanceUntilIdle()
        assertEquals(listOf("done 20:00:02.500"), engine.appended())
    }

    @Test
    fun `negative delay fails`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), block(2, "date_time.delay", params = mapOf("duration" to expr("-1")))))
        advanceUntilIdle()
        val failure = engine.log.entries().single { it.level == LogLevel.FAILURE && it.blockId == 2 && it.message.startsWith("Duration") }
        assertEquals("Duration: must be a non-negative number of seconds", failure.message)
    }

    @Test
    fun `fork copies variables and assigns uris`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "x", "1", 3),
            block(3, "flow.fork", Port.NEW to 4, Port.OK to 6, outputs = mapOf("childFiberUri" to "child", "parentFiberUri" to "parent")),
            setVar(4, "x", "x + 10", 5),
            logLine(5, "child x={x} parent={type(parent)} child={type(child)}"),
            block(6, "date_time.delay", Port.OK to 7, params = mapOf("duration" to fixed(1))),
            logLine(7, "parent x={x} parent={type(parent)} child={type(child)}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(
            listOf("child x=11 parent=text child=null", "parent x=1 parent=null child=text"),
            engine.appended(),
        )
    }

    @Test
    fun `stop with parent`() = runTest {
        for (stopWithParent in listOf(true, false)) {
            val engine = testEngine()
            val flow = testFlow(
                begin(1, 2),
                block(2, "flow.fork", Port.NEW to 3, params = mapOf("stopWithParent" to fixed(stopWithParent))),
                block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(60))),
                logLine(4, "child finished"),
            )
            engine.start(flow)
            advanceUntilIdle()
            val messages = engine.log.entries().map { it.message }
            if (stopWithParent) {
                assertTrue("Stopped with parent" in messages, messages.toString())
                assertEquals(emptyList<String>(), engine.appended())
            } else {
                assertEquals(listOf("child finished"), engine.appended())
            }
        }
    }

    @Test
    fun `fiber stop and fiber stopped`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.fork", Port.NEW to 3, Port.OK to 4, outputs = mapOf("childFiberUri" to "child")),
            block(3, "date_time.delay", params = mapOf("duration" to fixed(3600))),
            block(4, "flow.fiber_stopped", Port.YES to 99, Port.NO to 5, params = mapOf("fiberUri" to expr("child"))),
            block(5, "flow.fiber_stop", Port.OK to 6, params = mapOf("fiberUri" to expr("child"))),
            block(6, "flow.fiber_stopped", Port.YES to 7, Port.NO to 99, params = mapOf("fiberUri" to expr("child")),
                proceed = "when_stopped"),
            block(7, "flow.fiber_stopped", Port.YES to 8, Port.NO to 99, params = mapOf("fiberUri" to expr("null"))),
            logLine(8, "ok"),
            logLine(99, "unexpected"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("ok"), engine.appended())
        assertTrue(engine.log.entries().any { it.message == "Stopped by fiber 1" })
    }

    @Test
    fun `fiber stopped waits for a running child`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.fork", Port.NEW to 3, Port.OK to 4, outputs = mapOf("childFiberUri" to "child")),
            block(3, "date_time.delay", params = mapOf("duration" to fixed(10))),
            block(4, "flow.fiber_stopped", Port.YES to 5, params = mapOf("fiberUri" to expr("child")), proceed = "when_stopped"),
            logLine(5, "child gone at {dateFormat(Now, \"mm:ss\")}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("child gone at 00:10"), engine.appended())
    }

    @Test
    fun `fiber stop without uri does nothing`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), block(2, "flow.fiber_stop", Port.OK to 3), logLine(3, "still running")))
        advanceUntilIdle()
        assertEquals(listOf("still running"), engine.appended())
    }

    @Test
    fun `log append truncates long messages`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), logLine(2, "x".repeat(3000))))
        advanceUntilIdle()
        assertEquals(2048, engine.appended().single().length)
    }

    @Test
    fun `failure without catch stops the fiber`() = runTest {
        val engine = testEngine()
        val events = mutableListOf<EngineEvent>()
        backgroundScope.launchCollect(engine, events)
        engine.start(testFlow(begin(1, 2), setVar(2, "x", "1n + 1", 3), logLine(3, "not reached")))
        advanceUntilIdle()
        val lines = engine.log.entries().map { it.format(java.time.ZoneOffset.UTC) }
        assertTrue(lines.any { it.endsWith(" F 1@2: Cannot mix bigint and number; convert with + or bigint()") }, lines.toString())
        assertTrue(lines.any { it.endsWith(" F 1@2: Stopped by failure") }, lines.toString())
        val stopped = events.filterIsInstance<EngineEvent.FiberStopped>().single()
        assertEquals(StopReason.ByFailure("ExpressionError", "Cannot mix bigint and number; convert with + or bigint()"), stopped.reason)
    }

    @Test
    fun `failure catch with unconnected fail stops catching`() = runTest {
        val engine = testEngine()
        val events = mutableListOf<EngineEvent>()
        backgroundScope.launchCollect(engine, events)
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.failure_catch", Port.OK to 3, Port.FAIL to 6),
            block(3, "flow.failure_catch", Port.OK to 4),
            setVar(4, "x", "10n / 0n", 5),
            logLine(5, "not reached"),
            logLine(6, "not caught either"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(emptyList<String>(), engine.appended())
        assertTrue(events.filterIsInstance<EngineEvent.FiberStopped>().single().reason is StopReason.ByFailure)
    }

    @Test
    fun `failure catch proceeds through fail with outputs`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.failure_catch", Port.OK to 3, Port.FAIL to 4, outputs = mapOf(
                "retryCount" to "n", "failureBlockId" to "where", "failureType" to "type", "failureMessage" to "msg",
            )),
            setVar(3, "x", "10n / 0n", 5),
            logLine(4, "caught #{n} in block {where}: {type} {msg}"),
            logLine(5, "not reached"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("caught #1 in block 3: ExpressionError Division by zero"), engine.appended())
    }

    @Test
    fun `failure catch honours the retry limit`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.failure_catch", Port.OK to 3, Port.FAIL to 4, params = mapOf("retryLimit" to fixed(2)),
                outputs = mapOf("retryCount" to "n")),
            setVar(3, "x", "1n + 1"),
            logLine(4, "retry {n}", next = 3),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("retry 1", "retry 2"), engine.appended())
        assertTrue(engine.log.entries().last().message == "Stopped by failure")
    }

    @Test
    fun `for each over array, dictionary, text and number`() = runTest {
        val cases = mapOf(
            "[\"a\", \"b\"]" to listOf("0:a:", "1:b:", "end"),
            "{\"global\": 0x2, \"system\": 0x0}" to listOf("0:2:global", "1:0:system", "end"),
            "\"hi\"" to listOf("0:h:", "1:i:", "end"),
            "3" to listOf("0:0:", "1:1:", "2:2:", "end"),
            "[]" to listOf("end"),
        )
        for ((container, expected) in cases) {
            val engine = testEngine()
            val flow = testFlow(
                begin(1, 2),
                block(2, "general.for_each", Port.DO to 3, Port.OK to 4, params = mapOf("container" to expr(container)),
                    outputs = mapOf("entryValue" to "v", "entryIndex" to "i", "dictionaryKey" to "k")),
                logLine(3, "{i}:{v}:{k}", next = 2),
                logLine(4, "end"),
            )
            engine.start(flow)
            advanceUntilIdle()
            assertEquals(expected, engine.appended(), container)
        }
    }

    @Test
    fun `for each until and modification during iteration`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 5),
            setVar(5, "list", "[1, 2, 3, 4]", 2),
            block(2, "general.for_each", Port.DO to 3, Port.OK to 4,
                params = mapOf("container" to expr("list"), "until" to expr("v >= 3")),
                outputs = mapOf("entryValue" to "v")),
            setVar(3, "list", "[]", 6),
            logLine(6, "v={v}", next = 2),
            logLine(4, "stopped at {v}, list={list}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("v=1", "v=2", "stopped at 3, list=[]"), engine.appended())
    }

    @Test
    fun `settings finder structure forks one fiber per category`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 13),
            block(13, "general.for_each", Port.DO to 11, params = mapOf("container" to expr("{\"global\": 0x2, \"system\": 0x0, \"secure\": 0x1}")),
                outputs = mapOf("entryValue" to "categoryNum", "dictionaryKey" to "categoryName")),
            block(11, "flow.fork", Port.NEW to 15, Port.OK to 13),
            logLine(15, "watch content://settings/{categoryName} ({categoryNum})"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(
            listOf(
                "watch content://settings/global (2)",
                "watch content://settings/system (0)",
                "watch content://settings/secure (1)",
            ),
            engine.appended(),
        )
        assertFalse(engine.isRunning(flow.id))
    }

    @Test
    fun `log append only when logging enabled`() = runTest {
        val engine = testEngine(EngineSettings(loggingEnabled = false))
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.log_append", Port.OK to 3, params = mapOf("message" to fixed("hidden"), "onlyWhenLoggingEnabled" to fixed(true))),
            logLine(3, "shown"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("shown"), engine.appended())
    }

    @Test
    fun `block summaries`() {
        val registry = BlockRegistry.core()
        assertEquals("x = a + 1", registry["general.variable_set"]!!.summary(setVar(1, "x", "a + 1")))
        assertEquals(
            "valActivity = 1 ?",
            registry["general.expression_decision"]!!.summary(block(1, "general.expression_decision", params = mapOf("formula" to expr("valActivity = 1")))),
        )
        assertEquals("Delay 5 s", registry["date_time.delay"]!!.summary(block(1, "date_time.delay", params = mapOf("duration" to fixed(5)))))
    }

    @Test
    fun `runCurrent keeps waiting fibers`() = runTest {
        val engine = testEngine()
        engine.start(testFlow(begin(1, 2), block(2, "date_time.delay", params = mapOf("duration" to fixed(5)))))
        runCurrent()
        assertEquals(mapOf("flow-1" to 1), engine.running.value)
    }
}
