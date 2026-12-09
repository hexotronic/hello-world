package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port

/** What a block sees while it executes. Only valid during [BlockDefinition.execute]. */
interface BlockContext {
    val flow: Flow
    val block: Block
    val fiberUri: String

    /** Resolved proceed mode id (the block's setting or the definition's default). */
    val proceed: String

    val settings: EngineSettings

    /**
     * Value of an input argument: the expression result (fx on), the fixed value (fx off, text
     * templates expanded) or the default of the [ParamSpec]. Evaluated on every call, so
     * conditions like For each's "Until" see variables assigned earlier in the same execution.
     */
    fun param(id: String): Value

    /** True if the flow sets the argument (fixed value or expression), regardless of its value. */
    fun isParamSet(id: String): Boolean

    /** Assigns an output to the variable chosen in the block editor; ignored if none chosen. */
    fun setOutput(id: String, value: Value)

    /** Per-fiber state of this block (e.g. the For each position); [Value.Null] when unset. */
    var state: Value

    fun log(message: String, level: LogLevel = LogLevel.INFO)

    /** Suspends this fiber; [exact] and [wakeUp] select the alarm type on Android. */
    suspend fun sleep(seconds: Double, exact: Boolean = false, wakeUp: Boolean = false)

    /**
     * Starts a child fiber at the target of [port] with a deep copy of this fiber's variables.
     * [childOutputs] are assigned in the child only (e.g. the parent fiber URI).
     * @return the child's fiber URI.
     */
    fun fork(port: Port, stopWithParent: Boolean, childOutputs: Map<String, Value> = emptyMap()): String

    /** Stops the fiber with [uri]; null or the own URI stops this fiber after the block. */
    fun stopFiber(uri: String?)

    /** True if no running fiber has this URI (null counts as stopped). */
    fun isFiberStopped(uri: String?): Boolean

    /** Suspends until the fiber with [uri] has stopped. */
    suspend fun awaitFiberStopped(uri: String)

    /** Arms the failure handler of this fiber with this block as catcher (Failure catch). */
    fun armFailureCatch(retryLimit: Int)

    /** Payload passed to [FlowEngine.start] (Flow beginning output). */
    val startPayload: Value
}
