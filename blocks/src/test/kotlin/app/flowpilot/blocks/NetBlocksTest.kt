package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LogLevel
import app.flowpilot.expression.Value
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.net.ServerSocket

/** Connectivity category (RESEARCH §27). */
@OptIn(ExperimentalCoroutinesApi::class)
class NetBlocksTest {
    private val fakes = Fakes()
    private val net get() = fakes.net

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

    private fun decision(
        type: String,
        params: Map<String, ParamValue> = emptyMap(),
        outputs: Map<String, String> = emptyMap(),
        proceed: String? = null,
        message: String = "",
    ) = testFlow(
        begin(1, 2),
        block(2, type, Port.YES to 3, Port.NO to 4, params = params, outputs = outputs, proceed = proceed),
        log(3, "yes$message"),
        log(4, "no$message"),
    )

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun `registry has the Connectivity blocks with Automate names`() {
        val blocks = AndroidBlocks.connectivity(fakes.hosts, net, fakes.contentHosts, fakes.shells, fakes.server)
        assertEquals(27, blocks.size)
        assertTrue(blocks.all { it.category == BlockCategory.CONNECTIVITY })
        assertEquals(blocks.size, blocks.map { it.typeId }.toSet().size)
        assertEquals(
            listOf(
                "Data network default?", "Mobile data network type?", "Wi-Fi network connected?", "Wi-Fi signal strength?",
                "Wi-Fi network scan", "Wi-Fi network pick?", "HTTP request", "HTTP accept", "HTTP response", "Ping?",
                "Wake-on-LAN send", "Network service discover", "Network throughput?", "Data usage", "Wi-Fi hotspot enabled?",
                "USB device attached?", "USB configured?", "Restrict background data enabled?",
                "Restrict background data set state", "Infrared transmit", "Wi-Fi network connect?",
                "Wi-Fi hotspot set state", "Wi-Fi hotspot clients connected", "USB tethering enabled?",
                "USB tethering set state", "Ethernet tethering set state", "USB configuration set",
            ).sorted(),
            blocks.map { it.displayName }.sorted(),
        )
    }

    @Test
    fun `data network default checks transports and capabilities`() = runTest {
        val wifi = run(
            decision("connectivity.data_network_default", mapOf("interfaces" to expr("[\"wifi\", \"ethernet\"]")),
                mapOf("interfaceName" to "i", "downSpeed" to "d"), message = " {i} {d}"),
        )
        assertEquals(listOf("yes wlan0 100000000"), wifi.appended())
        val mobile = run(decision("connectivity.data_network_default", mapOf("interfaces" to expr("[\"cellular\"]"))))
        assertEquals(listOf("no"), mobile.appended())
        val validated = run(decision("connectivity.data_network_default", mapOf("capabilities" to expr("[\"validated\", \"not_metered\"]"))))
        assertEquals(listOf("yes"), validated.appended())
        net.network = null
        val none = run(decision("connectivity.data_network_default"))
        assertEquals(listOf("no"), none.appended())
    }

    @Test
    fun `data network default when changed waits for another network`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("connectivity.data_network_default", mapOf("interfaces" to expr("[\"cellular\"]")), proceed = "when_changed"))
        runCurrent()
        net.changed()
        runCurrent()
        assertEquals(emptyList<String>(), engine.appended())
        net.network = net.network!!.copy(transports = setOf(NetTransport.CELLULAR), interfaceName = "rmnet0")
        net.changed()
        advanceUntilIdle()
        assertEquals(listOf("yes"), engine.appended())
    }

    @Test
    fun `mobile data network type matches the chosen types`() = runTest {
        net.mobileType = 20
        val nr = run(decision("connectivity.mobile_data_network_type", mapOf("types" to expr("[\"lte\", \"nr\"]")), mapOf("type" to "t"), message = " {t}"))
        assertEquals(listOf("yes 20"), nr.appended())
        val lte = run(decision("connectivity.mobile_data_network_type", mapOf("types" to expr("[\"lte\"]"))))
        assertEquals(listOf("no"), lte.appended())
        assertEquals("NR (5G)", MobileNetworkTypes.byCode(20)!!.label)
        assertEquals(13, MobileNetworkTypes.byId("LTE")!!.code)
    }

    @Test
    fun `wifi network connected checks name and address`() = runTest {
        val any = run(decision("connectivity.wifi_network_connected", outputs = mapOf("name" to "n", "security" to "s", "ip" to "ip"), message = " {n} {s} {ip}"))
        assertEquals(listOf("yes Home 2 192.168.1.20"), any.appended())
        val other = run(decision("connectivity.wifi_network_connected", mapOf("name" to fixed("Office"))))
        assertEquals(listOf("no"), other.appended())
        val bssid = run(decision("connectivity.wifi_network_connected", mapOf("address" to fixed("AA:BB:CC:DD:EE:FF"))))
        assertEquals(listOf("yes"), bssid.appended())
        net.wifi = null
        assertEquals(listOf("no"), run(decision("connectivity.wifi_network_connected")).appended())
    }

    @Test
    fun `wifi signal strength converts the rssi to percent`() = runTest {
        assertEquals(0, WifiSignal.percent(-100))
        assertEquals(100, WifiSignal.percent(-40))
        assertEquals(88, WifiSignal.percent(-60))
        val engine = run(decision("connectivity.wifi_signal_strength", mapOf("minimum" to fixed(50)), mapOf("level" to "l"), message = " {l}"))
        assertEquals(listOf("yes 88"), engine.appended())
        val low = run(decision("connectivity.wifi_signal_strength", mapOf("minimum" to fixed(90))))
        assertEquals(listOf("no"), low.appended())
    }

    @Test
    fun `wifi security flags come from scan capabilities`() {
        assertEquals(WifiSecurity.WPA2, WifiSecurity.fromCapabilities("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"))
        assertEquals(WifiSecurity.WPA or WifiSecurity.WPA2, WifiSecurity.fromCapabilities("[WPA-PSK-TKIP][WPA2-PSK-CCMP][ESS]"))
        assertEquals(WifiSecurity.WEP, WifiSecurity.fromCapabilities("[WEP][ESS]"))
        assertEquals(0, WifiSecurity.fromCapabilities("[ESS]"))
        assertTrue(WifiSecurity.matches(0, listOf("open")))
        assertFalse(WifiSecurity.matches(WifiSecurity.WPA2, listOf("open", "wep")))
        assertTrue(WifiSecurity.matches(WifiSecurity.WPA2, emptyList()))
    }

    @Test
    fun `wifi network scan filters and sorts the results`() = runTest {
        net.scan = listOf(
            WifiNetwork("Cafe", "00:00:00:00:00:01", 0, -80),
            WifiNetwork("Home", "00:00:00:00:00:02", WifiSecurity.WPA2, -50),
            WifiNetwork("Old", "00:00:00:00:00:03", WifiSecurity.WEP, -70),
        )
        val all = run(action("connectivity.wifi_network_scan", outputs = mapOf("names" to "n", "levels" to "l"), message = "{n} {l}"))
        assertEquals(listOf("[\"Home\",\"Old\",\"Cafe\"] [-50,-70,-80]"), all.appended())
        val open = run(action("connectivity.wifi_network_scan", mapOf("security" to expr("[\"open\"]")), mapOf("addresses" to "a"), message = "{a}"))
        assertEquals(listOf("[\"00:00:00:00:00:01\"]"), open.appended())
    }

    @Test
    fun `wifi network scan when complete waits for new results`() = runTest {
        fun FlowEngine.messages() = appended().filterNot { it.startsWith("Wi-Fi scan refused") || it.startsWith("No new scan results") }
        net.scanAllowed = false
        val engine = engineWith(fakes)
        engine.start(action("connectivity.wifi_network_scan", proceed = "when_complete"))
        runCurrent()
        assertEquals(emptyList<String>(), engine.messages())
        assertTrue(engine.appended().any { it.startsWith("Wi-Fi scan refused") })
        net.scanned.tryEmit(Unit)
        advanceUntilIdle()
        assertEquals(listOf("done"), engine.messages())
        // no results within 30 s: the last ones are used
        val timeout = engineWith(fakes)
        timeout.start(action("connectivity.wifi_network_scan", proceed = "when_complete"))
        runCurrent()
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(listOf("done"), timeout.messages())
        assertTrue(timeout.appended().any { it.startsWith("No new scan results") })
    }

    @Test
    fun `wifi network pick shows the networks and assigns the choice`() = runTest {
        net.scan = listOf(WifiNetwork("Home", "00:00:00:00:00:02", WifiSecurity.WPA2, -50), WifiNetwork(null, "00:00:00:00:00:09", 0, -90))
        fakes.dialogs.answers += DialogResult.Chosen(listOf(Value.Text("00:00:00:00:00:02")))
        val engine = run(decision("connectivity.wifi_network_pick", outputs = mapOf("name" to "n", "address" to "a"), message = " {n} {a}"))
        assertEquals(listOf("yes Home 00:00:00:00:00:02"), engine.appended())
        val request = fakes.dialogs.requests.single() as DialogRequest.Choice
        assertEquals(listOf("Home", "(hidden network)"), request.items.map { it.title })
        fakes.dialogs.answers += DialogResult.Cancelled
        assertEquals(listOf("no"), run(decision("connectivity.wifi_network_pick")).appended())
    }

    @Test
    fun `http request builds the request and assigns the response`() = runTest {
        net.response = { HttpResult(201, mapOf("Content-Type" to "application/json"), "{\"id\":7}".toByteArray(), null) }
        val engine = run(
            action(
                "connectivity.http_request",
                mapOf(
                    "url" to fixed("https://example.com/items"),
                    "contentType" to fixed("application/json"),
                    "body" to expr("{\"name\": \"Ann\", \"n\": 2}"),
                    "headers" to expr("{\"Authorization\": \"Bearer x\"}"),
                    "save" to fixed("variable"),
                ),
                mapOf("status" to "s", "content" to "c", "headers" to "h"),
                message = "{s} {c} {h[\"Content-Type\"]}",
            ),
        )
        assertEquals(listOf("201 {\"id\":7} application/json"), engine.appended())
        val spec = net.requests.single()
        assertEquals("POST", spec.method)
        assertEquals("application/json", spec.contentType)
        assertEquals(mapOf("Authorization" to "Bearer x"), spec.headers)
        assertEquals("{\"name\":\"Ann\",\"n\":2}", String((spec.body.single() as BodyPart.Bytes).bytes))
        assertTrue(spec.followRedirects)
        assertTrue(spec.save)
        assertEquals(15_000, spec.timeoutMillis)
    }

    @Test
    fun `http request defaults to GET and validates its arguments`() = runTest {
        run(action("connectivity.http_request", mapOf("url" to fixed("http://example.com/"), "redirect" to fixed(true), "certificate" to fixed(true))))
        val spec = net.requests.single()
        assertEquals("GET", spec.method)
        assertTrue(spec.body.isEmpty())
        assertFalse(spec.followRedirects)
        assertTrue(spec.trustAll)
        assertFalse(spec.save)
        val noUrl = run(action("connectivity.http_request"))
        assertTrue(failures(noUrl).single().contains("Request URL"))
        val badMethod = run(action("connectivity.http_request", mapOf("url" to fixed("http://x/"), "method" to fixed("FETCH"))))
        assertTrue(failures(badMethod).single().contains("Request method"))
    }

    @Test
    fun `http request saves the response to a file in Download`() = runTest {
        File(fakes.root, "Download").mkdirs()
        net.response = { spec ->
            spec.saveTo!!.parentFile.mkdirs()
            spec.saveTo!!.writeText("data")
            HttpResult(200, emptyMap(), null, spec.saveTo)
        }
        val engine = run(
            action("connectivity.http_request", mapOf("url" to fixed("https://example.com/files/report.pdf?x=1"), "save" to fixed("file")),
                mapOf("content" to "c"), message = "{c}"),
        )
        assertEquals(listOf(File(File(fakes.root, "Download"), "report.pdf").path), engine.appended())
    }

    @Test
    fun `http bodies encode dictionaries and interleave files`() {
        val dict = Value.Dict(linkedMapOf("a" to Value.Text("x y"), "b" to Value.Arr(arrayListOf(Value.of(1), Value.of(2)))))
        assertEquals("a=x+y&b=1&b=2", String(HttpBodies.encode(dict, HttpBodies.FORM)))
        assertEquals("{\"a\":\"x y\",\"b\":[1,2]}", String(HttpBodies.encode(dict, "application/json; charset=utf-8")))
        assertEquals(HttpBodies.FORM, HttpBodies.contentType(null, dict))
        assertNull(HttpBodies.contentType(null, Value.Text("t")))
        val file = File.createTempFile("part", ".txt").apply { writeText("F") }
        val parts = HttpBodies.parts(Value.Arr(arrayListOf(Value.Text("1"), Value.Null, Value.Text("3"))), listOf(file, file), "text/plain")
        val out = java.io.ByteArrayOutputStream()
        HttpBodies.write(parts, out)
        assertEquals("1FF3", out.toString())
        assertEquals(Charsets.ISO_8859_1, HttpBodies.charset("text/plain; charset=ISO-8859-1"))
        assertEquals(Charsets.UTF_8, HttpBodies.charset("text/plain; charset=nonsense"))
    }

    @Test
    fun `http server answers an accepted request over loopback`() = runBlocking {
        val port = freePort()
        val hub = HttpServerHub(idleMillis = 300, replyMillis = 2_000)
        try {
            val accepted = async { hub.accept("fiber-1", HttpServerHub.AcceptSpec(port, false, Regex("/items/(\\d+)"), "POST", null)) }
            delay(100)
            val client = async(kotlinx.coroutines.Dispatchers.IO) {
                JvmHttp.execute(
                    HttpSpec("http://127.0.0.1:$port/items/42", "POST", mapOf("X-Test" to "1"), listOf(BodyPart.Bytes("hello".toByteArray())),
                        "text/plain", 5_000, trustAll = false, followRedirects = true, save = true, saveTo = null),
                )
            }
            val request = withTimeout(5_000) { accepted.await() }
            assertEquals(listOf("/items/42", "42"), request.uri)
            assertEquals("hello", String(request.body))
            assertEquals("1", request.headers["X-Test"])
            hub.respond("fiber-1", 201, mapOf("X-Reply" to "yes"), "text/plain", listOf(BodyPart.Bytes("done".toByteArray())))
            val result = withTimeout(5_000) { client.await() }
            assertEquals(201, result.status)
            assertEquals("done", String(result.body!!))
            assertEquals("yes", result.headers["X-Reply"])
            assertThrows<BlockFailure> { runBlocking { hub.respond("fiber-1", 200, emptyMap(), null, emptyList()) } }
        } finally {
            hub.close()
        }
    }

    @Test
    fun `http server sends 404 and 405 to unmatched requests`() = runBlocking {
        val port = freePort()
        val hub = HttpServerHub(idleMillis = 300, replyMillis = 2_000)
        try {
            val accepted = async { hub.accept("f", HttpServerHub.AcceptSpec(port, false, Regex("/only"), "GET", null)) }
            delay(100)
            suspend fun get(path: String, method: String = "GET") = JvmHttp.execute(
                HttpSpec("http://127.0.0.1:$port$path", method, emptyMap(), emptyList(), null, 5_000, false, true, true, null),
            )
            assertEquals(404, withTimeout(5_000) { get("/other") }.status)
            assertEquals(405, withTimeout(5_000) { get("/only", "DELETE") }.status)
            accepted.cancel()
        } finally {
            hub.close()
        }
    }

    @Test
    fun `http server answers 500 when no response follows`() = runBlocking {
        val port = freePort()
        val hub = HttpServerHub(idleMillis = 300, replyMillis = 200)
        try {
            val accepted = async { hub.accept("f", HttpServerHub.AcceptSpec(port, false, Regex("/"), "GET", null)) }
            delay(100)
            val client = async(kotlinx.coroutines.Dispatchers.IO) {
                JvmHttp.execute(HttpSpec("http://127.0.0.1:$port/", "GET", emptyMap(), emptyList(), null, 5_000, false, true, true, null))
            }
            withTimeout(5_000) { accepted.await() }
            assertEquals(500, withTimeout(5_000) { client.await() }.status)
        } finally {
            hub.close()
        }
    }

    @Test
    fun `http client saves to a file and reads error bodies`() = runBlocking {
        val port = freePort()
        val hub = HttpServerHub(idleMillis = 300, replyMillis = 2_000)
        val target = File.createTempFile("download", ".bin")
        try {
            val accepted = async { hub.accept("f", HttpServerHub.AcceptSpec(port, false, Regex("/f"), "GET", null)) }
            delay(100)
            val client = async(kotlinx.coroutines.Dispatchers.IO) {
                JvmHttp.execute(HttpSpec("http://127.0.0.1:$port/f", "GET", emptyMap(), emptyList(), null, 5_000, false, true, true, target))
            }
            withTimeout(5_000) { accepted.await() }
            hub.respond("f", 418, emptyMap(), "text/plain", listOf(BodyPart.Bytes("teapot".toByteArray())))
            val result = withTimeout(5_000) { client.await() }
            assertEquals(418, result.status)
            assertEquals(target, result.file)
            assertEquals("teapot", target.readText())
        } finally {
            hub.close()
            target.delete()
        }
    }

    @Test
    fun `http accept validates the port and the uri`() = runTest {
        val port = run(action("connectivity.http_accept", mapOf("port" to fixed(80))))
        assertTrue(failures(port).single().contains("Port"))
        val uri = run(action("connectivity.http_accept", mapOf("uri" to fixed("(unclosed"))))
        assertTrue(failures(uri).single().contains("Request URI"))
        val response = run(action("connectivity.http_response"))
        assertTrue(failures(response).single().contains("No accepted HTTP request"))
        val status = run(action("connectivity.http_response", mapOf("status" to fixed(42))))
        assertTrue(failures(status).single().contains("Response status code"))
    }

    @Test
    fun `ping passes the arguments and reports reachability`() = runTest {
        net.reachable = setOf("192.168.1.1")
        val yes = run(decision("connectivity.ping", mapOf("host" to fixed("192.168.1.1"), "hops" to fixed(5))))
        assertEquals(listOf("yes"), yes.appended())
        assertEquals("192.168.1.1 ipv6=false hops=5 timeout=3.0", net.pings.single())
        val no = run(decision("connectivity.ping", mapOf("host" to fixed("example.com"), "protocol" to fixed("ipv6"))))
        assertEquals(listOf("no"), no.appended())
        val bad = run(decision("connectivity.ping", mapOf("host" to fixed("-f example.com"))))
        assertTrue(failures(bad).single().contains("Host"))
        net.pingFailure = "Ping failed: network unreachable"
        val failed = run(decision("connectivity.ping", mapOf("host" to fixed("example.com"))))
        assertTrue(failures(failed).single().contains("network unreachable"))
    }

    @Test
    fun `wake on lan builds the magic packet`() = runTest {
        val mac = WakeOnLan.mac("01:23:45:67:89:ab")
        assertArrayEquals(byteArrayOf(1, 0x23, 0x45, 0x67, 0x89.toByte(), 0xab.toByte()), mac)
        assertArrayEquals(mac, WakeOnLan.mac("01-23-45-67-89-AB"))
        assertThrows<BlockFailure> { WakeOnLan.mac("01:23:45") }
        val packet = WakeOnLan.packet(mac, WakeOnLan.mac("ffeeddccbbaa"))
        assertEquals(6 + 16 * 6 + 6, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        assertArrayEquals(mac, packet.copyOfRange(6 + 15 * 6, 6 + 16 * 6))
        run(action("connectivity.wake_on_lan_send", mapOf("mac" to fixed("01:23:45:67:89:ab"))))
        val (host, port, payload) = net.datagrams.single()
        assertNull(host)
        assertEquals(9, port)
        assertEquals(102, payload.size)
        val bad = run(action("connectivity.wake_on_lan_send", mapOf("mac" to fixed("zz"))))
        assertTrue(failures(bad).single().contains("MAC address"))
    }

    @Test
    fun `network service discover filters by name and fills parallel arrays`() = runTest {
        net.services = listOf(
            NsdService("Printer B", "192.168.1.9", 631, mapOf("ty" to "Laser")),
            NsdService("printer a", "192.168.1.8", 631, emptyMap()),
            NsdService("Speaker", null, null, emptyMap()),
        )
        val engine = run(
            action("connectivity.network_service_discover", mapOf("type" to fixed("_ipp._tcp.local."), "name" to fixed("*rinter*")),
                mapOf("names" to "n", "ports" to "p", "attributes" to "a"), message = "{n} {p} {a[1][\"ty\"]}"),
        )
        assertEquals(listOf("[\"printer a\",\"Printer B\"] [631,631] Laser"), engine.appended())
        val bad = run(action("connectivity.network_service_discover", mapOf("type" to fixed("http"))))
        assertTrue(failures(bad).single().contains("Service type"))
    }

    @Test
    fun `network throughput measures bytes per second`() = runTest {
        val engine = engineWith(fakes)
        engine.start(decision("connectivity.network_throughput", mapOf("minimum" to fixed(1000)), mapOf("throughput" to "t"), message = " {t}"))
        runCurrent()
        net.bytes = ByteCounts(3_000, 500)
        advanceUntilIdle()
        assertEquals(listOf("yes 3500"), engine.appended())
        net.bytes = ByteCounts(0, 0)
        val upload = engineWith(fakes)
        upload.start(decision("connectivity.network_throughput", mapOf("direction" to fixed("upload"), "minimum" to fixed(1000))))
        runCurrent()
        net.bytes = ByteCounts(3_000, 500)
        advanceUntilIdle()
        assertEquals(listOf("no"), upload.appended())
    }

    @Test
    fun `data usage queries the interface and time range`() = runTest {
        net.usage = ByteCounts(2_000, 500)
        val engine = run(
            action("connectivity.data_usage", mapOf("interface" to fixed("wifi"), "minTimestamp" to fixed(1000), "package" to fixed("org.example")),
                mapOf("total" to "t", "downloaded" to "d", "uploaded" to "u"), message = "{t} {d} {u}"),
        )
        assertEquals(listOf("2500 2000 500"), engine.appended())
        assertEquals("wifi 1000000 ${net.now} org.example", net.usageQueries.single())
        val bad = run(action("connectivity.data_usage", mapOf("minTimestamp" to fixed(2_000_000_000), "maxTimestamp" to fixed(1))))
        assertTrue(failures(bad).single().contains("Maximum timestamp"))
    }

    @Test
    fun `wifi hotspot enabled reads the state and fails when unknown`() = runTest {
        net.hotspot = true
        assertEquals(listOf("yes"), run(decision("connectivity.wifi_hotspot_enabled")).appended())
        net.hotspot = null
        assertTrue(failures(run(decision("connectivity.wifi_hotspot_enabled"))).single().contains("unknown"))
    }

    @Test
    fun `usb device attached filters devices and reports changes`() = runTest {
        val stick = UsbDeviceInfo(0x5678, "Flash Drive", 0x1234, "Acme", 0, 0, "/dev/bus/usb/001/002")
        val keyboard = UsbDeviceInfo(0x0001, "Keyboard", 0x046d, "Logi", 3, 1, "/dev/bus/usb/001/003")
        net.usb = listOf(stick)
        val found = run(decision("connectivity.usb_device_attached", mapOf("manufacturer" to fixed("ac*")), mapOf("productName" to "p"), message = " {p}"))
        assertEquals(listOf("yes Flash Drive"), found.appended())
        val none = run(decision("connectivity.usb_device_attached", mapOf("type" to fixed(3))))
        assertEquals(listOf("no"), none.appended())
        val engine = engineWith(fakes)
        engine.start(decision("connectivity.usb_device_attached", outputs = mapOf("productName" to "p"), proceed = "when_changed", message = " {p}"))
        runCurrent()
        net.usb = listOf(stick, keyboard)
        net.changed()
        advanceUntilIdle()
        assertEquals(listOf("yes Keyboard"), engine.appended())
        val removed = engineWith(fakes)
        removed.start(decision("connectivity.usb_device_attached", outputs = mapOf("productName" to "p"), proceed = "when_changed", message = " {p}"))
        runCurrent()
        net.usb = listOf(keyboard)
        net.changed()
        advanceUntilIdle()
        assertEquals(listOf("no Flash Drive"), removed.appended())
    }

    @Test
    fun `usb configured checks all chosen functions`() = runTest {
        assertEquals(4L or 1L, UsbFunctions.bits(listOf("mtp", "adb")))
        net.usbState = UsbStatus(connected = true, configured = true, functions = 4L or 1L)
        val mtp = run(decision("connectivity.usb_configured", mapOf("configurations" to expr("[\"mtp\"]")), mapOf("current" to "c"), message = " {c}"))
        assertEquals(listOf("yes 5"), mtp.appended())
        val ptp = run(decision("connectivity.usb_configured", mapOf("configurations" to expr("[\"mtp\", \"ptp\"]"))))
        assertEquals(listOf("no"), ptp.appended())
        net.usbState = UsbStatus(connected = true, configured = false, functions = 0L)
        assertEquals(listOf("no"), run(decision("connectivity.usb_configured")).appended())
    }

    @Test
    fun `restrict background data reads and switches data saver`() = runTest {
        net.saver = true
        assertEquals(listOf("yes"), run(decision("connectivity.restrict_background_data_enabled")).appended())
        // already in the wanted state: nothing to run
        val same = run(action("connectivity.restrict_background_data_set_state", mapOf("state" to fixed(true))))
        assertEquals(listOf("done"), same.appended())
        assertTrue(fakes.privileged.commands.isEmpty())
        fakes.privileged.state = PrivilegedState.READY
        fakes.privileged.onExec = { command ->
            if (command.takeLast(2) == listOf("restrict-background", "false")) net.saver = false
        }
        val off = run(action("connectivity.restrict_background_data_set_state", mapOf("state" to fixed(false))))
        assertEquals(listOf("done"), off.appended())
        assertEquals(listOf("cmd", "netpolicy", "set", "restrict-background", "false"), fakes.privileged.commands.single().first)
    }

    @Test
    fun `infrared transmit validates the pattern`() = runTest {
        run(action("connectivity.infrared_transmit", mapOf("pattern" to expr("[9000, 4500, 560]"))))
        assertEquals(38_000 to listOf(9000, 4500, 560), net.transmissions.single())
        val long = run(action("connectivity.infrared_transmit", mapOf("pattern" to expr("[1500000, 600000]"))))
        assertTrue(failures(long).single().contains("2 seconds"))
        val notArray = run(action("connectivity.infrared_transmit", mapOf("pattern" to fixed("9000"))))
        assertTrue(failures(notArray).single().contains("array"))
        net.infrared = false
        val none = run(action("connectivity.infrared_transmit", mapOf("pattern" to expr("[1]"))))
        assertTrue(failures(none).single().contains("no infrared"))
    }
}
