package app.flowpilot.editor

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.ProceedMode
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Subtitle and flowchart text of blocks as in Automate (video V12). */
class BlockLabelTest {
    private class Decision(override val displayName: String) : BlockDefinition {
        override val typeId = "test.decision"
        override val description = "Test."
        override val category = BlockCategory.GENERAL
        override val kind = BlockKind.DECISION
        override val proceedModes = listOf(ProceedMode.IMMEDIATELY, ProceedMode("when_changed", "When changed"))
        override fun summary(block: Block) = block.comment?.let { "$displayName \"$it\"" } ?: displayName
        override suspend fun execute(ctx: BlockContext) = Port.YES
    }

    @Test
    fun `subtitle is the first sentence`() {
        assertEquals("Checks the battery charge level.", shortDescription("Checks the battery charge level. With a minimum …"))
        assertEquals(
            "Runs an app, e.g. a browser, in the foreground.",
            shortDescription("Runs an app, e.g. a browser, in the foreground. More text."),
        )
        assertEquals("Single sentence", shortDescription("Single sentence"))
        assertEquals("Ends with a path in /sdcard.", shortDescription("Ends with a path in /sdcard. (Then more.)"))
    }

    @Test
    fun `waiting decisions read When`() {
        val media = Decision("Media playing?")
        val block = Block(2, "test.decision", comment = "org.example.player")
        assertEquals("Media playing? \"org.example.player\"", blockLabel(media, block))
        assertEquals("When media playing \"org.example.player\"", blockLabel(media, block.copy(proceed = "when_changed")))
        assertEquals("When media playing", blockLabel(media, block.copy(proceed = "when_changed", comment = null)))
        assertEquals("When Wi-Fi connected", blockLabel(Decision("Wi-Fi connected?"), Block(2, "t", proceed = "when_changed")))
        assertEquals("unknown.type", blockLabel(null, Block(2, "unknown.type")))
    }
}
