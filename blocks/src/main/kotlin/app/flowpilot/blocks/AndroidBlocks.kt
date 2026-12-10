package app.flowpilot.blocks

import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.blocks.StandardBlocks

/** Blocks that need Android, created with the platform [UiHosts] they use. */
object AndroidBlocks {
    /** Package 2 "Time & Interface" (the time blocks without Android are in StandardBlocks.package2). */
    fun package2(hosts: UiHosts): List<BlockDefinition> = listOf(
        TimePickBlock(hosts),
        DatePickBlock(hosts),
        DurationPickBlock(hosts),
        TimeZoneGetBlock(hosts),
        FlowPickBlock(hosts),
        FlowBeginningPickBlock(hosts),
        ToastShowBlock(hosts),
        NotificationShowBlock(hosts),
        NotificationCancelBlock(hosts),
        DialogMessageBlock(hosts),
        DialogConfirmBlock(hosts),
        DialogInputBlock(hosts),
        DialogChoiceBlock(hosts),
        DialogNumberBlock(hosts),
        ClipboardGetBlock(hosts),
        ClipboardSetBlock(hosts),
    )

    /** All blocks of FlowPilot: the engine's standard blocks plus the Android blocks. */
    fun registry(hosts: UiHosts): BlockRegistry = BlockRegistry(StandardBlocks.all + package2(hosts))
}
