package app.flowpilot.blocks

import app.flowpilot.engine.ClaudeFlows
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LlmChat
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.FlowJson
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/** Speak file, voice questions with connected blocks, and the File argument of the AI blocks. */
class SpeakFileBlockTest {
    private val fakes = Fakes()
    private val sent = mutableListOf<String>()
    private val host = AiHost { _, _, _ ->
        object : LlmChat {
            override suspend fun send(message: String): String {
                sent += message
                return "Answer ${sent.size}"
            }
        }
    }

    @BeforeEach
    fun setUp() {
        File(fakes.root, "bill.txt").writeText("The bill is 25 Euro.")
    }

    private suspend fun TestScope.run(type: String, params: Map<String, ParamValue>, outputs: Map<String, String> = emptyMap(), message: String = "done", proceed: String? = null): FlowEngine {
        val engine = engineWith(fakes, host)
        engine.start(testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs, proceed = proceed), log(3, message)))
        advanceUntilIdle()
        return engine
    }

    private fun FlowEngine.failures() = log.entries("flow-1").filter { it.level == LogLevel.FAILURE }.map { it.message }

    @Test
    fun `the example flow answers spoken questions about a file until stop`() = runTest {
        val flow = FlowJson.decode(ClaudeFlows.normalize(File("../docs/flows/voice_questions.json").readText())).flow
        val withFile = flow.copy(blocks = flow.blocks.map { if (it.type == "general.ai_ask") it.copy(params = it.params + ("file" to fixed("bill.txt"))) else it })
        val engine = engineWith(fakes, host)
        assertEquals(emptyList<String>(), ClaudeFlows.check(flow, engine.registry))
        for (end in listOf(listOf("Stop."), emptyList())) {
            sent.clear()
            fakes.audio.spoken.clear()
            fakes.media.speech = emptyList()
            fakes.media.speechQueue += listOf("How much is it?", "When?") + end
            engine.start(withFile)
            advanceUntilIdle()
            assertFalse(engine.isRunning(flow.id))
            assertEquals(listOf("How much is it?", "When?").map { "$it\n\n<input>\nThe bill is 25 Euro.\n</input>" }, sent)
            assertEquals(listOf("Answer 1", "Answer 2"), fakes.audio.spoken.map { it.text })
        }
        assertEquals(emptyList<String>(), engine.log.entries(flow.id).filter { it.level == LogLevel.FAILURE }.map { it.message })
    }

    @Test
    fun `a file is read aloud in parts`() = runTest {
        File(fakes.root, "book.txt").writeText((1..1000).joinToString(" ") { "Sentence $it." })
        run("sound.speak_file", mapOf("file" to fixed("book.txt")), proceed = "when_complete")
        assertEquals(true, fakes.audio.spoken.size > 3)
        assertTrue(fakes.audio.spoken.last().text.endsWith("Sentence 1000."))
        fakes.audio.spoken.clear()
        run("sound.speak_file", mapOf("file" to fixed("book.txt"), "start" to fixed(99)))
        assertTrue(fakes.audio.spoken.single().text.length < 200)
        assertTrue("No such file" in run("sound.speak_file", mapOf("file" to fixed("gone.txt"))).failures().first())
    }

    @Test
    fun `AI ask takes a file`() = runTest {
        run("general.ai_ask", mapOf("prompt" to fixed("How much?"), "file" to fixed("bill.txt")))
        assertEquals("How much?\n\n<input>\nThe bill is 25 Euro.\n</input>", sent.single())
    }
}
