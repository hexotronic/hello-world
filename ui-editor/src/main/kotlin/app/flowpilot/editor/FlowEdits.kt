package app.flowpilot.editor

import app.flowpilot.expression.VariableRenamer
import app.flowpilot.expression.Expression
import app.flowpilot.expression.ExpressionException
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.max
import kotlin.math.roundToInt

/** Pure editing operations on flows. Every function returns a new [Flow]. */
object FlowEdits {
    /** Positions snap to this grid (dp). */
    const val SNAP = 12.0

    fun snap(v: Double): Double = max(0.0, (v / SNAP).roundToInt() * SNAP)

    /** Adds a block of [type]; returns the new flow and the new block number. */
    fun addBlock(flow: Flow, type: String, x: Double, y: Double): Pair<Flow, Int> {
        val id = flow.nextBlockNumber
        val block = Block(id = id, type = type, x = snap(x), y = snap(y))
        return flow.copy(blocks = flow.blocks + block, nextBlockNumber = id + 1) to id
    }

    private fun snapFree(v: Double): Double = (v / SNAP).roundToInt() * SNAP

    /**
     * How far all blocks shift when a block is dropped at (x, y) left of or above the origin: as in
     * Automate (video V9) the flowchart grows there instead of stopping the block at the edge.
     */
    fun moveShift(x: Double, y: Double): Pair<Double, Double> = max(0.0, -snapFree(x)) to max(0.0, -snapFree(y))

    fun moveBlock(flow: Flow, id: Int, x: Double, y: Double): Flow {
        val (sx, sy) = moveShift(x, y)
        val shifted = if (sx == 0.0 && sy == 0.0) flow else flow.copy(blocks = flow.blocks.map { it.copy(x = it.x + sx, y = it.y + sy) })
        return mapBlock(shifted, id) { it.copy(x = snapFree(x) + sx, y = snapFree(y) + sy) }
    }

    fun connect(flow: Flow, from: Int, port: Port, to: Int): Flow {
        if (flow.block(to) == null) return flow
        return mapBlock(flow, from) { it.copy(exits = it.exits + (port to to)) }
    }

    fun disconnect(flow: Flow, from: Int, port: Port): Flow =
        mapBlock(flow, from) { it.copy(exits = it.exits - port) }

    /** Connections leading into [target]: source block number and its port. */
    fun incoming(flow: Flow, target: Int): List<Pair<Int, Port>> =
        flow.blocks.flatMap { b -> b.exits.filterValues { it == target }.keys.map { b.id to it } }

    /**
     * Moves every connection leading into [target] to [newTarget], or deletes them when
     * [newTarget] is null (dragging an IN port, as in Automate).
     */
    fun retargetIncoming(flow: Flow, target: Int, newTarget: Int?): Flow {
        if (newTarget != null && flow.block(newTarget) == null) return flow
        if (newTarget == target) return flow
        return flow.copy(
            blocks = flow.blocks.map { b ->
                if (!b.exits.containsValue(target)) return@map b
                b.copy(
                    exits = if (newTarget == null) b.exits.filterValues { it != target }
                    else b.exits.mapValues { (_, v) -> if (v == target) newTarget else v },
                )
            },
        )
    }

    /** Removes a block and every connection pointing to it. Block numbers are not reused. */
    fun deleteBlock(flow: Flow, id: Int): Flow = flow.copy(
        blocks = flow.blocks.filter { it.id != id }.map { b ->
            if (b.exits.containsValue(id)) b.copy(exits = b.exits.filterValues { it != id }) else b
        },
    )

    /** Deletes several blocks and every connection leading into them. */
    fun deleteBlocks(flow: Flow, ids: Set<Int>): Flow = flow.copy(
        blocks = flow.blocks.filter { it.id !in ids }.map { b ->
            if (b.exits.values.any { it in ids }) b.copy(exits = b.exits.filterValues { it !in ids }) else b
        },
    )

    /**
     * The blocks [ids] for the clipboard: connections between them are kept, connections to
     * other blocks dropped. Positions stay as they are; [pasteBlocks] moves them.
     */
    fun copyBlocks(flow: Flow, ids: Set<Int>): List<Block> =
        flow.blocks.filter { it.id in ids }.sortedBy { it.id }.map { b -> b.copy(exits = b.exits.filterValues { it in ids }) }

    /**
     * Adds copied [blocks] with new numbers, their top-left corner at ([x], [y]); connections
     * between them follow the new numbers. Returns the new flow and the new block numbers.
     */
    fun pasteBlocks(flow: Flow, blocks: List<Block>, x: Double, y: Double): Pair<Flow, List<Int>> {
        if (blocks.isEmpty()) return flow to emptyList()
        val left = blocks.minOf { it.x }
        val top = blocks.minOf { it.y }
        var next = flow.nextBlockNumber
        val numbers = blocks.associate { it.id to next++ }
        val pasted = blocks.map { b ->
            b.copy(
                id = numbers.getValue(b.id),
                x = snap(x + b.x - left),
                y = snap(y + b.y - top),
                exits = b.exits.mapNotNull { (port, to) -> numbers[to]?.let { port to it } }.toMap(),
            )
        }
        return flow.copy(blocks = flow.blocks + pasted, nextBlockNumber = next) to pasted.map { it.id }
    }

    /** Copies a block (arguments, outputs, proceed) next to the original, without connections. */
    fun duplicateBlock(flow: Flow, id: Int): Pair<Flow, Int>? {
        val original = flow.block(id) ?: return null
        val newId = flow.nextBlockNumber
        val copy = original.copy(id = newId, x = snap(original.x + 24), y = snap(original.y + 96), exits = emptyMap())
        return flow.copy(blocks = flow.blocks + copy, nextBlockNumber = newId + 1) to newId
    }

    /** Replaces a block (same number) after editing it in the block editor. */
    fun updateBlock(flow: Flow, block: Block): Flow = mapBlock(flow, block.id) { block.copy(x = it.x, y = it.y, exits = it.exits) }

    fun setLocked(flow: Flow, locked: Boolean): Flow = flow.copy(editor = flow.editor.copy(locked = locked))

    fun setProperties(flow: Flow, title: String, description: String): Flow =
        flow.copy(title = title.ifBlank { "Untitled" }, description = description)

    /**
     * All variable names of the flow: assigned outputs plus variables read in expressions and text
     * templates, sorted case-insensitively.
     */
    fun variables(flow: Flow): List<String> {
        val names = LinkedHashSet<String>()
        for (block in flow.blocks) {
            block.outputs.values.filter { it.isNotEmpty() }.forEach { names += it }
            for (value in block.params.values) {
                try {
                    when (value) {
                        is ParamValue.Expr -> names += Expression.parse(value.source).variables
                        is ParamValue.Fixed -> {
                            val v = value.value
                            if (v is JsonPrimitive && v.isString) names += Expression.parseTemplate(v.content).variables
                            // lists of variables (Destructuring assign, Subroutine, Variables give/take)
                            if (v is JsonArray) v.forEach { e -> (e as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.let { names += it.content } }
                        }
                    }
                } catch (e: ExpressionException) {
                    // broken expressions contribute no names
                }
            }
        }
        return names.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** Renames a variable everywhere: output assignments, expressions and text templates. */
    fun renameVariable(flow: Flow, from: String, to: String): Flow {
        if (from == to) return flow
        return flow.copy(
            blocks = flow.blocks.map { block ->
                block.copy(
                    outputs = block.outputs.mapValues { (_, v) -> if (v == from) to else v },
                    params = block.params.mapValues { (_, value) ->
                        when (value) {
                            is ParamValue.Expr -> ParamValue.Expr(VariableRenamer.inExpression(value.source, from, to))
                            is ParamValue.Fixed -> {
                                val v = value.value
                                if (v is JsonPrimitive && v.isString) {
                                    ParamValue.Fixed(JsonPrimitive(VariableRenamer.inTemplate(v.content, from, to)))
                                } else if (v is JsonArray) {
                                    ParamValue.Fixed(JsonArray(v.map { e -> if (e is JsonPrimitive && e.isString && e.content == from) JsonPrimitive(to) else e }))
                                } else {
                                    value
                                }
                            }
                        }
                    },
                )
            },
        )
    }

    private inline fun mapBlock(flow: Flow, id: Int, transform: (Block) -> Block): Flow {
        if (flow.block(id) == null) return flow
        return flow.copy(blocks = flow.blocks.map { if (it.id == id) transform(it) else it })
    }
}
