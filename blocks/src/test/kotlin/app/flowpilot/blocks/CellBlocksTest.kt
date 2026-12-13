package app.flowpilot.blocks

import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Telephony 0.33.0: signal, cells, service state, preferred network, SIM settings (RESEARCH §41). */
@OptIn(ExperimentalCoroutinesApi::class)
class CellBlocksTest {
    private val fakes = Fakes()
    private val cells get() = fakes.cells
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

    private fun decision(type: String, params: Map<String, ParamValue> = emptyMap(), outputs: Map<String, String> = emptyMap(),
        proceed: String? = null, message: String = "") = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes$message"),
        log(4, "no$message"),
    )

    private fun action(type: String, params: Map<String, ParamValue> = emptyMap()) =
        testFlow(begin(1, 2), block(2, type, Port.OK to 3, params = params), log(3, "done"))

    @Test
    fun `cells are formatted, parsed and matched`() {
        assertEquals("lte:ca:ca:427", CellFormat.format("lte", 0xca, 0xca, 0x427))
        assertEquals("gsm:ca::427", CellFormat.format("gsm", 0xca, null, 0x427))
        assertEquals("nr:3d743a23d", CellFormat.format("nr", 0x3d743a23dL))
        assertEquals("wcdma:54ae", CellFormat.format("wcdma", 0x54ae, null))
        assertEquals("lte" to listOf("ca", "ca", "427"), CellFormat.parse("LTE:00CA:ca:427"))
        assertNull(CellFormat.parse("lte:1:2:3:4"))
        assertNull(CellFormat.parse("foo:1"))
        assertNull(CellFormat.parse("lte:xyz"))
        assertTrue(CellFormat.matches("lte:ca::427", "lte:ca:ca:427"))
        assertTrue(CellFormat.matches("lte:ca", "lte:ca:ca:427"))
        assertFalse(CellFormat.matches("lte:cb", "lte:ca:ca:427"))
        assertFalse(CellFormat.matches("gsm:ca", "lte:ca:ca:427"))
        assertEquals(listOf("lte:1", "gsm:2"), CellFormat.cellsOf(Value.Text("lte:1, gsm:2")))
        assertEquals(listOf("lte:1"), CellFormat.cellsOf(Value.Dict(linkedMapOf("lte:1" to Value.TRUE))))
    }

    @Test
    fun `preferred network modes keep the AOSP codes`() {
        assertEquals(34, PreferredNetwork.entries.size)
        assertEquals(PreferredNetwork.entries.indices.toList(), PreferredNetwork.entries.map { it.code })
        assertEquals(9, PreferredNetwork.byId("lte_gsm_wcdma")!!.code)
        assertEquals(PreferredNetwork.NR_LTE, PreferredNetwork.of(24))
    }

    @Test
    fun `cell signal strength checks the range and waits for changes`() = runTest {
        cells.level = 3
        val inRange = run(decision("telephony.cell_signal_strength", mapOf("min" to fixed(50)), mapOf("level" to "l"), message = " {l}"))
        assertEquals(listOf("yes 75"), inRange.appended())
        val engine = engineWith(fakes)
        engine.start(decision("telephony.cell_signal_strength", mapOf("min" to fixed(50)), proceed = "when_changed").copy(id = "flow-2"))
        runCurrent()
        cells.level = 2
        cells.changed()
        advanceUntilIdle()
        assertTrue(engine.appended("flow-2").isEmpty())
        cells.level = 1
        cells.changed()
        advanceUntilIdle()
        assertEquals(listOf("no"), engine.appended("flow-2"))
    }

    @Test
    fun `cell tower near scans, matches and waits`() = runTest {
        cells.towers = listOf(CellTower("lte:ca:ca:427", -80, CellConnection.PRIMARY), CellTower("gsm:ca::12", -100, CellConnection.NONE))
        val scan = run(decision("telephony.cell_tower_near", outputs = mapOf("cells" to "c", "strengths" to "s"), message = " {c} {s}"))
        assertEquals(listOf("yes [\"lte:ca:ca:427\",\"gsm:ca::12\"] [-80,-100]"), scan.appended())
        assertEquals(listOf("yes"), run(decision("telephony.cell_tower_near", mapOf("cells" to fixed("gsm:ca")))).appended())
        val primaryOnly = mapOf("cells" to fixed("gsm:ca"), "connection" to expr("[\"primary\"]"))
        assertEquals(listOf("no"), run(decision("telephony.cell_tower_near", primaryOnly)).appended())
        assertTrue(failures(run(decision("telephony.cell_tower_near", mapOf("cells" to fixed("foo:1"))))).single().contains("isn't a cell"))

        val engine = engineWith(fakes)
        engine.start(decision("telephony.cell_tower_near", mapOf("cells" to fixed("nr:5")), proceed = "when_changed").copy(id = "flow-2"))
        runCurrent()
        cells.towers = cells.towers + CellTower("nr:5", -90, CellConnection.SECONDARY)
        advanceTimeBy(31_000)
        advanceUntilIdle()
        assertEquals(listOf("yes"), engine.appended("flow-2"))
    }

    @Test
    fun `cell tower pick offers nearby and initial cells`() = runTest {
        cells.towers = listOf(CellTower("lte:1:2:3", -70, CellConnection.PRIMARY))
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("lte:1:2:3"), Value.Text("gsm:9")))
        val engine = run(testFlow(
            begin(1, 2),
            block(2, "telephony.cell_tower_pick", Port.YES to 3, Port.NO to 4, params = mapOf("initial" to fixed("gsm:9")), outputs = mapOf("cells" to "c")),
            log(3, "yes {c}"),
            log(4, "no"),
        ))
        assertEquals(listOf("yes [\"lte:1:2:3\",\"gsm:9\"]"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("lte:1:2:3", "gsm:9"), request.items.map { it.title })
        assertEquals(listOf<Value>(Value.Text("gsm:9")), request.preselected)
        assertTrue(request.multiSelect)
    }

    @Test
    fun `mobile service state checks and outputs the state`() = runTest {
        cells.state = MobileServiceState.EMERGENCY_ONLY
        val any = run(decision("telephony.mobile_service_state", outputs = mapOf("state" to "s"), message = " {s}"))
        assertEquals(listOf("yes emergency_only"), any.appended())
        val wanted = mapOf("states" to expr("[\"in_service\"]"))
        assertEquals(listOf("no"), run(decision("telephony.mobile_service_state", wanted)).appended())
    }

    @Test
    fun `preferred network is read without or with the privileged service`() = runTest {
        cells.preferred = 9
        val direct = run(decision("telephony.mobile_network_preferred", mapOf("network" to fixed("lte_gsm_wcdma")), mapOf("current" to "c"), message = " {c}"))
        assertEquals(listOf("yes lte_gsm_wcdma"), direct.appended())
        assertTrue(privileged.systemCalls.isEmpty())
        cells.preferred = null
        privileged.systemResults[PrivilegedSysOp.PREFERRED_NETWORK_GET] = "26"
        val viaService = run(decision("telephony.mobile_network_preferred", mapOf("subscriptionId" to fixed(3)), mapOf("current" to "c"), message = " {c}"))
        assertEquals(listOf("yes nr_lte_gsm_wcdma"), viaService.appended())
        assertEquals("PREFERRED_NETWORK_GET 3 0", privileged.systemCalls.single())
    }

    @Test
    fun `privileged telephony settings go to the service`() = runTest {
        run(action("telephony.mobile_network_preferred_set", mapOf("network" to fixed("lte_only"))))
        run(action("telephony.mobile_network_preferred_set"))
        fakes.phone.defaults[SubscriptionUsage.SMS] = 1
        run(action("telephony.subscription_default_set", mapOf("usage" to fixed("sms"), "subscriptionId" to fixed(1))))
        run(action("telephony.subscription_default_set", mapOf("usage" to fixed("sms"), "subscriptionId" to fixed(2))))
        fakes.phone.defaults[SubscriptionUsage.GENERIC] = 4
        run(action("telephony.subscription_set_state", mapOf("state" to fixed(false))))
        assertEquals(
            listOf("PREFERRED_NETWORK_SET  11", "PREFERRED_NETWORK_SET  -1", "SUBSCRIPTION_DEFAULT sms 2", "SUBSCRIPTION_ENABLED 4 0"),
            privileged.systemCalls,
        )
        privileged.state = PrivilegedState.NOT_RUNNING
        assertEquals(1, failures(run(action("telephony.subscription_set_state", mapOf("state" to fixed(true))))).size)
    }

    @Test
    fun `ringer silence tries the app first, then the privileged service`() = runTest {
        cells.silenceAllowed = true
        run(action("telephony.ringer_silence"))
        assertTrue(cells.silenced)
        assertTrue(privileged.systemCalls.isEmpty())
        cells.silenceAllowed = false
        run(action("telephony.ringer_silence"))
        assertEquals(listOf("SILENCE_RINGER  0"), privileged.systemCalls)
    }
}
