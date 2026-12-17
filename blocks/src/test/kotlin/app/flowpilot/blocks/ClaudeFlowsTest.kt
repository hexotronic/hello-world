package app.flowpilot.blocks

import app.flowpilot.engine.ClaudeFlows
import app.flowpilot.model.FlowFormatException
import app.flowpilot.model.FlowJson
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Building flows in an AI chat: prompt, pasted answers, checks. */
@OptIn(ExperimentalCoroutinesApi::class)
class ClaudeFlowsTest {
    private val fakes = Fakes()
    private val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth,
        fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera,
        fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)

    private val answer = """
        Here is your flow:
        ```json
        {"flow": {"title": "Battery warning", "blocks": [
          {"id": 1, "type": "flow.flow_beginning", "exits": {"GO": 2}},
          {"id": 2, "type": "battery.level", "proceed": "when_changed", "params": {"min": 0, "max": 20},
           "outputs": {"level": "lvl"}, "exits": {"yes": 3, "no": 2}},
          {"id": 3, "type": "interface.toast_show", "params": {"message": "Battery {lvl}%"}, "exits": {"ok": 4}},
          {"id": 4, "type": "general.variable_set", "params": {"value": "=lvl * 2"}, "outputs": {"variable": "double"}}
        ]}}
        ```
        Paste it into FlowPilot.
    """.trimIndent()

    @Test
    fun `the prompt lists every block with ports and params`() {
        val prompt = ClaudeFlows.prompt(registry)
        assertTrue(prompt.contains("`flow.flow_beginning` — Flow beginning [special] ports: go (no IN)"), prompt.take(3000))
        assertTrue(prompt.contains("`interface.toast_show` — Toast show"))
        assertTrue(registry.all.all { prompt.contains("`${it.typeId}`") })
        assertTrue(prompt.contains("## Functions") && prompt.contains("dateFormat"))
        // small enough for a clipboard and a chat message
        assertTrue(prompt.length < 400_000, "${prompt.length}")
    }

    @Test
    fun `a chat answer becomes a valid flow document`() {
        val flow = FlowJson.decode(ClaudeFlows.normalize(answer)).flow
        assertEquals("Battery warning", flow.title)
        assertEquals(5, flow.nextBlockNumber)
        val level = flow.block(2)!!
        assertEquals(ParamValue.Fixed(JsonPrimitive(20)), level.params["max"])
        assertEquals(mapOf(Port.YES to 3, Port.NO to 2), level.exits)
        assertEquals(Port.GO, flow.block(1)!!.exits.keys.single())
        assertEquals(ParamValue.Expr("lvl * 2"), flow.block(4)!!.params["value"])
        // laid out top-down
        assertEquals(0.0, flow.block(1)!!.y)
        assertTrue(flow.block(3)!!.y > flow.block(2)!!.y)
        assertEquals(emptyList<String>(), ClaudeFlows.check(flow, registry))
    }

    @Test
    fun `a bare flow object without fences is accepted, wrong blocks are reported`() {
        val text = """{"title": "x", "blocks": [{"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}},
            {"id": 2, "type": "made.up_block"}, {"id": 3, "type": "interface.toast_show", "exits": {"yes": 1}}]}"""
        val flow = FlowJson.decode(ClaudeFlows.normalize(text)).flow
        val issues = ClaudeFlows.check(flow, registry)
        assertTrue(issues.any { it.contains("Unknown block type 'made.up_block'") }, issues.toString())
        assertTrue(issues.any { it.startsWith("Block 3:") && it.contains("'yes'") }, issues.toString())
    }

    @Test
    fun `text without a flow is refused clearly`() {
        assertThrows<FlowFormatException> { ClaudeFlows.normalize("Sorry, I can't do that.") }
        assertThrows<FlowFormatException> { ClaudeFlows.normalize("""{"something": 1}""") }
    }

    @Test
    fun `a pasted flow runs`() = runTest {
        val flow = FlowJson.decode(ClaudeFlows.normalize("""```json
            {"flow": {"title": "t", "blocks": [{"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}},
              {"id": 2, "type": "flow.log_append", "params": {"message": "{1 + 2} done"}}]}}
            ```""")).flow
        val engine = engineWith(fakes)
        engine.start(flow.copy(id = "flow-1"))
        advanceUntilIdle()
        assertEquals(listOf("3 done"), engine.appended())
    }

    /** Writes the prompt for docs/AI_PROMPT.md (copied there by hand when blocks change). */
    @Test
    fun `prompt file is written to the build directory`() {
        java.io.File("build/ai-prompt.md").writeText(ClaudeFlows.prompt(registry))
    }
}
