package app.flowpilot.engine

import app.flowpilot.engine.blocks.paramText
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowValidator
import app.flowpilot.model.ParamValue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** One entry of a flow's list of starting points. [title] is null when the block has none. */
data class StartingPoint(val blockId: Int, val title: String?)

/**
 * The list of starting points shown by Start: every Flow beginning, lowest number first, without
 * those marked "Hidden" ("Don't show in list of starting points"). A Hidden argument given as an
 * expression cannot be known before the run, so such a block is listed.
 */
object StartingPoints {
    fun of(flow: Flow): List<StartingPoint> =
        flow.blocksOfType(FlowValidator.FLOW_BEGINNING_TYPE)
            .sortedBy { it.id }
            .filterNot { block ->
                val hidden = block.params["hideFromStartList"] as? ParamValue.Fixed
                (hidden?.value as? JsonPrimitive)?.booleanOrNull == true
            }
            .map { StartingPoint(it.id, it.paramText("title")) }
}
