package app.flowpilot.editor

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowEditsTest {
    private val base = Flow(
        id = "f",
        title = "Test",
        blocks = listOf(
            Block(1, "flow.flow_beginning", exits = mapOf(Port.OK to 2)),
            Block(2, "general.variable_set", y = 120.0, outputs = mapOf("variable" to "count"),
                params = mapOf("value" to ParamValue.Expr("count + 1")), exits = mapOf(Port.OK to 3)),
            Block(3, "flow.log_append", y = 240.0, params = mapOf("message" to ParamValue.Fixed.text("Count {count}"))),
        ),
    )

    @Test
    fun `snap rounds to grid and clamps at zero`() {
        assertEquals(24.0, FlowEdits.snap(19.0))
        assertEquals(12.0, FlowEdits.snap(17.9))
        assertEquals(0.0, FlowEdits.snap(-40.0))
    }

    @Test
    fun `moving a block above the top shifts the whole flowchart down`() {
        val flow = FlowEdits.moveBlock(base, 3, 0.0, -50.0)
        assertEquals(0.0 to 48.0, FlowEdits.moveShift(0.0, -50.0))
        assertEquals(0.0, flow.block(3)!!.y)
        assertEquals(48.0, flow.block(1)!!.y)
        assertEquals(168.0, flow.block(2)!!.y)
    }

    @Test
    fun `add block uses next number and snaps position`() {
        val (flow, id) = FlowEdits.addBlock(base, "date_time.delay", 31.0, 50.0)
        assertEquals(4, id)
        assertEquals(5, flow.nextBlockNumber)
        val b = flow.block(4)!!
        assertEquals(36.0, b.x)
        assertEquals(48.0, b.y)
    }

    @Test
    fun `block numbers are not reused after delete`() {
        val deleted = FlowEdits.deleteBlock(base, 3)
        val (_, id) = FlowEdits.addBlock(deleted, "date_time.delay", 0.0, 0.0)
        assertEquals(4, id)
    }

    @Test
    fun `delete removes incoming connections`() {
        val flow = FlowEdits.deleteBlock(base, 2)
        assertNull(flow.block(2))
        assertTrue(flow.block(1)!!.exits.isEmpty())
        assertEquals(mapOf<Port, Int>(), flow.block(3)!!.exits)
    }

    @Test
    fun `connect replaces existing exit and ignores missing target`() {
        val flow = FlowEdits.connect(base, 1, Port.OK, 3)
        assertEquals(3, flow.block(1)!!.exit(Port.OK))
        assertSame(base, FlowEdits.connect(base, 1, Port.OK, 99))
        assertNull(FlowEdits.disconnect(base, 1, Port.OK).block(1)!!.exit(Port.OK))
    }

    @Test
    fun `duplicate copies arguments but not connections`() {
        val (flow, id) = FlowEdits.duplicateBlock(base, 2)!!
        val copy = flow.block(id)!!
        assertEquals(base.block(2)!!.params, copy.params)
        assertEquals(base.block(2)!!.outputs, copy.outputs)
        assertTrue(copy.exits.isEmpty())
        assertEquals(216.0, copy.y)
        assertNull(FlowEdits.duplicateBlock(base, 42))
    }

    @Test
    fun `update keeps position and connections`() {
        val edited = base.block(2)!!.copy(x = 999.0, exits = emptyMap(), comment = "note")
        val b = FlowEdits.updateBlock(base, edited).block(2)!!
        assertEquals("note", b.comment)
        assertEquals(0.0, b.x)
        assertEquals(3, b.exit(Port.OK))
    }

    @Test
    fun `variables are collected from outputs expressions and templates`() {
        val flow = FlowEdits.updateBlock(base, base.block(3)!!.copy(
            params = mapOf("message" to ParamValue.Fixed.text("{Alpha} and {count}")),
        ))
        assertEquals(listOf("Alpha", "count"), FlowEdits.variables(flow))
    }

    @Test
    fun `rename changes outputs expressions and templates but not functions`() {
        val withCall = FlowEdits.updateBlock(base, base.block(2)!!.copy(
            params = mapOf("value" to ParamValue.Expr("count + len(count)")),
        ))
        val renamed = FlowEdits.renameVariable(withCall, "count", "total")
        assertEquals("total", renamed.block(2)!!.outputs["variable"])
        assertEquals(ParamValue.Expr("total + len(total)"), renamed.block(2)!!.params["value"])
        assertEquals(ParamValue.Fixed.text("Count {total}"), renamed.block(3)!!.params["message"])
    }

    @Test
    fun `properties default to Untitled`() {
        val flow = FlowEdits.setProperties(base, "  ", "desc")
        assertEquals("Untitled", flow.title)
        assertEquals("desc", flow.description)
    }

    @Test
    fun `deleting several blocks removes them and every connection into them`() {
        val flow = FlowEdits.deleteBlocks(base, setOf(2, 3))
        assertEquals(listOf(1), flow.blocks.map { it.id })
        assertEquals(emptyMap<Port, Int>(), flow.block(1)!!.exits)
    }

    @Test
    fun `copying keeps only connections between the copied blocks`() {
        val copied = FlowEdits.copyBlocks(base, setOf(1, 2))
        assertEquals(listOf(1, 2), copied.map { it.id })
        assertEquals(mapOf(Port.OK to 2), copied[0].exits)
        assertEquals(emptyMap<Port, Int>(), copied[1].exits)
    }

    @Test
    fun `pasting gives new numbers, keeps the layout and follows inner connections`() {
        val copied = FlowEdits.copyBlocks(base, setOf(1, 2))
        val (flow, ids) = FlowEdits.pasteBlocks(base, copied, 300.0, 600.0)
        val next = base.nextBlockNumber
        assertEquals(listOf(next, next + 1), ids)
        assertEquals(next + 2, flow.nextBlockNumber)
        val a = flow.block(ids[0])!!
        val b = flow.block(ids[1])!!
        assertEquals(300.0 to 600.0, a.x to a.y)
        assertEquals(300.0 to 720.0, b.x to b.y)
        assertEquals(mapOf(Port.OK to ids[1]), a.exits)
        assertEquals(base.block(2)!!.params, b.params)
        assertEquals(base.block(2)!!.outputs, b.outputs)
        // the originals are untouched
        assertEquals(base.blocks, flow.blocks.take(3))
    }

    @Test
    fun `pasting nothing changes nothing`() {
        val (flow, ids) = FlowEdits.pasteBlocks(base, emptyList(), 0.0, 0.0)
        assertSame(base, flow)
        assertTrue(ids.isEmpty())
    }
}
