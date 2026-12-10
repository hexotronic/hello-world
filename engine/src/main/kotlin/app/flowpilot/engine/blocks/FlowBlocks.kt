package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.FlowUris
import app.flowpilot.engine.LogLevel
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port

/** Short text of a parameter for block summaries: the expression source or the fixed value. */
internal fun Block.paramText(id: String): String? = when (val p = params[id]) {
    is ParamValue.Expr -> p.source.takeIf { it.isNotBlank() }
    is ParamValue.Fixed -> p.value.toString().removeSurrounding("\"").takeIf { it.isNotEmpty() && it != "null" }
    null -> null
}

/** Flow beginning: starting point of a flow; a started fiber proceeds through GO. */
object FlowBeginningBlock : BlockDefinition {
    override val typeId = "flow.flow_beginning"
    override val displayName = "Flow beginning"
    override val description = "Starting point of the flow. Starting the flow creates a new fiber that proceeds immediately."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.GO)
    override val hasInput = false
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown in the start list instead of the flow title.",
            section = ParamSection.OPTIONS),
        ParamSpec("parallelLaunch", "Parallel launch", ParamType.BOOLEAN, Value.FALSE,
            help = "Allow parallel launches from this block", section = ParamSection.OPTIONS),
        ParamSpec("hideFromStartList", "Hidden", ParamType.BOOLEAN, Value.FALSE,
            help = "Don't show in list of starting points", section = ParamSection.OPTIONS),
    )
    override val outputs = listOf(
        OutputSpec("payload", "Payload", "Value given by the starter, e.g. Flow start."),
        OutputSpec("fiberUri", "Fiber URI (deprecated)", "URI of the started fiber (deprecated in Automate)."),
    )

    override fun summary(block: Block) = block.paramText("title") ?: displayName

    override fun currentValues(flow: Flow, block: Block) = listOf("Flow URI" to FlowUris.beginning(flow.id, block.id))

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.setOutput("payload", ctx.startPayload)
        ctx.setOutput("fiberUri", Value.Text(ctx.fiberUri))
        return Port.GO
    }
}

/** Fork: starts a new fiber with a copy of the variables; the child proceeds through NEW. */
object ForkBlock : BlockDefinition {
    override val typeId = "flow.fork"
    override val displayName = "Fork"
    override val description = "Starts a new child fiber with a clone of this fiber's variables. The child proceeds through NEW, this fiber through OK."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.NEW)
    override val params = listOf(
        ParamSpec("stopWithParent", "Stop with parent", ParamType.BOOLEAN, Value.FALSE,
            help = "Also stop the new fiber when this fiber stops."),
    )
    override val outputs = listOf(
        OutputSpec("childFiberUri", "Child fiber URI", "Assigned in the forking (parent) fiber only."),
        OutputSpec("parentFiberUri", "Parent fiber URI", "Assigned in the new (child) fiber only."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val child = ctx.fork(
            port = Port.NEW,
            stopWithParent = ctx.param("stopWithParent").truthy,
            childOutputs = mapOf("parentFiberUri" to Value.Text(ctx.fiberUri)),
        )
        ctx.setOutput("childFiberUri", Value.Text(child))
        return Port.OK
    }
}

/** Fiber stop: stops another fiber, or this one when the URI is empty. */
object FiberStopBlock : BlockDefinition {
    override val typeId = "flow.fiber_stop"
    override val displayName = "Fiber stop"
    override val description = "Stops another fiber, e.g. from Fork or Flow start. Without URI nothing is stopped. The own fiber stops at an unconnected dot."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.ACTION
    override val params = listOf(ParamSpec("fiberUri", "Fiber URI", ParamType.TEXT))

    override fun summary(block: Block) = block.paramText("fiberUri")?.let { "Stop $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        // Automate: without a Fiber URI the block does nothing (RESEARCH §12.7)
        val uri = ctx.param("fiberUri").takeIf { it !== Value.Null && it.toText().isNotEmpty() }?.toText()
        if (uri != null) ctx.stopFiber(uri)
        return Port.OK
    }
}

/** Fiber stopped?: checks or waits until a fiber has stopped. */
object FiberStoppedBlock : BlockDefinition {
    val WHEN_STOPPED = ProceedMode("when_stopped", "When stopped", "Pause until the fiber has stopped.")

    override val typeId = "flow.fiber_stopped"
    override val displayName = "Fiber stopped?"
    override val description = "Checks whether a fiber has stopped, either manually or by a failure. A Fiber URI of null counts as stopped."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_STOPPED)
    override val params = listOf(ParamSpec("fiberUri", "Fiber URI", ParamType.TEXT))

    override suspend fun execute(ctx: BlockContext): Port {
        val value = ctx.param("fiberUri")
        val uri = if (value === Value.Null || value.toText().isEmpty()) null else value.toText()
        if (uri != null && ctx.proceed == WHEN_STOPPED.id) {
            ctx.awaitFiberStopped(uri)
            return Port.YES
        }
        return if (ctx.isFiberStopped(uri)) Port.YES else Port.NO
    }
}

/** Failure catch: following failures of this fiber proceed through FAIL instead of stopping it. */
object FailureCatchBlock : BlockDefinition {
    override val typeId = "flow.failure_catch"
    override val displayName = "Failure catch"
    override val description = "Catches failures of the blocks this fiber executes afterwards and proceeds through FAIL. " +
        "Only failures of the current fiber are caught, not of child fibers."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.FAIL)
    override val params = listOf(
        ParamSpec("retryLimit", "Retry limit", ParamType.NUMBER, Value.of(3),
            help = "How many failures may proceed through FAIL before the fiber stops."),
    )
    override val outputs = listOf(
        OutputSpec("retryCount", "Retry count", "Failures caught since the block was last entered through IN."),
        OutputSpec("failureBlockId", "Failure block id", "Number of the block that failed."),
        OutputSpec("failureType", "Failure type"),
        OutputSpec("failureMessage", "Failure message"),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val limit = ctx.param("retryLimit").toNumber()
        ctx.armFailureCatch(if (limit.isNaN()) 3 else limit.toInt())
        ctx.setOutput("retryCount", Value.ZERO)
        return Port.OK
    }
}

/** Log append: writes a line to the flow log. */
object LogAppendBlock : BlockDefinition {
    override val typeId = "flow.log_append"
    override val displayName = "Log append"
    override val description = "Appends a message to the flow log. Messages are cut to about 2048 characters."
    override val category = BlockCategory.FLOW
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true),
        ParamSpec("onlyWhenLoggingEnabled", "Only when logging enabled", ParamType.BOOLEAN, Value.FALSE),
    )

    override fun summary(block: Block) = block.paramText("message")?.let { "Log $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        if (!ctx.param("onlyWhenLoggingEnabled").truthy || ctx.settings.loggingEnabled) {
            ctx.log(ctx.param("message").toText().take(MAX_MESSAGE), LogLevel.INFO)
        }
        return Port.OK
    }

    /** Automate truncates log messages to ~2048 characters (RESEARCH §12.7). */
    const val MAX_MESSAGE = 2048
}

/** Raised by blocks for invalid arguments. */
internal fun invalidArgument(label: String, detail: String): Nothing =
    throw BlockFailure("$label: $detail", "IllegalArgument")
