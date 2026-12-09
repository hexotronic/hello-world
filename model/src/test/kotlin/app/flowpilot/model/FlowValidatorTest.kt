package app.flowpilot.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowValidatorTest {
    private fun flow(vararg blocks: Block, next: Int? = null) = Flow(
        id = "f",
        title = "t",
        blocks = blocks.toList(),
        nextBlockNumber = next ?: ((blocks.maxOfOrNull { it.id } ?: 0) + 1),
    )

    @Test
    fun `valid flow has no issues`() {
        val f = flow(
            Block(1, "flow.flow_beginning", exits = mapOf(Port.GO to 2)),
            Block(2, "general.variable_set", outputs = mapOf("variable" to "x")),
        )
        assertTrue(FlowValidator.validate(f).isEmpty())
    }

    @Test
    fun `reports structural errors`() {
        val f = flow(
            Block(1, "flow.flow_beginning", exits = mapOf(Port.GO to 7)),
            Block(1, "Bad Type"),
            Block(3, "general.variable_set", outputs = mapOf("variable" to "1abc")),
            next = 2,
        )
        val messages = FlowValidator.validate(f).map { it.message }
        assertTrue(messages.contains("Duplicate block number 1"), messages.toString())
        assertTrue(messages.contains("Invalid block type id 'Bad Type'"))
        assertTrue(messages.contains("Output 'variable' has invalid variable name '1abc'"))
        assertTrue(messages.contains("Port 'go' points to missing block 7"))
        assertTrue(messages.contains("nextBlockNumber 2 must be greater than 3"))
    }

    @Test
    fun `missing flow beginning is a warning`() {
        val issues = FlowValidator.validate(flow(Block(1, "general.variable_set")))
        assertEquals(listOf(FlowIssue.Severity.WARNING), issues.map { it.severity })
    }
}
