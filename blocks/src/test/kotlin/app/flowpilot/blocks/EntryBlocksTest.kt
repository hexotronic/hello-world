package app.flowpilot.blocks

import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Process text selection/set and Assist request (RESEARCH §35). */
@OptIn(ExperimentalCoroutinesApi::class)
class EntryBlocksTest {
    private val fakes = Fakes()
    private val hub get() = fakes.entries

    private fun selection(setConnected: Boolean, replacement: app.flowpilot.model.ParamValue? = null) = testFlow(
        begin(1, 2),
        if (setConnected) {
            block(2, "interface.process_text_selection", Port.OK to 3, Port.SET to 4, params = mapOf("title" to fixed("Shout")),
                outputs = mapOf("text" to "t"))
        } else {
            block(2, "interface.process_text_selection", Port.OK to 3, outputs = mapOf("text" to "t"))
        },
        log(3, "ok {t}"),
        block(4, "interface.process_text_set", Port.OK to 5, params = replacement?.let { mapOf("text" to it) } ?: emptyMap()),
        log(5, "set {t}"),
    )

    @Test
    fun `entry blocks have Automate names and the SET port`() {
        val blocks = AndroidBlocks.entries(hub)
        assertEquals(listOf("Assist request", "Process text selection", "Process text set"), blocks.map { it.displayName })
        val selection = blocks[1]
        assertEquals(BlockKind.SPECIAL, selection.kind)
        assertEquals(listOf(Port.OK, Port.SET), selection.ports)
    }

    @Test
    fun `selected text goes to SET and Process text set replies the replacement`() = runTest {
        val engine = engineWith(fakes)
        engine.start(selection(setConnected = true, replacement = expr("upperCase(t)")))
        runCurrent()
        val offer = hub.offers(EntryKind.PROCESS_TEXT).single()
        assertEquals("Shout", offer.title)
        assertEquals("Test", offer.flowTitle)
        val request = ProcessTextRequest("hello", readOnly = false)
        assertTrue(hub.deliver(offer.id, request))
        advanceUntilIdle()
        assertEquals(listOf("set hello"), engine.appended())
        assertEquals("HELLO", request.reply.getCompleted())
        assertTrue(hub.offers(EntryKind.PROCESS_TEXT).isEmpty())
        assertFalse(hub.deliver(offer.id, request))
    }

    @Test
    fun `read-only text and an unconnected SET take OK and keep the text`() = runTest {
        val engine = engineWith(fakes)
        engine.start(selection(setConnected = true))
        runCurrent()
        val readOnly = ProcessTextRequest("fixed", readOnly = true)
        hub.deliver(hub.offers(EntryKind.PROCESS_TEXT).single().id, readOnly)
        advanceUntilIdle()
        engine.start(selection(setConnected = false))
        runCurrent()
        val editable = ProcessTextRequest("free", readOnly = false)
        hub.deliver(hub.offers(EntryKind.PROCESS_TEXT).single().id, editable)
        advanceUntilIdle()
        assertEquals(listOf("ok fixed", "ok free"), engine.appended())
        assertNull(readOnly.reply.getCompleted())
        assertNull(editable.reply.getCompleted())
    }

    @Test
    fun `process text set without a selection fails and a stopped fiber releases the reply`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "interface.process_text_set", Port.OK to 3), log(3, "x")))
        advanceUntilIdle()
        assertTrue(engine.log.entries("flow-1").any { it.level == LogLevel.FAILURE && it.message.contains("No text selection") })
        val request = ProcessTextRequest("abc", readOnly = false)
        hub.holdReply("fiber-x", request)
        assertEquals(request, hub.takeReply("fiber-x"))
        assertNull(hub.takeReply("fiber-x"))
    }

    @Test
    fun `assist request outputs the context and private entries hide on the lock screen`() = runTest {
        val engine = engineWith(fakes)
        engine.start(
            testFlow(
                begin(1, 2),
                block(2, "interface.assist_request", Port.OK to 3,
                    outputs = mapOf("package" to "p", "activityClass" to "c", "categories" to "k", "webUrl" to "w", "extras" to "e")),
                log(3, "{p} {c} {k[0]} {w} {e[\"q\"]}"),
            ),
        )
        runCurrent()
        assertEquals(1, hub.offers(EntryKind.ASSIST).size)
        assertTrue(hub.offers(EntryKind.ASSIST, locked = true).isEmpty())
        val offer = hub.offers(EntryKind.ASSIST).single()
        hub.deliver(
            offer.id,
            AssistContext("org.example", "org.example.Main", "android.intent.action.VIEW", null, null,
                listOf("android.intent.category.BROWSABLE"), Value.dictOf("q" to Value.Text("cats")), "https://example.org"),
        )
        advanceUntilIdle()
        assertEquals(listOf("org.example org.example.Main android.intent.category.BROWSABLE https://example.org cats"), engine.appended())
    }

    @Test
    fun `public assist requests stay on the lock screen and a stopped fiber leaves the list`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "interface.assist_request", Port.OK to 3, params = mapOf("visibility" to fixed("public"))), log(3, "x")))
        runCurrent()
        assertEquals(1, hub.offers(EntryKind.ASSIST, locked = true).size)
        engine.stopAll()
        advanceUntilIdle()
        assertTrue(hub.offers(EntryKind.ASSIST).isEmpty())
    }
}
