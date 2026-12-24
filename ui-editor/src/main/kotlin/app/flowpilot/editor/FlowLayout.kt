package app.flowpilot.editor

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port

/** A point in flowchart coordinates (dp, origin top-left). */
data class Pt(val x: Float, val y: Float)

/** Geometry of the flowchart: block size, port positions and orthogonal edge routes. */
object FlowLayout {
    /** Six grid cells, so both sides and the IN port of a block lie on grid lines. */
    const val BLOCK_WIDTH = 144f
    const val BLOCK_HEIGHT = 84f
    const val PORT_RADIUS = 10f
    const val GRID = 24f

    /** Distance an edge keeps from blocks before turning. */
    const val LANE = 18f

    enum class Side { TOP, BOTTOM, RIGHT }

    /** Primary exits leave at the bottom, secondary ones (NO, FAIL, NEW, DO) on the right. */
    fun sideOf(port: Port): Side = when (port) {
        Port.OK, Port.GO, Port.YES -> Side.BOTTOM
        Port.NO, Port.FAIL, Port.NEW, Port.DO, Port.NA, Port.UP, Port.SET -> Side.RIGHT
    }

    fun inPort(block: Block): Pt = Pt(block.x.toFloat() + BLOCK_WIDTH / 2, block.y.toFloat())

    fun outPort(block: Block, port: Port): Pt = when (sideOf(port)) {
        Side.BOTTOM -> Pt(block.x.toFloat() + BLOCK_WIDTH / 2, block.y.toFloat() + BLOCK_HEIGHT)
        Side.RIGHT -> Pt(block.x.toFloat() + BLOCK_WIDTH, block.y.toFloat() + BLOCK_HEIGHT / 2)
        Side.TOP -> inPort(block)
    }

    fun contains(block: Block, p: Pt): Boolean =
        p.x >= block.x && p.x <= block.x + BLOCK_WIDTH && p.y >= block.y && p.y <= block.y + BLOCK_HEIGHT

    /** Topmost block under [p] (later blocks are drawn above earlier ones). */
    fun blockAt(flow: Flow, p: Pt): Block? = flow.blocks.lastOrNull { contains(it, p) }

    /** How close (dp) a dragged connection end must come to an IN port to snap onto it. */
    const val SNAP_RADIUS = 28f

    /**
     * Block a dragged connection end at [p] connects to: the block whose IN port is nearest within
     * [SNAP_RADIUS] (point to point), else the block under [p]. [exclude] is never a target.
     */
    fun dropTarget(flow: Flow, p: Pt, exclude: Int? = null): Block? {
        val near = flow.blocks.filter { it.id != exclude }
            .map { it to inPort(it).let { q -> (q.x - p.x) * (q.x - p.x) + (q.y - p.y) * (q.y - p.y) } }
            .filter { it.second <= SNAP_RADIUS * SNAP_RADIUS }
            .minByOrNull { it.second }?.first
        return near ?: blockAt(flow, p)?.takeIf { it.id != exclude }
    }

    /** Size needed to show all blocks plus room for edges and new blocks. */
    fun contentSize(flow: Flow): Pt {
        val maxX = flow.blocks.maxOfOrNull { it.x.toFloat() + BLOCK_WIDTH } ?: 0f
        val maxY = flow.blocks.maxOfOrNull { it.y.toFloat() + BLOCK_HEIGHT } ?: 0f
        return Pt(maxX + 400f, maxY + 400f)
    }

    /** Bounding box (left, top, right, bottom) of all blocks, or null for an empty flow. */
    fun bounds(flow: Flow): FloatArray? {
        if (flow.blocks.isEmpty()) return null
        return floatArrayOf(
            flow.blocks.minOf { it.x.toFloat() },
            flow.blocks.minOf { it.y.toFloat() },
            flow.blocks.maxOf { it.x.toFloat() + BLOCK_WIDTH },
            flow.blocks.maxOf { it.y.toFloat() + BLOCK_HEIGHT },
        )
    }

    /** Route from an exit of [from] to a loose end at [end] (a connection being dragged). */
    fun routeTo(from: Block, port: Port, end: Pt): List<Pt> =
        route(from, port, Block(id = -1, type = "", x = (end.x - BLOCK_WIDTH / 2).toDouble(), y = end.y.toDouble()))

    /**
     * Orthogonal route from an exit of [from] to the IN port of [to]. Forward edges bend once in
     * the middle; edges going upwards (loops) run in a lane beside both blocks.
     */
    fun route(from: Block, port: Port, to: Block): List<Pt> {
        val s = outPort(from, port)
        val t = inPort(to)
        val above = t.y - LANE
        val points = ArrayList<Pt>()
        points += s
        when (sideOf(port)) {
            Side.BOTTOM -> {
                val below = s.y + LANE
                if (above >= below) {
                    val midY = (s.y + t.y) / 2
                    if (s.x != t.x) {
                        points += Pt(s.x, midY)
                        points += Pt(t.x, midY)
                    }
                } else {
                    // loops approach a little higher than forward edges so the two do not overlap
                    val lane = maxOf(from.x, to.x).toFloat() + BLOCK_WIDTH + LANE * 2
                    val loopAbove = t.y - LANE * 1.5f
                    points += Pt(s.x, below)
                    points += Pt(lane, below)
                    points += Pt(lane, loopAbove)
                    points += Pt(t.x, loopAbove)
                }
            }
            Side.RIGHT, Side.TOP -> {
                val right = s.x + LANE
                if (t.x >= right && above >= s.y) {
                    points += Pt(t.x, s.y)
                } else if (to.x.toFloat() >= s.x + LANE * 2) {
                    // target starts right of this block (e.g. same row): bend in the gap between them
                    val midX = (s.x + to.x.toFloat()) / 2
                    points += Pt(midX, s.y)
                    points += Pt(midX, above)
                    points += Pt(t.x, above)
                } else {
                    val lane = maxOf(right, to.x.toFloat() + BLOCK_WIDTH + LANE)
                    points += Pt(lane, s.y)
                    points += Pt(lane, above)
                    points += Pt(t.x, above)
                }
            }
        }
        points += t
        return points
    }
}
