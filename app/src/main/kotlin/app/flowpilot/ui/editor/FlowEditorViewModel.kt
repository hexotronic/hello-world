package app.flowpilot.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.di.ApplicationScope
import app.flowpilot.editor.EditorState
import app.flowpilot.editor.FlowEditorActions
import app.flowpilot.editor.FlowEditorController
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
) : ViewModel(), FlowEditorActions {

    @AssistedFactory
    interface Factory {
        fun create(flowId: String): FlowEditorViewModel
    }

    private val _state = MutableStateFlow<EditorScreenState>(EditorScreenState.Loading)
    val state: StateFlow<EditorScreenState> = _state.asStateFlow()

    private var controller: FlowEditorController? = null
    private var savedContent: Flow? = null

    init {
        viewModelScope.launch {
            when (val loaded = repository.load(flowId)) {
                null -> _state.value = EditorScreenState.Missing
                is LoadedFlow.Broken -> _state.value = EditorScreenState.Broken(loaded.message)
                is LoadedFlow.Ok -> attach(FlowEditorController(loaded.flow, registry))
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

    /** The flow without timestamps: what decides whether a save is needed. */
    private fun content(flow: Flow): Flow = flow.copy(createdAt = null, modifiedAt = null)

    private suspend fun save() {
        val c = controller ?: return
        val current = c.flow
        if (content(current) == savedContent) return
        val stored = repository.save(current)
        savedContent = content(stored)
        c.replaceSaved(stored)
    }

    override fun onCleared() {
        // Leaving the editor before the debounce fired: save in a scope that outlives the screen.
        val c = controller ?: return
        if (content(c.flow) != savedContent) {
            val pending = c.flow
            appScope.launch { repository.save(pending) }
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
