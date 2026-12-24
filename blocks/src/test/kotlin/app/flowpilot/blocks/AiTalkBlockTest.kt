package app.flowpilot.blocks

import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LlmChat
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/** AI talk, Speak file and the File argument of the AI blocks. */
class AiTalkBlockTest {
    private val fakes = Fakes()
    private val sent = mutableListOf<String>()
    private val remembered = mutableListOf<Int>()
    private val host = AiHost { _, _, examples ->
        remembered += examples.size
        object : LlmChat {
            override suspend fun send(message: String): String {
                sent += message
                return "**Answer** ${sent.size}"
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
    fun `questions about a file are answered aloud until nobody asks`() = runTest {
        fakes.media.speechQueue += listOf("How much is it?", "When?", "Danke.")
        val engine = run("general.ai_talk", mapOf("file" to fixed("bill.txt"), "say" to fixed("Ask me"), "engine" to fixed("voice:")), mapOf("answer" to "a", "conversation" to "c"), "{a} {#c} {c[0][\"question\"]}")
        assertEquals(listOf("**Answer** 2 2 How much is it?"), engine.appended(), engine.failures().toString())
        assertEquals("How much is it?\n\n<input>\nThe bill is 25 Euro.\n</input>", sent[0])
        // the second question knows the first
        assertEquals(listOf(0, 1), remembered)
        assertEquals(listOf("Ask me", "Answer 1", "Answer 2"), fakes.audio.spoken.map { it.text })
        assertTrue(fakes.audio.spoken.all { it.engine == "voice:" })
    }

    @Test
    fun `the first question needs no microphone`() = runTest {
        val engine = run("general.ai_talk", mapOf("file" to fixed("bill.txt"), "prompt" to fixed("Summarize"), "max" to fixed(1)))
        assertEquals(listOf("done"), engine.appended(), engine.failures().toString())
        assertEquals(1, sent.size)
        assertEquals(0, fakes.media.speechSpecs.size)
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
