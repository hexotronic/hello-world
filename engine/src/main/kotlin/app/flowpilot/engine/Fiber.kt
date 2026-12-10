package app.flowpilot.engine

import app.flowpilot.expression.Environment
import app.flowpilot.expression.Value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import java.time.ZoneId
import java.util.Locale

/** Armed Failure catch of a fiber. */
internal data class CatchState(val blockId: Int, val retryLimit: Int, var retryCount: Int = 0)

/** Mutable runtime state of one fiber. Only touched on the engine thread. */
internal class Fiber(
    val flowId: String,
    val id: Long,
    val parentId: Long?,
    val stopWithParent: Boolean,
    var blockId: Int,
    val variables: MutableMap<String, Value>,
    val blockState: MutableMap<Int, Value>,
    var catchState: CatchState?,
    val startPayload: Value,
    /** Flow beginning this fiber descends from (for "Allow parallel launches"). */
    val originBlockId: Int,
) {
    val uri: String = FiberUris.of(flowId, id)
    var job: Job? = null
    var waiting: Boolean = false
    var stopReason: StopReason? = null
    val stopped = CompletableDeferred<Unit>()

    /** Debugger: completed to let a paused fiber execute its current block. */
    var gate: CompletableDeferred<Unit>? = null
    val paused: Boolean get() = gate != null

    /** Debugger: halt again before the next block (single step). */
    var pauseNext: Boolean = false

    /** Fibers started by Flow start with "Stop with parent" (any flow); stopped with this one. */
    val linkedChildren = ArrayList<String>()

    /** Variables take: queued value sets per take block number. */
    val takeQueues = HashMap<Int, ArrayDeque<GivenVariables>>()

    /** Completed when a value set is given while this fiber waits at Variables take. */
    var takeSignal: CompletableDeferred<Unit>? = null

    /** Run when the fiber stops (BlockContext.onFiberStop); not persisted. */
    val stopActions = LinkedHashMap<String, () -> Unit>()

    /** Steps in the current throttling window. */
    var windowStart: Long = 0
    var windowSteps: Int = 0
    var throttleLogged: Boolean = false

    fun info(): FiberInfo = FiberInfo(flowId, id, uri, parentId, blockId, waiting, HashMap(variables), paused, originBlockId)
}

/** Expression environment of a fiber during one block execution. */
internal class FiberEnvironment(
    private val fiber: Fiber,
    override val now: Double,
    override val zone: ZoneId,
    override val locale: Locale,
) : Environment {
    override fun variable(name: String): Value = fiber.variables[name] ?: Value.Null

    override fun runtime(name: String): Value = when (name) {
        "fiberuri" -> Value.Text(fiber.uri)
        "flowuri" -> Value.Text(FlowUris.flow(fiber.flowId))
        else -> Value.Null
    }
}
