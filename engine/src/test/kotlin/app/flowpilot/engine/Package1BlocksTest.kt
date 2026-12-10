package app.flowpilot.engine

import app.flowpilot.engine.blocks.FlowBeginningBlock
import app.flowpilot.engine.blocks.StandardBlocks
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Block package 1 "Flow & General & Concurrency" (Phase 5, RESEARCH §13). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package1BlocksTest {
    private fun names(vararg names: String): ParamValue = ParamValue.Fixed(JsonArray(names.map { JsonPrimitive(it) }))

    @Test
    fun `standard registry holds 31 blocks with Automate names`() {
        val registry = BlockRegistry.standard()
        assertEquals(31, StandardBlocks.all.size)
        assertEquals(
            listOf(
                "Failure catch", "Fiber stop", "Fiber stopped?", "Flow beginning", "Flow start", "Flow stop", "Fork",
                "Go to", "Label", "Log append", "Subroutine",
            ),
            registry.byCategory()[BlockCategory.FLOW]!!.map { it.displayName },
        )
        assertEquals(
            listOf(
                "Atomic add & load", "Atomic clear all", "Atomic compare & store?", "Atomic load", "Atomic store",
                "Variables give", "Variables take?",
            ),
            registry.byCategory()[BlockCategory.CONCURRENCY]!!.map { it.displayName },
        )
    }

    @Test
    fun `subroutine runs the new path in a fiber and copies returned variables back`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "a", "1", 3),
            block(3, "flow.subroutine", Port.OK to 4, Port.NEW to 10, params = mapOf("returned" to names("r"))),
            logLine(4, "a={a} r={r}"),
            setVar(10, "a", "100", 11),
            block(11, "date_time.delay", Port.OK to 12, params = mapOf("duration" to fixed(5))),
            setVar(12, "r", "a + 1"),
        )
        engine.start(flow)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(2, engine.fibers(flow.id).size)
        assertTrue(engine.appended().isEmpty())
        advanceUntilIdle()
        // a stays 1 in the caller (independent variables), r comes back from the subroutine
        assertEquals(listOf("a=1 r=101"), engine.appended())
    }

    @Test
    fun `subroutine without new path proceeds at once`() = runTest {
        val engine = testEngine()
        val flow = testFlow(begin(1, 2), block(2, "flow.subroutine", Port.OK to 3), logLine(3, "done"))
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.appended())
    }

    @Test
    fun `go to jumps to the label with the equal value or proceeds through na`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "n", "0", 3),
            block(3, "flow.label", Port.OK to 4, params = mapOf("value" to expr("\"loop\""))),
            setVar(4, "n", "n + 1", 5),
            block(5, "flow.go_to", Port.NA to 6, params = mapOf("value" to expr("n < 3 ? \"loop\" : 7"))),
            logLine(6, "n/a {n}"),
            block(7, "flow.label", Port.OK to 8, params = mapOf("value" to expr("7"))),
            logLine(8, "label 7 n={n}", 9),
            // "7" (text) never equals 7 (number): different kinds
            block(9, "flow.go_to", Port.NA to 6, params = mapOf("value" to expr("\"7\""))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("label 7 n=3", "n/a 3"), engine.appended())
    }

    @Test
    fun `flow beginning shows its flow uri as current value`() {
        val flow = testFlow(begin(1, null), id = "abc")
        assertEquals(
            listOf("Flow URI" to "flowpilot://flow/abc/beginning/1"),
            FlowBeginningBlock.currentValues(flow, flow.block(1)!!),
        )
        assertEquals("abc" to 1, FlowUris.parseBeginning("flowpilot://flow/abc/beginning/1"))
        assertEquals("abc", FlowUris.parseFlow("flowpilot://flow/abc"))
        assertNull(FlowUris.parseFlow("flowpilot://flow/abc/beginning/1"))
    }

    @Test
    fun `flow start starts another stored flow with payload and stop with parent`() = runTest {
        val other = testFlow(
            block(1, "flow.flow_beginning", Port.GO to 2, outputs = mapOf("payload" to "p")),
            logLine(2, "got {p}", 3),
            block(3, "date_time.delay", params = mapOf("duration" to fixed(60))),
            id = "other",
        )
        val engine = testEngine(flowSource = FlowSource { if (it == "other") other else null })
        val main = testFlow(
            begin(1, 2),
            block(
                2, "flow.flow_start", Port.OK to 3,
                params = mapOf(
                    "flowUri" to fixed(FlowUris.beginning("other", 1)),
                    "payload" to expr("[1, 2]"),
                    "stopWithParent" to fixed(true),
                ),
                outputs = mapOf("fiberUri" to "child"),
            ),
            logLine(3, "child {child}", 4),
            block(4, "date_time.delay", params = mapOf("duration" to fixed(10))),
        )
        engine.start(main)
        advanceTimeBy(1000)
        runCurrent()
        assertTrue(engine.isRunning("other"))
        assertEquals(listOf("got [1,2]"), engine.appended("other"))
        assertTrue(engine.appended().single().startsWith("child flowpilot://flow/other/fiber/"))
        advanceTimeBy(10_000)
        runCurrent()
        // the parent fiber stopped after its delay, so the child stopped with it
        assertFalse(engine.isRunning("flow-1"))
        assertFalse(engine.isRunning("other"))
    }

    @Test
    fun `flow start fails for unknown flows`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.flow_start", params = mapOf("flowUri" to fixed("flowpilot://flow/missing/beginning/1"))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertTrue(engine.log.entries(flow.id).any { it.level == LogLevel.FAILURE && it.message.startsWith("No such flow") })
    }

    @Test
    fun `flow stop without uri stops every fiber of the flow including the own one`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.fork", Port.OK to 3, Port.NEW to 5),
            block(3, "flow.flow_stop", Port.OK to 4),
            logLine(4, "not reached"),
            block(5, "date_time.delay", Port.OK to 6, params = mapOf("duration" to fixed(60))),
            logLine(6, "not reached either"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertFalse(engine.isRunning(flow.id))
        assertTrue(engine.appended().isEmpty())
    }

    @Test
    fun `android version checks the range`() = runTest {
        val engine = testEngine(EngineSettings(androidSdk = 36))
        fun check(id: Int, min: Int?, max: Int?, next: Int) = block(
            id, "general.android_version", Port.YES to next, Port.NO to next,
            params = buildMap {
                if (min != null) put("minimum", fixed(min))
                if (max != null) put("maximum", fixed(max))
            },
            outputs = mapOf("current" to "v$id"),
        )
        val flow = testFlow(
            begin(1, 2),
            block(2, "general.android_version", Port.YES to 3, Port.NO to 3, params = mapOf("minimum" to fixed(34), "maximum" to fixed(36)),
                outputs = mapOf("current" to "sdk")),
            block(3, "general.expression_decision", Port.YES to 4, params = mapOf("formula" to expr("sdk = 36"))),
            block(4, "general.android_version", Port.YES to 5, Port.NO to 6, params = mapOf("minimum" to fixed(37))),
            logLine(5, "yes"),
            block(6, "general.android_version", Port.YES to 7, params = mapOf("maximum" to fixed(36))),
            logLine(7, "no then yes"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("no then yes"), engine.appended())
    }

    @Test
    fun `array add, set and remove`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "general.array_add", Port.OK to 3, params = mapOf("value" to expr("\"a\"")), outputs = mapOf("array" to "arr")),
            block(3, "general.array_add", Port.OK to 4, params = mapOf("index" to fixed(0), "value" to expr("\"b\"")), outputs = mapOf("array" to "arr")),
            block(4, "general.array_set", Port.OK to 5, params = mapOf("index" to fixed(4), "value" to expr("9")), outputs = mapOf("array" to "arr")),
            block(5, "general.array_set", Port.OK to 6, params = mapOf("index" to fixed(-1), "value" to expr("8")), outputs = mapOf("array" to "arr")),
            logLine(6, "{arr}", 7),
            block(7, "general.array_remove", Port.OK to 8, outputs = mapOf("array" to "arr", "removed" to "x")),
            block(8, "general.array_remove", Port.OK to 9, params = mapOf("index" to fixed(99)), outputs = mapOf("array" to "arr", "removed" to "y")),
            logLine(9, "{arr} {x} {y = null}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("[\"b\",\"a\",null,null,8]", "[\"a\",null,null,8] b 1"), engine.appended())
    }

    @Test
    fun `destructuring assign`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "general.destructuring_assign", Port.OK to 3,
                params = mapOf("variables" to names("a", "", "c", "d"), "value" to expr("[1, 2, 3]"))),
            logLine(3, "{a} {c} {d = null}", 4),
            block(4, "general.destructuring_assign", params = mapOf("variables" to names("a"), "value" to expr("\"text\""))),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("1 3 1"), engine.appended())
        assertTrue(engine.log.entries(flow.id).any { it.level == LogLevel.FAILURE && it.message.startsWith("Value: must be an array") })
    }

    @Test
    fun `variables lists must not be expressions`() = runTest {
        val engine = testEngine()
        val flow = testFlow(begin(1, 2), block(2, "general.destructuring_assign", params = mapOf("variables" to expr("[a]"))))
        val issues = engine.compile(flow).issues
        assertTrue(issues.any { it.message == "Variables: cannot be an expression" })
    }

    @Test
    fun `dictionary put and remove with conversion type`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "general.dictionary_put", Port.OK to 3, params = mapOf("key" to fixed("n"), "value" to expr("5"), "conversion" to fixed("Int")),
                outputs = mapOf("dictionary" to "d")),
            block(3, "general.dictionary_put", Port.OK to 4, params = mapOf("key" to fixed("n"), "value" to expr("6")),
                outputs = mapOf("dictionary" to "d", "replaced" to "old")),
            block(4, "general.dictionary_put", Port.OK to 5, params = mapOf("key" to fixed("u"), "value" to expr("\"x\""), "conversion" to fixed("Uri")),
                outputs = mapOf("dictionary" to "d")),
            logLine(5, "{d} {old} {convType(d, \"n\") = null} {convType(d, \"u\")}", 6),
            block(6, "general.dictionary_remove", Port.OK to 7, params = mapOf("key" to fixed("u")), outputs = mapOf("dictionary" to "d", "removed" to "r")),
            logLine(7, "{d} {r}"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("{\"n\":6,\"u\":\"x\"} 5 1 Uri", "{\"n\":6} x"), engine.appended())
    }

    @Test
    fun `atomics are shared by fibers and kept until the flow is altered`() = runTest {
        val store = InMemoryAtomicStore()
        val engine = testEngine(atomicStore = store)
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.fork", Port.OK to 3, Port.NEW to 3),
            block(3, "concurrency.atomic_add_load", Port.OK to 4, params = mapOf("delta" to fixed(1)), outputs = mapOf("atomic" to "count")),
            logLine(4, "count {count}"),
        ).copy(modifiedAt = Instant.ofEpochSecond(100))
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("count 1", "count 2"), engine.appended().sorted())
        assertEquals(Value.of(2), store.load(flow.id, flow.atomicStamp, "count"))
        // a different flow version sees the values as cleared
        assertEquals(Value.Null, store.load(flow.id, 200_000, "count"))
    }

    @Test
    fun `atomic store, load, compare and store and clear all`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            setVar(2, "v", "\"first\"", 3),
            block(3, "concurrency.atomic_compare_store", Port.YES to 4, Port.NO to 99, outputs = mapOf("atomic" to "v")),
            setVar(4, "v", "\"second\"", 5),
            block(5, "concurrency.atomic_compare_store", Port.YES to 99, Port.NO to 6,
                params = mapOf("expected" to expr("\"other\"")), outputs = mapOf("atomic" to "v")),
            block(6, "concurrency.atomic_load", Port.OK to 7, outputs = mapOf("atomic" to "v")),
            logLine(7, "loaded {v}", 8),
            setVar(8, "v", "3", 9),
            block(9, "concurrency.atomic_store", Port.OK to 10, outputs = mapOf("atomic" to "v")),
            block(10, "concurrency.atomic_clear_all", Port.OK to 11),
            block(11, "concurrency.atomic_load", Port.OK to 12, outputs = mapOf("atomic" to "v")),
            logLine(12, "after clear {v = null}"),
            logLine(99, "wrong path"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("loaded first", "after clear 1"), engine.appended())
    }

    @Test
    fun `variables give and take pass values between fibers in order`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            // child: waits a second, so both sets are queued before it takes them
            block(2, "flow.fork", Port.OK to 3, Port.NEW to 19, outputs = mapOf("childFiberUri" to "taker")),
            block(19, "date_time.delay", Port.OK to 20, params = mapOf("duration" to fixed(1))),
            setVar(3, "a", "1", 4),
            setVar(4, "b", "\"x\"", 5),
            block(5, "concurrency.variables_give", Port.OK to 6,
                params = mapOf("takerBlock" to fixed(20), "takerFiberUri" to expr("taker"), "given" to names("a", "b"))),
            setVar(6, "a", "2", 7),
            block(7, "concurrency.variables_give",
                params = mapOf("takerBlock" to fixed(20), "takerFiberUri" to expr("taker"), "given" to names("a", "b"))),
            block(20, "concurrency.variables_take", Port.YES to 21, Port.NO to 30,
                params = mapOf("taken" to names("p", "q")), outputs = mapOf("giver" to "from")),
            // the queue belongs to the take block, so the loop returns to block 20
            logLine(21, "took {p} {q}", 20),
            logLine(30, "queue empty"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("took 1 x", "took 2 x", "queue empty"), engine.appended())
    }

    @Test
    fun `variables take waits when available`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "flow.fork", Port.OK to 3, Port.NEW to 10, outputs = mapOf("childFiberUri" to "taker")),
            block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(5))),
            setVar(4, "a", "42", 5),
            block(5, "concurrency.variables_give",
                params = mapOf("takerBlock" to fixed(10), "takerFiberUri" to expr("taker"), "given" to names("a"))),
            block(10, "concurrency.variables_take", Port.YES to 11, proceed = "when_available",
                params = mapOf("taken" to names("got")), outputs = mapOf("giver" to "from")),
            logLine(11, "got {got} from parent {from = runtime(\"fiberUri\")}"),
        )
        engine.start(flow)
        advanceTimeBy(4000)
        runCurrent()
        assertTrue(engine.fibers(flow.id).any { it.waiting && it.blockId == 10 })
        advanceUntilIdle()
        assertEquals(listOf("got 42 from parent 0"), engine.appended())
    }

    @Test
    fun `variables give to a stopped fiber does nothing`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "concurrency.variables_give", Port.OK to 3,
                params = mapOf("takerBlock" to fixed(5), "takerFiberUri" to fixed("flowpilot://flow/flow-1/fiber/999"))),
            logLine(3, "ok"),
            block(5, "concurrency.variables_take"),
        )
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("ok"), engine.appended())
    }

    @Test
    fun `block references to wrong blocks are warned about`() = runTest {
        val engine = testEngine()
        val flow = testFlow(
            begin(1, 2),
            block(2, "concurrency.variables_give", params = mapOf("takerBlock" to fixed(1))),
        )
        assertTrue(engine.compile(flow).issues.any { it.message == "Taker block: block 1 is not a Variables take?" })
    }

    @Test
    fun `runtime function knows fiber and flow uri`() = runTest {
        val engine = testEngine()
        val flow = testFlow(begin(1, 2), logLine(2, "{runtime(\"flowUri\")} {runtime(\"FIBERURI\") = runtime(\"fiberUri\")}"))
        engine.start(flow)
        advanceUntilIdle()
        assertEquals(listOf("flowpilot://flow/flow-1 1"), engine.appended())
    }
}
