package app.flowpilot.engine

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import java.time.ZoneId
import java.util.Locale

/** Engine clock following the virtual time of the test scheduler, starting 2026-12-09T20:00:00Z. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TestClock(private val scheduler: TestCoroutineScheduler) : EngineClock {
    override fun nowMillis(): Long = 1_796_846_400_000L + scheduler.currentTime
}

/**
 * Engine on the test scheduler. Its scope is not a background scope, so advanceUntilIdle() also
 * runs the engine's delayed work; it is cancelled together with the test.
 */
fun TestScope.testEngine(
    settings: EngineSettings = EngineSettings(zone = ZoneId.of("UTC"), locale = Locale.US),
    registry: BlockRegistry = BlockRegistry.standard(),
    flowSource: FlowSource = FlowSource.NONE,
    atomicStore: AtomicStore = InMemoryAtomicStore(),
): FlowEngine {
    val scope = CoroutineScope(SupervisorJob())
    backgroundScope.coroutineContext.job.invokeOnCompletion { scope.cancel() }
    return FlowEngine(
        registry = registry,
        parentScope = scope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = TestClock(testScheduler),
        settings = settings,
        flowSource = flowSource,
        atomicStore = atomicStore,
    )
}

fun expr(source: String): ParamValue = ParamValue.Expr(source)
fun fixed(text: String): ParamValue = ParamValue.Fixed.text(text)
fun fixed(number: Number): ParamValue = ParamValue.Fixed.number(number)
fun fixed(value: Boolean): ParamValue = ParamValue.Fixed.bool(value)

fun block(
    id: Int,
    type: String,
    vararg exits: Pair<Port, Int>,
    params: Map<String, ParamValue> = emptyMap(),
    outputs: Map<String, String> = emptyMap(),
    proceed: String? = null,
) = Block(id = id, type = type, params = params, outputs = outputs, exits = exits.toMap(), proceed = proceed)

fun testFlow(vararg blocks: Block, id: String = "flow-1") = Flow(id = id, title = "Test", blocks = blocks.toList())

fun begin(id: Int, next: Int?, parallel: Boolean = false) = block(
    id, "flow.flow_beginning", *listOfNotNull(next?.let { Port.GO to it }).toTypedArray(),
    params = if (parallel) mapOf("parallelLaunch" to ParamValue.Fixed.bool(true)) else emptyMap(),
)

fun setVar(id: Int, name: String, value: String, next: Int? = null) = block(
    id, "general.variable_set", *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
    params = mapOf("value" to expr(value)), outputs = mapOf("variable" to name),
)

fun logLine(id: Int, message: String, next: Int? = null) = block(
    id, "flow.log_append", *listOfNotNull(next?.let { Port.OK to it }).toTypedArray(),
    params = mapOf("message" to fixed(message)),
)

/** Messages written by Log append blocks of a flow, oldest first. */
fun FlowEngine.appended(flowId: String = "flow-1"): List<String> =
    log.entries(flowId).filter {
        it.level == LogLevel.INFO && !it.entered && !it.message.startsWith("Fiber ") && !it.message.startsWith("Resumed after") && !it.message.startsWith("Stopped")
    }
        .map { it.message }
