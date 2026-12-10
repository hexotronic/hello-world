package app.flowpilot.engine.blocks

import app.flowpilot.engine.BlockDefinition

/**
 * All blocks of the engine module (no Android APIs needed): the ten basic blocks of Phase 2,
 * block package 1 "Flow & General & Concurrency" and the time blocks of package 2. The Android
 * blocks of package 2 and later live in the module `blocks`.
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

    /** Package 2 "Time & Interface": the blocks that need no Android API. */
    val package2: List<BlockDefinition> = listOf(
        TimeAwaitBlock,
        TimeWindowBlock,
    )

    val all: List<BlockDefinition> = CoreBlocks.all + package1 + package2
}
