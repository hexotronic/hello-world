package app.flowpilot.blocks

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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Connectivity 0.31.0: Wi-Fi network connect, hotspot, tethering, USB configuration (RESEARCH §39). */
@OptIn(ExperimentalCoroutinesApi::class)
class TetherBlocksTest {
    private val fakes = Fakes()
    private val net get() = fakes.net
    private val privileged get() = fakes.privileged

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        advanceUntilIdle()
        return engine
    }

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, message: String = "done") =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params, outputs = outputs, proceed = proceed), log(3, message))

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), proceed: String? = null) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, proceed = proceed),
        log(3, "yes"),
        log(4, "no"),
    )

    @Test
    fun `hotspot clients are read from the neighbor table of tethered Wi-Fi interfaces`() {
        val table = """
            192.168.43.12 dev swlan0 lladdr AA:BB:CC:00:00:01 REACHABLE
            192.168.43.13 dev swlan0 lladdr aa:bb:cc:00:00:02 STALE
            192.168.43.14 dev swlan0  FAILED
            192.168.43.15 dev swlan0 lladdr aa:bb:cc:00:00:03 FAILED
            192.168.1.1 dev wlan0 lladdr 11:22:33:44:55:66 REACHABLE
            fe80::1 dev swlan0 lladdr aa:bb:cc:00:00:01 router STALE
        """.trimIndent()
        assertEquals(listOf("aa:bb:cc:00:00:01", "aa:bb:cc:00:00:02"), HotspotClients.parse(table, setOf("swlan0")))
        assertTrue(HotspotClients.parse(table, emptySet()).isEmpty())
    }

    @Test
    fun `tethered interfaces are classified by name`() {
        assertTrue(TetherInterfaces.isUsb("rndis0"))
        assertTrue(TetherInterfaces.isUsb("ncm0"))
        assertFalse(TetherInterfaces.isUsb("wlan1"))
        assertTrue(TetherInterfaces.isWifi("swlan0"))
        assertTrue(TetherInterfaces.isWifi("ap0"))
        assertFalse(TetherInterfaces.isWifi("rndis0"))
    }

    @Test
    fun `wifi connect requests survive the trip to the privileged service`() {
        val request = WifiConnectRequest("Cafe", null, "pa ss", add = true, exclusive = false)
        assertEquals(request, WifiConnectRequest.decode(request.encode(), request.flags))
        val any = WifiConnectRequest(null, null, null, add = false, exclusive = true)
        assertEquals(any, WifiConnectRequest.decode(any.encode(), any.flags))
        assertEquals("Home", WifiConnectRequest.unquote("\"Home\""))
    }

    @Test
    fun `wifi network connect uses the privileged service and waits for the connection`() = runTest {
        net.wifi = null
        val engine = engineWith(fakes)
        engine.start(decision("connectivity.wifi_network_connect",
            mapOf("name" to fixed("Cafe"), "password" to fixed("secret"), "exclusive" to fixed(true)), proceed = "when_connected"))
        runCurrent()
        assertEquals(listOf("WIFI_CONNECT Cafe\u0000\u0000secret 2"), privileged.systemCalls)
        assertTrue(engine.appended().isEmpty())
        net.wifi = WifiConnection("Cafe", "00:11:22:33:44:55", 0, 0, null, "10.0.0.2", -50)
        net.changed()
        advanceUntilIdle()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `wifi network connect takes NO when refused or not connected in time`() = runTest {
        net.wifi = null
        val timeout = engineWith(fakes)
        timeout.start(decision("connectivity.wifi_network_connect", mapOf("name" to fixed("Cafe")), proceed = "when_connected"))
        runCurrent()
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(listOf("no"), timeout.appended())
        // before Android 10 the app itself connects
        net.legacyConnect = false
        assertEquals(listOf("no"), run(decision("connectivity.wifi_network_connect", mapOf("name" to fixed("Cafe")))).appended())
        assertEquals("Cafe", net.legacyRequests.last().ssid)
        net.legacyConnect = true
        assertEquals(listOf("yes"), run(decision("connectivity.wifi_network_connect")).appended())
        assertEquals(1, privileged.systemCalls.size)
    }

    @Test
    fun `wifi network connect fails without the privileged service`() = runTest {
        privileged.state = PrivilegedState.NOT_RUNNING
        val engine = run(decision("connectivity.wifi_network_connect", mapOf("name" to fixed("Cafe"))))
        assertEquals(1, failures(engine).size)
        assertTrue(engine.appended().none { it == "yes" || it == "no" })
    }

    @Test
    fun `tethering set state blocks start and stop tethering`() = runTest {
        net.hotspot = false
        assertEquals(listOf("done"), run(action("connectivity.wifi_hotspot_set_state", mapOf("state" to fixed(true)))).appended())
        // already off: nothing to do
        assertEquals(listOf("done"), run(action("connectivity.wifi_hotspot_set_state", mapOf("state" to fixed(false)))).appended())
        net.tethered = listOf("rndis0")
        run(action("connectivity.usb_tethering_set_state", mapOf("state" to fixed(false))))
        run(action("connectivity.usb_tethering_set_state", mapOf("state" to fixed(true))))
        run(action("connectivity.ethernet_tethering_set_state", mapOf("state" to fixed(true))))
        assertEquals(listOf("TETHERING 0 1", "TETHERING 1 0", "TETHERING 5 1"), privileged.systemCalls)
    }

    @Test
    fun `usb tethering enabled checks the tethered interfaces`() = runTest {
        net.tethered = listOf("swlan0")
        assertEquals(listOf("no"), run(decision("connectivity.usb_tethering_enabled")).appended())
        net.tethered = listOf("rndis0", "swlan0")
        assertEquals(listOf("yes"), run(decision("connectivity.usb_tethering_enabled")).appended())
        net.tethered = null
        assertTrue(failures(run(decision("connectivity.usb_tethering_enabled"))).single().contains("unknown"))
    }

    @Test
    fun `hotspot clients connected counts clients and waits for changes`() = runTest {
        net.tethered = listOf("swlan0")
        privileged.result = ShellResult(0, "192.168.43.12 dev swlan0 lladdr aa:bb:cc:00:00:01 REACHABLE\n", "")
        val now = run(action("connectivity.wifi_hotspot_clients_connected", outputs = mapOf("count" to "c", "macs" to "m"), message = "{c} {m}"))
        assertEquals(listOf("1 [\"aa:bb:cc:00:00:01\"]"), now.appended())
        assertEquals(listOf("ip", "neigh", "show"), privileged.commands.last().first)
        val engine = engineWith(fakes)
        engine.start(action("connectivity.wifi_hotspot_clients_connected", outputs = mapOf("count" to "c"), proceed = "when_changed", message = "{c}"))
        runCurrent()
        advanceTimeBy(6_000)
        assertTrue(engine.appended().isEmpty())
        privileged.result = ShellResult(0, "192.168.43.12 dev swlan0 lladdr aa:bb:cc:00:00:01 REACHABLE\n" +
            "192.168.43.13 dev swlan0 lladdr aa:bb:cc:00:00:02 REACHABLE\n", "")
        advanceTimeBy(6_000)
        advanceUntilIdle()
        assertEquals(listOf("2"), engine.appended())
        // hotspot off: no clients without asking the neighbor table
        net.tethered = emptyList()
        val before = privileged.commands.size
        assertEquals(listOf("0"), run(action("connectivity.wifi_hotspot_clients_connected", outputs = mapOf("count" to "c"), message = "{c}")).appended())
        assertEquals(before, privileged.commands.size)
    }

    @Test
    fun `usb configuration set runs svc usb setFunctions`() = runTest {
        run(action("connectivity.usb_configuration_set", mapOf("configuration" to fixed("mtp"))))
        run(action("connectivity.usb_configuration_set"))
        assertEquals(
            listOf(listOf("svc", "usb", "setFunctions", "mtp"), listOf("svc", "usb", "setFunctions")),
            privileged.commands.map { it.first },
        )
        privileged.result = ShellResult(1, "", "Usage: svc usb")
        assertTrue(failures(run(action("connectivity.usb_configuration_set", mapOf("configuration" to fixed("ptp"))))).single().contains("refused"))
    }
}
