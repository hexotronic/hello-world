package app.flowpilot.editor

import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.CompiledFlow
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowIssue
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** State shown by the flowchart editor. */
data class EditorState(
    val flow: Flow,
    val canUndo: Boolean,
    val canRedo: Boolean,
    /** Problems per block number (null key = whole flow). */
    val issues: Map<Int?, List<FlowIssue>>,
    val variables: List<String>,
) {
    val locked: Boolean get() = flow.editor.locked
}

/**
 * Holds the flow being edited with undo/redo. UI-independent so it can be unit tested; the app's
 * ViewModel owns one instance and persists [state] changes.
 */
class FlowEditorController(initial: Flow, private val registry: BlockRegistry) {
    private var history = EditHistory(initial)
    private val _state = MutableStateFlow(stateOf(history))
    val state: StateFlow<EditorState> = _state.asStateFlow()

    val flow: Flow get() = history.present

    private fun stateOf(h: EditHistory<Flow>): EditorState {
        val issues = CompiledFlow(h.present, registry).issues.groupBy { it.blockId }
        return EditorState(h.present, h.canUndo, h.canRedo, issues, FlowEdits.variables(h.present))
    }

    private fun commit(next: EditHistory<Flow>) {
        if (next === history) return
        history = next
        _state.value = stateOf(next)
    }

    /** Applies an edit; refused while the flowchart is locked (except unlocking). */
    fun edit(change: (Flow) -> Flow) {
        if (flow.editor.locked) return
        commit(history.push(change(flow)))
    }

    fun undo() = commit(history.undo())
    fun redo() = commit(history.redo())

    /** Swaps in the saved version (new modification time) without creating an undo step. */
    fun replaceSaved(saved: Flow) {
        if (saved.copy(modifiedAt = null, createdAt = null) == flow.copy(modifiedAt = null, createdAt = null)) {
            history = history.replace(saved)
            _state.value = _state.value.copy(flow = saved)
        }
    }

    fun addBlock(type: String, x: Double, y: Double): Int? {
        if (flow.editor.locked || registry[type] == null) return null
        val (next, id) = FlowEdits.addBlock(flow, type, x, y)
        commit(history.push(next))
        return id
    }

    fun moveBlock(id: Int, x: Double, y: Double) = edit { FlowEdits.moveBlock(it, id, x, y) }
    fun connect(from: Int, port: Port, to: Int) {
        if (!acceptsInput(to)) return
        edit { FlowEdits.connect(it, from, port, to) }
    }

    /** Moves (or with null deletes) all connections leading into [target]. */
    fun retargetIncoming(target: Int, newTarget: Int?) {
        if (newTarget != null && !acceptsInput(newTarget)) return
        edit { FlowEdits.retargetIncoming(it, target, newTarget) }
    }

    /** False for blocks without IN port (Flow beginning). Unknown types accept, to stay editable. */
    fun acceptsInput(id: Int): Boolean {
        val block = flow.block(id) ?: return false
        return registry[block.type]?.hasInput ?: true
    }
    fun disconnect(from: Int, port: Port) = edit { FlowEdits.disconnect(it, from, port) }
    fun updateBlock(block: Block) = edit { FlowEdits.updateBlock(it, block) }
    fun deleteBlock(id: Int) = edit { FlowEdits.deleteBlock(it, id) }
    fun duplicateBlock(id: Int) = edit { FlowEdits.duplicateBlock(it, id)?.first ?: it }
    fun deleteBlocks(ids: Set<Int>) = edit { FlowEdits.deleteBlocks(it, ids) }

    /** Pastes copied blocks with new numbers; returns them (empty while locked). */
    fun pasteBlocks(blocks: List<Block>, x: Double, y: Double): List<Int> {
        if (flow.editor.locked || blocks.isEmpty()) return emptyList()
        val (next, ids) = FlowEdits.pasteBlocks(flow, blocks, x, y)
        commit(history.push(next))
        return ids
    }
    fun renameVariable(from: String, to: String) = edit { FlowEdits.renameVariable(it, from, to) }
    fun setProperties(title: String, description: String) = edit { FlowEdits.setProperties(it, title, description) }

    /** Locking is itself undoable but works while locked. */
    fun setLocked(locked: Boolean) = commit(history.push(FlowEdits.setLocked(flow, locked)))

    /**
     * Remembers zoom and the flowchart point at the center of the view (dp), so the flow opens
     * where it was left. Not an edit: no undo step, works while locked.
     */
    fun setView(zoom: Double, centerX: Double, centerY: Double) {
        val next = flow.copy(editor = flow.editor.copy(zoom = zoom, panX = centerX, panY = centerY))
        if (next == flow) return
        history = history.replace(next)
        _state.value = _state.value.copy(flow = next)
    }

    /** Locks without an undo step (setting "Lock flowchart by default" when the editor opens). */
    fun lockOnOpen() {
        if (flow.editor.locked) return
        history = history.replace(FlowEdits.setLocked(flow, true))
        _state.value = stateOf(history)
    }
}
