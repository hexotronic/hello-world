package app.flowpilot.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.assistant.AssistantSettings
import app.flowpilot.assistant.ModelIds
import app.flowpilot.assistant.VoiceSettings
import app.flowpilot.assistant.serverModels
import app.flowpilot.blocks.VoiceModels
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.di.ApplicationScope
import app.flowpilot.editor.EditorState
import app.flowpilot.editor.FieldOption
import app.flowpilot.editor.FlowEditorActions
import app.flowpilot.editor.FlowEditorController
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowUris
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowValidator
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import app.flowpilot.settings.AppSettings
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

sealed interface EditorScreenState {
    data object Loading : EditorScreenState
    data object Missing : EditorScreenState
    data class Broken(val message: String) : EditorScreenState
    data class Ready(val editor: EditorState) : EditorScreenState
}

/**
 * Owns a [FlowEditorController] for one flow and saves every change shortly after it happens
 * (autosave, as Automate has no explicit save button in the flowchart editor).
 */
@HiltViewModel(assistedFactory = FlowEditorViewModel.Factory::class)
class FlowEditorViewModel @AssistedInject constructor(
    @Assisted private val flowId: String,
    private val repository: FlowRepository,
    val registry: BlockRegistry,
    @ApplicationScope private val appScope: CoroutineScope,
    private val settings: AppSettings,
    private val engine: FlowEngine,
    private val assistant: AssistantSettings,
    private val voices: VoiceSettings,
) : ViewModel(), FlowEditorActions {

    @AssistedFactory
    interface Factory {
        fun create(flowId: String): FlowEditorViewModel
    }

    private val _state = MutableStateFlow<EditorScreenState>(EditorScreenState.Loading)
    val state: StateFlow<EditorScreenState> = _state.asStateFlow()

    private val stoppedChannel = Channel<Unit>(Channel.CONFLATED)

    /** The running flow was stopped because it was changed. */
    val stopped = stoppedChannel.receiveAsFlow()

    private var controller: FlowEditorController? = null
    private var savedContent: Flow? = null

    init {
        viewModelScope.launch {
            when (val loaded = repository.load(flowId)) {
                null -> _state.value = EditorScreenState.Missing
                is LoadedFlow.Broken -> _state.value = EditorScreenState.Broken(loaded.message)
                is LoadedFlow.Ok -> attach(
                    FlowEditorController(loaded.flow, registry).apply {
                        // Settings → Lock flowchart by default; a new flow (only Flow beginning) stays open
                        if (settings.state.value.lockByDefault && loaded.flow.blocks.size > 1) lockOnOpen()
                    },
                )
            }
        }
    }

    @OptIn(FlowPreview::class)
    private fun attach(c: FlowEditorController) {
        controller = c
        savedContent = content(c.flow)
        viewModelScope.launch {
            c.state.collect { _state.value = EditorScreenState.Ready(it) }
        }
        viewModelScope.launch {
            c.state
                .map { content(it.flow) }
                .distinctUntilChanged()
                .drop(1)
                .debounce(AUTOSAVE_DELAY_MS)
                .collect { save() }
        }
    }

    /** The flow without timestamps, zoom and position: what decides whether the flow changed. */
    private fun content(flow: Flow): Flow =
        flow.copy(createdAt = null, modifiedAt = null, editor = flow.editor.withoutView())

    private suspend fun save() {
        val c = controller ?: return
        val current = c.flow
        if (content(current) == savedContent) return
        val before = savedContent
        val stored = repository.save(current)
        savedContent = content(stored)
        c.replaceSaved(stored)
        if (stopIfChanged(before, current)) stoppedChannel.trySend(Unit)
    }

    /** A running flow keeps the blocks it was started with, so a change that matters stops it. */
    private suspend fun stopIfChanged(before: Flow?, now: Flow): Boolean {
        if (before == null || sameBehavior(before, now) || !engine.isRunning(flowId)) return false
        engine.stop(flowId)
        return true
    }

    /** Entries for the field Model of the AI blocks: the phone's models, then the server's. */
    suspend fun modelOptions(): List<FieldOption> {
        val state = assistant.state.value
        val server = if (state.savedServerUrl.isBlank()) emptyList() else runCatching { serverModels(state.savedServerUrl) }.getOrDefault(emptyList())
        return state.models.map { FieldOption(it.title, it.fileName, it.origin) } + server.map { FieldOption(it, ModelIds.ofServer(it), "Server") }
    }

    /** The voice models on the phone, for fields that take a speech engine. */
    fun voiceOptions(): List<FieldOption> {
        val state = voices.state.value
        if (state.models.isEmpty()) return emptyList()
        return listOf(FieldOption("Voice chosen in AI models", VoiceModels.PREFIX, "FlowPilot")) + state.models.flatMap { model ->
            val names = state.voices[model.fileName].orEmpty()
            if (names.size < 2) listOf(FieldOption(model.title, VoiceModels.PREFIX + model.fileName, model.origin))
            else names.map { FieldOption(it.title, "${VoiceModels.PREFIX}${model.fileName}#${it.id}", model.title) }
        }
    }

    /** Entries for fields that take a flow of the user. */
    suspend fun flowOptions(beginnings: Boolean): List<FieldOption> = repository.observeSummaries().first().flatMap { summary ->
        if (!beginnings) return@flatMap listOf(FieldOption(summary.title, FlowUris.flow(summary.id), summary.description))
        val blocks = (repository.load(summary.id) as? LoadedFlow.Ok)?.flow?.blocksOfType(FlowValidator.FLOW_BEGINNING_TYPE).orEmpty()
        blocks.sortedBy { it.id }.map { block ->
            val name = (block.params["title"] as? ParamValue.Fixed)?.let { (it.value as? JsonPrimitive)?.contentOrNull }?.ifBlank { null }
            FieldOption(
                if (name == null) summary.title else "${summary.title}: $name",
                FlowUris.beginning(summary.id, block.id),
                "Flow beginning, block ${block.id}",
            )
        }
    }

    override fun saveView(zoom: Double, centerX: Double, centerY: Double) {
        controller?.setView(zoom, centerX, centerY)
    }

    override fun onCleared() {
        // Leaving the editor before the debounce fired: save in a scope that outlives the screen.
        // A changed view alone (zoom, position) keeps the modification time.
        val c = controller ?: return
        val pending = c.flow
        val before = savedContent
        val changed = content(pending) != before
        appScope.launch {
            repository.save(pending, touch = changed)
            stopIfChanged(before, pending)
        }
    }

    override fun undo() { controller?.undo() }
    override fun redo() { controller?.redo() }
    override fun addBlock(type: String, x: Double, y: Double): Int? = controller?.addBlock(type, x, y)
    override fun moveBlock(id: Int, x: Double, y: Double) { controller?.moveBlock(id, x, y) }
    override fun connect(from: Int, port: Port, to: Int) { controller?.connect(from, port, to) }
    override fun disconnect(from: Int, port: Port) { controller?.disconnect(from, port) }
    override fun retargetIncoming(target: Int, newTarget: Int?) { controller?.retargetIncoming(target, newTarget) }
    override fun updateBlock(block: Block) { controller?.updateBlock(block) }
    override fun deleteBlock(id: Int) { controller?.deleteBlock(id) }
    override fun duplicateBlock(id: Int) { controller?.duplicateBlock(id) }
    override fun deleteBlocks(ids: Set<Int>) { controller?.deleteBlocks(ids) }
    override fun pasteBlocks(blocks: List<Block>, x: Double, y: Double): List<Int> =
        controller?.pasteBlocks(blocks, x, y).orEmpty()
    override fun renameVariable(from: String, to: String) { controller?.renameVariable(from, to) }
    override fun setProperties(title: String, description: String) { controller?.setProperties(title, description) }
    override fun setLocked(locked: Boolean) { controller?.setLocked(locked) }

    private companion object {
        const val AUTOSAVE_DELAY_MS = 600L
    }
}

/** Whether both do the same when they run: positions, comments, title and description don't matter. */
internal fun sameBehavior(a: Flow, b: Flow): Boolean {
    fun essence(flow: Flow) = flow.blocks.map { it.copy(x = 0.0, y = 0.0, comment = null) }.sortedBy { it.id }
    return essence(a) == essence(b)
}
