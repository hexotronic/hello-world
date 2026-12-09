package app.flowpilot.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.engine.EngineEvent
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowStartException
import app.flowpilot.model.Flow
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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
)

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
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(flowId: String): FlowDetailViewModel
    }

    private val messageChannel = Channel<DetailMessage>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    /** Bumped to re-read the log after clearing it. */
    private val logRefresh = MutableStateFlow(0)

    private val logLines = merge(
        logRefresh.map { },
        engine.events.filter { it.flowId == flowId && it is EngineEvent.Logged }.map { },
    ).conflate().map {
        engine.log.entries(flowId).takeLast(MAX_LOG_LINES).map { e -> e.format(engine.settings.zone) }
    }

    val state: StateFlow<FlowDetailState> = combine(
        repository.observe(flowId),
        engine.running,
        logLines,
    ) { loaded, running, log ->
        FlowDetailState(
            content = when (loaded) {
                null -> DetailContent.Missing
                is LoadedFlow.Broken -> DetailContent.Broken(loaded.message)
                is LoadedFlow.Ok -> DetailContent.Ready(loaded.flow)
            },
            runningFibers = running[flowId] ?: 0,
            log = log,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FlowDetailState())

    fun start() {
        val flow = (state.value.content as? DetailContent.Ready)?.flow ?: return
        viewModelScope.launch {
            try {
                engine.start(flow)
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
        logRefresh.value++
    }

    fun saveProperties(title: String, description: String) {
        val flow = (state.value.content as? DetailContent.Ready)?.flow ?: return
        viewModelScope.launch { repository.save(flow.copy(title = title.ifBlank { FlowRepository.UNTITLED }, description = description)) }
    }

    fun duplicate() {
        viewModelScope.launch {
            repository.duplicate(flowId)?.let { messageChannel.send(DetailMessage.Duplicated(it.id)) }
        }
    }

    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            engine.stop(flowId)
            engine.log.clear(flowId)
            repository.delete(flowId)
            onDeleted()
        }
    }

    private companion object {
        const val MAX_LOG_LINES = 500
    }
}
