package app.flowpilot.blocks

import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Plug-in action, Plug-in decision?, Plug-in event (RESEARCH §53). */
@OptIn(ExperimentalCoroutinesApi::class)
class PluginBlocksTest {
    private val fakes = Fakes()
    private val plugin = "plugin" to fixed("com.example.plugin/com.example.plugin.Edit")

    @Test
    fun `plug-in action fires the bundle with variables replaced`() = runTest {
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "general.variable_set", Port.OK to 3, params = mapOf("value" to fixed("Anna")), outputs = mapOf("variable" to "name")),
            block(3, "apps.plugin_action", params = mapOf(plugin, "bundle" to fixed("Hi %name, %unknown"))),
        ))
        advanceUntilIdle()
        assertEquals(listOf("com.example.plugin Hi Anna, %unknown"), fakes.plugins.fired)
    }

    @Test
    fun `plug-in decision checks now and waits for a change`() = runTest {
        fakes.plugins.answers += PluginAnswer(PluginState.UNSATISFIED, emptyMap())
        fakes.plugins.answers += PluginAnswer(PluginState.UNSATISFIED, emptyMap())
        fakes.plugins.answers += PluginAnswer(PluginState.SATISFIED, mapOf("level" to "5"))
        val engine = engineWith(fakes)
        engine.start(testFlow(
            begin(1, 2),
            block(2, "apps.plugin_decision", Port.YES to 9, Port.NO to 3, params = mapOf(plugin)),
            block(3, "apps.plugin_decision", Port.YES to 4, Port.NO to 9, params = mapOf(plugin, "setVariables" to fixed(true)), proceed = "when_changed"),
            log(4, "changed {level}"),
            log(9, "unexpected"),
        ))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), engine.appended())
        fakes.plugins.requestFlow.emit(PluginRequest("com.example.plugin.Edit", null))
        advanceUntilIdle()
        assertEquals(listOf("changed 5"), engine.appended())
        assertEquals(3, fakes.plugins.queried.size)
    }

    @Test
    fun `plug-in event waits for a request with matching pass-through data`() = runTest {
        fakes.plugins.answers += PluginAnswer(PluginState.UNSATISFIED, emptyMap())
        fakes.plugins.answers += PluginAnswer(PluginState.SATISFIED, emptyMap())
        val engine = engineWith(fakes)
        engine.start(testFlow(begin(1, 2), block(2, "apps.plugin_event", Port.OK to 3, params = mapOf(plugin)), log(3, "event")))
        advanceUntilIdle()
        fakes.plugins.requestFlow.emit(PluginRequest("other.Edit", "x"))
        fakes.plugins.requestFlow.emit(PluginRequest("com.example.plugin.Edit", "first"))
        advanceUntilIdle()
        fakes.plugins.requestFlow.emit(PluginRequest(null, "second"))
        advanceUntilIdle()
        assertEquals(listOf("event"), engine.appended())
        assertEquals(listOf("com.example.plugin {} first", "com.example.plugin {} second"), fakes.plugins.queried)
    }

    @Test
    fun `picker lists plug-ins and turns the edit result into arguments`() {
        val block = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells,
            fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal,
            fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras, plugins = fakes.plugins).get("apps.plugin_action")!!
        val picker = block.argumentPicker!!
        val option = picker.options().single()
        assertEquals("edit com.example.plugin.Edit", option.launch)
        assertEquals(mapOf("bundle" to app.flowpilot.expression.Value.Text("{\"k\":1}"), "blurb" to app.flowpilot.expression.Value.Text("blurb")),
            picker.result(option, "{\"k\":1}"))
    }

    @Test
    fun `variables are replaced by name`() {
        val vars = mapOf("a" to app.flowpilot.expression.Value.Text("1"))
        assertEquals("1 %b 100%", PluginVariables.replace("%a %b 100%") { vars[it] })
    }
}
