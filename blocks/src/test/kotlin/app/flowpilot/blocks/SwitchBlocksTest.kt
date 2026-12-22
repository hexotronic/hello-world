package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Wi-Fi, airplane mode, mobile data, NFC, power save and night mode blocks (RESEARCH §22). */
@OptIn(ExperimentalCoroutinesApi::class)
class SwitchBlocksTest {
    private val fakes = Fakes()
    private val switches get() = fakes.switches

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun setFlow(type: String, enabled: Boolean, sub: Int? = null) = testFlow(
        begin(1, 2),
        block(2, type, Port.OK to 3, params = buildMap {
            put("enabled", fixed(enabled))
            sub?.let { put("subscriptionId", fixed(it)) }
        }),
        log(3, "done"),
    )

    private fun checkFlow(type: String, proceed: String? = null) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, proceed = proceed),
        log(3, "yes"),
        log(4, "no"),
    )

    private fun commands() = fakes.privileged.commands.map { it.first.joinToString(" ") }

    @Test
    fun `registry has the switch blocks with Automate names and categories`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        val blocks = AndroidBlocks.switches(switches, fakes.shells)
        assertEquals(12, blocks.size)
        val names = blocks.associate { it.displayName to it.category }
        assertEquals(BlockCategory.CONNECTIVITY, names["Wi-Fi set state"])
        assertEquals(BlockCategory.CONNECTIVITY, names["Airplane mode enabled?"])
        assertEquals(BlockCategory.CONNECTIVITY, names["Mobile data set state"])
        assertEquals(BlockCategory.CONNECTIVITY, names["NFC enabled?"])
        assertEquals(BlockCategory.BATTERY_POWER, names["Power save mode set state"])
        assertEquals(BlockCategory.INTERFACE, names["Night mode set state"])
        assertTrue(blocks.all { registry[it.typeId] != null })
        assertTrue(blocks.filter { it.displayName.endsWith("set state") }.all { it.notice != null })
    }

    @Test
    fun `Wi-Fi set state uses the privileged service and checks the result`() = runTest {
        switches.working += "cmd wifi set-wifi-enabled enabled"
        val engine = run(setFlow("connectivity.wifi_set_state", true))
        assertEquals(listOf("done"), engine.appended())
        assertTrue(switches.isEnabled(SystemSwitch.WIFI))
        assertEquals(listOf("cmd wifi set-wifi-enabled enabled"), commands())
    }

    @Test
    fun `a command that changes nothing is followed by the next one`() = runTest {
        switches.working += "svc wifi disable"
        switches.set(SystemSwitch.WIFI, true)
        val engine = run(setFlow("connectivity.wifi_set_state", false))
        assertEquals(listOf("done"), engine.appended())
        assertFalse(switches.isEnabled(SystemSwitch.WIFI))
        assertEquals(listOf("cmd wifi set-wifi-enabled disabled", "svc wifi disable"), commands())
    }

    @Test
    fun `nothing runs when the switch already has the state`() = runTest {
        switches.set(SystemSwitch.NFC, true)
        val engine = run(setFlow("connectivity.nfc_set_state", true))
        assertEquals(listOf("done"), engine.appended())
        assertTrue(commands().isEmpty())
    }

    @Test
    fun `refused commands fail the block`() = runTest {
        val engine = run(setFlow("connectivity.airplane_mode_set_state", true))
        assertEquals(listOf("cmd connectivity airplane-mode enable"), commands())
        assertTrue(failures(engine).single().contains("Airplane mode wasn't switched on"))
    }

    @Test
    fun `without the service the failure says what to do`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_RUNNING
        val engine = run(setFlow("battery.power_save_mode_set_state", true))
        assertTrue(failures(engine).single().contains("Privileged service not running: start it"))
    }

    @Test
    fun `without the service the app's own way is used where Android allows it`() = runTest {
        fakes.privileged.state = PrivilegedState.NOT_INSTALLED
        switches.direct = true
        val engine = run(setFlow("connectivity.wifi_set_state", true))
        assertEquals(listOf("done"), engine.appended())
        assertTrue(switches.isEnabled(SystemSwitch.WIFI))
    }

    @Test
    fun `mobile data switches only the default data SIM`() = runTest {
        switches.working += "svc data enable"
        val other = run(setFlow("connectivity.mobile_data_set_state", true, sub = 2))
        assertTrue(failures(other).single().contains("Only the default data SIM"))
        val default = run(setFlow("connectivity.mobile_data_set_state", true, sub = 1))
        assertEquals(listOf("done"), default.appended())
        assertEquals(listOf("svc data enable"), commands())
    }

    @Test
    fun `enabled check follows the state and waits with When changed`() = runTest {
        switches.set(SystemSwitch.POWER_SAVE, true)
        assertEquals(listOf("yes"), run(checkFlow("battery.power_save_mode_enabled")).appended())

        val engine = engineWith(fakes)
        engine.start(checkFlow("connectivity.airplane_mode_enabled", proceed = "when_changed"))
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        switches.set(SystemSwitch.AIRPLANE_MODE, true)
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `missing hardware answers NO and fails to switch`() = runTest {
        switches.missing += SystemSwitch.NFC
        assertEquals(listOf("no"), run(checkFlow("connectivity.nfc_enabled")).appended())
        assertTrue(failures(run(setFlow("connectivity.nfc_set_state", true))).single().contains("NFC not available"))
    }

    @Test
    fun `night mode set state uses uimode and falls back to car mode`() = runTest {
        switches.working += "cmd uimode night yes"
        val flow = testFlow(
            begin(1, 2),
            block(2, "interface.night_mode_set_state", Port.OK to 3, params = mapOf("mode" to fixed("on"))),
            block(3, "interface.night_mode_enabled", Port.YES to 4, Port.NO to 5),
            log(4, "night"),
            log(5, "day"),
        )
        assertEquals(listOf("night"), run(flow).appended())
        assertEquals(listOf("cmd uimode night yes"), commands())

        fakes.privileged.state = PrivilegedState.NO_PERMISSION
        val refused = run(flow)
        assertTrue(failures(refused).single().contains("allow FlowPilot in Shizuku"))
    }

    @Test
    fun `commands per switch and Android version`() {
        assertEquals(
            listOf(listOf("cmd", "power", "set-mode", "1"), listOf("settings", "put", "global", "low_power", "1")),
            SwitchCommands.candidates(SystemSwitch.POWER_SAVE, true, 36),
        )
        assertEquals(1, SwitchCommands.candidates(SystemSwitch.AIRPLANE_MODE, true, 30).size)
        val old = SwitchCommands.candidates(SystemSwitch.AIRPLANE_MODE, false, 28)
        assertEquals(2, old.size)
        assertTrue(old[1].last().contains("airplane_mode_on 0") && old[1].last().contains("--ez state false"))
        assertEquals(listOf("cmd", "uimode", "night", "auto"), SwitchCommands.night(NightMode.AUTO))
    }

    @Test
    fun `accepted needs exit code 0 and no error text`() {
        assertTrue(SwitchCommands.accepted(ShellResult(0, "", "")))
        assertFalse(SwitchCommands.accepted(ShellResult(1, "", "")))
        assertFalse(SwitchCommands.accepted(ShellResult(0, "Unknown command: set-mode", "")))
        assertFalse(SwitchCommands.accepted(ShellResult(0, "", "java.lang.SecurityException: denied")))
    }
}
