package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSection
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.expression.Operators
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port

private const val ATOMIC_NOTE = " Every variable may have an atomic counterpart shared by all fibers of the flow; " +
    "it is kept until the flow is altered or cleared."

private val ATOMIC_OUTPUT = OutputSpec("atomic", "Atomic variable", "The variable and the name of its atomic counterpart.",
    OutputSection.VARIABLE)

/** Name of the block's atomic variable; fails if none is chosen. */
private fun BlockContext.atomicName(): String =
    block.outputVariable("atomic") ?: invalidArgument("Atomic variable", "no variable chosen")

private fun atomicSummary(block: Block, verb: String, fallback: String) =
    block.outputVariable("atomic")?.let { "$verb $it" } ?: fallback

/** Atomic load: assigns the stored value to the variable. */
object AtomicLoadBlock : BlockDefinition {
    override val typeId = "concurrency.atomic_load"
    override val displayName = "Atomic load"
    override val description = "Assigns the stored atomic value to the variable.$ATOMIC_NOTE"
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.ACTION
    override val outputs = listOf(ATOMIC_OUTPUT)

    override fun summary(block: Block) = atomicSummary(block, "Load", displayName)

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.atomicName()
        ctx.writeVariable(name, ctx.atomics.load(name))
        return Port.OK
    }
}

/** Atomic store: stores the value of the variable. */
object AtomicStoreBlock : BlockDefinition {
    override val typeId = "concurrency.atomic_store"
    override val displayName = "Atomic store"
    override val description = "Stores the value of the variable as its atomic value.$ATOMIC_NOTE"
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.ACTION
    override val outputs = listOf(ATOMIC_OUTPUT)

    override fun summary(block: Block) = atomicSummary(block, "Store", displayName)

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.atomicName()
        ctx.atomics.store(name, ctx.readVariable(name))
        return Port.OK
    }
}

/** Atomic add & load: adds a delta to the stored value, stores and assigns the sum. */
object AtomicAddLoadBlock : BlockDefinition {
    override val typeId = "concurrency.atomic_add_load"
    override val displayName = "Atomic add & load"
    override val description = "Adds the delta to the stored atomic value, stores the sum and assigns it to the variable.$ATOMIC_NOTE"
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("delta", "Delta value", ParamType.NUMBER, Value.ZERO, help = "Number added to the stored value."),
    )
    override val outputs = listOf(ATOMIC_OUTPUT)

    override fun summary(block: Block) = atomicSummary(block, "Add ${block.paramText("delta") ?: "0"} to", displayName)

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.atomicName()
        val delta = ctx.param("delta")
        val stored = ctx.atomics.load(name)
        // an unset atomic counts as zero of the delta's type, so bigint counters work too
        val base = if (stored === Value.Null && delta is Value.Big) Value.Big(java.math.BigInteger.ZERO) else stored
        val sum = Operators.add(base, delta)
        ctx.atomics.store(name, sum)
        ctx.writeVariable(name, sum)
        return Port.OK
    }
}

/** Atomic compare & store?: stores the variable's value only if the stored value equals the expected one. */
object AtomicCompareStoreBlock : BlockDefinition {
    override val typeId = "concurrency.atomic_compare_store"
    override val displayName = "Atomic compare & store?"
    override val description = "If the stored atomic value equals the expected value it is replaced with the value of " +
        "the variable and the fiber proceeds through YES, otherwise through NO.$ATOMIC_NOTE"
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.DECISION
    override val params = listOf(
        ParamSpec("expected", "Expected value", ParamType.ANY, help = "Value that must be stored; default is null."),
    )
    override val outputs = listOf(ATOMIC_OUTPUT)

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.atomicName()
        if (!Operators.valuesEqual(ctx.atomics.load(name), ctx.param("expected"))) return Port.NO
        ctx.atomics.store(name, ctx.readVariable(name))
        return Port.YES
    }
}

/** Atomic clear all: removes all atomic values of the flow. */
object AtomicClearAllBlock : BlockDefinition {
    override val typeId = "concurrency.atomic_clear_all"
    override val displayName = "Atomic clear all"
    override val description = "Clears all atomic values stored for this flow.$ATOMIC_NOTE"
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        ctx.atomics.clearAll()
        return Port.OK
    }
}

/** Variables take?: takes a set of values given by other fibers (FIFO queue). */
object VariablesTakeBlock : BlockDefinition {
    const val TYPE = "concurrency.variables_take"
    val WHEN_AVAILABLE = ProceedMode("when_available", "When available", "Pause until values are given, then proceed through YES.")

    override val typeId = TYPE
    override val displayName = "Variables take?"
    override val description = "Takes the oldest set of values given by Variables give blocks and assigns them to the " +
        "taken variables, then proceeds through YES. If nothing was given it proceeds through NO, or waits (When available). " +
        "Values are matched by position: the first given variable goes to the first taken one."
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_AVAILABLE)
    override val params = listOf(
        ParamSpec("taken", "Taken variables", ParamType.VARIABLES, section = ParamSection.VARIABLES,
            help = "Assigned with the given values in the same order."),
    )
    override val outputs = listOf(OutputSpec("giver", "Giver fiber URI", "URI of the giving fiber, e.g. to reply."))

    override suspend fun execute(ctx: BlockContext): Port {
        val given = ctx.takeVariables(wait = ctx.proceed == WHEN_AVAILABLE.id) ?: return Port.NO
        ctx.variableNames("taken").forEachIndexed { i, name ->
            if (name != null) ctx.writeVariable(name, given.values.getOrElse(i) { Value.Null })
        }
        ctx.setOutput("giver", Value.Text(given.giverUri))
        return Port.YES
    }
}

/** Variables give: gives variable values to a fiber waiting at a Variables take block. */
object VariablesGiveBlock : BlockDefinition {
    override val typeId = "concurrency.variables_give"
    override val displayName = "Variables give"
    override val description = "Gives the values of variables to another fiber that takes them with a Variables take " +
        "block. The taker queues at least 128 value sets; when full this block fails. Nothing happens if the taker has stopped."
    override val category = BlockCategory.CONCURRENCY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("takerBlock", "Taker block", ParamType.BLOCK, section = ParamSection.OPTIONS,
            blockType = VariablesTakeBlock.TYPE, help = "The receiving Variables take block."),
        ParamSpec("given", "Given variables", ParamType.VARIABLES, section = ParamSection.VARIABLES,
            help = "Their values are given in this order."),
        ParamSpec("takerFiberUri", "Taker fiber URI", ParamType.TEXT,
            help = "URI of the fiber waiting at the Variables take block, e.g. from Fork or Flow start."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val takerBlock = ctx.blockRef("takerBlock") ?: invalidArgument("Taker block", "no block chosen")
        val uri = ctx.textOrNull("takerFiberUri") ?: return Port.OK
        val values = ctx.variableNames("given").map { name -> name?.let(ctx::readVariable) ?: Value.Null }
        ctx.giveVariables(uri, takerBlock, values)
        return Port.OK
    }
}
