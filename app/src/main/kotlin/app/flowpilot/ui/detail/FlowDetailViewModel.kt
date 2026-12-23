package app.flowpilot.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.FlowTransfer
import app.flowpilot.data.LoadedFlow
import app.flowpilot.data.LogLine
import app.flowpilot.data.LogRepository
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowStartException
import app.flowpilot.engine.LogEntry
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.Flow
import app.flowpilot.runtime.Privilege
import app.flowpilot.runtime.Privileges
import app.flowpilot.settings.AppSettings
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface DetailContent {
    data object Loading : DetailContent
    data object Missing : DetailContent
    data class Broken(val message: String) : DetailContent
    data class Ready(val flow: Flow) : DetailContent
}

data class FlowDetailState(
    val content: DetailContent = DetailContent.Loading,
    val runningFibers: Int = 0,
    val log: List<String> = emptyList(),
    /** Size of the shown log in bytes (Automate shows "Log (430 B)"). */
    val logBytes: Int = 0,
    /** Switch above the log: off = nothing is written for this flow. */
    val logOn: Boolean = true,
    /** Privileges the flow's blocks need, as Automate's per-flow "Privileges" list. */
    val privileges: List<Privilege> = Privileges.FOR_FLOWS,
)

/** Formats stored log lines like the engine (`MM-dd HH:mm:ss.SSS L fiber@block: message`). */
fun formatLog(lines: List<LogLine>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<String> =
    lines.map { l ->
        val level = LogLevel.entries.firstOrNull { it.letter == l.level } ?: LogLevel.INFO
        LogEntry(l.time, level, "", l.fiberId, l.blockId, l.message, l.entered).format(zone)
    }

/** One-shot messages shown in a snackbar. */
sealed interface DetailMessage {
    data class StartFailed(val reason: String) : DetailMessage
    data class Duplicated(val newFlowId: String) : DetailMessage
}

@HiltViewModel(assistedFactory = FlowDetailViewModel.Factory::class)
class FlowDetailViewModel @AssistedInject constructor(
    @Assisted private val flowId: String,
    private val repository: FlowRepository,
    private val engine: FlowEngine,
    private val logs: LogRepository,
    private val registry: BlockRegistry,
    private val transfer: FlowTransfer,
    private val settings: AppSettings,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(flowId: String): FlowDetailViewModel
    }

    private val messageChannel = Channel<DetailMessage>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    /** Persisted log (written in batches by RuntimeCoordinator). */
    private val logLines = logs.observe(flowId, MAX_LOG_LINES).map { formatLog(it, engine.settings.zone) }

    val state: StateFlow<FlowDetailState> = combine(
        repository.observe(flowId),
        engine.running,
        logLines,
        settings.state.map { flowId !in it.logOffFlows }.distinctUntilChanged(),
    ) { loaded, running, log, logOn ->
        FlowDetailState(
            content = when (loaded) {
                null -> DetailContent.Missing
                is LoadedFlow.Broken -> DetailContent.Broken(loaded.message)
                is LoadedFlow.Ok -> DetailContent.Ready(loaded.flow)
            },
            runningFibers = running[flowId] ?: 0,
            privileges = (loaded as? LoadedFlow.Ok)?.flow?.let { Privileges.forFlow(it, registry) } ?: Privileges.FOR_FLOWS,
            log = log,
            logOn = logOn,
            logBytes = log.sumOf { it.toByteArray().size + 1 },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FlowDetailState())

    /** Starts the flow at [beginningBlockId], or at its lowest numbered Flow beginning. */
    fun start(beginningBlockId: Int? = null) {
        val flow = (state.value.content as? DetailContent.Ready)?.flow ?: return
        viewModelScope.launch {
            try {
                engine.start(flow, beginningBlockId)
            } catch (e: FlowStartException) {
                messageChannel.send(DetailMessage.StartFailed(e.message ?: e.toString()))
            }
        }
    }

    fun stop() {
        viewModelScope.launch { engine.stop(flowId) }
    }

    fun clearLog() {
        engine.log.clear(flowId)
        viewModelScope.launch { logs.clear(flowId) }
    }

    fun setLogOn(on: Boolean) = settings.setFlowLog(flowId, on)

    fun saveProperties(title: String, description: String) {
        val flow = (state.value.content as? DetailContent.Ready)?.flow ?: return
        viewModelScope.launch { repository.save(flow.copy(title = title.ifBlank { FlowRepository.UNTITLED }, description = description)) }
    }

    /** The flow as a file: name and text, for Share and Export to file; null while not loaded. */
    fun exportFile(): Pair<String, String>? {
        val flow = (state.value.content as? DetailContent.Ready)?.flow ?: return null
        return FlowTransfer.fileName(flow.title) to transfer.exportText(flow)
    }

    fun duplicate() {
        viewModelScope.launch {
            repository.duplicate(flowId)?.let { messageChannel.send(DetailMessage.Duplicated(it.id)) }
        }
    }

    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            engine.stop(flowId)
            engine.clearAtomics(flowId)
            engine.log.clear(flowId)
            logs.clear(flowId)
            repository.delete(flowId)
            settings.setFlowLog(flowId, on = true) // forgets the deleted flow
            onDeleted()
        }
    }

    private companion object {
        const val MAX_LOG_LINES = 500
    }
}
