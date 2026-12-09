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
) {
    val uri: String = FiberUris.of(flowId, id)
    var job: Job? = null
    var waiting: Boolean = false
    var stopReason: StopReason? = null
    val stopped = CompletableDeferred<Unit>()

    /** Steps in the current throttling window. */
    var windowStart: Long = 0
    var windowSteps: Int = 0
    var throttleLogged: Boolean = false

    fun info(): FiberInfo = FiberInfo(flowId, id, uri, parentId, blockId, waiting, HashMap(variables))
}

/** Expression environment of a fiber during one block execution. */
internal class FiberEnvironment(
    private val fiber: Fiber,
    override val now: Double,
    override val zone: ZoneId,
    override val locale: Locale,
) : Environment {
    override fun variable(name: String): Value = fiber.variables[name] ?: Value.Null
}
