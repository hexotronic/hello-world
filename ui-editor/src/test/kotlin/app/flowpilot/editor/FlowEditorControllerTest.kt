package app.flowpilot.editor

import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class FlowEditorControllerTest {
    private val registry = BlockRegistry.core()
    private fun newFlow() = Flow(id = "f", title = "T", blocks = listOf(Block(1, "flow.flow_beginning")))

    @Test
    fun `add block connect and undo`() {
        val c = FlowEditorController(newFlow(), registry)
        val id = c.addBlock("flow.log_append", 0.0, 120.0)!!
        c.connect(1, Port.OK, id)
        assertEquals(id, c.state.value.flow.block(1)!!.exit(Port.OK))
        assertTrue(c.state.value.canUndo)
        c.undo()
        assertNull(c.state.value.flow.block(1)!!.exit(Port.OK))
        c.undo()
        assertNull(c.state.value.flow.block(id))
        c.redo()
        assertEquals(2, c.state.value.flow.blocks.size)
    }

    @Test
    fun `view and lock on open add no undo step`() {
        val c = FlowEditorController(newFlow(), registry)
        c.setView(1.5, 120.0, -40.0)
        val editor = c.state.value.flow.editor
        assertEquals(1.5, editor.zoom)
        assertEquals(120.0, editor.panX)
        assertEquals(-40.0, editor.panY)
        c.lockOnOpen()
        assertTrue(c.state.value.locked)
        assertFalse(c.state.value.canUndo)
        val stripped = c.state.value.flow.editor.withoutView()
        assertEquals(1.0, stripped.zoom)
        assertEquals(0.0, stripped.panX)
        assertTrue(stripped.locked)
    }

    @Test
    fun `nothing connects into a flow beginning`() {
        val c = FlowEditorController(newFlow(), registry)
        val id = c.addBlock("flow.log_append", 0.0, 120.0)!!
        c.connect(id, Port.OK, 1)
        assertNull(c.state.value.flow.block(id)!!.exit(Port.OK))
        assertFalse(c.acceptsInput(1))
        assertTrue(c.acceptsInput(id))
    }

    @Test
    fun `dragging an IN port moves or deletes all incoming connections`() {
        val c = FlowEditorController(newFlow(), registry)
        val a = c.addBlock("general.expression_decision", 0.0, 120.0)!!
        val b = c.addBlock("flow.log_append", 0.0, 240.0)!!
        val d = c.addBlock("flow.log_append", 200.0, 240.0)!!
        c.connect(1, Port.GO, a)
        c.connect(a, Port.YES, b)
        c.connect(a, Port.NO, b)
        c.retargetIncoming(b, d)
        assertEquals(mapOf(Port.YES to d, Port.NO to d), c.state.value.flow.block(a)!!.exits)
        c.retargetIncoming(d, null)
        assertEquals(emptyMap<Port, Int>(), c.state.value.flow.block(a)!!.exits)
        c.undo()
        assertEquals(2, FlowEdits.incoming(c.state.value.flow, d).size)
        c.retargetIncoming(d, 1) // Flow beginning has no IN port: refused
        assertEquals(2, FlowEdits.incoming(c.state.value.flow, d).size)
    }

    @Test
    fun `unknown block types are not added`() {
        val c = FlowEditorController(newFlow(), registry)
        assertNull(c.addBlock("nope.nope", 0.0, 0.0))
        assertFalse(c.state.value.canUndo)
    }

    @Test
    fun `locked flowchart refuses edits until unlocked`() {
        val c = FlowEditorController(newFlow(), registry)
        c.setLocked(true)
        assertTrue(c.state.value.locked)
        assertNull(c.addBlock("flow.log_append", 0.0, 0.0))
        c.moveBlock(1, 300.0, 300.0)
        assertEquals(0.0, c.state.value.flow.block(1)!!.x)
        c.setLocked(false)
        c.moveBlock(1, 300.0, 300.0)
        assertEquals(300.0, c.state.value.flow.block(1)!!.x)
    }

    @Test
    fun `issues are grouped by block`() {
        val c = FlowEditorController(newFlow(), registry)
        val id = c.addBlock("flow.fiber_stop", 0.0, 120.0)!!
        c.connect(id, Port.OK, 99)
        val flow = c.state.value.flow
        val broken = flow.copy(blocks = flow.blocks.map { if (it.id == id) it.copy(exits = mapOf(Port.OK to 99)) else it })
        val c2 = FlowEditorController(broken, registry)
        assertTrue(c2.state.value.issues[id].orEmpty().isNotEmpty())
    }

    @Test
    fun `replaceSaved swaps timestamps without undo step`() {
        val c = FlowEditorController(newFlow(), registry)
        c.setProperties("New", "")
        val saved = c.flow.copy(modifiedAt = Instant.parse("2026-01-01T00:00:00Z"))
        c.replaceSaved(saved)
        assertEquals(saved, c.state.value.flow)
        c.undo()
        assertEquals("T", c.state.value.flow.title)
    }

    @Test
    fun `replaceSaved ignores stale versions`() {
        val c = FlowEditorController(newFlow(), registry)
        val stale = c.flow
        c.setProperties("New", "")
        c.replaceSaved(stale.copy(modifiedAt = Instant.EPOCH))
        assertEquals("New", c.state.value.flow.title)
    }
}
