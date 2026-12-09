package app.flowpilot.editor

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowLayoutTest {
    private fun assertOrthogonal(points: List<Pt>) {
        for ((a, b) in points.zipWithNext()) {
            assertTrue(a.x == b.x || a.y == b.y, "segment $a → $b is not orthogonal")
        }
    }

    @Test
    fun `straight edge below`() {
        val a = Block(1, "t", x = 0.0, y = 0.0)
        val b = Block(2, "t", x = 0.0, y = 200.0)
        val r = FlowLayout.route(a, Port.OK, b)
        assertEquals(listOf(FlowLayout.outPort(a, Port.OK), FlowLayout.inPort(b)), r)
    }

    @Test
    fun `forward edge with offset bends in the middle`() {
        val a = Block(1, "t", x = 0.0, y = 0.0)
        val b = Block(2, "t", x = 300.0, y = 300.0)
        val r = FlowLayout.route(a, Port.OK, b)
        assertEquals(4, r.size)
        assertOrthogonal(r)
    }

    @Test
    fun `loop back edge runs in a lane right of both blocks`() {
        val a = Block(1, "t", x = 0.0, y = 0.0)
        val b = Block(2, "t", x = 0.0, y = 300.0)
        val r = FlowLayout.route(b, Port.OK, a)
        assertOrthogonal(r)
        val laneX = r.maxOf { it.x }
        assertTrue(laneX > FlowLayout.BLOCK_WIDTH)
        assertEquals(FlowLayout.inPort(a), r.last())
    }

    @Test
    fun `side exits leave to the right`() {
        val a = Block(1, "t")
        assertEquals(FlowLayout.Side.RIGHT, FlowLayout.sideOf(Port.NO))
        assertEquals(FlowLayout.Side.BOTTOM, FlowLayout.sideOf(Port.YES))
        val r = FlowLayout.route(a, Port.NO, Block(2, "t", x = 400.0, y = 200.0))
        assertOrthogonal(r)
    }

    @Test
    fun `hit testing and bounds`() {
        val flow = Flow(id = "f", title = "t", blocks = listOf(Block(1, "t", x = 100.0, y = 50.0)))
        assertEquals(1, FlowLayout.blockAt(flow, Pt(110f, 60f))?.id)
        assertNull(FlowLayout.blockAt(flow, Pt(10f, 10f)))
        val b = FlowLayout.bounds(flow)!!
        assertEquals(100f, b[0])
        assertNull(FlowLayout.bounds(flow.copy(blocks = emptyList())))
    }

    @Test
    fun `side exit to a block on the same row bends between the blocks`() {
        val a = Block(1, "t", x = 0.0, y = 0.0)
        val b = Block(2, "t", x = 192.0, y = 0.0)
        val r = FlowLayout.route(a, Port.DO, b)
        assertOrthogonal(r)
        assertTrue(r.all { it.x <= FlowLayout.inPort(b).x }, "route must not pass right of the target")
    }
}
