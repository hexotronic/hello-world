package app.flowpilot.assistant

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class LazyModelTest {
    private val events = mutableListOf<String>()
    private var keep = 60_000L

    private fun TestScope.model() = LazyModel<String>(backgroundScope, { keep }) { events += "free $it" }

    private suspend fun LazyModel<String>.ask(name: String) = use(name, { name.also { events += "load $it" } }) { "answer of $it" }

    @Test
    fun `loaded by the first use and freed when nobody needs it any more`() = runTest {
        val model = model()
        assertNull(model.loaded.value)
        assertEquals("answer of a", model.ask("a"))
        advanceTimeBy(50_000)
        model.ask("a")
        advanceTimeBy(50_000)
        assertEquals("a", model.loaded.value)
        advanceTimeBy(10_001)
        assertEquals(listOf("load a", "free a"), events)
        assertNull(model.loaded.value)
    }

    @Test
    fun `only one model is in memory`() = runTest {
        val model = model()
        model.ask("a")
        model.ask("b")
        keep = 0
        model.ask("b")
        assertEquals(listOf("load a", "free a", "load b", "free b"), events)
    }

    @Test
    fun `a working model isn't freed`() = runTest {
        val model = model()
        val answer = CompletableDeferred<Unit>()
        val job = launch { model.use("a", { "a" }) { answer.await() } }
        runCurrent()
        assertFalse(model.releaseIdle())
        advanceTimeBy(100_000)
        assertEquals("a", model.loaded.value)
        answer.complete(Unit)
        job.join()
        assertTrue(model.releaseIdle())
        assertEquals(listOf("free a"), events)
    }

    @Test
    fun `a model that can't be loaded is tried again`() = runTest {
        val model = model()
        assertTrue(runCatching { model.use("a", { error("broken") }) { } }.isFailure)
        assertFalse(model.loading.value)
        assertEquals("answer of a", model.ask("a"))
    }

    @Test
    fun `the voice fits the language`() {
        val voices = listOf(VoiceEntry("emma", "en-GB"), VoiceEntry("heart", "en-US"), VoiceEntry("siwis", "fr-FR"))
        fun choose(wanted: String?, language: String?) = VoiceSettings.choose(voices, wanted, language, Locale.GERMANY)?.id
        assertEquals("heart", choose(null, "en-US"))
        assertEquals("emma", choose(null, "en"))
        assertEquals("siwis", choose(null, "fr-CA"))
        assertNull(choose(null, "de-DE"))
        assertEquals("emma", choose(null, null))
        assertEquals("siwis", choose("siwis", "en-US"))
        assertNull(choose("gone", null))
    }
}
