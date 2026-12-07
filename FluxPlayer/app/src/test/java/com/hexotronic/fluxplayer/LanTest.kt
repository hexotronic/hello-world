package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.lan.Discovery
import com.hexotronic.fluxplayer.lan.FluxServer
import com.hexotronic.fluxplayer.lan.LanClient
import com.hexotronic.fluxplayer.lan.LanFile
import com.hexotronic.fluxplayer.lan.LanItem
import com.hexotronic.fluxplayer.lan.LanLibrary
import com.hexotronic.fluxplayer.lan.LanPeer
import com.hexotronic.fluxplayer.lan.LanProtocol
import com.hexotronic.fluxplayer.lan.MirrorProtocol
import com.hexotronic.fluxplayer.lan.PairingStore
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import com.hexotronic.fluxplayer.lan.InputSender
import com.hexotronic.fluxplayer.lan.RemoteEvent
import com.hexotronic.fluxplayer.lan.RemoteProtocol
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** FluxLink: Kotlin-Server/Client untereinander und gegen die Windows-Version (Node, falls installiert). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LanTest {

    private val data = ByteArray(80_000) { (it % 251).toByte() }

    private inner class TestLibrary : LanLibrary {
        override fun list() = listOf(LanItem("v1", "Urlaub", data.size.toLong(), "video/mp4", "Kamera", 1L))
        override fun open(id: String): LanFile? = if (id != "v1") null else
            LanFile("Urlaub.mp4", "video/mp4", data.size.toLong()) { off -> data.inputStream().also { it.skip(off) } }
    }

    private class Recorder : FluxServer.Callbacks {
        lateinit var server: FluxServer
        var allowRemote = true
        var ready = true
        val inputs = java.util.concurrent.CopyOnWriteArrayList<com.hexotronic.fluxplayer.lan.RemoteEvent>()
        override fun onRemote(from: PairingStore.Client): FluxServer.RemoteGrant {
            if (!allowRemote) throw FluxServer.RemoteRefused(403, "Die Fernsteuerung wurde am Handy abgelehnt.")
            val (key, hub) = server.createMirror {}
            hub.onInput = { inputs += it }
            return FluxServer.RemoteGrant(key, true, "Bildschirm von Pixel", if (ready) "" else "Bedienungshilfe einschalten", ready)
        }
        val casts = ArrayList<Triple<String, String, Long>>()
        val controls = ArrayList<Pair<String, Long>>()
        override fun onCast(url: String, title: String, positionMs: Long, from: PairingStore.Client): Boolean {
            casts += Triple(url, title, positionMs)
            return true
        }
        override fun onControl(action: String, positionMs: Long, value: Double, from: PairingStore.Client) {
            controls += action to positionMs
        }
        override fun status(): JSONObject = JSONObject().put("state", "playing").put("title", "Urlaub").put("position", 1500L).put("duration", 9000L).put("speed", 1.0)
        override fun continueList(from: PairingStore.Client): List<com.hexotronic.fluxplayer.lan.ContinueSync.Item> = listOf(
            com.hexotronic.fluxplayer.lan.ContinueSync.Item("urlaub", "Urlaub.mp4", 61_000, 80_000, 1_765_000_000_000, media = "v1"),
            com.hexotronic.fluxplayer.lan.ContinueSync.Item("clip", "Clip", 9_000, 0, 1_765_000_000_500, url = "https://cdn.example.com/clip.mp4"),
            com.hexotronic.fluxplayer.lan.ContinueSync.Item("fertig", "Fertig", 0, 80_000, 1_764_000_000_000, done = true)
        )
    }

    private fun startServer(rec: Recorder, dir: File): Pair<FluxServer, PairingStore> {
        val store = PairingStore(File(dir, "pairing.json"))
        val server = FluxServer(store, { FluxServer.Info("Pixel", "android", "1.7.0") }, TestLibrary(), rec)
        rec.server = server
        server.start(InetAddress.getByName("127.0.0.1"), 0..0)
        return server to store
    }

    private fun get(url: String, range: String? = null): Triple<Int, Map<String, String>, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        range?.let { c.setRequestProperty("Range", it) }
        val code = c.responseCode
        val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
        val headers = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(",") }
        c.disconnect()
        return Triple(code, headers, body)
    }

    @Test
    fun remoteKotlin() {
        val rec = Recorder()
        val (server, store) = startServer(rec, Files.createTempDirectory("rk").toFile())
        try {
            val paired = LanClient.pair(LanClient.Target("127.0.0.1", server.port), store.code, LanClient.Me("pc", "PC", "windows"))
            val t = LanClient.Target("127.0.0.1", server.port, paired.getString("token"))
            rec.allowRemote = false
            val refused = runCatching { LanClient.remote(t) }.exceptionOrNull()
            assertTrue(refused?.message.orEmpty().contains("abgelehnt"))
            rec.allowRemote = true
            // Steuerung erlaubt, Bedienungshilfe aber noch aus: Eingabekanal trotzdem dabei, „ready“ false + Hinweis
            rec.ready = false
            val waiting = LanClient.remote(t)
            assertTrue(waiting.getBoolean("control"))
            assertTrue(!waiting.getBoolean("ready"))
            assertTrue(waiting.getString("input").contains("/remote/"))
            assertTrue(waiting.getString("note").contains("Bedienungshilfe"))
            rec.ready = true
            val r = LanClient.remote(t)
            assertTrue(r.getBoolean("control"))
            assertTrue(r.getBoolean("ready"))
            assertTrue(r.getString("url").matches(Regex("^http://127\\.0\\.0\\.1:\\d+/mirror/[0-9a-f]{32}$")))
            val s = InputSender(r.getString("input"))
            val evs = listOf(RemoteEvent.Move(0.1, 0.9), RemoteEvent.Button(true, 2, 0.1, 0.9), RemoteEvent.Button(false, 2), RemoteEvent.Text("😀 ok"), RemoteEvent.Rel(0.01, -0.02))
            for (e in evs) s.send(e)
            val until = System.currentTimeMillis() + 5000
            while (rec.inputs.size < evs.size && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(evs, rec.inputs.toList())
            s.close()
            // falscher Schlüssel
            val c = URL("http://127.0.0.1:${server.port}/remote/${"0".repeat(32)}/input").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.use { it.write("[{\"t\":\"move\",\"x\":0,\"y\":0}]\n".toByteArray()) }
            assertEquals(404, c.responseCode)
            // Einladung mit Eingabe-Adresse wird geprüft
            assertTrue(runCatching { LanClient.mirror(t, "http://1.2.3.4/mirror/x", "T", "file:///etc/passwd", "screen", "windows") }.isFailure)
        } finally {
            server.stop()
        }
    }

    @Test
    fun pairingStorePersistsAndChecksCode() {
        val dir = Files.createTempDirectory("ps").toFile()
        val s = PairingStore(File(dir, "p.json"))
        assertTrue(Regex("\\d{6}").matches(s.code))
        assertTrue(s.checkCode(s.code))
        assertTrue(!s.checkCode("12345"))
        val t1 = s.addClient("pc", "PC", "windows")
        val t2 = s.addClient("pc", "PC", "windows")
        assertEquals(null, s.clientForToken(t1))
        assertEquals("PC", s.clientForToken(t2)!!.name)
        s.setPeer(PairingStore.Paired("x", "Laptop", "windows", "tok", "10.0.0.3", 47821))
        val again = PairingStore(File(dir, "p.json"))
        assertEquals(s.deviceId, again.deviceId)
        assertEquals("pc", again.clientForToken(t2)!!.id)
        assertEquals("tok", again.peer("x")!!.token)
        assertEquals("video/x-matroska", LanProtocol.mimeFor("Film.MKV"))
    }

    @Test
    fun kotlinServerAndClient() {
        val rec = Recorder()
        val (server, store) = startServer(rec, Files.createTempDirectory("ks").toFile())
        try {
            val host = "127.0.0.1"
            val info = LanClient.info(host, server.port)
            assertEquals("Pixel", info.getString("name"))
            assertEquals(store.deviceId, info.getString("id"))
            val anon = LanClient.Target(host, server.port)
            try {
                LanClient.library(anon)
                throw AssertionError("ohne Token erlaubt")
            } catch (e: LanClient.LanException) {
                assertEquals(401, e.status)
            }
            try {
                LanClient.pair(anon, "000000x", LanClient.Me("pc", "PC", "windows"))
                throw AssertionError("falscher Code akzeptiert")
            } catch (e: LanClient.LanException) {
                assertEquals(403, e.status)
            }
            val paired = LanClient.pair(anon, store.code, LanClient.Me("pc", "PC", "windows"))
            val t = anon.copy(token = paired.getString("token"))
            assertEquals("Urlaub", LanClient.library(t).single().title)
            val url = LanClient.mediaUrl(t, "v1")
            val (code, headers, body) = get(url, "bytes=500-1499")
            assertEquals(206, code)
            assertEquals("bytes 500-1499/80000", headers["content-range"])
            assertArrayEquals(data.copyOfRange(500, 1500), body)
            assertEquals("*", headers["access-control-allow-origin"])
            assertEquals(80000, get(url).third.size)
            assertEquals(416, get(url, "bytes=90000-").first)
            assertArrayEquals(data.copyOfRange(79900, 80000), get(url, "bytes=-100").third)
            val key = server.share(TestLibrary().open("v1")!!)
            assertEquals(200, get("http://$host:${server.port}/cast/$key").first)
            LanClient.cast(t, "https://example.org/a.m3u8", "Stream", 7000)
            assertEquals(Triple("https://example.org/a.m3u8", "Stream", 7000L), rec.casts.single())
            LanClient.control(t, "seek", 2500)
            assertEquals("seek" to 2500L, rec.controls.single())
            assertEquals("playing", LanClient.status(t).getString("state"))
            // Sperre nach 5 Fehlversuchen
            repeat(5) {
                try {
                    LanClient.pair(anon, "999999", LanClient.Me("x", "X", ""))
                } catch (_: LanClient.LanException) {
                }
            }
            try {
                LanClient.pair(anon, store.code, LanClient.Me("x", "X", ""))
                throw AssertionError("Sperre wirkt nicht")
            } catch (e: LanClient.LanException) {
                assertEquals(429, e.status)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun discoveryFindsPeerOnLoopback() {
        val seenA = ArrayList<List<LanPeer>>()
        val lo = { listOf(InetAddress.getByName("127.0.0.1")) }
        val a = Discovery("A", { Discovery.Hello("Pixel", "android", "1.7.0", 1111) }, 47960, 47961, lo, 200) { seenA += it }
        val b = Discovery("B", { Discovery.Hello("PC", "windows", "1.7.0", 2222) }, 47961, 47960, lo, 200)
        a.start()
        b.start()
        try {
            val until = System.currentTimeMillis() + 3000
            while (a.list().isEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
            val p = a.list().single()
            assertEquals("PC", p.name)
            assertEquals(2222, p.port)
            assertEquals("windows", p.platform)
            assertTrue(seenA.isNotEmpty())
            // eigene / kaputte Nachrichten ignorieren
            a.handle("{\"flux\":1,\"type\":\"hello\",\"id\":\"A\",\"port\":5}", InetAddress.getByName("1.2.3.4"), 1)
            a.handle("kaputt", InetAddress.getByName("1.2.3.4"), 1)
            assertEquals(1, a.list().size)
        } finally {
            a.stop()
            b.stop()
        }
    }

    @Test
    fun meshnetAddresses() {
        assertTrue(Discovery.isMeshAddress("100.64.0.0"))
        assertTrue(Discovery.isMeshAddress("100.127.255.255"))
        assertTrue(!Discovery.isMeshAddress("100.63.255.255"))
        assertTrue(!Discovery.isMeshAddress("100.128.0.1"))
        assertTrue(!Discovery.isMeshAddress("192.168.1.2"))
        assertTrue(!Discovery.isMeshAddress("100.64.0"))
        assertTrue(Discovery.isMeshHost("pc-amber.nord"))
        assertTrue(Discovery.isMeshHost("100.80.1.1"))
        assertTrue(!Discovery.isMeshHost("192.168.1.2"))
        // wie auf dem Handy mit NordVPN-Meshnet: tun0 mit /32 vor wlan0
        val list = listOf(Discovery.Local("100.70.1.2", 32, "tun0"), Discovery.Local("10.0.0.7", 24, "wlan0"), Discovery.Local("10.5.0.2", 8, "tun1"))
        assertEquals(listOf("100.70.1.2"), Discovery.meshAddresses(list))
        assertEquals("10.0.0.7", Discovery.addressFor("10.0.0.9", list)) // WLAN, längstes Präfix
        assertEquals("100.70.1.2", Discovery.addressFor("100.100.2.3", list)) // über Meshnet
        assertEquals("100.70.1.2", Discovery.addressFor("pc-amber.nord", list))
        assertEquals("10.0.0.7", Discovery.addressFor("8.8.8.8", list)) // unbekannt: erste Nicht-Meshnet-Adresse
        assertEquals("100.70.1.2", Discovery.addressFor("100.100.2.3", listOf(Discovery.Local("100.70.1.2", 10), Discovery.Local("192.168.1.10", 24))))
        assertEquals("192.168.1.10", Discovery.addressFor("100.100.2.3", listOf(Discovery.Local("192.168.1.10", 24))))
        assertEquals("127.0.0.1", Discovery.addressFor("1.2.3.4", emptyList()))
        assertTrue(Discovery.isDirectLan("10.0.0.20", list))
        assertTrue(!Discovery.isDirectLan("100.70.9.9", list))
        assertTrue(!Discovery.isDirectLan("8.8.8.8", list.take(2)))
        assertEquals("192.168.1.20" to 47821, com.hexotronic.fluxplayer.lan.LanManager.parseHostInput(" 192.168.1.20 "))
        assertEquals("100.64.1.2" to 47830, com.hexotronic.fluxplayer.lan.LanManager.parseHostInput("http://100.64.1.2:47830/api/info"))
        assertEquals("pc-amber.nord" to 47821, com.hexotronic.fluxplayer.lan.LanManager.parseHostInput("pc-amber.nord"))
    }

    @Test
    fun meshnetDiscoveryByDirectQuery() {
        // A kennt B (gekoppelt) und fragt direkt; Broadcast kommt nicht an – wie über Meshnet
        val none = { emptyList<InetAddress>() }
        val a = Discovery("A", { Discovery.Hello("Pixel", "android", "3.1.1", 1111) }, 47962, 47963, none, 200, unicast = { listOf("127.0.0.1", " ", "127.0.0.1") })
        val b = Discovery("B", { Discovery.Hello("PC", "windows", "3.1.1", 2222) }, 47963, 47962, none, 200)
        b.start()
        a.start()
        try {
            val until = System.currentTimeMillis() + 3000
            while ((a.list().isEmpty() || b.list().isEmpty()) && System.currentTimeMillis() < until) Thread.sleep(50)
            assertEquals(listOf("PC"), a.list().map { it.name }) // Antwort auf die Direktanfrage
            assertEquals(listOf("Pixel"), b.list().map { it.name }) // die Anfrage selbst meldet A
            assertEquals(listOf("127.0.0.1"), a.unicastTargets())
            a.addManual(LanPeer("M", "Laptop", "windows", "1", "laptop.nord", 47821, 0))
            assertEquals(listOf("127.0.0.1", "laptop.nord"), a.unicastTargets())
        } finally {
            a.stop()
            b.stop()
        }
    }

    @Test
    fun meshnetKeepsLanAddressAndStoresHosts() {
        val changes = ArrayList<List<LanPeer>>()
        val d = Discovery("A", { Discovery.Hello("Pixel", "android", "1", 1) }) { changes += it }
        d.locals = { listOf(Discovery.Local("192.168.1.10", 24, "wlan0"), Discovery.Local("100.70.1.2", 32, "tun0")) }
        val msg = "{\"flux\":1,\"type\":\"hello\",\"id\":\"C\",\"name\":\"PC\",\"platform\":\"windows\",\"port\":2222}"
        val lan = InetAddress.getByName("192.168.1.20")
        val mesh = InetAddress.getByName("100.80.0.5")
        d.handle(msg, lan, 1)
        d.handle(msg, mesh, 1)
        d.handle(msg, lan, 1)
        d.handle(msg, mesh, 1)
        assertEquals("192.168.1.20", d.list().single().host)
        assertEquals(1, changes.size) // kein Hin und Her
        // WLAN-Adresse lange nicht gesehen (Handy unterwegs) -> Meshnet
        val f = Discovery::class.java.getDeclaredField("peers").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val peers = f.get(d) as java.util.concurrent.ConcurrentHashMap<String, LanPeer>
        peers["C"] = peers["C"]!!.copy(lastSeen = 0)
        d.handle(msg, mesh, 1)
        assertEquals("100.80.0.5", d.list().single().host)
        d.handle(msg, lan, 1) // wieder zu Hause: WLAN bevorzugt
        assertEquals("192.168.1.20", d.list().single().host)

        // gekoppeltes Gerät merkt sich WLAN- und Meshnet-Adresse über einen Neustart hinweg
        val file = File.createTempFile("pair", ".json").apply { delete() }
        try {
            val store = PairingStore(file)
            store.setPeer(PairingStore.Paired("C", "PC", "windows", "t0k3n", "192.168.1.20", 47821))
            store.setPeer(store.peer("C")!!.movedTo("100.80.0.5", 47821))
            store.setPeer(store.peer("C")!!.movedTo("192.168.1.20", 47821))
            val again = PairingStore(file).peer("C")!!
            assertEquals("192.168.1.20", again.host)
            assertEquals(listOf("192.168.1.20", "100.80.0.5"), again.allHosts())
            assertEquals(4, (1..9).fold(again) { p, i -> p.movedTo("10.0.0.$i", 1) }.hosts.size)
        } finally {
            file.delete()
        }
    }

    @Test
    fun mirrorStreamKotlin() {
        val rec = Recorder()
        val (server, _) = startServer(rec, Files.createTempDirectory("mk").toFile())
        try {
            var needKey = 0
            val (key, hub) = server.createMirror { needKey++ }
            hub.setConfig(JSONObject().put("video", JSONObject().put("codec", "avc").put("width", 64).put("height", 64)).put("title", "T"))
            val conn = URL(server.mirrorUrl(key, "127.0.0.1")).openConnection() as HttpURLConnection
            assertEquals(200, conn.responseCode)
            assertEquals("application/x-fluxmirror", conn.getHeaderField("Content-Type"))
            val reader = com.hexotronic.fluxplayer.lan.MirrorProtocol.Reader(conn.inputStream)
            assertEquals('C', reader.next()!!.type)
            val until = System.currentTimeMillis() + 3000
            while (hub.count < 1 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue(needKey >= 1)
            // Empfänger fordert nach verworfenen Bildern ein Schlüsselbild an (gedrosselt)
            fun postKey(k: String): Int = (URL("http://127.0.0.1:${server.port}/mirror/$k/key").openConnection() as HttpURLConnection).run {
                requestMethod = "POST"
                doOutput = true
                outputStream.close()
                responseCode.also { disconnect() }
            }
            val before = needKey
            assertEquals(200, postKey(key))
            assertEquals(200, postKey(key))
            assertEquals("zweite Anfrage innerhalb von 300 ms gedrosselt", before + 1, needKey)
            assertEquals(404, postKey("falsch"))
            assertTrue(hub.backlog() >= 0)
            hub.video(1, false, byteArrayOf(9)) // vor Schlüsselbild -> verworfen
            hub.video(5_000_000_123L, true, byteArrayOf(1, 2, 3))
            hub.audio(5_000_000_200L, byteArrayOf(4, 5))
            server.endMirror(key)
            val v = reader.next()!!
            assertEquals('V', v.type)
            assertTrue(v.key)
            assertEquals(5_000_000_123L, v.ts)
            assertArrayEquals(byteArrayOf(1, 2, 3), v.frame)
            assertEquals('A', reader.next()!!.type)
            assertEquals('E', reader.next()!!.type)
            conn.disconnect()
            assertEquals(404, (URL(server.mirrorUrl(key, "127.0.0.1")).openConnection() as HttpURLConnection).responseCode)
        } finally {
            server.stop()
        }
    }

    // ------------------------------------------------------------------ gegen die Windows-Version (Node)

    @Test
    fun windowsReadsAndroidMirror() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val (server, _) = startServer(Recorder(), Files.createTempDirectory("wm").toFile())
        try {
            val (key, hub) = server.createMirror {}
            hub.setConfig(JSONObject().put("video", JSONObject().put("codec", "avc").put("width", 1920).put("height", 864).put("fps", 60))
                .put("audio", JSONObject().put("rate", 44100).put("channels", 2).put("format", "s16le")).put("title", "Vom Handy"))
            val proc = ProcessBuilder("node", "test/mirror-peer.js", "read", server.mirrorUrl(key, "127.0.0.1")).directory(dir).redirectErrorStream(true).start()
            val until = System.currentTimeMillis() + 10_000
            while (hub.count < 1 && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(1, hub.count)
            hub.video(2_000_000, true, byteArrayOf(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x28, 0, 0, 0, 1, 0x65))
            hub.video(2_016_666, false, byteArrayOf(0, 0, 0, 1, 0x41))
            hub.audio(2_000_000, ByteArray(4096) { (it % 7).toByte() })
            server.endMirror(key)
            val text = proc.inputStream.bufferedReader().readText()
            assertTrue(proc.waitFor(20, TimeUnit.SECONDS))
            val r = JSONObject(text.trim().lines().last())
            assertEquals(200, r.getInt("status"))
            val ps = r.getJSONArray("packets")
            assertEquals(listOf("C", "V", "V", "A", "E"), (0 until ps.length()).map { ps.getJSONObject(it).getString("type") })
            assertEquals(1920, ps.getJSONObject(0).getJSONObject("config").getJSONObject("video").getInt("width"))
            assertTrue(ps.getJSONObject(1).getBoolean("key"))
            assertEquals(2_000_000, ps.getJSONObject(1).getLong("ts"))
            assertEquals(13, ps.getJSONObject(1).getInt("len"))
            assertEquals(false, ps.getJSONObject(2).getBoolean("key"))
            assertEquals(4096, ps.getJSONObject(3).getInt("len"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun androidReadsWindowsMirror() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val proc = ProcessBuilder("node", "test/mirror-peer.js", "serve").directory(dir).redirectErrorStream(true).start()
        try {
            val out = BufferedReader(InputStreamReader(proc.inputStream))
            val hello = JSONObject(out.readLine())
            val conn = URL("http://127.0.0.1:${hello.getInt("port")}/mirror/${hello.getString("key")}").openConnection() as HttpURLConnection
            val reader = com.hexotronic.fluxplayer.lan.MirrorProtocol.Reader(conn.inputStream)
            assertEquals(1, JSONObject(out.readLine()).getInt("clients"))
            proc.outputStream.write("go\n".toByteArray())
            proc.outputStream.flush()
            val types = ArrayList<Char>()
            var cfg: JSONObject? = null
            var key: MirrorProtocol.Packet? = null
            while (true) {
                val p = reader.next() ?: break
                types += p.type
                if (p.type == 'C') cfg = p.config
                if (p.type == 'V' && key == null) key = p
                if (p.type == 'E') break
            }
            assertEquals(listOf('C', 'V', 'V', 'A', 'E'), types)
            assertEquals("Vom PC", cfg!!.getString("title"))
            assertEquals(48000, cfg.getJSONObject("audio").getInt("rate"))
            assertTrue(key!!.key)
            assertEquals(1_000_000L, key.ts)
            assertEquals(0x67, key.frame[4].toInt())
        } finally {
            proc.outputStream.close()
            proc.waitFor(5, TimeUnit.SECONDS)
            proc.destroy()
        }
    }

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "src/main/lan/server.js").exists() }

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    @Test
    fun androidClientTalksToWindowsServer() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val seen = ArrayList<List<LanPeer>>()
        val disc = Discovery("android-test", { Discovery.Hello("Pixel", "android", "1.7.0", 4444) }, 47971, 47970, { listOf(InetAddress.getByName("127.0.0.1")) }, 300) { seen += it }
        disc.start()
        val proc = ProcessBuilder("node", "test/peer-server.js", "--disc-listen=47970", "--disc-send=47971").directory(dir).redirectErrorStream(true).start()
        try {
            val out = BufferedReader(InputStreamReader(proc.inputStream))
            val hello = JSONObject(out.readLine())
            val port = hello.getInt("port")
            val info = LanClient.info("127.0.0.1", port)
            assertEquals("Node-PC", info.getString("name"))
            assertEquals("windows", info.getString("platform"))
            val paired = LanClient.pair(LanClient.Target("127.0.0.1", port), hello.getString("code"), LanClient.Me("pixel-1", "Pixel", "android"), "0123456789abcdef0123456789abcdef" to 4444)
            val t = LanClient.Target("127.0.0.1", port, paired.getString("token"))
            val item = LanClient.library(t).single()
            assertEquals("Testfilm", item.title)
            assertEquals(hello.getLong("fileSize"), item.size)
            assertEquals("video/mp4", item.mime)
            val (code, headers, body) = get(LanClient.mediaUrl(t, item.id), "bytes=1000-1999")
            assertEquals(206, code)
            assertEquals("bytes 1000-1999/50000", headers["content-range"])
            assertTrue(body.withIndex().all { (i, b) -> (b.toInt() and 0xff) == (1000 + i) % 251 })
            assertEquals(200, get("http://127.0.0.1:$port/cast/${hello.getString("shareKey")}").first)
            LanClient.cast(t, "http://192.168.0.7:47821/cast/xyz", "Vom Handy", 3300)
            LanClient.control(t, "toggle")
            assertEquals("paused", LanClient.status(t).getString("state"))
            // „Weiterschauen“ vom Node-PC
            val cont = LanClient.continueList(t)
            assertEquals(listOf("testfilm", "serie s01e01"), cont.map { it.key })
            assertEquals(item.id, cont[0].media)
            assertEquals(42_000L, cont[0].position)
            assertEquals(1_765_000_000_000L, cont[0].updated)
            assertTrue(cont[1].done)
            assertNull(cont[1].media)
            // Handy steuert den PC: Anfrage + Eingabekanal (chunked) zum Node-Server
            val remote = LanClient.remote(t)
            assertEquals("windows", remote.getString("platform"))
            val sender = InputSender(remote.getString("input"))
            sender.send(listOf(RemoteEvent.Move(0.25, 0.75), RemoteEvent.Button(true, 0)))
            sender.send(listOf(RemoteEvent.Button(false, 0), RemoteEvent.Text("Grüße €"), RemoteEvent.Key("Control", true), RemoteEvent.Wheel(0.0, 1.5)))
            val untilSent = System.currentTimeMillis() + 5000
            while (sender.sent < 6 && System.currentTimeMillis() < untilSent) Thread.sleep(20)
            Thread.sleep(300)
            // Gerätesuche Kotlin <-> Node
            val until = System.currentTimeMillis() + 4000
            while (disc.list().none { it.name == "Node-PC" } && System.currentTimeMillis() < until) Thread.sleep(50)
            val pc = disc.list().first { it.name == "Node-PC" }
            assertEquals(port, pc.port)
            sender.close()
            proc.outputStream.write("dump\n".toByteArray())
            proc.outputStream.flush()
            val dump = JSONObject(out.readLine())
            val inputs = dump.getJSONArray("inputs")
            assertEquals(
                listOf(RemoteEvent.Move(0.25, 0.75), RemoteEvent.Button(true, 0), RemoteEvent.Button(false, 0), RemoteEvent.Text("Grüße €"), RemoteEvent.Key("Control", true), RemoteEvent.Wheel(0.0, 1.5)),
                (0 until inputs.length()).mapNotNull { RemoteProtocol.normalize(inputs.getJSONObject(it)) }
            )
            val cast = dump.getJSONArray("casts").getJSONObject(0)
            assertEquals("http://192.168.0.7:47821/cast/xyz", cast.getString("url"))
            assertEquals(3300, cast.getLong("position"))
            assertEquals("toggle", dump.getJSONArray("controls").getJSONObject(0).getString("action"))
            val nodePeers = dump.getJSONArray("peers")
            assertTrue("Node sieht das Android-Gerät", (0 until nodePeers.length()).any { nodePeers.getJSONObject(it).getString("name") == "Pixel" })
            val pairedOnPc = dump.getJSONArray("paired")
            val me = (0 until pairedOnPc.length()).map { pairedOnPc.getJSONObject(it) }.first { it.getString("id") == "pixel-1" }
            assertEquals("0123456789abcdef0123456789abcdef", me.getString("token"))
            assertEquals(4444, me.getInt("port"))
            // Erreichbarkeit: der „PC“ (Node) ruft auf Bitte die Info-Adresse ab
            assertEquals(true, LanClient.probe(t, "http://127.0.0.1:$port/api/info"))
            assertEquals(false, LanClient.probe(t, "http://127.0.0.1:9/api/info"))
        } finally {
            proc.outputStream.close()
            proc.waitFor(5, TimeUnit.SECONDS)
            proc.destroy()
            disc.stop()
        }
    }

    @Test
    fun windowsClientTalksToAndroidServer() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val rec = Recorder()
        val (server, store) = startServer(rec, Files.createTempDirectory("ws").toFile())
        try {
            val proc = ProcessBuilder("node", "test/peer-client.js", server.port.toString(), store.code).directory(dir).redirectErrorStream(true).start()
            val text = proc.inputStream.bufferedReader().readText()
            assertTrue(proc.waitFor(30, TimeUnit.SECONDS))
            val r = JSONObject(text.trim().lines().last())
            assertEquals(text, 0, proc.exitValue())
            assertEquals("Pixel", r.getJSONObject("info").getString("name"))
            assertEquals("Falscher Code.", r.getString("wrongCode"))
            assertEquals("Pixel", r.getString("pairedName"))
            assertEquals("Urlaub", r.getJSONArray("items").getJSONObject(0).getString("title"))
            assertEquals(206, r.getInt("rangeStatus"))
            assertEquals("bytes 100-199/80000", r.getString("contentRange"))
            assertTrue(r.getBoolean("rangeOk"))
            assertEquals(80000, r.getInt("fullLength"))
            assertEquals("*", r.getString("cors"))
            assertEquals(401, r.getInt("unauthorized"))
            assertEquals("playing", r.getJSONObject("status").getString("state"))
            // „Weiterschauen“ vom Handy, gelesen vom Windows-Client
            val cont = r.getJSONArray("continue")
            assertEquals(3, cont.length())
            assertEquals("urlaub", cont.getJSONObject(0).getString("key"))
            assertEquals("v1", cont.getJSONObject(0).getString("media"))
            assertEquals(1_765_000_000_000L, cont.getJSONObject(0).getLong("updated"))
            assertEquals("https://cdn.example.com/clip.mp4", cont.getJSONObject(1).getString("url"))
            assertFalse(cont.getJSONObject(1).has("media"))
            assertTrue(cont.getJSONObject(2).getBoolean("done"))
            assertEquals("http://10.0.0.2:47821/cast/abc", rec.casts.single().first)
            assertEquals("pause", rec.controls.single().first)
            // Windows steuert das Handy: Anfrage + Eingaben über den Kotlin-Server
            val remote = r.getJSONObject("remote")
            assertEquals("android", remote.getString("platform"))
            assertTrue(remote.getString("input").matches(Regex("^http://127\\.0\\.0\\.1:\\d+/remote/[0-9a-f]{32}/input$")))
            assertEquals(
                listOf(RemoteEvent.Move(0.5, 0.25), RemoteEvent.Button(true, 0), RemoteEvent.Button(false, 0), RemoteEvent.Text("Grüße"), RemoteEvent.Nav("home")),
                rec.inputs.toList()
            )
            assertNotNull(store.clients().firstOrNull { it.name == "Node-PC" && it.platform == "windows" })
            // gegenseitig gekoppelt: das Handy kennt jetzt den PC mit dessen Token
            val pc = store.peer("pc-1")!!
            assertEquals("abcdef0123456789abcdef0123456789", pc.token)
            assertEquals(47999, pc.port)
            assertEquals("Node-PC", pc.name)
            assertTrue(r.getJSONObject("probeOk").getBoolean("ok"))
            assertTrue(!r.getJSONObject("probeDead").getBoolean("ok"))
        } finally {
            server.stop()
        }
    }
}
