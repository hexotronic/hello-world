package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.expression.Operators
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port

/** Text of an argument, or null when it is null or empty. */
internal fun BlockContext.textOrNull(id: String): String? =
    param(id).takeIf { it !== Value.Null }?.toText()?.takeIf { it.isNotEmpty() }

/**
 * Subroutine: runs the NEW path in a new fiber with a clone of the variables, waits until that
 * fiber has stopped and copies the returned variables back (Automate doc, RESEARCH §13).
 */
object SubroutineBlock : BlockDefinition {
    override val typeId = "flow.subroutine"
    override val displayName = "Subroutine"
    override val description = "Runs the blocks of the NEW path in a new fiber and waits until it stops. " +
        "The new fiber starts with a clone of the variables and stops with this fiber; " +
        "the returned variables are copied back when it stops. This fiber then proceeds through OK."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.NEW)
    override val params = listOf(
        ParamSpec("returned", "Returned variables", ParamType.VARIABLES, section = ParamSection.VARIABLES,
            help = "Copied from the subroutine fiber when it stops."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.runSubroutine(Port.NEW, ctx.variableNames("returned").filterNotNull())
        return Port.OK
    }
}

/** Label: destination of Go to; passes through to OK. */
object LabelBlock : BlockDefinition {
    const val TYPE = "flow.label"

    override val typeId = TYPE
    override val displayName = "Label"
    override val description = "Does nothing; a destination for Go to blocks with the same label value."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK)
    override val params = listOf(
        ParamSpec("value", "Label value", ParamType.ANY, section = ParamSection.OPTIONS,
            help = "A constant, e.g. \"retry\" or 3."),
    )

    override fun summary(block: Block) = block.paramText("value")?.let { "Label $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port = Port.OK
}

/** Go to: jumps to the Label block whose value equals the label value; N/A if there is none. */
object GoToBlock : BlockDefinition {
    override val typeId = "flow.go_to"
    override val displayName = "Go to"
    override val description = "Continues at the Label block whose label value equals the given value " +
        "(compared like the = operator). Proceeds through N/A if no label has this value. Use sparingly."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.NA)
    override val params = listOf(
        ParamSpec("value", "Label value", ParamType.ANY, help = "Decides which Label to go to."),
    )

    override fun summary(block: Block) = block.paramText("value")?.let { "Go to $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.param("value")
        val target = ctx.flow.blocksOfType(LabelBlock.TYPE).sortedBy { it.id }
            .firstOrNull { Operators.valuesEqual(ctx.paramOf(it, "value"), wanted) }
        if (target != null) ctx.jumpTo(target.id)
        return Port.NA
    }
}

/** Flow start: starts a flow at a Flow beginning given by its URI. */
object FlowStartBlock : BlockDefinition {
    override val typeId = "flow.flow_start"
    override val displayName = "Flow start"
    override val description = "Starts a flow at a specific Flow beginning block. Copy the Flow URI from the " +
        "\"Current values\" of that Flow beginning. This fiber proceeds immediately."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("stopWithParent", "Stop with parent", ParamType.BOOLEAN, Value.FALSE, section = ParamSection.OPTIONS,
            help = "Also stop the started fiber when this fiber stops."),
        ParamSpec("flowUri", "Flow URI", ParamType.TEXT, help = "URI of the Flow beginning to start.", picker = ParamPicker.FLOW_BEGINNING),
        ParamSpec("payload", "Payload", ParamType.ANY, help = "Passed to the Payload output of the Flow beginning."),
    )
    override val outputs = listOf(OutputSpec("fiberUri", "Fiber URI", "URI of the started fiber."))

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.textOrNull("flowUri") ?: invalidArgument("Flow URI", "missing")
        val fiber = ctx.startFlow(uri, ctx.param("payload"), ctx.param("stopWithParent").truthy)
        ctx.setOutput("fiberUri", Value.Text(fiber))
        return Port.OK
    }
}

/** Flow stop: stops all fibers of a flow; without URI (or this flow's URI) including the own one. */
object FlowStopBlock : BlockDefinition {
    override val typeId = "flow.flow_stop"
    override val displayName = "Flow stop"
    override val description = "Stops a flow and all its fibers. Without Flow URI, or with the URI of this flow, " +
        "the current fiber stops here as well; otherwise it proceeds immediately."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("flowUri", "Flow URI", ParamType.TEXT, help = "URI of the flow (without beginning); default is this flow.", picker = ParamPicker.FLOW),
    )

    override fun summary(block: Block) = block.paramText("flowUri")?.let { "Stop $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.stopFlow(ctx.textOrNull("flowUri"))
        return Port.OK
    }
}
