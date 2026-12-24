package app.flowpilot.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch

/** Conversations survive that their model leaves the memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AssistantModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = AssistantSettings(context)
    private val voices = VoiceSettings(context)
    private val events = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val started = CompletableDeferred<Unit>()
    private val cancelled = CountDownLatch(1)
    private val model = AssistantModel(context, settings, ModelDownloads(context, settings, voices), VoiceModel(voices, settings)).apply {
        loader = { file, _, _ ->
            events += "load ${file.name}"
            object : ChatEngine {
                override fun conversation(systemPrompt: String, history: List<Pair<String, String>>) = object : ChatConversation {
                    override fun send(message: String): String {
                        if (message == "long") {
                            started.complete(Unit)
                            cancelled.await()
                            error("cancelled")
                        }
                        return "re $message after ${history.map { it.first }}"
                    }

                    override fun cancel() = cancelled.countDown()

                    override fun close() { events += "close chat" }
                }

                override fun close() { events += "close model" }
            }
        }
    }

    init {
        File(context.filesDir, "models").apply { mkdirs() }.resolve("a.litertlm").writeText("x")
        settings.useModel("a.litertlm")
    }

    @Test
    fun `a chat goes on after its model was freed`() = runBlocking {
        val chat = model.newChat("system", listOf("example" to "x"))
        assertNull("nothing is loaded before the first message", model.memory.loaded.value)
        assertEquals("re one after [example]", chat.send("one"))
        assertEquals("re two after [example]", chat.send("two"))
        model.unload()
        // the native conversation has to be closed before its engine
        assertEquals(listOf("load a.litertlm", "close chat", "close model"), events.toList())
        assertEquals("re three after [example, one, two]", chat.send("three"))
    }

    @Test
    fun `a stopped answer is cancelled and forgotten`() = runBlocking {
        val chat = model.newChat("system", emptyList())
        chat.send("one")
        val job = launch { chat.send("long") }
        started.await()
        withTimeout(5_000) { job.cancelAndJoin() }
        assertEquals("re two after [one]", chat.send("two"))
        assertTrue("close model" !in events)
    }

    @Test
    fun `nothing stays in memory if the user wants that`() = runBlocking {
        settings.setKeepMillis(0)
        val chat = model.newChat("system", emptyList())
        chat.send("one")
        assertNull(model.memory.loaded.value)
        assertEquals("re two after [one]", chat.send("two"))
    }
}
