package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Battery & power blocks (RESEARCH §23). */
@OptIn(ExperimentalCoroutinesApi::class)
class PowerBlocksTest {
    private val fakes = Fakes()
    private val power get() = fakes.power

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun choices(vararg ids: String) = ParamValue.Fixed(JsonArray(ids.map { JsonPrimitive(it) }))

    /** Decision [type] with YES → "yes {v}" and NO → "no {v}", output [output] in variable v. */
    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), output: String? = null, proceed: String? = null) =
        testFlow(
            begin(1, 2),
            block(2, type, Port.YES to 3, Port.NO to 4, params = params,
                outputs = output?.let { mapOf(it to "v") } ?: emptyMap(), proceed = proceed),
            log(3, "yes {v}"),
            log(4, "no {v}"),
        )

    @Test
    fun `registry has the Battery & power blocks with Automate names`() {
        val blocks = AndroidBlocks.power(power, fakes.shells)
        assertEquals(12, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.BATTERY_POWER })
        assertEquals(
            setOf(
                "Battery charging?", "Battery level?", "Battery properties", "Power source plugged?", "Device interactive?",
                "Device doze mode active?", "Device doze mode set state", "Device keep awake", "Device reboot",
                "Device restart", "Device shutdown", "Display power mode?",
            ),
            blocks.map { it.displayName }.toSet(),
        )
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, fakes.bluetooth, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        assertEquals(17, registry.byCategory()[BlockCategory.BATTERY_POWER]!!.size)
    }

    @Test
    fun `battery range follows Automate's rules`() {
        assertTrue(BatteryRange.matches(50, null, null))
        assertTrue(BatteryRange.matches(null, null, null))
        assertTrue(BatteryRange.matches(50, 50.0, null))
        assertFalse(BatteryRange.matches(49, 50.0, null))
        assertTrue(BatteryRange.matches(20, null, 20.0))
        assertFalse(BatteryRange.matches(61, 20.0, 60.0))
        assertFalse(BatteryRange.matches(null, 20.0, 60.0))
    }

    @Test
    fun `battery level checks the range and assigns the level`() = runTest {
        val inRange = run(decision("battery.level", mapOf("min" to fixed(20), "max" to fixed(60)), "level"))
        assertEquals(listOf("yes 50"), inRange.appended())
        power.battery = power.battery.copy(level = 15)
        assertEquals(listOf("no 15"), run(decision("battery.level", mapOf("min" to fixed(20)), "level")).appended())
    }

    @Test
    fun `battery level When changed waits until the level leaves the range`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("battery.level", mapOf("min" to fixed(30)), "level", proceed = "when_changed"))
        runCurrent()
        power.update { battery = battery.copy(level = 40) }
        runCurrent()
        assertTrue(engine.appended().isEmpty())
        power.update { battery = battery.copy(level = 29) }
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("no 29"), engine.appended())
    }

    @Test
    fun `battery charging gives the time until full`() = runTest {
        power.battery = power.battery.copy(charging = true, chargeTimeMillis = 1_800_000)
        assertEquals(listOf("yes 1800"), run(decision("battery.charging", output = "timeToFull")).appended())

        val engine = engineWith(fakes)
        engine.start(decision("battery.charging", output = "timeToFull", proceed = "when_changed"))
        runCurrent()
        power.update { battery = battery.copy(charging = false) }
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("no "), engine.appended())
    }

    @Test
    fun `power source plugged checks the chosen sources`() = runTest {
        power.battery = power.battery.copy(plugged = 1)
        assertEquals(listOf("no 1"), run(decision("battery.power_source_plugged", mapOf("sources" to choices("usb", "wireless")), "source")).appended())
        assertEquals(listOf("yes 1"), run(decision("battery.power_source_plugged", output = "source")).appended())
        power.battery = power.battery.copy(plugged = 0)
        assertEquals(listOf("no 0"), run(decision("battery.power_source_plugged", output = "source")).appended())
    }

    @Test
    fun `battery properties assigns the values`() = runTest {
        power.battery = BatteryState(level = 80, voltageMillivolts = 4100, temperatureCelsius = 31.5, technology = "Li-ion")
        power.properties = BatteryProperties(capacityMah = 4500.0, remainingPercent = 80, currentMa = -350.0)
        val flow = testFlow(
            begin(1, 2),
            block(2, "battery.properties", Port.YES to 3, Port.NO to 4,
                outputs = mapOf("capacity" to "c", "voltage" to "u", "temperature" to "t", "technology" to "k", "current" to "i", "remainingEnergy" to "e")),
            log(3, "{c} {u} {t} {k} {i} {e}"),
            log(4, "no battery"),
        )
        assertEquals(listOf("4500 4100 31.5 Li-ion -350 "), run(flow).appended())
        power.battery = BatteryState(present = false)
        assertEquals(listOf("no battery"), run(flow).appended())
    }

    @Test
    fun `interactive and doze checks`() = runTest {
        power.interactive = false
        assertEquals(listOf("no "), run(decision("battery.device_interactive")).appended())
        power.dozing = true
        assertEquals(listOf("yes "), run(decision("battery.device_doze_mode_active")).appended())
    }

    @Test
    fun `display power mode compares the chosen modes`() = runTest {
        assertEquals(listOf("no 2"), run(decision("battery.display_power_mode", mapOf("modes" to choices("off", "doze")), "mode")).appended())
        assertEquals(listOf("yes 2"), run(decision("battery.display_power_mode", output = "mode")).appended())
        assertEquals(listOf("no "), run(decision("battery.display_power_mode", mapOf("displayId" to fixed(5)), "mode")).appended())
    }

    @Test
    fun `keep awake holds a lock until the fiber stops`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            block(2, "battery.device_keep_awake", Port.OK to 3, params = mapOf("cpu" to fixed("screen_dim"), "wifi" to fixed("low_latency"))),
            block(3, "battery.device_interactive", Port.YES to 4, Port.NO to 4, proceed = "when_changed"),
            log(4, "done"),
        )
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        assertEquals(listOf("screen_dim low_latency true"), power.locks.values.toList())
        engine.stopAll()
        runCurrent()
        assertTrue(power.locks.isEmpty())
    }

    @Test
    fun `doze mode set state runs the commands and checks the result`() = runTest {
        fakes.privileged.onExec = { command ->
            if (command == listOf("dumpsys", "deviceidle", "force-idle")) power.update { dozing = true }
        }
        val flow = testFlow(begin(1, 2), block(2, "battery.device_doze_mode_set_state", Port.OK to 3, params = mapOf("active" to fixed(true))), log(3, "done"))
        assertEquals(listOf("done"), run(flow).appended())
        assertEquals(PowerCommands.doze(true), fakes.privileged.commands.map { it.first })

        fakes.privileged.onExec = {}
        power.dozing = false
        val refused = run(flow)
        assertTrue(failures(refused).single().contains("Doze mode wasn't entered"))
    }

    @Test
    fun `reboot proceeds after the device started up again`() = runTest {
        val flow = testFlow(begin(1, 2), block(2, "battery.device_reboot", Port.OK to 3, params = mapOf("mode" to fixed("recovery"))), log(3, "up"))
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceTimeBy(2_500)
        assertEquals(listOf(listOf("svc", "power", "reboot", "recovery")), fakes.privileged.commands.map { it.first })
        val saved = engine.snapshot("flow-1")
        engine.stopAll()

        power.boots += 1
        val after = engineWith(fakes)
        after.resume(flow, saved)
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("Resumed after app restart", "Device started up again", "up"), after.appended())
        assertEquals(1, fakes.privileged.commands.size)
    }

    @Test
    fun `reboot fails when the device stays up or the service is missing`() = runTest {
        val flow = testFlow(begin(1, 2), block(2, "battery.device_shutdown", Port.OK to 3), log(3, "up"))
        val stayed = run(flow)
        assertTrue(failures(stayed).single().contains("didn't go down"))
        assertEquals(listOf("svc", "power", "shutdown"), fakes.privileged.commands.first().first)

        fakes.privileged.result = ShellResult(1, "", "denied")
        assertTrue(failures(run(flow)).single().contains("refused the command"))

        fakes.privileged.state = PrivilegedState.NOT_INSTALLED
        assertTrue(failures(run(flow)).single().contains("Privileged service not running: start it"))
    }

    @Test
    fun `power commands`() {
        assertEquals(listOf(listOf("svc", "power", "reboot"), listOf("reboot")), PowerCommands.reboot(null))
        assertEquals(listOf(listOf("svc", "power", "reboot", "userspace")), PowerCommands.restart())
        assertEquals(listOf("dumpsys", "battery", "reset"), PowerCommands.doze(false).last())
    }
}
