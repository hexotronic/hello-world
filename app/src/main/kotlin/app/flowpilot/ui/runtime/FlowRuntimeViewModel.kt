package app.flowpilot.ui.runtime

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.data.LogRepository
import app.flowpilot.editor.BlockMarker
import app.flowpilot.editor.EditorState
import app.flowpilot.editor.FiberActivity
import app.flowpilot.editor.FlowEdits
import app.flowpilot.engine.FiberInfo
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowStartException
import app.flowpilot.expression.JsonValues
import app.flowpilot.expression.Value
import app.flowpilot.expression.formatNumber
import app.flowpilot.model.Flow
import app.flowpilot.ui.detail.formatLog
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch

/** A variable as the inspector shows it. */
data class VariableRow(val name: String, val type: String, val value: String)

data class RuntimeState(
    val flow: Flow? = null,
    val fibers: List<FiberInfo> = emptyList(),
    val selectedFiberId: Long? = null,
    val stepMode: Boolean = false,
    val breakpoints: Set<Int> = emptySet(),
    val log: List<String> = emptyList(),
) {
    val selected: FiberInfo? get() = fibers.firstOrNull { it.fiberId == selectedFiberId } ?: fibers.firstOrNull()
    val running: Boolean get() = fibers.isNotEmpty()

    /** Read-only editor state for the flowchart. */
    val chart: EditorState? get() = flow?.let { EditorState(it, false, false, emptyMap(), FlowEdits.variables(it)) }

    /** Fibers per block for the flowchart markers; the selected fiber's block is emphasized. */
    val markers: Map<Int, BlockMarker>
        get() = fibers.groupBy { it.blockId }.mapValues { (blockId, list) ->
            val activity = when {
                list.any { it.paused } -> FiberActivity.PAUSED
                list.all { it.waiting } -> FiberActivity.WAITING
                else -> FiberActivity.RUNNING
            }
            BlockMarker(list.size, activity, selected = selected?.blockId == blockId)
        }

    val variables: List<VariableRow>
        get() = selected?.variables?.entries?.sortedBy { it.key.lowercase() }?.map { (k, v) -> VariableRow(k, typeOf(v), display(v)) }
            ?: emptyList()

    companion object {
        fun display(v: Value): String = when (v) {
            Value.Null -> "null"
            is Value.Num -> formatNumber(v.value)
            is Value.Big -> "${v.value}n"
            is Value.Text -> JsonValues.encode(v, indent = null)
            is Value.Arr, is Value.Dict -> JsonValues.encode(v, indent = null)
        }

        fun typeOf(v: Value): String = when (v) {
            Value.Null -> "null"
            is Value.Num -> "number"
            is Value.Big -> "bigint"
            is Value.Text -> "text"
            is Value.Arr -> "array"
            is Value.Dict -> "dictionary"
        }
    }
}

/**
 * Runtime view of one flow: running fibers on the flowchart, variables of the selected fiber,
 * debugger (step mode, single steps, breakpoints) and the latest log lines.
 */
@HiltViewModel(assistedFactory = FlowRuntimeViewModel.Factory::class)
class FlowRuntimeViewModel @AssistedInject constructor(
    @Assisted private val flowId: String,
    repository: FlowRepository,
    private val engine: FlowEngine,
    logs: LogRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(flowId: String): FlowRuntimeViewModel
    }

    private val selected = MutableStateFlow<Long?>(null)
    private val stepMode = MutableStateFlow(false)
    private val breakpoints = MutableStateFlow<Set<Int>>(emptySet())
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            stepMode.value = engine.isStepMode(flowId)
            breakpoints.value = engine.breakpoints(flowId)
        }
    }

    /** Fibers re-read after every engine event of this flow, at most every [REFRESH_MS]. */
    private val fibers = merge(flowOf(Unit), engine.events.filter { it.flowId == flowId }.map { })
        .conflate()
        .transform {
            emit(engine.fibers(flowId))
            delay(REFRESH_MS)
        }

    private val flow = repository.observe(flowId).map { (it as? LoadedFlow.Ok)?.flow }

    val state: StateFlow<RuntimeState> = combine(
        flow,
        fibers,
        combine(selected, stepMode, breakpoints) { s, m, b -> Triple(s, m, b) },
        logs.observe(flowId, LOG_LINES).map { formatLog(it, engine.settings.zone) },
    ) { f, fibers, (sel, step, bps), log ->
        RuntimeState(f, fibers, sel, step, bps, log)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RuntimeState())

    fun select(fiberId: Long) {
        selected.value = fiberId
    }

    fun toggleBreakpoint(blockId: Int) {
        val next = breakpoints.value.let { if (blockId in it) it - blockId else it + blockId }
        breakpoints.value = next
        viewModelScope.launch { engine.setBreakpoints(flowId, next) }
    }

    fun setStepMode(enabled: Boolean) {
        stepMode.value = enabled
        viewModelScope.launch { engine.setStepMode(flowId, enabled) }
    }

    fun step() {
        val fiber = state.value.selected ?: return
        viewModelScope.launch { engine.step(fiber.uri) }
    }

    fun resume() {
        stepMode.value = false
        viewModelScope.launch { engine.resumeDebug(flowId) }
    }

    fun stopFiber() {
        val fiber = state.value.selected ?: return
        viewModelScope.launch { engine.stopFiber(fiber.uri) }
    }

    fun start() {
        val f = state.value.flow ?: return
        viewModelScope.launch {
            try {
                engine.start(f)
            } catch (e: FlowStartException) {
                messageChannel.send(e.message ?: e.toString())
            }
        }
    }

    fun stop() {
        viewModelScope.launch { engine.stop(flowId) }
    }

    private companion object {
        const val REFRESH_MS = 150L
        const val LOG_LINES = 200
    }
}
