package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockDefinition

/** The ten basic blocks of Phase 2 (flow control, variables, decisions, waiting, logging). */
object CoreBlocks {
    val all: List<BlockDefinition> = listOf(
        FlowBeginningBlock,
        VariableSetBlock,
        ExpressionDecisionBlock,
        DelayBlock,
        ForkBlock,
        FiberStopBlock,
        FiberStoppedBlock,
        FailureCatchBlock,
        ForEachBlock,
        LogAppendBlock,
    )
}
