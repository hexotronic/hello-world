package app.flowpilot.engine

import app.flowpilot.expression.ExpressionException
import app.flowpilot.expression.Value
import app.flowpilot.expression.deepCopy
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowIssue
import app.flowpilot.model.FlowValidator
import app.flowpilot.model.Port
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Thrown by [FlowEngine.start] when a flow cannot be started; [issues] holds the reasons. */
class FlowStartException(message: String, val issues: List<FlowIssue> = emptyList()) : Exception(message)

/**
 * Executes flows. All flow state is confined to one engine thread
 * (`dispatcher.limitedParallelism(1)`), so blocks never run concurrently and variables need no
 * locking; blocks that do slow work switch to another dispatcher inside [BlockDefinition.execute].
 *
 * Semantics follow Automate (RESEARCH.md §1): every fiber has its own variables; Fork copies them;
 * a failure stops the fiber unless a Failure catch was passed before.
 *
 * Debugging (FlowPilot addition, RESEARCH.md §12): per flow, breakpoints and a step mode halt
 * fibers *before* they execute a block; [step] runs one block, [resumeDebug] runs on.
 */
class FlowEngine(
    private val registry: BlockRegistry,
    parentScope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: EngineClock = EngineClock.SYSTEM,
    private val timer: EngineTimer = EngineTimer.COROUTINE,
    settings: EngineSettings = EngineSettings(),
    private val flowSource: FlowSource = FlowSource.NONE,
    private val atomicStore: AtomicStore = InMemoryAtomicStore(),
) {
    @Volatile
    var settings: EngineSettings = settings

    private val engineDispatcher = dispatcher.limitedParallelism(1)

    private val crashHandler = CoroutineExceptionHandler { _, e ->
        log.add(LogEntry(clock.nowMillis(), LogLevel.FAILURE, "", null, null, "Engine error: $e"))
    }

    private val scope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + engineDispatcher + crashHandler,
    )

    private class FlowRun(val compiled: CompiledFlow) {
        val flow: Flow get() = compiled.flow
        val fibers = LinkedHashMap<Long, Fiber>()
    }

    private val runs = LinkedHashMap<String, FlowRun>()
    private var nextFiberId = 1L

    /** Debugger settings per flow; they outlive single runs. */
    private class DebugState {
        var stepping = false
        var breakpoints: Set<Int> = emptySet()
    }

    private val debug = HashMap<String, DebugState>()

    private val _events = MutableSharedFlow<EngineEvent>(
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Everything that happens, for the runtime view and debugger. Never suspends the engine. */
    val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    private val _running = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Running flows: flow id → number of fibers. */
    val running: StateFlow<Map<String, Int>> = _running.asStateFlow()

    val log = EngineLog(settings.logCapacity)

    /** Checks a flow against the registry without running it. */
    fun compile(flow: Flow): CompiledFlow = CompiledFlow(flow, registry)

    fun isRunning(flowId: String): Boolean = running.value.containsKey(flowId)

    /**
     * Starts a new fiber at a Flow beginning block ([beginningBlockId] or the lowest numbered one).
     * @return the URI of the new fiber.
     */
    suspend fun start(flow: Flow, beginningBlockId: Int? = null, payload: Value = Value.Null): String =
        withContext(engineDispatcher) { startInternal(flow, beginningBlockId, payload) }

    /** Clears the atomic variables of a flow (e.g. when it is deleted). */
    suspend fun clearAtomics(flowId: String) = withContext(engineDispatcher) { atomicStore.clear(flowId) }

    /** Runs on the engine thread; used by [start] and the Flow start block. */
    private fun startInternal(flow: Flow, beginningBlockId: Int?, payload: Value): String {
        // resolve the beginning first, so that a bad request leaves no empty run behind
        val beginning = if (beginningBlockId != null) {
            flow.block(beginningBlockId)?.takeIf { it.type == FlowValidator.FLOW_BEGINNING_TYPE }
                ?: throw FlowStartException("Block $beginningBlockId is not a Flow beginning")
        } else {
            flow.blocksOfType(FlowValidator.FLOW_BEGINNING_TYPE).minByOrNull { it.id }
                ?: throw FlowStartException("Flow has no Flow beginning block")
        }
        val run = runFor(flow)
        if (!run.compiled.parallelLaunch(beginning) && run.fibers.values.any { it.originBlockId == beginning.id }) {
            // same meaning as Automate's refusal (RESEARCH §12.6), worded for FlowPilot
            throw FlowStartException("Already running from block ${beginning.id}; parallel launches are disabled for this block")
        }
        val fiber = Fiber(
            flowId = flow.id,
            id = nextFiberId++,
            parentId = null,
            stopWithParent = false,
            blockId = beginning.id,
            variables = HashMap(),
            blockState = HashMap(),
            catchState = null,
            startPayload = payload.deepCopy(),
            originBlockId = beginning.id,
        )
        launchFiber(run, fiber)
        return fiber.uri
    }

    /** Stops all fibers of a flow. */
    suspend fun stop(flowId: String) = withContext(engineDispatcher) {
        runs[flowId]?.fibers?.values?.toList()?.forEach { stopFiberInternal(it, StopReason.ByUser) }
        Unit
    }

    suspend fun stopAll() = withContext(engineDispatcher) {
        runs.keys.toList().forEach { id -> runs[id]?.fibers?.values?.toList()?.forEach { stopFiberInternal(it, StopReason.ByUser) } }
    }

    /** Stops one fiber by URI; returns false if no such fiber runs. */
    suspend fun stopFiber(uri: String): Boolean = withContext(engineDispatcher) {
        val fiber = findFiber(uri) ?: return@withContext false
        stopFiberInternal(fiber, StopReason.ByUser)
        true
    }

    suspend fun fibers(flowId: String): List<FiberInfo> = withContext(engineDispatcher) {
        runs[flowId]?.fibers?.values?.map { it.info() } ?: emptyList()
    }

    /** Suspends until the flow has no running fiber. */
    suspend fun awaitStopped(flowId: String) {
        running.first { flowId !in it }
    }

    /** Persistable state of all fibers of a flow (see [resume]). */
    suspend fun snapshot(flowId: String): List<FiberSnapshot> = withContext(engineDispatcher) {
        runs[flowId]?.fibers?.values?.map { f ->
            FiberSnapshot(
                fiberId = f.id,
                parentId = f.parentId,
                stopWithParent = f.stopWithParent,
                blockId = f.blockId,
                variables = f.variables.mapValues { it.value.deepCopy() },
                blockState = f.blockState.mapValues { it.value.deepCopy() },
                catchBlockId = f.catchState?.blockId,
                catchRetryLimit = f.catchState?.retryLimit ?: 0,
                catchRetryCount = f.catchState?.retryCount ?: 0,
                startPayload = f.startPayload,
                originBlockId = f.originBlockId,
            )
        } ?: emptyList()
    }

    /**
     * Restarts fibers from snapshots, e.g. after the process was killed while they waited.
     * Each fiber re-enters the block it was in.
     */
    suspend fun resume(flow: Flow, snapshots: List<FiberSnapshot>) = withContext(engineDispatcher) {
        if (snapshots.isEmpty()) return@withContext
        if (runs.containsKey(flow.id)) throw FlowStartException("Flow '${flow.title}' is already running")
        val run = runFor(flow)
        for (s in snapshots.sortedBy { it.fiberId }) {
            if (flow.block(s.blockId) == null) {
                logLine(flow.id, s.fiberId, s.blockId, LogLevel.WARNING, "Not resumed: block ${s.blockId} no longer exists")
                continue
            }
            nextFiberId = maxOf(nextFiberId, s.fiberId + 1)
            val fiber = Fiber(
                flowId = flow.id,
                id = s.fiberId,
                parentId = s.parentId,
                stopWithParent = s.stopWithParent,
                blockId = s.blockId,
                variables = HashMap(s.variables),
                blockState = HashMap(s.blockState),
                catchState = s.catchBlockId?.let { CatchState(it, s.catchRetryLimit, s.catchRetryCount) },
                startPayload = s.startPayload,
                originBlockId = s.originBlockId,
            )
            launchFiber(run, fiber, resumed = true)
        }
        if (run.fibers.isEmpty()) {
            runs.remove(flow.id)
            updateRunning()
        }
    }

    /** Flows with at least one fiber, with the flow version they run. */
    suspend fun runningFlows(): List<Flow> = withContext(engineDispatcher) { runs.values.map { it.flow } }

    // ------------------------------------------------------------------ debugger

    /** Fibers of [flowId] halt before every block when [enabled]; disabling lets them run on. */
    suspend fun setStepMode(flowId: String, enabled: Boolean) = withContext(engineDispatcher) {
        debugFor(flowId).stepping = enabled
        if (!enabled) releaseAll(flowId)
    }

    suspend fun isStepMode(flowId: String): Boolean = withContext(engineDispatcher) { debug[flowId]?.stepping == true }

    /** Fibers halt before executing any of [blockIds]. */
    suspend fun setBreakpoints(flowId: String, blockIds: Set<Int>) = withContext(engineDispatcher) {
        debugFor(flowId).breakpoints = blockIds.toSet()
    }

    suspend fun breakpoints(flowId: String): Set<Int> = withContext(engineDispatcher) { debug[flowId]?.breakpoints.orEmpty() }

    /** Lets a paused fiber execute one block; it halts again before the next one. */
    suspend fun step(fiberUri: String): Boolean = withContext(engineDispatcher) {
        val fiber = findFiber(fiberUri) ?: return@withContext false
        val gate = fiber.gate ?: return@withContext false
        fiber.pauseNext = true
        gate.complete(Unit)
        true
    }

    /** Ends step mode for [flowId] and lets all paused fibers run on (until the next breakpoint). */
    suspend fun resumeDebug(flowId: String) = setStepMode(flowId, false)

    private fun debugFor(flowId: String) = debug.getOrPut(flowId) { DebugState() }

    private fun releaseAll(flowId: String) {
        runs[flowId]?.fibers?.values?.forEach { f ->
            f.pauseNext = false
            f.gate?.complete(Unit)
        }
    }

    /** Halts [fiber] before its current block if the debugger asks for it. */
    private suspend fun debugGate(fiber: Fiber) {
        val state = debug[fiber.flowId]
        val single = fiber.pauseNext
        fiber.pauseNext = false
        val halt = single || (state != null && (state.stepping || fiber.blockId in state.breakpoints))
        if (!halt) return
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        fiber.gate = gate
        emit(EngineEvent.FiberPaused(fiber.flowId, fiber.id, fiber.blockId))
        logLine(fiber.flowId, fiber.id, fiber.blockId, LogLevel.DEBUG, "Paused")
        try {
            gate.await()
        } finally {
            fiber.gate = null
            emit(EngineEvent.FiberResumed(fiber.flowId, fiber.id, fiber.blockId))
        }
    }

    // ------------------------------------------------------------------ internals

    private fun runFor(flow: Flow): FlowRun {
        runs[flow.id]?.let { existing ->
            if (existing.flow != flow) {
                throw FlowStartException("Flow '${flow.title}' is running with an older version; stop it first")
            }
            return existing
        }
        val compiled = compile(flow)
        if (compiled.hasErrors) {
            val errors = compiled.issues.filter { it.severity == FlowIssue.Severity.ERROR }
            throw FlowStartException(
                "Flow '${flow.title}' has errors: " + errors.joinToString("; ") { i ->
                    (i.blockId?.let { "block $it: " } ?: "") + i.message
                },
                compiled.issues,
            )
        }
        val run = FlowRun(compiled)
        runs[flow.id] = run
        emit(EngineEvent.FlowStarted(flow.id))
        return run
    }

    private fun launchFiber(run: FlowRun, fiber: Fiber, resumed: Boolean = false) {
        run.fibers[fiber.id] = fiber
        updateRunning()
        emit(EngineEvent.FiberStarted(fiber.flowId, fiber.id, fiber.parentId, fiber.blockId))
        if (resumed) logLine(fiber.flowId, fiber.id, fiber.blockId, LogLevel.INFO, "Resumed after app restart")
        val job = scope.launch { runFiber(run, fiber) }
        fiber.job = job
        job.invokeOnCompletion { cause ->
            if (fiber.stopReason == null) {
                fiber.stopReason = when (cause) {
                    null -> StopReason.Completed
                    is CancellationException -> StopReason.ByUser
                    else -> StopReason.ByFailure("Internal", cause.toString())
                }
            }
            finishFiber(run, fiber)
        }
    }

    private suspend fun runFiber(run: FlowRun, fiber: Fiber) {
        while (true) {
            debugGate(fiber)
            val next = step(run, fiber) ?: break
            fiber.blockId = next
            throttle(fiber)
        }
    }

    /** Executes the current block; returns the next block id or null when the fiber ends. */
    private suspend fun step(run: FlowRun, fiber: Fiber): Int? {
        val blockId = fiber.blockId
        val block = run.flow.block(blockId)
            ?: return failure(run, fiber, blockId, "MissingBlock", "Block $blockId does not exist")
        val def = registry[block.type]
            ?: return failure(run, fiber, blockId, "UnknownBlock", "Unknown block type '${block.type}'")
        emit(EngineEvent.BlockEntered(fiber.flowId, fiber.id, blockId))
        if (settings.logBlockEntries) logLine(fiber.flowId, fiber.id, blockId, LogLevel.INFO, def.displayName, entered = true)
        val ctx = Ctx(run, fiber, block, def, clock.nowMillis() / 1000.0)
        val port = try {
            def.execute(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BlockFailure) {
            return failure(run, fiber, blockId, e.type, e.message ?: e.type)
        } catch (e: ExpressionException) {
            return failure(run, fiber, blockId, "ExpressionError", e.message ?: "Expression error")
        } catch (e: Exception) {
            return failure(run, fiber, blockId, e::class.simpleName ?: "Exception", e.message ?: e.toString())
        }
        if (ctx.stopSelf) {
            fiber.stopReason = StopReason.Completed
            return null
        }
        ctx.jumpTarget?.let { return it }
        if (port !in def.ports) {
            return failure(run, fiber, blockId, "Internal", "${def.displayName} returned undeclared port '${port.id}'")
        }
        return block.exits[port]
    }

    /**
     * Handles a block failure: proceeds through the FAIL port of the armed Failure catch, or stops
     * the fiber. A retry limit of 0 or less means unlimited. A Failure catch with an unconnected
     * FAIL dot stops catching, so the fiber stops by failure (Automate doc, RESEARCH §12.7).
     */
    private fun failure(run: FlowRun, fiber: Fiber, blockId: Int, type: String, message: String): Int? {
        val armed = fiber.catchState
        val catchBlock = armed?.let { run.flow.block(it.blockId) }?.takeIf { it.exits[Port.FAIL] != null }
        if (armed != null && catchBlock != null && (armed.retryLimit <= 0 || armed.retryCount < armed.retryLimit)) {
            armed.retryCount++
            fun out(id: String, value: Value) {
                val name = catchBlock.outputVariable(id) ?: return
                fiber.variables[name] = value
                emit(EngineEvent.VariableChanged(fiber.flowId, fiber.id, name, value))
            }
            out("retryCount", Value.of(armed.retryCount))
            out("failureBlockId", Value.of(blockId))
            out("failureType", Value.Text(type))
            out("failureMessage", Value.Text(message))
            logLine(fiber.flowId, fiber.id, blockId, LogLevel.WARNING, "Failure caught by block ${catchBlock.id}: $message")
            return catchBlock.exits[Port.FAIL]
        }
        logLine(fiber.flowId, fiber.id, blockId, LogLevel.FAILURE, message)
        fiber.stopReason = StopReason.ByFailure(type, message)
        return null
    }

    private suspend fun throttle(fiber: Fiber) {
        val now = clock.nowMillis()
        if (now - fiber.windowStart >= 1000 || now < fiber.windowStart) {
            fiber.windowStart = now
            fiber.windowSteps = 0
        }
        fiber.windowSteps++
        if (fiber.windowSteps > settings.maxStepsPerSecond) {
            if (!fiber.throttleLogged) {
                fiber.throttleLogged = true
                logLine(
                    fiber.flowId, fiber.id, fiber.blockId, LogLevel.WARNING,
                    "Throttled: more than ${settings.maxStepsPerSecond} blocks per second",
                )
            }
            delay((1000 - (now - fiber.windowStart)).coerceAtLeast(1))
        } else {
            yield()
        }
    }

    private fun finishFiber(run: FlowRun, fiber: Fiber) {
        if (run.fibers.remove(fiber.id) == null) return
        val reason = fiber.stopReason ?: StopReason.Completed
        val (level, text) = when (reason) {
            StopReason.Completed -> LogLevel.INFO to "Fiber stopped"
            StopReason.ByUser -> LogLevel.INFO to "Stopped by user"
            is StopReason.ByFiber -> LogLevel.INFO to "Stopped by fiber ${FiberUris.parse(reason.stopperUri)?.second ?: reason.stopperUri}"
            StopReason.WithParent -> LogLevel.INFO to "Stopped with parent"
            is StopReason.ByFailure -> LogLevel.FAILURE to "Stopped by failure"
        }
        logLine(fiber.flowId, fiber.id, fiber.blockId, level, text)
        emit(EngineEvent.FiberStopped(fiber.flowId, fiber.id, fiber.blockId, reason))
        fiber.stopped.complete(Unit)
        val actions = fiber.stopActions.values.toList()
        fiber.stopActions.clear()
        for (action in actions) {
            try {
                action()
            } catch (e: Exception) {
                logLine(fiber.flowId, fiber.id, fiber.blockId, LogLevel.WARNING, "Cleanup failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        run.fibers.values.filter { it.parentId == fiber.id && it.stopWithParent }
            .forEach { stopFiberInternal(it, StopReason.WithParent) }
        fiber.linkedChildren.mapNotNull(::findFiber).forEach { stopFiberInternal(it, StopReason.WithParent) }
        if (run.fibers.isEmpty() && runs[run.flow.id] === run) {
            runs.remove(run.flow.id)
            emit(EngineEvent.FlowStopped(run.flow.id))
        }
        updateRunning()
    }

    private fun stopFiberInternal(fiber: Fiber, reason: StopReason) {
        if (fiber.stopReason == null) fiber.stopReason = reason
        fiber.job?.cancel()
    }

    private fun findFiber(uri: String): Fiber? {
        val (flowId, fiberId) = FiberUris.parse(uri) ?: return null
        return runs[flowId]?.fibers?.get(fiberId)
    }

    private fun updateRunning() {
        _running.value = runs.mapValues { it.value.fibers.size }.filterValues { it > 0 }
    }

    private fun emit(event: EngineEvent) {
        _events.tryEmit(event)
    }

    private fun logLine(
        flowId: String,
        fiberId: Long?,
        blockId: Int?,
        level: LogLevel,
        message: String,
        entered: Boolean = false,
    ) {
        if (level < settings.logLevel) return
        val entry = LogEntry(clock.nowMillis(), level, flowId, fiberId, blockId, message, entered)
        log.add(entry)
        emit(EngineEvent.Logged(flowId, entry))
    }

    private inner class Ctx(
        private val run: FlowRun,
        private val fiber: Fiber,
        override val block: Block,
        private val def: BlockDefinition,
        nowSeconds: Double,
    ) : BlockContext {
        private val env = FiberEnvironment(fiber, nowSeconds, settings.zone, settings.locale)
        var stopSelf = false
            private set

        /** Set by Go to: the block to continue with. */
        var jumpTarget: Int? = null
            private set

        override val flow: Flow get() = run.flow
        override val fiberUri: String get() = fiber.uri
        override val proceed: String =
            block.proceed ?: def.proceedModes.firstOrNull()?.id ?: ProceedMode.IMMEDIATELY.id
        override val settings: EngineSettings get() = this@FlowEngine.settings
        override val startPayload: Value get() = fiber.startPayload

        override fun param(id: String): Value {
            val spec = def.params.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("${def.typeId} has no input argument '$id'")
            return when (val p = run.compiled.param(block, spec)) {
                is CompiledParam.Constant -> p.value.deepCopy()
                is CompiledParam.Dynamic -> p.expression.evaluate(env)
                is CompiledParam.Invalid -> throw BlockFailure("${spec.label}: ${p.message}", "ExpressionError")
            }
        }

        override fun isParamSet(id: String): Boolean = run.compiled.isSet(block, id)

        override fun variableNames(id: String): List<String?> = run.compiled.variableNames(block, id)

        override fun blockRef(id: String): Int? = run.compiled.blockRef(block, id)

        override fun paramOf(other: Block, id: String): Value {
            val otherDef = registry[other.type] ?: throw IllegalArgumentException("Unknown block type '${other.type}'")
            val spec = otherDef.params.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("${otherDef.typeId} has no input argument '$id'")
            return when (val p = run.compiled.param(other, spec)) {
                is CompiledParam.Constant -> p.value.deepCopy()
                is CompiledParam.Dynamic -> p.expression.evaluate(env)
                is CompiledParam.Invalid -> throw BlockFailure("Block ${other.id}, ${spec.label}: ${p.message}", "ExpressionError")
            }
        }

        override fun setOutput(id: String, value: Value) {
            val name = block.outputVariable(id) ?: return
            writeVariable(name, value)
        }

        override fun outputValue(id: String): Value = block.outputVariable(id)?.let(::readVariable) ?: Value.Null

        override fun hasOutput(id: String): Boolean = block.outputVariable(id) != null

        override fun readVariable(name: String): Value = fiber.variables[name] ?: Value.Null

        override fun writeVariable(name: String, value: Value) {
            fiber.variables[name] = value
            emit(EngineEvent.VariableChanged(fiber.flowId, fiber.id, name, value))
        }

        override var state: Value
            get() = fiber.blockState[block.id] ?: Value.Null
            set(value) {
                if (value === Value.Null) fiber.blockState.remove(block.id) else fiber.blockState[block.id] = value
            }

        override fun log(message: String, level: LogLevel) = logLine(fiber.flowId, fiber.id, block.id, level, message)

        override fun currentTimeMillis(): Long = clock.nowMillis()

        override suspend fun <T> waitFor(action: suspend () -> T): T = waiting(action)

        override fun onFiberStop(key: String, action: () -> Unit) {
            fiber.stopActions[key] = action
        }

        override fun removeOnFiberStop(key: String) {
            fiber.stopActions.remove(key)
        }

        private suspend fun <T> waiting(action: suspend () -> T): T {
            fiber.waiting = true
            emit(EngineEvent.FiberWaiting(fiber.flowId, fiber.id, block.id))
            try {
                return action()
            } finally {
                fiber.waiting = false
                emit(EngineEvent.FiberResumed(fiber.flowId, fiber.id, block.id))
            }
        }

        override suspend fun sleep(seconds: Double, exact: Boolean, wakeUp: Boolean) {
            if (!(seconds > 0)) return
            val millis = if (seconds * 1000 >= Long.MAX_VALUE) Long.MAX_VALUE else (seconds * 1000).toLong().coerceAtLeast(1)
            waiting { timer.sleep(millis, exact, wakeUp) }
        }

        private fun childFiber(target: Int, stopWithParent: Boolean): Fiber = Fiber(
            flowId = fiber.flowId,
            id = nextFiberId++,
            parentId = fiber.id,
            stopWithParent = stopWithParent,
            blockId = target,
            variables = HashMap<String, Value>(fiber.variables.size).also { copy ->
                fiber.variables.forEach { (k, v) -> copy[k] = v.deepCopy() }
            },
            blockState = HashMap<Int, Value>().also { copy ->
                fiber.blockState.forEach { (k, v) -> copy[k] = v.deepCopy() }
            },
            catchState = null, // only failures of the current fiber are caught (Automate doc)
            startPayload = fiber.startPayload,
            originBlockId = fiber.originBlockId,
        )

        override fun fork(port: Port, stopWithParent: Boolean, childOutputs: Map<String, Value>): String {
            val target = block.exits[port] ?: return FiberUris.of(fiber.flowId, nextFiberId++)
            val child = childFiber(target, stopWithParent)
            for ((outputId, value) in childOutputs) {
                block.outputVariable(outputId)?.let { child.variables[it] = value }
            }
            launchFiber(run, child)
            return child.uri
        }

        override suspend fun runSubroutine(port: Port, returned: List<String>) {
            // after a resume the block state still names a running subroutine fiber
            val resumed = (state as? Value.Text)?.value?.let(::findFiber)
            val child = resumed ?: run {
                val target = block.exits[port] ?: return
                childFiber(target, stopWithParent = true).also {
                    state = Value.Text(it.uri)
                    launchFiber(run, it)
                }
            }
            waiting { child.stopped.await() }
            state = Value.Null
            for (name in returned) writeVariable(name, child.variables[name] ?: Value.Null)
        }

        override fun jumpTo(blockId: Int) {
            jumpTarget = blockId
        }

        override fun stopFiber(uri: String?) {
            if (uri == null || uri == fiber.uri) {
                stopSelf = true
                return
            }
            findFiber(uri)?.let { stopFiberInternal(it, StopReason.ByFiber(fiber.uri)) }
        }

        override fun isFiberStopped(uri: String?): Boolean = uri == null || findFiber(uri) == null

        override suspend fun awaitFiberStopped(uri: String) {
            val other = findFiber(uri) ?: return
            if (other === fiber) throw BlockFailure("A fiber cannot wait for itself to stop")
            waiting { other.stopped.await() }
        }

        override fun armFailureCatch(retryLimit: Int) {
            fiber.catchState = CatchState(block.id, retryLimit)
        }

        override suspend fun startFlow(beginningUri: String, payload: Value, stopWithParent: Boolean): String {
            val (flowId, blockId) = FlowUris.parseBeginning(beginningUri)
                ?: throw BlockFailure("Not a flow beginning URI: '$beginningUri'", "IllegalArgument")
            // a running flow is started in the version it runs, others as stored
            val target = runs[flowId]?.flow
                ?: flowSource.flow(flowId)
                ?: throw BlockFailure("No such flow: '$beginningUri'", "FlowNotFound")
            val uri = try {
                startInternal(target, blockId, payload)
            } catch (e: FlowStartException) {
                throw BlockFailure(e.message ?: "Flow start failed", "FlowStart")
            }
            if (stopWithParent) fiber.linkedChildren += uri
            return uri
        }

        override suspend fun stopFlow(flowUri: String?) {
            val flowId = if (flowUri == null) {
                fiber.flowId
            } else {
                FlowUris.parseFlow(flowUri) ?: throw BlockFailure("Not a flow URI: '$flowUri'", "IllegalArgument")
            }
            runs[flowId]?.fibers?.values?.toList()?.forEach { other ->
                if (other !== fiber) stopFiberInternal(other, StopReason.ByFiber(fiber.uri))
            }
            if (flowId == fiber.flowId) stopSelf = true
        }

        override val atomics: AtomicVariables = object : AtomicVariables {
            override fun load(name: String): Value = atomicStore.load(run.flow.id, run.flow.atomicStamp, name)
            override fun store(name: String, value: Value) = atomicStore.store(run.flow.id, run.flow.atomicStamp, name, value)
            override fun clearAll() = atomicStore.clear(run.flow.id)
        }

        override fun giveVariables(takerUri: String, takerBlockId: Int, values: List<Value>) {
            val taker = findFiber(takerUri) ?: return
            val queue = taker.takeQueues.getOrPut(takerBlockId) { ArrayDeque() }
            if (queue.size >= TAKE_QUEUE_CAPACITY) {
                throw BlockFailure("The queue of the taking fiber is full ($TAKE_QUEUE_CAPACITY value sets)", "QueueFull")
            }
            queue.addLast(GivenVariables(fiber.uri, values.map { it.deepCopy() }))
            taker.takeSignal?.complete(Unit)
        }

        override suspend fun takeVariables(wait: Boolean): GivenVariables? {
            while (true) {
                fiber.takeQueues[block.id]?.removeFirstOrNull()?.let { return it }
                if (!wait) return null
                val signal = kotlinx.coroutines.CompletableDeferred<Unit>()
                fiber.takeSignal = signal
                try {
                    waiting { signal.await() }
                } finally {
                    fiber.takeSignal = null
                }
            }
        }
    }

    private companion object {
        /** Automate: "a capacity of at least 128 variable value sets". */
        const val TAKE_QUEUE_CAPACITY = 128
    }
}
