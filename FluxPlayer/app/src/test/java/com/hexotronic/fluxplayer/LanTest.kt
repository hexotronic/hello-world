package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.lan.Discovery
import com.hexotronic.fluxplayer.lan.FluxServer
import com.hexotronic.fluxplayer.lan.LanClient
import com.hexotronic.fluxplayer.lan.LanFile
import com.hexotronic.fluxplayer.lan.LanItem
import com.hexotronic.fluxplayer.lan.LanLibrary
import com.hexotronic.fluxplayer.lan.LanPeer
import com.hexotronic.fluxplayer.lan.LanProtocol
import com.hexotronic.fluxplayer.lan.PairingStore
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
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
    }

    private fun startServer(rec: Recorder, dir: File): Pair<FluxServer, PairingStore> {
        val store = PairingStore(File(dir, "pairing.json"))
        val server = FluxServer(store, { FluxServer.Info("Pixel", "android", "1.7.0") }, TestLibrary(), rec)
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

    // ------------------------------------------------------------------ gegen die Windows-Version (Node)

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
            val paired = LanClient.pair(LanClient.Target("127.0.0.1", port), hello.getString("code"), LanClient.Me("pixel-1", "Pixel", "android"))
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
            // Gerätesuche Kotlin <-> Node
            val until = System.currentTimeMillis() + 4000
            while (disc.list().none { it.name == "Node-PC" } && System.currentTimeMillis() < until) Thread.sleep(50)
            val pc = disc.list().first { it.name == "Node-PC" }
            assertEquals(port, pc.port)
            proc.outputStream.write("dump\n".toByteArray())
            proc.outputStream.flush()
            val dump = JSONObject(out.readLine())
            val cast = dump.getJSONArray("casts").getJSONObject(0)
            assertEquals("http://192.168.0.7:47821/cast/xyz", cast.getString("url"))
            assertEquals(3300, cast.getLong("position"))
            assertEquals("toggle", dump.getJSONArray("controls").getJSONObject(0).getString("action"))
            val nodePeers = dump.getJSONArray("peers")
            assertTrue("Node sieht das Android-Gerät", (0 until nodePeers.length()).any { nodePeers.getJSONObject(it).getString("name") == "Pixel" })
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
            assertEquals("http://10.0.0.2:47821/cast/abc", rec.casts.single().first)
            assertEquals("pause", rec.controls.single().first)
            assertNotNull(store.clients().firstOrNull { it.name == "Node-PC" && it.platform == "windows" })
        } finally {
            server.stop()
        }
    }
}
