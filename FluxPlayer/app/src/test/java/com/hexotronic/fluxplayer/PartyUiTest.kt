package com.hexotronic.fluxplayer

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.MediaSubtitle
import com.hexotronic.fluxplayer.lan.LanManager
import com.hexotronic.fluxplayer.party.Party
import com.hexotronic.fluxplayer.party.PartyHost
import com.hexotronic.fluxplayer.party.PartyProtocol
import com.hexotronic.fluxplayer.ui.player.PartyActions
import com.hexotronic.fluxplayer.ui.player.PartyLayer
import com.hexotronic.fluxplayer.ui.player.PartyPanel
import com.hexotronic.fluxplayer.ui.player.PlayerUiState
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * „Gemeinsam schauen“ in der Handy-Oberfläche: Zustand der App (Party) mit echtem FluxLink-Server bzw. echter Runde am
 * PC (Node, Windows-Code), Fenster und Anzeige im Bild. Bildschirmfotos mit FLUX_SHOTS=<Ordner>.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PartyUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @After fun cleanup() {
        if (Party.isHost) Party.end()
        if (Party.isGuest) Party.leave()
        pump(300) { false }
    }

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "test/fixtures/party-peer.js").exists() }

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    /** Hauptthread laufen lassen, bis [cond] gilt */
    private fun pump(ms: Long = 8000, cond: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    private class Peer(dir: File, vararg args: String) : AutoCloseable {
        val proc: Process = ProcessBuilder(listOf("node", "test/fixtures/party-peer.js") + args).directory(dir).redirectErrorStream(true).start()
        val lines = LinkedBlockingQueue<JSONObject>()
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

        fun send(o: JSONObject) { writer.write(o.toString()); writer.write("\n"); writer.flush() }

        fun next(ms: Long = 8000, pred: (JSONObject) -> Boolean = { true }): JSONObject {
            val until = System.currentTimeMillis() + ms
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left <= 0) fail("keine passende Antwort von Node; Ausgabe:\n$log")
                val o = lines.poll(left, TimeUnit.MILLISECONDS) ?: continue
                if (pred(o)) return o
            }
        }

        fun cmd(c: JSONObject): JSONObject { val n = c.getString("cmd"); send(c); return next { it.optString("ok") == n || it.has("err") } }

        override fun close() {
            try { send(JSONObject().put("cmd", "quit")) } catch (_: Exception) {}
            if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
    }

    private fun has(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val noActions = PartyActions({}, {}, {}, {})

    /** Fenster-Inhalt und Anzeige im Bild nebeneinander (Fenster vorne, Video-Fläche dahinter) */
    private fun showPanel(ui: PlayerUiState = PlayerUiState()) {
        rule.setContent {
            FluxTheme {
                Box(Modifier.fillMaxSize().background(Color(0xFF203040))) {
                    PartyLayer(ui)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(12.dp)) {
                        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) { PartyPanel(noActions) }
                    }
                }
            }
        }
    }

    @Test
    fun startPanel() {
        LanManager.init(ctx)
        showPanel()
        rule.waitForIdle()
        assertTrue(has("Runde mit diesem Video starten"))
        assertTrue(has("Einladung annehmen"))
        pump(3000) { Party.nearby != null }
        rule.waitForIdle()
        assertTrue(has("Keine laufende Runde"))
        shot("party-start.png")
        // keine Einladung → klare Meldung, kein Absturz
        var err: Throwable? = null
        Party.join(ctx, "hallo") { r -> err = r.exceptionOrNull() }
        assertTrue(err?.message, err?.message?.contains("keine FluxPlayer-Einladung") == true)
        // nicht teilbare Videos
        assertNotNull(Party.whyNotShareable("http://192.168.1.5:47821/media/abc"))
        assertNotNull(Party.whyNotShareable("rtsp://kamera/stream"))
        assertEquals(null, Party.whyNotShareable("https://cdn.example.com/film.mp4"))
        assertEquals(null, Party.whyNotShareable("content://media/external/video/1"))
        assertEquals(null, Party.whyNotShareable("nas://wohnzimmer/Filme/a.mkv"))
    }

    @Test
    fun handyLeitetPcSchautMit() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        LanManager.init(ctx)
        LanManager.startNow()
        val server = LanManager.activeServer
        assumeTrue("FluxLink-Server startet hier nicht", server != null)
        val data = ByteArray(200_000) { (it % 251).toByte() }
        val video = File(ctx.filesDir, "Urlaub am Meer.mp4").apply { writeBytes(data) }
        val srt = File(ctx.filesDir, "Urlaub am Meer.de.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHallo\n") }
        val commands = LinkedBlockingQueue<PartyHost.Command>()
        Party.onCommand = { commands.put(it) }
        var started: Result<String>? = null
        Party.startHost(ctx, Party.Source(video.absolutePath, "Urlaub am Meer", 60.0, listOf(MediaSubtitle("file://" + srt.absolutePath, "Deutsch", "de"))),
            false, 3.0, 1.0) { started = it }
        assertTrue("Runde startet", pump { started != null })
        assertTrue(started.toString(), started!!.isSuccess)
        assertTrue(Party.isHost)
        val view = Party.view!!
        assertTrue(view.invite, PartyProtocol.parseInvite(view.invite) != null)
        val key = PartyProtocol.parseInvite(view.invite)!!.key
        val invite = PartyProtocol.makeInvite(listOf("127.0.0.1"), server!!.port, key)
        // Gast-Funktionen gehen als Gastgeber nicht
        var joinErr: Throwable? = null
        Party.join(ctx, invite) { joinErr = it.exceptionOrNull() }
        assertTrue(joinErr?.message?.contains("leitest") == true)

        Peer(dir!!, "client", invite).use { pc ->
            val hello = pc.next { it.has("ready") }
            assertTrue(pc.log.toString(), hello.getBoolean("ready"))
            assertEquals("Urlaub am Meer", hello.getJSONObject("hello").getString("title"))
            assertEquals("Deutsch", hello.getJSONObject("hello").getJSONObject("media").getJSONArray("subs").getJSONObject(0).getString("label"))
            val got = pc.cmd(JSONObject().put("cmd", "fetch")).getJSONObject("r")
            assertEquals(data.size, got.getInt("length"))
            assertTrue("Mitglied erscheint", pump { Party.view?.members?.any { it.name == "Node-Gast" && it.online } == true })

            // Gastgeber-Player meldet Abspielen → PC bekommt es
            Party.hostUpdate(true, 7.0, 1.0)
            val st = pc.next { it.optString("ev") == "state" }.getJSONObject("e")
            assertEquals(7.0, st.getJSONObject("state").getDouble("pos"), 1e-9)
            // PC springt → Befehl für den Handy-Player, Hinweis im Bild
            pc.cmd(JSONObject().put("cmd", "act").put("type", "seek").put("payload", JSONObject().put("pos", 42)))
            assertTrue(pump { commands.isNotEmpty() })
            assertEquals("seek", commands.poll()!!.type)
            assertTrue(Party.notice?.first, Party.notice?.first?.contains("Node-Gast: springt zu") == true)
            // Chat und Reaktion vom PC: Blase und fliegendes Emoji
            pc.cmd(JSONObject().put("cmd", "act").put("type", "chat").put("payload", JSONObject().put("text", "Popcorn ist fertig 🍿")))
            pc.cmd(JSONObject().put("cmd", "act").put("type", "react").put("payload", JSONObject().put("emoji", "😂")))
            assertTrue(pump { Party.chat.any { it.text == "Popcorn ist fertig 🍿" } && Party.flying.isNotEmpty() })
            assertTrue(Party.bubbles.any { it.msg.text == "Popcorn ist fertig 🍿" })
            var said = false
            Party.say("Super, gleich gehts los") { said = it }
            assertTrue(said)
            pc.next { it.optString("ev") == "chat" && it.getJSONObject("e").getJSONObject("msg").getString("text") == "Super, gleich gehts los" }
            Party.react("👍")
            pc.next { it.optString("ev") == "react" }

            // Rechte
            Party.setAllControl(ctx, false)
            assertTrue(pump { Party.view?.allControl == false })
            val denied = pc.cmd(JSONObject().put("cmd", "act").put("type", "pause").put("payload", JSONObject().put("pos", 10)))
            assertEquals(403, denied.getInt("status"))

            showPanel(PlayerUiState().apply { controlsVisible = false })
            rule.waitForIdle()
            assertTrue(has("Dabei (2)"))
            assertTrue(has("Node-Gast"))
            assertTrue(has("Popcorn ist fertig"))
            assertTrue(has("Steuern an"))
            shot("party-host.png")

            Party.end()
            val end = pc.next { it.optString("ev") == "end" }.getJSONObject("e")
            assertFalse(end.getBoolean("kicked"))
            assertFalse(Party.active)
            Party.setAllControl(ctx, true)
        }
        Party.onCommand = null
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-xxhdpi")
    fun pcLeitetHandySchautMit() {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        LanManager.init(ctx)
        Peer(dir!!, "host").use { pc ->
            val ready = pc.next { it.has("ready") }
            var joined: Result<Unit>? = null
            Party.join(ctx, "Schau mit mir: " + ready.getString("invite")) { joined = it }
            assertTrue(pump { joined != null })
            assertTrue(joined.toString(), joined!!.isSuccess)
            assertTrue(Party.isGuest)
            val v = Party.view!!
            assertEquals("Node-PC", v.hostName)
            assertEquals("Film (2024)", v.title)
            assertTrue(v.youControl)
            val entry = Party.guestEntry()!!
            assertTrue(entry.uri, entry.uri.contains("/party/") && entry.uri.contains("?m="))
            assertEquals(entry.uri, Party.guestUrl)
            assertEquals("Deutsch · vom Gastgeber", entry.subtitles.single().label)
            assertNotNull("Video der Runde lässt sich nicht weiter teilen", Party.whyNotShareable(entry.uri))
            assertEquals(5.0, Party.guestStartSec(), 1e-9)

            // PC spielt ab → Soll-Stelle läuft
            pc.cmd(JSONObject().put("cmd", "update").put("playing", true).put("pos", 20).put("rate", 1))
            assertTrue(pump { Party.state?.playing == true })
            assertTrue(Party.notice?.first?.contains("Node-PC: weiter") == true)
            Thread.sleep(300)
            assertTrue("Startstelle läuft mit: ${Party.guestStartSec()}", Party.guestStartSec() in 20.2..21.5)
            // Handy springt → PC bekommt den Befehl
            var acted: Result<JSONObject>? = null
            Party.act("seek", JSONObject().put("pos", 33.5)) { acted = it }
            assertTrue(pump { acted != null })
            assertTrue(acted.toString(), acted!!.isSuccess)
            assertEquals(33.5, Party.state!!.pos, 1e-9)
            val cmd = pc.next { it.optString("ev") == "command" }.getJSONObject("c")
            assertEquals(33.5, cmd.getDouble("pos"), 1e-9)
            // Chat
            Party.say("Bin dabei!")
            pc.next { it.optString("ev") == "event" && it.getJSONObject("e").optString("type") == "chat" &&
                it.getJSONObject("e").getJSONObject("msg").getString("text") == "Bin dabei!" }
            pc.cmd(JSONObject().put("cmd", "say").put("text", "Willkommen 👋"))
            pc.cmd(JSONObject().put("cmd", "react").put("emoji", "❤️"))
            assertTrue(pump { Party.bubbles.any { it.msg.text == "Willkommen 👋" } && Party.flying.any { it.emoji == "❤️" } })
            // Puffern beim PC: Warte-Hinweis
            pc.cmd(JSONObject().put("cmd", "buffering").put("on", true))
            assertTrue("Warte-Hinweis", pump(6000) { Party.waiting != null })
            // nur der Gastgeber steuert
            pc.cmd(JSONObject().put("cmd", "allControl").put("on", false))
            assertTrue(pump { Party.view?.youControl == false })

            // frische Reaktion für die Anzeige (die vorige ist nach 3,4 s weggeflogen)
            pc.cmd(JSONObject().put("cmd", "react").put("emoji", "🎉"))
            assertTrue(pump { Party.flying.any { it.emoji == "🎉" } })
            val ui = PlayerUiState().apply { controlsVisible = false }
            rule.mainClock.autoAdvance = false // sonst laufen die Animationen beim Aufbau schon bis zum Ende
            rule.setContent { FluxTheme { Box(Modifier.fillMaxSize().background(Color(0xFF283848))) { PartyLayer(ui) } } }
            rule.mainClock.advanceTimeBy(900)
            assertTrue(has("Willkommen"))
            assertTrue(has("Warte auf"))
            assertTrue("fliegende Reaktion: ${Party.flying.map { it.emoji }}", has("🎉"))
            shot("party-overlay.png")
            rule.mainClock.autoAdvance = true

            // Gastgeber beendet
            var ended: String? = null
            Party.onGuestEnd = { ended = it }
            pc.cmd(JSONObject().put("cmd", "end").put("reason", "Gute Nacht"))
            assertTrue(pump { ended != null })
            assertEquals("Gute Nacht", ended)
            assertFalse(Party.active)
            assertEquals("Gute Nacht", Party.message)
            Party.onGuestEnd = null
        }
    }
}
