package app.flowpilot.blocks

import app.flowpilot.engine.Assistant
import app.flowpilot.engine.ChatEntry
import app.flowpilot.engine.LlmChat
import app.flowpilot.model.Flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The on-device assistant's tool loop with a scripted model (RESEARCH §56). */
@OptIn(ExperimentalCoroutinesApi::class)
class AssistantTest {
    private val fakes = Fakes()

    /** A model that answers from a script and records what it was sent. */
    private class ScriptedModel(vararg replies: String) : LlmChat {
        val replies = ArrayDeque(replies.toList())
        val sent = mutableListOf<String>()
        override suspend fun send(message: String): String {
            sent += message
            return replies.removeFirst()
        }
    }

    private fun kotlinx.coroutines.test.TestScope.assistant(allowed: Set<String>, saved: MutableList<Flow> = mutableListOf()): Assistant {
        val engine = engineWith(fakes)
        return Assistant(engine.registry, engine, { allowed }, { f -> f.also { saved += it } })
    }

    @Test
    fun `the model finds and runs an allowed block and answers with its result`() = runTest {
        fakes.power.battery = fakes.power.battery.copy(level = 42)
        val model = ScriptedModel(
            "Let me check.\nCALL {\"tool\": \"find_blocks\", \"query\": \"battery level\"}",
            "CALL {\"tool\": \"run_block\", \"type\": \"battery.level\", \"params\": {\"min\": 0, \"max\": 50}}",
            "Your battery is at 42 %.",
        )
        val entries = mutableListOf<ChatEntry>()
        val answer = assistant(setOf("battery.level")).ask(model, "How full is my battery?") { entries += it }
        assertEquals("Your battery is at 42 %.", answer)
        val found = model.sent[1]
        assertTrue(found.startsWith("RESULT ") && found.contains("`battery.level`"), found)
        val ran = model.sent[2]
        assertTrue(ran.contains("\"port\":\"yes\"") && ran.contains("\"level\":42"), ran)
        assertEquals(listOf(ChatEntry.Role.ASSISTANT, ChatEntry.Role.TOOL, ChatEntry.Role.TOOL, ChatEntry.Role.TOOL, ChatEntry.Role.TOOL, ChatEntry.Role.ASSISTANT),
            entries.map { it.role })
    }

    @Test
    fun `blocks the user hasn't allowed are refused and not listed`() = runTest {
        val a = assistant(setOf("battery.level"))
        val listed = a.findBlocks("sms send")["blocks"]!!.jsonArray
        assertTrue(listed.isEmpty())
        val e = org.junit.jupiter.api.assertThrows<app.flowpilot.engine.BlockFailure> {
            a.execute(kotlinx.serialization.json.Json.parseToJsonElement(
                """{"tool": "run_block", "type": "messaging.sms_send", "params": {"phoneNumber": "1", "message": "x"}}""",
            ).jsonObject)
        }
        assertTrue(e.message!!.contains("hasn't allowed"), e.message)
        assertTrue(fakes.messaging.sent.isEmpty())
    }

    @Test
    fun `create_flow saves a checked flow without starting it`() = runTest {
        val saved = mutableListOf<Flow>()
        val a = assistant(emptySet(), saved)
        val ok = a.createFlow(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"title": "Hello", "blocks": [{"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}},
               {"id": 2, "type": "interface.toast_show", "params": {"message": "Hi"}}]}""",
        ).jsonObject)
        assertEquals("Hello", ok["saved"]!!.jsonPrimitive.content)
        assertEquals(1, saved.size)
        val bad = a.createFlow(kotlinx.serialization.json.Json.parseToJsonElement("""{"blocks": [{"id": 1, "type": "no.such"}]}""").jsonObject)
        assertTrue(bad["error"]!!.jsonPrimitive.content.contains("Unknown block type"))
    }

    @Test
    fun `tool calls are found in free text`() {
        assertEquals("find_blocks", Assistant.parseCall("Sure! CALL {\"tool\": \"find_blocks\", \"query\": \"a } b\"} thanks")!!["tool"]!!.jsonPrimitive.content)
        assertEquals(null, Assistant.parseCall("No tools needed."))
    }
}
