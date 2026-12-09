package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.expression.Value
import app.flowpilot.expression.shallowCopy
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlin.math.floor

/** Variable set: assigns a value to a variable of this fiber. */
object VariableSetBlock : BlockDefinition {
    override val typeId = "general.variable_set"
    override val displayName = "Variable set"
    override val description = "Sets a variable of the current fiber to the given value."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.ACTION
    override val params = listOf(ParamSpec("value", "Value", ParamType.ANY))
    override val outputs = listOf(OutputSpec("variable", "Variable"))

    override fun summary(block: Block): String {
        val name = block.outputVariable("variable") ?: return displayName
        return "$name = ${block.paramText("value") ?: "null"}"
    }

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.setOutput("variable", ctx.param("value"))
        return Port.OK
    }
}

/** Expression true?: decides by the truthiness of an expression. */
object ExpressionDecisionBlock : BlockDefinition {
    override val typeId = "general.expression_decision"
    override val displayName = "Expression true?"
    override val description = "Proceeds through YES if the expression is true, otherwise through NO. " +
        "False are null, 0, NaN, empty text, empty array and empty dictionary."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.DECISION
    override val params = listOf(ParamSpec("formula", "Expression", ParamType.ANY))

    override fun summary(block: Block) = block.paramText("formula")?.let { "$it ?" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port =
        if (ctx.param("formula").truthy) Port.YES else Port.NO
}

/**
 * For each: iterates the elements of an array, entries of a dictionary, characters of a text or
 * a number of times. Each iteration proceeds through DO; looping back into the block continues
 * with the next entry; when done (or Until is true) it proceeds through OK.
 * A shallow copy of the container is iterated, so the loop may modify the original.
 */
object ForEachBlock : BlockDefinition {
    override val typeId = "general.for_each"
    override val displayName = "For each"
    override val description = "Iterates over each element in an array, entry in a dictionary, character in a text, or a number of times."
    override val category = BlockCategory.GENERAL
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.DO)
    override val params = listOf(
        ParamSpec("container", "Container", ParamType.ANY, help = "Array, dictionary, text or number of iterations."),
        ParamSpec("until", "Until", ParamType.ANY, help = "Stop iterating when true; may use the output variables.",
            section = ParamSection.CONDITION),
    )
    override val outputs = listOf(
        OutputSpec("entryValue", "Entry value", "Element, dictionary value or character (number: the index; assumed)."),
        OutputSpec("entryIndex", "Entry index", "Iteration count, starting at 0."),
        OutputSpec("dictionaryKey", "Dictionary key", "Key of the dictionary entry."),
    )

    override fun summary(block: Block) = block.paramText("container")?.let { "For each in $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        var state = ctx.state as? Value.Arr
        if (state == null) {
            state = Value.Arr(mutableListOf(ctx.param("container").shallowCopy(), Value.ZERO))
        }
        val container = state.items[0]
        val index = state.items[1].toNumber().toInt()
        val size = when (container) {
            is Value.Arr -> container.items.size
            is Value.Dict -> container.entries.size
            is Value.Text -> container.value.length
            Value.Null -> 0
            else -> container.toNumber().let { if (it.isNaN() || it <= 0) 0 else floor(it).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt() }
        }
        if (index >= size) {
            ctx.state = Value.Null
            return Port.OK
        }
        when (container) {
            is Value.Arr -> ctx.setOutput("entryValue", container.items[index])
            is Value.Dict -> {
                val entry = container.entries.entries.elementAt(index)
                ctx.setOutput("entryValue", entry.value)
                ctx.setOutput("dictionaryKey", Value.Text(entry.key))
            }
            is Value.Text -> ctx.setOutput("entryValue", Value.Text(container.value[index].toString()))
            else -> ctx.setOutput("entryValue", Value.of(index))
        }
        ctx.setOutput("entryIndex", Value.of(index))
        state.items[1] = Value.of(index + 1)
        ctx.state = state
        if (ctx.isParamSet("until") && ctx.param("until").truthy) {
            ctx.state = Value.Null
            return Port.OK
        }
        return Port.DO
    }
}

/** Delay: pauses the fiber for a duration in seconds. */
object DelayBlock : BlockDefinition {
    val INEXACT = ProceedMode("inexact", "Inexact", "The delay may be prolonged so that alarms are batched, saving battery.")
    val EXACT = ProceedMode("exact", "Exact", "As accurate as possible.")

    override val typeId = "date_time.delay"
    override val displayName = "Delay"
    override val description = "Pauses the fiber for the given duration in seconds."
    override val category = BlockCategory.DATE_TIME
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(INEXACT, EXACT)
    override val params = listOf(
        ParamSpec("duration", "Duration", ParamType.DURATION, Value.ZERO,
            help = "Length of the delay in seconds; fractions like 0.5 are allowed."),
        ParamSpec("wakeUp", "Wake up", ParamType.BOOLEAN, Value.FALSE, help = "Wake the device from sleep."),
    )

    override fun summary(block: Block) = block.paramText("duration")?.let { "Delay $it s" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val seconds = ctx.param("duration").toNumber()
        if (seconds.isNaN() || seconds < 0) invalidArgument("Duration", "must be a non-negative number of seconds")
        ctx.sleep(seconds, exact = ctx.proceed == EXACT.id, wakeUp = ctx.param("wakeUp").truthy)
        return Port.OK
    }
}
