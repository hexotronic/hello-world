package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.model.Block
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Package 6 "Bluetooth" (RESEARCH §18). */
@OptIn(ExperimentalCoroutinesApi::class)
class Package6BlocksTest {
    private val fakes = Fakes()
    private val bt = fakes.bluetooth
    private val headphones = BtDevice("F4:4E:FD:10:22:8B", "Headphones", 0x0418, paired = true)
    private val car = BtDevice("00:1A:7D:DA:71:13", "Car", 0x0420, paired = true)

    /** Flow: [b] (block 2), then log [message] (block 3); NO logs "no: [message]". */
    private fun single(b: Block, message: String = "{v}"): app.flowpilot.model.Flow {
        val exits = b.exits.keys.associateWith { port -> if (port == Port.NO) 4 else 3 }
        return testFlow(begin(1, 2), b.copy(exits = exits), log(3, message), log(4, "no: $message"))
    }

    private fun decision(type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap(), proceed: String? = null) =
        block(2, type, Port.YES to 0, Port.NO to 0, params = params.toMap(), outputs = outputs, proceed = proceed)

    private fun action(type: String, vararg params: Pair<String, ParamValue>, outputs: Map<String, String> = emptyMap()) =
        block(2, type, Port.OK to 0, params = params.toMap(), outputs = outputs)

    private fun failures(engine: FlowEngine) =
        engine.log.entries("flow-1").filter { it.level == LogLevel.FAILURE && !it.message.startsWith("Stopped") }.map { it.message }

    private suspend fun TestScope.run(flow: app.flowpilot.model.Flow): FlowEngine {
        val engine = engineWith(fakes)
        engine.start(flow)
        runCurrent()
        return engine
    }

    @Test
    fun `registry has the Bluetooth blocks with Automate names`() {
        val registry = AndroidBlocks.registry(fakes.hosts, fakes.phoneHosts, fakes.contentHosts, fakes.sensors, bt, fakes.shells, fakes.switches, fakes.power, fakes.apps, fakes.location, fakes.audio, fakes.net, fakes.media, fakes.camera, fakes.personal, fakes.deviceUi, fakes.a11y, fakes.sys, fakes.extras)
        val names = AndroidBlocks.package6(fakes.hosts, bt).map { it.displayName }
        assertEquals(14, names.size)
        assertTrue("Bluetooth device pick?" in names)
        assertEquals(
            listOf("Bluetooth SCO set state", "Bluetooth device active set"),
            registry.byCategory()[BlockCategory.CAMERA_SOUND]!!.map { it.displayName }.filter { it.startsWith("Bluetooth") }.sorted(),
        )
        assertTrue(registry.byCategory()[BlockCategory.CONNECTIVITY]!!.count { it.typeId.startsWith("bluetooth.") } == 12)
    }

    @Test
    fun `Bluetooth enabled checks now or waits for a change`() = runTest {
        val now = run(single(decision("bluetooth.enabled"), "on"))
        advanceUntilIdle()
        assertEquals(listOf("on"), now.appended())
        val waiting = run(single(decision("bluetooth.enabled", proceed = "when_changed"), "on"))
        bt.enabled.emit(true) // no change
        runCurrent()
        assertEquals(emptyList<String>(), waiting.appended())
        bt.on = false
        bt.enabled.emit(false)
        advanceUntilIdle()
        assertEquals(listOf("no: on"), waiting.appended())
    }

    @Test
    fun `Bluetooth set state switches only when needed and reports a refusal`() = runTest {
        run(single(action("bluetooth.set_state"), "done"))
        advanceUntilIdle()
        assertEquals(emptyList<String>(), bt.calls)
        val off = run(single(action("bluetooth.set_state", "enabled" to fixed(false)), "done"))
        advanceUntilIdle()
        assertEquals(listOf("setEnabled false"), bt.calls)
        assertEquals(listOf("done"), off.appended())
        bt.userAcceptsEnable = false
        val refused = run(single(action("bluetooth.set_state"), "done"))
        advanceUntilIdle()
        assertTrue(failures(refused).single().contains("wasn't switched on"))
    }

    @Test
    fun `device connected finds a matching device and outputs it`() = runTest {
        bt.connectedNow += headphones
        val any = run(
            single(
                decision("bluetooth.device_connected", outputs = mapOf("deviceName" to "n", "deviceType" to "t")),
                "{n} {t}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("Headphones 1048"), any.appended())
        val carType = run(single(decision("bluetooth.device_connected", "deviceType" to fixed("audiovisual_car_audio"), outputs = mapOf("deviceName" to "n")), "{n}"))
        advanceUntilIdle()
        assertEquals(listOf("no: "), carType.appended())
        // a main class matches its sub classes
        val audio = run(single(decision("bluetooth.device_connected", "deviceType" to fixed("audiovisual"), "paired" to fixed(true)), "yes"))
        advanceUntilIdle()
        assertEquals(listOf("yes"), audio.appended())
    }

    @Test
    fun `device connected when changed waits for the device`() = runTest {
        val engine = run(
            single(
                decision("bluetooth.device_connected", "name" to fixed("Car"), outputs = mapOf("deviceAddress" to "a"), proceed = "when_changed"),
                "{a}",
            ),
        )
        bt.events.emit(BtConnectionEvent(headphones, true))
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        bt.events.emit(BtConnectionEvent(car, true))
        advanceUntilIdle()
        assertEquals(listOf(car.address), engine.appended())
    }

    @Test
    fun `device connect uses the first paired device and fails when Bluetooth is off`() = runTest {
        bt.paired += listOf(car, headphones)
        val engine = run(single(decision("bluetooth.device_connect", "profile" to fixed("a2dp"), proceed = "when_connected"), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("ok"), engine.appended())
        assertEquals(listOf("connect ${car.address} a2dp wait=true"), bt.calls)
        bt.accept = false
        val refused = run(single(decision("bluetooth.device_connect", "name" to fixed("Headphones")), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("no: ok"), refused.appended())
        assertEquals("connect ${headphones.address} headset wait=false", bt.calls.last())
        bt.on = false
        val off = run(single(decision("bluetooth.device_connect"), "ok"))
        advanceUntilIdle()
        assertTrue(failures(off).single().contains("Bluetooth disabled"))
    }

    @Test
    fun `device connect is NO without a paired device and disconnect fails when refused`() = runTest {
        val none = run(single(decision("bluetooth.device_connect"), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("no: ok"), none.appended())
        bt.paired += car
        bt.accept = false
        val refused = run(single(action("bluetooth.device_disconnect", "address" to fixed(car.address.lowercase())), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("disconnect ${car.address} headset"), bt.calls)
        assertTrue(failures(refused).single().contains("refused to disconnect Car"))
    }

    @Test
    fun `pair and unpair`() = runTest {
        bt.paired += car
        val already = run(single(decision("bluetooth.device_pair", "name" to fixed("Car")), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("ok"), already.appended())
        assertEquals(emptyList<String>(), bt.calls)
        val pair = run(single(decision("bluetooth.device_pair", "address" to fixed("C8:2B:96:4A:0F:31")), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("ok"), pair.appended())
        assertEquals(listOf("pair C8:2B:96:4A:0F:31"), bt.calls)
        val unpair = run(single(decision("bluetooth.device_unpair", "name" to fixed("Car")), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("ok"), unpair.appended())
        assertEquals("unpair ${car.address}", bt.calls.last())
        // not paired (any more): YES without asking Android
        val gone = run(single(decision("bluetooth.device_unpair", "name" to fixed("Car")), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("ok"), gone.appended())
        assertEquals(2, bt.calls.size)
    }

    @Test
    fun `device pick shows the Bluetooth dialog and outputs the device`() = runTest {
        fakes.dialogs.answers += DialogResult.Picked(listOf(car.address, "Car", "1056"))
        val engine = run(
            single(
                decision(
                    "bluetooth.device_pick", "deviceType" to fixed("audiovisual"), "paired" to fixed(true),
                    outputs = mapOf("deviceAddress" to "a", "deviceName" to "n", "deviceType" to "t"),
                ),
                "{a} {n} {t}",
            ),
        )
        advanceUntilIdle()
        assertEquals(DialogRequest.BluetoothPick("Choose Bluetooth device", "audiovisual", true), fakes.dialogs.requests.single())
        assertEquals(listOf("${car.address} Car 1056"), engine.appended())
        fakes.dialogs.answers += DialogResult.Cancelled
        val cancelled = run(single(decision("bluetooth.device_pick"), "picked"))
        advanceUntilIdle()
        assertEquals(listOf("no: picked"), cancelled.appended())
    }

    @Test
    fun `scan filters, merges and sorts by signal strength`() = runTest {
        val beacon = BtAdvertising.parse(IBEACON)
        bt.scanResult = listOf(
            BtDevice("AA:00:00:00:00:01", null, 0, rssi = -80.0),
            BtDevice("AA:00:00:00:00:02", "Tag", 0, rssi = -70.0, advertisement = beacon),
            BtDevice("AA:00:00:00:00:01", "Far", 0, rssi = -60.0),
            BtDevice("AA:00:00:00:00:03", "Watch", 0x0704, paired = true),
        )
        val engine = run(
            single(
                action(
                    "bluetooth.device_scan", "scanMode" to fixed("active_low_energy"),
                    outputs = mapOf("deviceAddresses" to "a", "deviceNames" to "n", "signalStrengths" to "s", "deviceAdvertisements" to "ad"),
                ),
                "{a[0]} {n[0]} {s[0]} {n[1]} {a[2]} {s[2]} {ad[1][\"iBeacon\"][\"major\"]} {#a}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("scan active_low_energy"), bt.calls)
        assertEquals(listOf("AA:00:00:00:00:01 Far -60 Tag AA:00:00:00:00:03 -Infinity 1 3"), engine.appended())
        val filtered = run(
            single(
                action(
                    "bluetooth.device_scan", "filters" to expr("[{\"iBeacon\": {\"major\": 1}}]"),
                    outputs = mapOf("deviceNames" to "n"),
                ),
                "{n}",
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("[\"Tag\"]"), filtered.appended())
        val watches = run(single(action("bluetooth.device_scan", "deviceType" to fixed("wearable"), outputs = mapOf("deviceNames" to "n")), "{n}"))
        advanceUntilIdle()
        assertEquals(listOf("[\"Watch\"]"), watches.appended())
    }

    @Test
    fun `GATT read decodes with the device's format or the chosen one`() = runTest {
        bt.paired += headphones
        bt.gatt = GattValue(byteArrayOf(87), formatCode = 0x04)
        val battery = run(
            single(
                decision(
                    "bluetooth.gatt_read", "serviceUuid" to fixed("0x180F"), "characteristicUuid" to fixed("2a19"),
                    outputs = mapOf("value" to "v"),
                ),
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("87"), battery.appended())
        assertEquals(
            "gatt ${headphones.address} 0000180f-0000-1000-8000-00805f9b34fb 00002a19-0000-1000-8000-00805f9b34fb notify=false",
            bt.calls.single(),
        )
        bt.gatt = GattValue(byteArrayOf(0x34, 0x12))
        val hex = run(single(decision("bluetooth.gatt_read", "serviceUuid" to fixed(6159), "characteristicUuid" to fixed(10777), outputs = mapOf("value" to "v"))))
        advanceUntilIdle()
        assertEquals(listOf("3412"), hex.appended())
        val uint16 = run(
            single(
                decision(
                    "bluetooth.gatt_read", "serviceUuid" to fixed(6159), "characteristicUuid" to fixed(10777),
                    "valueFormat" to fixed("uint16"), outputs = mapOf("value" to "v"), proceed = "when_changed",
                ),
            ),
        )
        advanceUntilIdle()
        assertEquals(listOf("4660"), uint16.appended())
        assertTrue(bt.calls.last().endsWith("notify=true"))
        bt.gatt = null
        val missing = run(single(decision("bluetooth.gatt_read", "serviceUuid" to fixed(1), "characteristicUuid" to fixed(2)), "found"))
        advanceUntilIdle()
        assertEquals(listOf("no: found"), missing.appended())
        val bad = run(single(decision("bluetooth.gatt_read", "serviceUuid" to fixed("battery"), "characteristicUuid" to fixed(2)), "found"))
        advanceUntilIdle()
        assertTrue(failures(bad).single().contains("Service UUID"))
    }

    @Test
    fun `tethering and active device`() = runTest {
        val off = run(single(decision("bluetooth.tethering_enabled"), "on"))
        advanceUntilIdle()
        assertEquals(listOf("no: on"), off.appended())
        run(single(action("bluetooth.tethering_set_state"), "done"))
        advanceUntilIdle()
        assertTrue(bt.tethering)
        bt.accept = false
        val refused = run(single(action("bluetooth.tethering_set_state", "enabled" to fixed(false)), "done"))
        advanceUntilIdle()
        assertTrue(failures(refused).single().contains("BLUETOOTH_PRIVILEGED"))
        val clear = run(single(decision("bluetooth.device_active_set"), "ok"))
        advanceUntilIdle()
        assertEquals(listOf("no: ok"), clear.appended())
        assertEquals("active null a2dp", bt.calls.last())
    }

    @Test
    fun `tethering enabled waits while Bluetooth is off`() = runTest {
        bt.on = false
        bt.tethering = true
        val engine = run(single(decision("bluetooth.tethering_enabled"), "on"))
        assertEquals(emptyList<String>(), engine.appended())
        bt.on = true
        bt.enabled.emit(true)
        advanceUntilIdle()
        assertEquals(listOf("on"), engine.appended())
    }

    @Test
    fun `SCO stays on only while the fiber runs`() = runTest {
        val flow = testFlow(
            begin(1, 2),
            action("bluetooth.sco_set_state", "keepEnabled" to fixed(true)).copy(exits = mapOf(Port.OK to 3)),
            block(3, "date_time.delay", Port.OK to 4, params = mapOf("duration" to fixed(10))),
            log(4, "done"),
        )
        run(flow)
        runCurrent()
        assertTrue(bt.sco)
        assertEquals(listOf("sco on keep=true"), bt.calls)
        advanceUntilIdle()
        assertEquals(listOf("sco on keep=true", "sco off"), bt.calls)
    }

    @Test
    fun `pick device lists the paired devices for the editor`() {
        bt.paired += listOf(car, headphones)
        val picker = AndroidBlocks.package6(fakes.hosts, bt).first { it.typeId == "bluetooth.device_connect" }.argumentPicker!!
        val options = picker.options()
        assertEquals(listOf("Car", "Headphones"), options.map { it.label })
        assertEquals("${car.address} · Audiovisual: Car audio", options[0].detail)
        assertEquals(mapOf("address" to Value.Text(car.address), "name" to Value.Text("Car")), options[0].values)
        bt.paired.clear()
        assertThrows<BlockFailure> { picker.options() }
    }

    @Test
    fun `advertising data parser reads iBeacon and Eddystone`() {
        val ibeacon = BtAdvertising.parse(IBEACON)
        val i = (ibeacon["iBeacon"] as Value.Dict).entries
        assertEquals("e2c56db5-dffb-48d2-b060-d0f5a71096e0", i["uuid"]!!.toText())
        assertEquals(Value.of(1), i["major"])
        assertEquals(Value.of(2), i["minor"])
        assertEquals(Value.of(-59), ibeacon["txPower"])
        val url = BtAdvertising.parse(EDDYSTONE_URL)
        assertEquals("https://example.com/", (url["eddystone"] as Value.Dict).entries["url"]!!.toText())
        assertEquals(Value.of(-20), url["txPower"])
        assertEquals(listOf("0000feaa-0000-1000-8000-00805f9b34fb"), (url["services"] as Value.Arr).items.map { it.toText() })
        // a truncated record doesn't throw
        BtAdvertising.parse(byteArrayOf(0x05, 0x16, 0xAA.toByte()))
    }

    @Test
    fun `GATT formats decode numbers, text and IEEE-11073 floats`() {
        assertEquals(Value.of(-2), GattFormat.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()), GattFormat.SINT16, 0))
        // 8 bits from bit 4: high nibble of 0xF0, low nibble of 0x0A → 0xAF
        assertEquals(Value.of(175), GattFormat.decode(byteArrayOf(0xF0.toByte(), 0x0A), GattFormat.UINT8, 4))
        assertEquals(Value.of(true), GattFormat.decode(byteArrayOf(0x02), GattFormat.BOOLEAN, 1))
        assertEquals(Value.Text("hi"), GattFormat.decode("hi".toByteArray(), GattFormat.UTF8, 0))
        // SFLOAT 0xF072: exponent -1, mantissa 114 → 11.4
        assertEquals(11.4, GattFormat.decode(byteArrayOf(0x72, 0xF0.toByte()), GattFormat.SFLOAT, 0).toText().toDouble(), 1e-9)
        assertEquals("NaN", GattFormat.decode(byteArrayOf(0xFF.toByte(), 0x07), GattFormat.SFLOAT, 0).toText())
        // exponent of the presentation format: 2500 × 10^-2
        assertEquals(25.0, GattFormat.decode(byteArrayOf(0xC4.toByte(), 0x09), GattFormat.UINT16, 0, exponent = -2).toText().toDouble(), 1e-9)
        assertThrows<BlockFailure> { GattFormat.decode(byteArrayOf(1), GattFormat.UINT16, 0) }
    }

    @Test
    fun `device classes and filters`() {
        val headphonesType = BtDeviceClass.byId("audiovisual_headphones")!!
        assertTrue(BtDeviceClass.matches(headphonesType, 0x240418))
        assertTrue(BtDeviceClass.matches(BtDeviceClass.byId("audiovisual"), 0x0420))
        assertTrue(!BtDeviceClass.matches(BtDeviceClass.byId("computer"), 0x0420))
        assertEquals(emptyList<BtScanFilter>(), BtScanFilter.parse(Value.Null))
        assertThrows<BlockFailure> { BtScanFilter.parse(Value.Arr(mutableListOf(Value.Text("x")))) }
        val f = BtScanFilter.parse(Value.dictOf("address" to Value.Text("aa:00:00:00:00:02"))).single()
        assertTrue(f.matches(BtDevice("AA:00:00:00:00:02", null)))
        assertNull(f.name)
        assertEquals(
            "0000180f-0000-1000-8000-00805f9b34fb",
            BluetoothGattReadBlock.gattUuid(Value.of(0x180F), "UUID").toString(),
        )
    }

    private companion object {
        /** Flags + Apple iBeacon: UUID E2C56DB5-…, major 1, minor 2, tx power -59. */
        val IBEACON: ByteArray = hex("0201061aff4c000215e2c56db5dffb48d2b060d0f5a71096e000010002c5")

        /** Service list 0xFEAA + Eddystone-URL "https://example.com/" with tx power -20. */
        val EDDYSTONE_URL: ByteArray = hex("0303aafe0e16aafe10ec036578616d706c6500")

        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
