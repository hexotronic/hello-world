package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockDefinition

/**
 * All blocks of the engine module: the ten basic blocks of Phase 2 and block package 1
 * "Flow & General & Concurrency" of Phase 5 (no Android APIs needed).
 */
object StandardBlocks {
    val package1: List<BlockDefinition> = listOf(
        SubroutineBlock,
        GoToBlock,
        LabelBlock,
        FlowStartBlock,
        FlowStopBlock,
        AndroidVersionBlock,
        ArrayAddBlock,
        ArrayRemoveBlock,
        ArraySetBlock,
        DestructuringAssignBlock,
        DictionaryPutBlock,
        DictionaryRemoveBlock,
        AtomicLoadBlock,
        AtomicStoreBlock,
        AtomicAddLoadBlock,
        AtomicCompareStoreBlock,
        AtomicClearAllBlock,
        VariablesGiveBlock,
        VariablesTakeBlock,
    )

    val all: List<BlockDefinition> = CoreBlocks.all + package1
}
