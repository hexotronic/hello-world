package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.lan.FluxServer
import com.hexotronic.fluxplayer.lan.LanFile
import com.hexotronic.fluxplayer.lan.PairingStore
import com.hexotronic.fluxplayer.party.PartyClient
import com.hexotronic.fluxplayer.party.PartyHost
import com.hexotronic.fluxplayer.party.PartyProtocol
import com.hexotronic.fluxplayer.party.PartySync
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * „Gemeinsam schauen“ auf Android: Protokoll-Regeln gleich wie am PC (Abgleich gegen party-protocol.js), Abgleich im
 * Player ([PartySync]) und echte Runden über HTTP in beide Richtungen – Handy leitet, PC (Node, Windows-Code) schaut mit,
 * und umgekehrt (desktop/test/fixtures/party-peer.js).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PartyTest {
    private val P = PartyProtocol
    private val key = "0123456789abcdef0123456789abcdef"

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "test/fixtures/party-peer.js").exists() }

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    /** Node-Gegenstück mit Zeilen-Ein-/Ausgabe */
    private class Peer(dir: File, vararg args: String) : AutoCloseable {
        val proc: Process = ProcessBuilder(listOf("node", "test/fixtures/party-peer.js") + args).directory(dir).redirectErrorStream(true).start()
        private val lines = LinkedBlockingQueue<JSONObject>()
        private val writer = proc.outputStream.bufferedWriter(Charsets.UTF_8)
        val log = StringBuffer()

        init {
            thread(isDaemon = true) {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).forEachLine { l ->
                    log.append(l).append('\n')
                    try { lines.put(JSONObject(l)) } catch (_: Exception) {}
                }
            }
        }

        fun send(o: JSONObject) {
            writer.write(o.toString())
            writer.write("\n")
            writer.flush()
        }

        /** nächste Zeile, für die [pred] gilt (andere werden verworfen) */
        fun next(ms: Long = 8000, pred: (JSONObject) -> Boolean = { true }): JSONObject {
            val until = System.currentTimeMillis() + ms
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) fail("keine passende Antwort von Node; Ausgabe:\n$log")
                val o = lines.poll(left, TimeUnit.MILLISECONDS) ?: continue
                if (pred(o)) return o
            }
        }

        fun cmd(c: JSONObject, ms: Long = 8000): JSONObject {
            val name = c.getString("cmd")
            send(c)
            return next(ms) { it.optString("ok") == name || it.has("err") }
        }

        override fun close() {
            try { send(JSONObject().put("cmd", "quit")) } catch (_: Exception) {}
            if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
    }

    // ------------------------------------------------------------------ Regeln gleich wie am PC

    /** JSON-Werte vergleichen (Zahlen als Double) */
    private fun same(a: Any?, b: Any?): Boolean {
        val x = if (a == null) JSONObject.NULL else a
        val y = if (b == null) JSONObject.NULL else b
        return when {
            x is Number && y is Number -> Math.abs(x.toDouble() - y.toDouble()) < 1e-9
            x is JSONObject && y is JSONObject -> x.keys().asSequence().toSet() == y.keys().asSequence().toSet() &&
                x.keys().asSequence().all { k -> same(x.opt(k), y.opt(k)) }
            x is JSONArray && y is JSONArray -> x.length() == y.length() && (0 until x.length()).all { same(x.opt(it), y.opt(it)) }
            else -> x == y
        }
    }

    private fun stateOf(o: JSONObject?): PartyProtocol.State? =
        o?.let { PartyProtocol.State(0, it.optBoolean("playing"), it.optDouble("pos", 0.0), it.optDouble("rate", 1.0), it.optLong("at", 0)) }

    /** Kotlin-Gegenstück zu einem Aufruf in party-protocol.js; Ausnahme = Fehler */
    private fun kotlin(fn: String, a: JSONArray): Any? = when (fn) {
        "makeInvite" -> P.makeInvite((0 until a.getJSONArray(0).length()).map { a.getJSONArray(0).getString(it) }, a.getInt(1), a.getString(2))
        "parseInvite" -> P.parseInvite(a.optString(0))?.let { JSONObject().put("hosts", JSONArray(it.hosts)).put("port", it.port).put("key", it.key) }
        "validHost" -> P.validHost(a.optString(0))
        "isMeshAddress" -> P.isMeshAddress(a.optString(0))
        "predict" -> P.predict(stateOf(a.optJSONObject(0)), a.getLong(1))
        "syncAdvice" -> P.syncAdvice(a.getDouble(0), a.getDouble(1), a.getBoolean(2), a.getDouble(3)).let {
            JSONObject().put("seek", it.seek ?: JSONObject.NULL).put("rate", it.rate)
        }
        "clockOffset" -> {
            val arr = a.getJSONArray(0)
            P.clockOffset((0 until arr.length()).map { arr.getJSONObject(it).let { s -> PartyProtocol.ClockSample(s.getLong("t0"), s.getLong("server"), s.getLong("t1")) } })
                ?.let { JSONObject().put("rtt", it.rtt).put("offset", it.offset) }
        }
        "cleanName" -> P.cleanName(if (a.isNull(0)) null else a.getString(0), if (a.length() < 2 || a.isNull(1)) null else a.getString(1))
        "cleanChat" -> P.cleanChat(if (a.isNull(0)) null else a.getString(0))
        "colorFor" -> P.colorFor(a.optString(0))
        else -> error("unbekannt: $fn")
    }

    @Test
    fun protocolMatchesWindows() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val cases = ArrayList<JSONObject>()
        fun case(fn: String, vararg args: Any?) { cases += JSONObject().put("fn", fn).put("args", JSONArray(args.map { it ?: JSONObject.NULL })) }
        // Einladungen
        val hostLists = listOf(
            listOf("192.168.1.20", "100.101.5.7", "pc.tail1234.ts.net", "böse/host"), listOf("10.0.0.2"), listOf("100.64.0.1", "100.127.0.9", "100.128.0.1"),
            listOf("[fd7a:115c:a1e0::1]", "192.168.0.5"), emptyList(), listOf("a", "b", "c", "d", "e", "f", "g", "h"), listOf("x x", "user@host")
        )
        for (h in hostLists) for (port in listOf(47821, 0, 70000)) case("makeInvite", JSONArray(h), port, key)
        case("makeInvite", JSONArray(listOf("1.2.3.4")), 47821, "kurz")
        val invites = listOf(
            "Schau mit: http://100.101.5.7:47821/party/$key#alt=192.168.1.20,pc.tail1234.ts.net bis gleich",
            "http://[fd7a:115c::1]:47822/party/$key/", "http://host:99999/party/$key", "http://host:47821/party/zu-kurz", "hallo", "",
            "http://a:1/party/$key#alt=x/y,b,a", "http://a:1/party/$key#alt=%31%2E2.3.4,b", "http://a:1/party/$key#alt=%E0%A4%A",
            "http://a:1/party/$key#alt=%ZZ,b", "http://a:1/party/$key#x=1&alt=c,d", "https://a.b:443/party/$key?x#alt=e",
            "HTTP://A:1/party/$key", "http://a:1/party/${key.uppercase()}", "http://a:1/party/$key#alt=" + (1..9).joinToString(",") { "h$it" },
            "http://a:1/party/$key#alt=%F0%9F%98%80,b", "xx http://user@a:1/party/$key"
        )
        invites.forEach { case("parseInvite", it) }
        listOf("1.2.3.4", "host.name", "[::1]", "a/b", "", "x".repeat(254), "100.64.0.0", "100.63.255.255", "100.127.255.255", "100.128.0.0", "100.100.1.1", "100.064.1.1")
            .forEach { case("validHost", it); case("isMeshAddress", it) }
        // Abgleich
        val states = listOf(
            null, JSONObject().put("playing", false).put("pos", 10).put("at", 0).put("rate", 1),
            JSONObject().put("playing", true).put("pos", 10).put("at", 1000).put("rate", 1.5),
            JSONObject().put("playing", true).put("pos", 3.25).put("at", 0).put("rate", 1),
            JSONObject().put("playing", true).put("pos", 7).put("at", 9000).put("rate", 0.5)
        )
        for (s in states) for (t in listOf(0L, 1000L, 3000L, 5000L, 123457L)) case("predict", s, t)
        val r = java.util.Random(7)
        repeat(300) {
            val exp = r.nextDouble() * 100
            val diff = listOf(0.0, 0.05, 0.08, 0.081, 0.1, 0.16, 0.25, 0.26, 0.5, 1.0, 1.49, 1.5, 1.51, 3.0, 10.0)[r.nextInt(15)] * (if (r.nextBoolean()) 1 else -1)
            val rate = listOf(1.0, 0.5, 1.25, 2.0, 0.0, 1.5)[r.nextInt(6)]
            case("syncAdvice", exp, exp - diff, r.nextBoolean(), rate)
        }
        case("clockOffset", JSONArray(listOf(
            JSONObject().put("t0", 0).put("server", 5100).put("t1", 200), JSONObject().put("t0", 1000).put("server", 6010).put("t1", 1020),
            JSONObject().put("t0", 5).put("server", 1).put("t1", 1)
        )))
        case("clockOffset", JSONArray(listOf(JSONObject().put("t0", 10).put("server", 20).put("t1", 13))))
        case("clockOffset", JSONArray())
        // Namen und Chat
        val texts = listOf(
            "  Anna‮\u0007  Müller  ", "", "   ", "x".repeat(60), "Ä B C　D﻿", "Zeile1\nZeile2", "⁦rück⁩wärts",
            "Emoji 👋🏽 Familie 👨‍👩‍👧", "  hi\u0000\n\n\n\nda ", "x".repeat(900), "a\r\nb\tc", "​ null breit", "😀".repeat(30)
        )
        for (t in texts) {
            case("cleanName", t, null)
            case("cleanName", t, "Gast")
            case("cleanName", t, "")
            case("cleanChat", t)
        }
        case("cleanName", null, "Gerät")
        listOf("host", "a1b2c3", "", "Ünïcödé", "😀x", "𝔘𝔫𝔦", "x".repeat(200)).forEach { case("colorFor", it) }

        val proc = ProcessBuilder("node", "test/fixtures/party-peer.js", "proto").directory(dir).start()
        proc.outputStream.bufferedWriter(Charsets.UTF_8).use { w -> cases.forEach { w.write(it.toString()); w.write("\n") } }
        val outs = proc.inputStream.bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(proc.waitFor(20, TimeUnit.SECONDS))
        assertEquals(proc.errorStream.bufferedReader().readText(), cases.size, outs.size)
        var mismatches = 0
        val report = StringBuilder()
        cases.forEachIndexed { i, c ->
            val js = JSONObject(outs[i])
            val kt = try { JSONObject().put("r", kotlin(c.getString("fn"), c.getJSONArray("args")) ?: JSONObject.NULL) } catch (e: Exception) {
                JSONObject().put("error", e.message ?: e.javaClass.simpleName)
            }
            val ok = if (js.has("error") || kt.has("error")) js.has("error") == kt.has("error") else same(js.opt("r"), kt.opt("r"))
            if (!ok) { mismatches++; report.append("$c\n  JS: $js\n  KT: $kt\n") }
        }
        assertEquals("Abweichungen zwischen Kotlin und JavaScript:\n$report", 0, mismatches)
    }

    // ------------------------------------------------------------------ Abgleich im Player

    /** nachgebauter Player: Zeit läuft nur, wenn [advance] aufgerufen wird */
    private class FakePlayback : PartySync.Playback {
        override var position = 0.0
        override var duration = 600.0
        override var playWhenReady = false
        override var buffering = false
        override var ended = false
        override var loaded = true
        var speed = 1.0
        override val rate get() = speed
        val seeks = ArrayList<Double>()
        val rates = ArrayList<Double>()
        override fun play() { playWhenReady = true }
        override fun pause() { playWhenReady = false }
        override fun seek(sec: Double) { seeks += sec; position = sec }
        override fun setRate(rate: Double) { rates += rate; speed = rate }
        fun advance(ms: Long) { if (playWhenReady && !buffering) position += ms / 1000.0 * rate }
    }

    @Test
    fun syncFollowsHost() {
        val p = FakePlayback()
        val s = PartySync(p)
        var now = 100_000L
        // Gastgeber spielt ab Stelle 10
        s.state = PartyProtocol.State(1, true, 10.0, 1.0, now)
        s.tick(now)
        assertTrue("startet die Wiedergabe", p.playWhenReady)
        assertEquals("springt voraus um die erwartete Sprungdauer", 10.4, p.seeks.single(), 1e-6)
        assertNull("eigener Sprung ist keine Nutzeraktion", s.onSeek(10.4, now))
        assertFalse(s.ready)
        // Sprung war schnell (0,2 s): Dauer lernen
        s.onReady(now + 200)
        assertEquals(0.3, s.seekLatency, 1e-9)
        now += 200
        p.position = s.expected(now) // Sprung angekommen
        // weiter laufen: Abweichung klein → nur Tempo
        repeat(3) { now += 400; p.advance(400); s.tick(now) }
        assertTrue(s.ready)
        p.position -= 0.3 // Gast hängt etwas hinterher
        s.tick(now)
        assertEquals(1, p.seeks.size)
        assertTrue("holt mit leicht höherem Tempo auf: ${p.rate}", p.rate > 1.0 && p.rate <= 1.08)
        assertNull("eigenes Tempo ist keine Nutzeraktion", s.onRate(p.rate))
        // aufgeholt → wieder normales Tempo
        p.position = s.expected(now)
        s.tick(now)
        assertEquals(1.0, p.rate, 1e-9)

        // Bedienung durch den Gast
        assertEquals(PartySync.UserAct("pause", pos = p.position), s.onPlayWhenReady(false).also { p.playWhenReady = false })
        assertNull("Abspielen, wenn der Gastgeber schon spielt, ist nichts Neues", s.onPlayWhenReady(true))
        assertEquals("seek", s.onSeek(200.0, now)?.type)
        assertNull("kleiner Sprung (Lücke im Stream) regelt der Abgleich", s.onSeek(s.expected(now) + 0.6, now))
        assertEquals(PartySync.UserAct("rate", rate = 1.5), s.onRate(1.5))
        assertNull("gleiches Tempo wie der Gastgeber", s.onRate(1.0))

        // eigene Aktion unterwegs: kein Abgleich bis dahin
        p.playWhenReady = false
        s.holdUntil = now + 3000
        s.tick(now + 100)
        assertFalse(p.playWhenReady)
        s.revert()
        s.tick(now + 200)
        assertTrue("ohne Steuerrecht: zurück zum Stand des Gastgebers", p.playWhenReady)

        // Gastgeber pausiert bei 50: genau dorthin, angehalten
        now += 5000
        s.state = PartyProtocol.State(2, false, 50.0, 1.0, now)
        val seeksBefore = p.seeks.size
        s.tick(now)
        assertFalse(p.playWhenReady)
        assertEquals(50.0, p.seeks.last(), 1e-9)
        assertEquals(seeksBefore + 1, p.seeks.size)
        assertEquals("Abspielen während der Pause", "play", s.onPlayWhenReady(true)?.type)
        // kleine Abweichung in der Pause (unter 0,25 s) bleibt
        p.position = 50.2
        s.tick(now + 3000)
        assertEquals(seeksBefore + 1, p.seeks.size)

        // nicht zu oft springen: höchstens alle 2,5 s
        s.state = PartyProtocol.State(3, true, 100.0, 1.0, now + 3000)
        s.tick(now + 3000)
        val n = p.seeks.size
        p.position = 0.0
        s.tick(now + 3400)
        assertEquals("kein zweiter Sprung so kurz danach", n, p.seeks.size)
        s.tick(now + 5600)
        assertEquals(n + 1, p.seeks.size)

        // Puffern: kein Springen, kein Tempo
        p.buffering = true
        p.position = 0.0
        s.tick(now + 9000)
        assertEquals(n + 1, p.seeks.size)

        // vor dem ersten Abgleich zählt nichts als Nutzeraktion
        s.reset()
        assertNull(s.onSeek(300.0, now))
        assertNull(s.onRate(2.0))
        // Ende des Videos: nicht über die Dauer hinaus erwarten
        p.duration = 120.0
        assertEquals(119.95, s.expected(now + 1_000_000), 1e-9)
    }

    // ------------------------------------------------------------------ Handy leitet, PC schaut mit

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun androidHostWindowsGuest() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val tmp = Files.createTempDirectory("party-host").toFile()
        val data = ByteArray(300_000) { ((it * 7) % 253).toByte() }
        val video = File(tmp, "Urlaub am Meer.mp4").apply { writeBytes(data) }
        val srt = File(tmp, "Urlaub.de.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nGrüße vom Handy\n") }
        fun lanFile(f: File, mime: String) = LanFile(f.name, mime, f.length()) { off -> f.inputStream().also { it.skip(off) } }
        val store = PairingStore(File(tmp, "pairing.json"))
        val server = FluxServer(store, { FluxServer.Info("Pixel", "android", "3.6.0") }, null, object : FluxServer.Callbacks {
            override fun onCast(url: String, title: String, positionMs: Long, from: PairingStore.Client) = false
            override fun onControl(action: String, positionMs: Long, value: Double, from: PairingStore.Client) {}
            override fun status() = JSONObject()
        })
        server.start(InetAddress.getByName("127.0.0.1"), 0..0)
        val host = PartyHost({ "Pixel" }, "android", { t -> store.clientForToken(t)?.name })
        val commands = LinkedBlockingQueue<PartyHost.Command>()
        val events = LinkedBlockingQueue<JSONObject>()
        host.listener = object : PartyHost.Listener {
            override fun onCommand(c: PartyHost.Command) { commands.put(c) }
            override fun onEvent(ev: JSONObject) { events.put(JSONObject(ev.toString())) }
        }
        val partyKey = host.start(
            PartyHost.Media("Urlaub am Meer", "Urlaub am Meer.mp4", 60.0, subs = listOf(PartyHost.Sub("Deutsch", "de", "Urlaub.de.srt") { lanFile(srt, "application/x-subrip") })) {
                lanFile(video, "video/mp4")
            }, playing = false, pos = 5.0, rate = 1.0
        )
        server.party = host
        val invite = P.makeInvite(listOf("127.0.0.1"), server.port, partyKey)
        try {
            // Einladungsseite für den Browser (falls jemand den Link ohne FluxPlayer öffnet)
            val page = URL("http://127.0.0.1:${server.port}/party/$partyKey").openConnection() as HttpURLConnection
            page.setRequestProperty("Accept", "text/html")
            assertEquals(200, page.responseCode)
            assertTrue(page.inputStream.readBytes().toString(Charsets.UTF_8).contains("FluxPlayer"))

            Peer(dir!!, "client", invite).use { pc ->
                val hello = pc.next { it.has("ready") }
                assertTrue(pc.log.toString(), hello.getBoolean("ready"))
                val h = hello.getJSONObject("hello")
                assertEquals("Urlaub am Meer", h.getString("title"))
                assertEquals("Pixel", h.getJSONObject("host").getString("name"))
                assertEquals("android", h.getJSONObject("host").getString("platform"))
                assertTrue(h.getJSONObject("you").getBoolean("control"))
                assertEquals(5.0, h.getJSONObject("state").getDouble("pos"), 1e-9)
                assertEquals("Deutsch", h.getJSONObject("media").getJSONArray("subs").getJSONObject(0).getString("label"))
                assertTrue("Uhrenabgleich: ${hello.getDouble("offset")}", Math.abs(hello.getDouble("offset")) < 100)
                val guestId = hello.getString("id")
                assertEquals("Gastgeber + Gast", 2, host.members().length())

                // nur dieses eine Video – ganz und ab einer Stelle
                val full = pc.cmd(JSONObject().put("cmd", "fetch")).getJSONObject("r")
                assertEquals(200, full.getInt("status"))
                assertEquals(data.size, full.getInt("length"))
                assertEquals(md5(data), full.getString("md5"))
                val part = pc.cmd(JSONObject().put("cmd", "fetch").put("range", "bytes=1000-1999")).getJSONObject("r")
                assertEquals(206, part.getInt("status"))
                assertEquals(md5(data.copyOfRange(1000, 2000)), part.getString("md5"))
                val sub = pc.cmd(JSONObject().put("cmd", "fetch").put("url", hello.getString("subUrl"))).getJSONObject("r")
                assertEquals(200, sub.getInt("status"))
                assertEquals(md5(srt.readBytes()), sub.getString("md5"))
                // ohne Mitglieds-Schlüssel nichts
                val noKey = URL("http://127.0.0.1:${server.port}/party/$partyKey/media/x.mp4").openConnection() as HttpURLConnection
                assertEquals(403, noKey.responseCode)

                // Handy spielt ab → PC folgt
                assertTrue(host.update(true, 12.0, 1.0))
                val st = pc.next { it.optString("ev") == "state" }.getJSONObject("e")
                assertEquals("play", st.getString("action"))
                assertEquals(12.0, st.getJSONObject("state").getDouble("pos"), 1e-9)
                assertTrue(st.getJSONObject("state").getBoolean("playing"))

                // PC springt → Handy-Player bekommt den Befehl
                val r = pc.cmd(JSONObject().put("cmd", "act").put("type", "seek").put("payload", JSONObject().put("pos", 30)))
                assertTrue(r.toString(), r.getJSONObject("r").getBoolean("ok"))
                val c = commands.poll(5, TimeUnit.SECONDS)!!
                assertEquals("seek", c.type)
                assertEquals(30.0, c.pos, 1e-9)
                assertEquals("Node-Gast", c.byName)
                assertEquals(30.0, host.predicted(), 0.5)

                // Steuerrechte entziehen
                host.setAllControl(false)
                pc.next { it.optString("ev") == "rights" || it.optString("ev") == "members" }
                val denied = pc.cmd(JSONObject().put("cmd", "act").put("type", "pause").put("payload", JSONObject().put("pos", 31)))
                assertEquals(denied.toString(), 403, denied.getInt("status"))
                host.setControl(guestId, true)
                val allowed = pc.cmd(JSONObject().put("cmd", "act").put("type", "pause").put("payload", JSONObject().put("pos", 31)))
                assertTrue(allowed.toString(), allowed.getJSONObject("r").getBoolean("ok"))
                assertEquals("pause", commands.poll(5, TimeUnit.SECONDS)!!.type)

                // Chat und Reaktionen in beide Richtungen
                pc.cmd(JSONObject().put("cmd", "act").put("type", "chat").put("payload", JSONObject().put("text", "Hallo vom PC 👋")))
                var ev: JSONObject
                do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "chat" || ev.getJSONObject("msg").optBoolean("system"))
                assertEquals("Hallo vom PC 👋", ev.getJSONObject("msg").getString("text"))
                assertEquals("Node-Gast", ev.getJSONObject("msg").getString("name"))
                assertTrue(host.say("Hallo vom Handy"))
                val chat = pc.next { it.optString("ev") == "chat" && it.getJSONObject("e").getJSONObject("msg").getString("text") == "Hallo vom Handy" }
                assertEquals("Pixel", chat.getJSONObject("e").getJSONObject("msg").getString("name"))
                pc.cmd(JSONObject().put("cmd", "act").put("type", "react").put("payload", JSONObject().put("emoji", "🔥")))
                do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "react")
                assertEquals("🔥", ev.getString("emoji"))
                val bad = pc.cmd(JSONObject().put("cmd", "act").put("type", "react").put("payload", JSONObject().put("emoji", "💩")))
                assertEquals(400, bad.getInt("status"))

                // Puffern beim Gast: Runde wartet (Gastgeber-Player bekommt „Pause“ mit Namen)
                pc.cmd(JSONObject().put("cmd", "act").put("type", "play").put("payload", JSONObject().put("pos", 31)))
                assertEquals("play", commands.poll(5, TimeUnit.SECONDS)!!.type)
                pc.cmd(JSONObject().put("cmd", "act").put("type", "status").put("payload", JSONObject().put("buffering", true).put("pos", 31)))
                val wait = commands.poll(6, TimeUnit.SECONDS)
                assertNotNull("wartet auf den Gast", wait)
                assertTrue(wait!!.auto)
                assertEquals("pause", wait.type)
                assertEquals(listOf("Node-Gast"), wait.waiting)
                pc.cmd(JSONObject().put("cmd", "act").put("type", "status").put("payload", JSONObject().put("buffering", false).put("pos", 31)))
                val resume = commands.poll(6, TimeUnit.SECONDS)!!
                assertTrue(resume.auto)
                assertEquals("play", resume.type)

                // anderes Video → PC lädt neu
                host.setMedia(PartyHost.Media("Folge 2", "Folge 2.mp4", 30.0) { lanFile(video, "video/mp4") }, true, 0.0, 1.0)
                val media = pc.next { it.optString("ev") == "media" }.getJSONObject("e")
                assertEquals("Folge 2", media.getJSONObject("media").getString("title"))
                assertEquals(2, media.getJSONObject("media").getInt("v"))

                // entfernen
                host.kick(guestId)
                val end = pc.next { it.optString("ev") == "end" }.getJSONObject("e")
                assertTrue(end.getBoolean("kicked"))
                assertEquals(1, host.members().length())
            }
            host.end()
            val gone = URL("http://127.0.0.1:${server.port}/party/$partyKey").openConnection() as HttpURLConnection
            assertEquals(404, gone.responseCode)
        } finally {
            host.end()
            server.stop()
        }
    }

    // ------------------------------------------------------------------ PC leitet, Handy schaut mit

    @Test
    fun windowsHostAndroidGuest() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        Peer(dir!!, "host").use { pc ->
            val ready = pc.next { it.has("ready") }
            assertTrue(pc.log.toString(), ready.getBoolean("ready"))
            val invite = ready.getString("invite")

            // falsche Einladungen
            try { PartyClient("Pixel", "android", "dev").join("hallo"); fail() } catch (e: PartyClient.PartyException) { assertEquals("EBADINVITE", e.code) }
            try {
                PartyClient("Pixel", "android", "dev").join(invite.replace(ready.getString("key"), "f".repeat(32))); fail()
            } catch (e: PartyClient.PartyException) { assertEquals("ENOPARTY", e.code) }

            val c = PartyClient("Pixel 8", "android", "pixel-dev-1")
            val events = LinkedBlockingQueue<JSONObject>()
            val ends = LinkedBlockingQueue<String>()
            c.listener = object : PartyClient.Listener {
                override fun onEvent(ev: JSONObject) { events.put(JSONObject(ev.toString())) }
                override fun onEnd(reason: String, kicked: Boolean) { ends.put(reason) }
            }
            val hello = c.join("Komm schauen: $invite")
            assertEquals("Film (2024)", hello.getString("title"))
            assertEquals("Node-PC", hello.getJSONObject("host").getString("name"))
            assertEquals("windows", hello.getJSONObject("host").getString("platform"))
            assertEquals(5.0, hello.getJSONObject("state").getDouble("pos"), 1e-9)
            assertTrue("Uhrenabgleich ${c.offset}", Math.abs(c.offset) < 100)
            val members = pc.cmd(JSONObject().put("cmd", "members")).getJSONArray("members")
            val me = (0 until members.length()).map { members.getJSONObject(it) }.single { !it.optBoolean("host") }
            assertEquals("Pixel 8", me.getString("name"))
            assertEquals("android", me.getString("platform"))

            // Video und Untertitel über die Runde
            val url = c.mediaUrl()!!
            val bytes = URL(url).readBytes()
            assertEquals(ready.getInt("size"), bytes.size)
            assertEquals(ready.getString("md5"), md5(bytes))
            assertTrue(URL(c.subUrl(0)!!).readBytes().toString(Charsets.UTF_8).contains("Hallo Grüße"))
            assertNull(c.subUrl(1))

            // PC spielt ab → Handy bekommt den Stand
            pc.cmd(JSONObject().put("cmd", "update").put("playing", true).put("pos", 20).put("rate", 1.25))
            var ev: JSONObject
            do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "state")
            val st = PartyProtocol.State.from(ev.getJSONObject("state"))!!
            assertTrue(st.playing)
            assertEquals(20.0, st.pos, 1e-9)
            assertEquals(1.25, st.rate, 1e-9)
            assertEquals("Stand ist im Schnappschuss", 20.0, c.snapshot()!!.getJSONObject("state").getDouble("pos"), 1e-9)
            val expectedNow = PartyProtocol.predict(st, c.hostNow())
            assertTrue("Soll-Stelle läuft weiter: $expectedNow", expectedNow >= 20.0 && expectedNow < 22.0)

            // Handy springt → PC-Player bekommt den Befehl
            val r = c.act("seek", JSONObject().put("pos", 42.5))
            assertTrue(r.getBoolean("ok"))
            val cmd = pc.next { it.optString("ev") == "command" }.getJSONObject("c")
            assertEquals("seek", cmd.getString("type"))
            assertEquals(42.5, cmd.getDouble("pos"), 1e-9)
            assertEquals("Pixel 8", cmd.getJSONObject("by").getString("name"))

            // Chat mit Umlauten/Emoji
            c.act("chat", JSONObject().put("text", "Grüße vom Handy 😀"))
            val chat = pc.next { it.optString("ev") == "event" && it.getJSONObject("e").optString("type") == "chat" &&
                !it.getJSONObject("e").getJSONObject("msg").optBoolean("system") }
            assertEquals("Grüße vom Handy 😀", chat.getJSONObject("e").getJSONObject("msg").getString("text"))
            pc.cmd(JSONObject().put("cmd", "say").put("text", "Hallo Handy"))
            do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "chat" || ev.getJSONObject("msg").getString("text") != "Hallo Handy")
            assertEquals("Node-PC", ev.getJSONObject("msg").getString("name"))
            pc.cmd(JSONObject().put("cmd", "react").put("emoji", "🎉"))
            do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "react")
            assertEquals("🎉", ev.getString("emoji"))

            // Rechte: nur der Gastgeber
            pc.cmd(JSONObject().put("cmd", "allControl").put("on", false))
            do { ev = events.poll(5, TimeUnit.SECONDS)!! } while (ev.optString("type") != "members" && ev.optString("type") != "rights")
            val deadline = System.currentTimeMillis() + 3000
            while (c.snapshot()!!.getJSONObject("you").getBoolean("control") && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertFalse(c.snapshot()!!.getJSONObject("you").getBoolean("control"))
            try { c.act("pause", JSONObject().put("pos", 43)); fail() } catch (e: PartyClient.PartyException) { assertEquals(403, e.status) }

            // Runde endet
            pc.cmd(JSONObject().put("cmd", "end").put("reason", "Feierabend"))
            assertEquals("Feierabend", ends.poll(5, TimeUnit.SECONDS))
            assertTrue(c.closed)
        }
    }
}
