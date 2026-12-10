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

    /**
     * Names of a [ParamType.VARIABLES] argument in order; null marks a skipped (empty) position.
     */
    fun variableNames(id: String): List<String?>

    /** Block number of a [ParamType.BLOCK] argument, or null if none chosen. */
    fun blockRef(id: String): Int?

    /**
     * Value of an input argument of another block of this flow, evaluated in this fiber
     * (Go to reads the values of the Label blocks).
     */
    fun paramOf(other: Block, id: String): Value

    /** Assigns an output to the variable chosen in the block editor; ignored if none chosen. */
    fun setOutput(id: String, value: Value)

    /** Current value of the variable chosen for output [id]; [Value.Null] if none chosen or unset. */
    fun outputValue(id: String): Value

    /** True if the block editor assigned a variable to output [id]. */
    fun hasOutput(id: String): Boolean

    /** Reads a variable of this fiber by name. */
    fun readVariable(name: String): Value

    /** Assigns a variable of this fiber by name. */
    fun writeVariable(name: String, value: Value)

    /** Per-fiber state of this block (e.g. the For each position); [Value.Null] when unset. */
    var state: Value

    fun log(message: String, level: LogLevel = LogLevel.INFO)

    /** Current time of the engine clock in milliseconds (virtual time in tests). */
    fun currentTimeMillis(): Long

    /**
     * Marks the fiber as waiting while [action] runs, e.g. until the user answers a dialog.
     * Stopping the fiber cancels [action].
     */
    suspend fun <T> waitFor(action: suspend () -> T): T

    /**
     * Runs [action] once when this fiber stops (e.g. removes the notification it shows).
     * An action registered earlier under the same [key] is replaced.
     */
    fun onFiberStop(key: String, action: () -> Unit)

    /** Forgets the stop action registered under [key]. */
    fun removeOnFiberStop(key: String)

    /** Suspends this fiber; [exact] and [wakeUp] select the alarm type on Android. */
    suspend fun sleep(seconds: Double, exact: Boolean = false, wakeUp: Boolean = false)

    /**
     * Starts a child fiber at the target of [port] with a deep copy of this fiber's variables.
     * [childOutputs] are assigned in the child only (e.g. the parent fiber URI).
     * @return the child's fiber URI.
     */
    fun fork(port: Port, stopWithParent: Boolean, childOutputs: Map<String, Value> = emptyMap()): String

    /**
     * Subroutine: runs the path of [port] in a new fiber that stops with this one, waits until it
     * has stopped and copies the [returned] variables back. Survives a resume: a subroutine fiber
     * that is still running is awaited instead of started again.
     */
    suspend fun runSubroutine(port: Port, returned: List<String>)

    /** Continues this fiber at block [blockId] instead of the port returned by execute (Go to). */
    fun jumpTo(blockId: Int)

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

    /**
     * Starts a flow at the beginning named by [beginningUri] (see [FlowUris]); this flow or
     * another stored one. @return the URI of the new fiber.
     */
    suspend fun startFlow(beginningUri: String, payload: Value, stopWithParent: Boolean): String

    /**
     * Stops all fibers of the flow with [flowUri]; null or this flow's URI also stops the
     * current fiber at this block.
     */
    suspend fun stopFlow(flowUri: String?)

    /** Atomic variables of this flow (Concurrency blocks); kept until the flow is altered. */
    val atomics: AtomicVariables

    /**
     * Variables give: queues [values] for the fiber [takerUri] waiting at Variables take block
     * [takerBlockId]. Does nothing if that fiber has stopped; fails if its queue is full.
     */
    fun giveVariables(takerUri: String, takerBlockId: Int, values: List<Value>)

    /**
     * Variables take: takes the oldest set of values given to this fiber at this block.
     * With [wait] the fiber pauses until a set arrives; otherwise null when the queue is empty.
     */
    suspend fun takeVariables(wait: Boolean): GivenVariables?
}

/** A set of values given by Variables give, with the URI of the giving fiber. */
data class GivenVariables(val giverUri: String, val values: List<Value>)

/** Atomic variables of one flow (as seen by a block). */
interface AtomicVariables {
    fun load(name: String): Value
    fun store(name: String, value: Value)
    fun clearAll()
}
