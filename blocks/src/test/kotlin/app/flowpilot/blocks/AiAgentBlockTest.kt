package app.flowpilot.blocks

import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LlmChat
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** AI agent? with a scripted model: steps, limits, permissions, questions and the screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class AiAgentBlockTest {
    private val fakes = Fakes()
    private val replies = ArrayDeque<String>()
    private val sent = mutableListOf<String>()
    private var system = ""
    private var history = emptyList<Pair<String, String>>()
    private var closed = 0
    private var allowed = setOf("battery.level", "sound.flashlight_set_state", "messaging.sms_send", "date_time.delay", "general.ai_agent")
    private val saved = mutableListOf<Flow>()

    private val ai = AiHost { instructions, _, examples ->
        system = instructions
        history = examples
        object : LlmChat {
            override suspend fun send(message: String): String {
                sent += message
                return replies.removeFirstOrNull() ?: awaitCancellation()
            }

            override fun close() { closed++ }
        }
    }

    private fun call(json: String) = "CALL {\"tool\": $json}"
    private fun block(type: String, params: String = "{}") = call("\"run_block\", \"type\": \"$type\", \"params\": $params")

    private fun TestScope.engine(): FlowEngine {
        lateinit var engine: FlowEngine
        val agent = object : AgentHost {
            override val engine get() = engine
            override fun allowed() = allowed
            override suspend fun saveFlow(flow: Flow) = flow.copy(id = "new").also { saved += it }
            override val ownPackage = "app.flowpilot"
        }
        engine = engineWith(fakes, ai, agent)
        return engine
    }

    private suspend fun FlowEngine.agent(vararg params: Pair<String, ParamValue>) = start(
        Flow(
            id = "flow-1", title = "Test",
            blocks = listOf(
                begin(1, 2),
                block(2, "general.ai_agent", Port.YES to 3, Port.NO to 4, params = mapOf("prompt" to fixed("Do it")) + params,
                    outputs = mapOf("answer" to "a", "steps" to "s", "flowUri" to "u")),
                block(3, "flow.log_append", params = mapOf("message" to fixed("yes: {a} {#s} {u}"))),
                block(4, "flow.log_append", params = mapOf("message" to fixed("no: {a}"))),
            ),
        ),
    )

    private fun FlowEngine.end() = log.entries("flow-1").filter { it.blockId in 3..4 && !it.entered && it.level == LogLevel.INFO }.map { it.message }.filter { it != "Fiber stopped" }

    @Test
    fun `harmless blocks run without asking, the answer has the chosen form`() = runTest {
        fakes.power.battery = fakes.power.battery.copy(level = 42)
        replies += listOf(block("battery.level", """{"min": 0}"""), "about 42 percent")
        val engine = engine()
        engine.agent("format" to fixed("number"))
        advanceUntilIdle()
        assertEquals(listOf("yes: 42 2 "), engine.end().map { "$it" })
        assertTrue("\"level\":42" in sent[1], sent[1])
        assertTrue("single number" in system && "ask_user" in system && "read_screen" !in system && "create_flow" !in system, system)
        assertTrue(fakes.dialogs.requests.isEmpty())
        assertEquals(1, closed)
    }

    @Test
    fun `a risky block asks, and doesn't run when refused`() = runTest {
        val sms = block("messaging.sms_send", """{"phoneNumber": "123", "message": "Hi"}""")
        replies += listOf(sms, "FAILED: not allowed")
        fakes.dialogs.answers += DialogResult.Cancelled
        val engine = engine()
        engine.agent()
        advanceUntilIdle()
        assertEquals(listOf("no: not allowed"), engine.end())
        assertTrue(fakes.messaging.sent.isEmpty())
        val asked = fakes.dialogs.requests.single() as DialogRequest.Confirm
        assertTrue("SMS send" in asked.message && "123" in asked.message && "Hi" in asked.message, asked.message)
    }

    @Test
    fun `always asks for harmless blocks too, never doesn't ask`() = runTest {
        replies += listOf(block("battery.level"), "done", block("messaging.sms_send", """{"phoneNumber": "123", "message": "Hi"}"""), "done")
        fakes.dialogs.answers += DialogResult.Confirmed
        val engine = engine()
        engine.agent("confirm" to fixed("always"))
        advanceUntilIdle()
        assertEquals(1, fakes.dialogs.requests.size)
        engine.agent("confirm" to fixed("never"))
        advanceUntilIdle()
        assertEquals(1, fakes.dialogs.requests.size)
        assertEquals(1, fakes.messaging.sent.size)
    }

    @Test
    fun `blocks that aren't allowed and the agent itself are refused`() = runTest {
        replies += listOf(block("telephony.call_number", """{"phoneNumber": "1"}"""), block("general.ai_agent", """{"prompt": "x"}"""), "ok")
        val engine = engine()
        engine.agent("confirm" to fixed("never"))
        advanceUntilIdle()
        assertTrue("hasn't allowed" in sent[1] && "hasn't allowed" in sent[2], sent.toString())
    }

    @Test
    fun `step limit and time limit end in no`() = runTest {
        repeat(4) { replies += block("battery.level") }
        val engine = engine()
        engine.agent("maxSteps" to fixed(2))
        advanceUntilIdle()
        assertTrue(engine.end().single().startsWith("no: I stopped after 2"), engine.end().toString())

        replies.clear()
        engine.log.clear("flow-1")
        engine.agent("timeout" to fixed(30))
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(listOf("no: The time limit was reached"), engine.end())
    }

    @Test
    fun `stopping the flow also stops the block the agent runs`() = runTest {
        replies += block("date_time.delay", """{"duration": 50}""")
        val engine = engine()
        engine.agent()
        advanceTimeBy(5_000)
        assertEquals(2, engine.running.value.size)
        engine.stop("flow-1")
        runCurrent()
        assertTrue(engine.running.value.isEmpty(), engine.running.value.toString())
        assertEquals(1, closed)
    }

    @Test
    fun `it asks the user, builds a flow and remembers the conversation`() = runTest {
        replies += listOf(
            call(""""ask_user", "question": "Which one?", "choices": ["A", "B"]"""),
            call(""""create_flow", "flow": {"title": "Hello", "blocks": [{"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}}, {"id": 2, "type": "interface.toast_show", "params": {"message": "Hi"}}]}"""),
            "Built B",
        )
        fakes.dialogs.answers += DialogResult.Text("B")
        val engine = engine()
        engine.agent("createFlows" to fixed(true), "conversation" to fixed("chat"))
        advanceUntilIdle()
        assertEquals(DialogRequest.Input("Which one?", InputTypes.CAP_SENTENCES, "", null, null, listOf("A", "B")), fakes.dialogs.requests.single())
        assertEquals("RESULT {\"answer\":\"B\"}", sent[1])
        assertEquals("Hello", saved.single().title)
        assertTrue(engine.end().single().endsWith("flowpilot://flow/new"), engine.end().toString())

        replies += "Again"
        engine.agent("conversation" to fixed("chat"))
        advanceUntilIdle()
        assertEquals("Do it" to "Built B", history.last())
        replies += "New"
        engine.agent()
        advanceUntilIdle()
        assertFalse("Built B" in history.map { it.second })
    }

    // ---------------------------------------------------------------- screen

    private val send = UiNode("android.widget.Button", mapOf("clickable" to "true"), listOf(UiNode("android.widget.TextView", mapOf("text" to "Send"))))
    private val field = UiNode("android.widget.EditText", mapOf("hint" to "Message", "editable" to "true"))
    private val password = UiNode("android.widget.EditText", mapOf("text" to "geheim", "editable" to "true", "password" to "true"))
    private val row = UiNode("android.widget.TextView", mapOf("text" to "Eva", "layout_x" to "0", "layout_y" to "100", "layout_width" to "200", "layout_height" to "100"))
    private val hidden = UiNode("android.widget.TextView", mapOf("text" to "secret", "visible" to "false"))

    private fun screen(app: String) = UiSnapshot.of(
        UiDisplay(
            mapOf("layout_width" to "1000", "layout_height" to "1000"),
            listOf(
                UiWindow(mapOf("windowType" to "input_method", "packageName" to "keyboard"), send),
                UiWindow(mapOf("windowType" to "application", "active" to "true", "packageName" to app),
                    UiNode("android.widget.FrameLayout", children = listOf(field, password, row, hidden, send))),
            ),
        ),
    )

    private fun act(action: String, element: Int, text: String? = null) =
        call(""""screen", "action": "$action", "element": $element""" + (text?.let { """, "text": "$it"""" } ?: ""))

    @Test
    fun `it operates the screen and asks once per app and for Send`() = runTest {
        fakes.a11yUi.snapshotValue = screen("com.chat")
        replies += listOf(call("\"read_screen\""), act("set_text", 1, "Hello"), act("click", 3), act("set_text", 2, "x"), act("click", 4), "sent")
        repeat(2) { fakes.dialogs.answers += DialogResult.Confirmed }
        val engine = engine()
        engine.agent("means" to fixed("blocks_screen"))
        advanceUntilIdle()
        assertEquals(
            """RESULT {"app":"com.chat","elements":["1 field \"Message\"","2 field \"(password)\"","3 text \"Eva\"","4 button \"Send\""]}""", sent[1],
        )
        assertEquals(listOf(NodeAction.SET_TEXT, NodeAction.CLICK), fakes.a11yUi.performed.map { it.second })
        assertEquals(10.0 to 15.0, fakes.a11yUi.gestures.single().let { it.x0 to it.y0 })
        assertTrue("Password" in sent[4], sent[4])
        val asked = fakes.dialogs.requests.map { (it as DialogRequest.Confirm).message }
        assertEquals(2, asked.size)
        assertTrue("com.chat" in asked[0] && "Hello" in asked[0], asked[0])
        assertTrue("Send" in asked[1], asked[1])
        assertEquals(1, engine.end().size)
    }

    @Test
    fun `FlowPilot itself and a changed app aren't touched`() = runTest {
        fakes.a11yUi.snapshotValue = screen("app.flowpilot")
        replies += listOf(act("click", 4), call("\"read_screen\""), act("click", 4))
        val engine = engine()
        engine.agent("means" to fixed("blocks_screen"), "confirm" to fixed("never"))
        advanceTimeBy(5_000)
        assertTrue("read_screen first" in sent[1], sent[1])
        assertTrue("can't be operated" in sent[3], sent[3])
        fakes.a11yUi.snapshotValue = screen("com.other")
        engine.stop("flow-1")
        advanceUntilIdle()
        assertTrue(fakes.a11yUi.performed.isEmpty())
    }

    @Test
    fun `without the accessibility service the screen mode fails`() = runTest {
        fakes.a11yUi.access = false
        val engine = engine()
        engine.agent("means" to fixed("blocks_screen"))
        advanceUntilIdle()
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && "accessibility" in it.message })
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `the harmless blocks exist, and nothing that sends, deletes or runs commands is among them`() = runTest {
        val all = engineWith(fakes).registry.all.map { it.typeId }.toSet()
        assertEquals(emptySet<String>(), AgentRisk.HARMLESS - all)
        val risky = listOf("send", "call_", "delete", "shell", "adb", "write", "move", "http", "ftp", "upload", "interface.interact", "insert", "ussd", "flow_start", "system_setting_set")
        assertEquals(emptyList<String>(), AgentRisk.HARMLESS.filter { id -> id != "telephony.call_state" && risky.any { it in id } })
    }

    @Test
    fun `committing labels and sensitive apps are recognized`() {
        for (label in listOf("Send", "Jetzt kaufen", "\"Löschen\"", "Überweisen")) assertTrue(AgentRisk.COMMITTING.containsMatchIn(label), label)
        for (label in listOf("Sender", "Settings", "Weiter")) assertFalse(AgentRisk.COMMITTING.containsMatchIn(label), label)
        assertTrue(AgentRisk.SENSITIVE_APP.matches("com.android.settings") && AgentRisk.SENSITIVE_APP.matches("de.sparkasse.app"))
        assertFalse(AgentRisk.SENSITIVE_APP.matches("com.chat"))
        assertTrue(AgentRisk.harmless("apps.app_start", setOf("package")))
        assertFalse(AgentRisk.harmless("apps.app_start", setOf("package", "dataUri")))
        assertFalse(AgentRisk.harmless("some.new_block", emptySet()))
    }
}
