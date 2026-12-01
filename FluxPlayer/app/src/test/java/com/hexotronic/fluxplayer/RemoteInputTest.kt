package com.hexotronic.fluxplayer

import android.view.KeyEvent
import com.hexotronic.fluxplayer.lan.GesturePlanner
import com.hexotronic.fluxplayer.lan.GesturePlanner.Action
import com.hexotronic.fluxplayer.lan.KeyMapper
import com.hexotronic.fluxplayer.lan.RemoteEvent
import com.hexotronic.fluxplayer.lan.RemoteProtocol
import com.hexotronic.fluxplayer.lan.TextEdit
import com.hexotronic.fluxplayer.lan.TouchMapper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Fernsteuerung: Protokoll (gleich wie Windows), Gesten, Textbearbeitung, Touch und Tastatur. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteInputTest {

    private val samples = listOf(
        """{"t":"move","x":1.5,"y":-2}""", """{"t":"move","x":"a","y":1}""", """{"t":"down","b":2,"x":0.5,"y":0.5}""", """{"t":"up"}""",
        """{"t":"down","b":7}""", """{"t":"down","b":"1"}""", """{"t":"wheel","dy":900}""", """{"t":"wheel","dx":0,"dy":0}""",
        """{"t":"key","key":"A","down":false}""", """{"t":"key","key":"ArrowLeft"}""", """{"t":"key","key":"rm -rf"}""",
        """{"t":"key","key":"€","down":true}""", """{"t":"text","s":"Grüße €\u0007"}""", """{"t":"text","s":""}""",
        """{"t":"nav","a":"home"}""", """{"t":"nav","a":"reboot"}""", """{"t":"rel","dx":0.01,"dy":-3}""", """{"t":"rel","dx":0.01}""",
        """{"t":"exec","cmd":"calc"}""", """{"t":"down","b":1,"x":0.25}"""
    )

    @Test
    fun protokollWieWindows() {
        assertEquals(RemoteEvent.Move(1.0, 0.0), RemoteProtocol.normalize(JSONObject(samples[0])))
        assertEquals(RemoteEvent.Button(true, 2, 0.5, 0.5), RemoteProtocol.normalize(JSONObject(samples[2])))
        assertNull(RemoteProtocol.normalize(JSONObject(samples[5])))
        assertEquals(RemoteEvent.Text("Grüße €"), RemoteProtocol.normalize(JSONObject(samples[12])))
        assertEquals(500, (RemoteProtocol.normalize(JSONObject().put("t", "text").put("s", "ä".repeat(900))) as RemoteEvent.Text).s.length)
        // Zeilen: Array und Einzelereignis, Unsinn wird ignoriert
        assertEquals(2, RemoteProtocol.eventsFromLine("""[{"t":"move","x":0.1,"y":0.2},{"t":"böse"},{"t":"text","s":"x"}]""").size)
        assertEquals(listOf(RemoteEvent.Nav("back")), RemoteProtocol.eventsFromLine("""{"t":"nav","a":"back"}"""))
        assertEquals(emptyList<RemoteEvent>(), RemoteProtocol.eventsFromLine("kaputt"))
        // Hin und zurück
        val evs = listOf(RemoteEvent.Move(0.5, 0.25), RemoteEvent.Button(false, 0), RemoteEvent.Wheel(0.0, -2.0, 0.1, 0.2), RemoteEvent.Key("Enter", true), RemoteEvent.Text("ö"), RemoteEvent.Rel(0.1, -0.1))
        assertEquals(evs, RemoteProtocol.eventsFromLine(RemoteProtocol.line(evs)))

        // gleiche Ergebnisse wie normalizeEvent in remote-protocol.js
        val dir = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "src/renderer/player/remote-protocol.js").exists() } ?: return
        val js = try {
            // Beispiele per stdin (UTF-8), nicht als Argument (Kodierung der Befehlszeile)
            val p = ProcessBuilder("node", "-e", "const R=require('./src/renderer/player/remote-protocol.js');let d='';process.stdin.setEncoding('utf8');process.stdin.on('data',c=>d+=c).on('end',()=>{const s=JSON.parse(d);console.log(JSON.stringify(s.map(x=>R.normalizeEvent(JSON.parse(x)))))})")
                .directory(dir).redirectErrorStream(true).start()
            p.outputStream.use { it.write(JSONArray(samples).toString().toByteArray(Charsets.UTF_8)) }
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
            if (p.waitFor() != 0) return
            JSONArray(out.trim().lines().last())
        } catch (_: java.io.IOException) {
            return
        }
        samples.forEachIndexed { i, s ->
            val kt = RemoteProtocol.normalize(JSONObject(s))
            val j = js.opt(i)
            if (j == null || j == JSONObject.NULL) assertNull("Beispiel $i: $s", kt)
            else assertEquals("Beispiel $i: $s", RemoteProtocol.normalize(j as JSONObject), kt)
        }
    }

    @Test
    fun gestenAusMausUndTastatur() {
        val g = GesturePlanner().apply { width = 1001; height = 2001 }
        // Klick = kurzes Tippen
        assertEquals(emptyList<Action>(), g.handle(RemoteEvent.Button(true, 0, 0.5, 0.5), 1000))
        assertEquals(listOf(Action.Gesture(listOf(500f to 1000f), 40)), g.handle(RemoteEvent.Button(false, 0, 0.5, 0.5), 1040))
        // lange gedrückt = langes Drücken
        g.handle(RemoteEvent.Button(true, 0, 0.1, 0.1), 2000)
        assertEquals(listOf(Action.Gesture(listOf(100f to 200f), 700)), g.handle(RemoteEvent.Button(false, 0), 2700))
        // Ziehen = Wischen über die Punkte
        g.handle(RemoteEvent.Button(true, 0, 0.5, 0.8), 3000)
        g.handle(RemoteEvent.Move(0.5, 0.6), 3050)
        g.handle(RemoteEvent.Move(0.5, 0.4), 3100)
        val swipe = g.handle(RemoteEvent.Button(false, 0, 0.5, 0.2), 3150).single() as Action.Gesture
        assertEquals(listOf(500f to 1600f, 500f to 1200f, 500f to 800f, 500f to 400f), swipe.points)
        assertEquals(150L, swipe.durationMs)
        // Rechtsklick = Zurück, Mitte = Home, Esc = Zurück
        assertEquals(listOf(Action.Global("back")), g.handle(RemoteEvent.Button(true, 2), 4000))
        assertEquals(emptyList<Action>(), g.handle(RemoteEvent.Button(false, 2), 4010))
        assertEquals(listOf(Action.Global("home")), g.handle(RemoteEvent.Button(true, 1), 4020))
        assertEquals(listOf(Action.Global("back")), g.handle(RemoteEvent.Key("Escape", true), 4030))
        // Mausrad nach unten = Finger wischt nach oben (im Bildschirm begrenzt)
        val wheel = g.handle(RemoteEvent.Wheel(0.0, 2.0, 0.5, 0.5), 5000).single() as Action.Gesture
        assertTrue(wheel.points[1].second < wheel.points[0].second)
        assertEquals(480f, wheel.points[0].second - wheel.points[1].second, 1f)
        val edge = g.handle(RemoteEvent.Wheel(0.0, 3.0, 0.5, 0.01), 5100).single() as Action.Gesture
        assertTrue(edge.points.all { it.second in 0f..2001f })
        // Text, Bearbeitungstasten, Strg+V
        assertEquals(listOf(Action.Text("Hallo")), g.handle(RemoteEvent.Text("Hallo"), 6000))
        assertEquals(listOf(Action.Edit("Backspace")), g.handle(RemoteEvent.Key("Backspace", true), 6010))
        assertEquals(emptyList<Action>(), g.handle(RemoteEvent.Key("Backspace", false), 6020))
        g.handle(RemoteEvent.Key("Control", true), 6030)
        assertEquals(listOf(Action.Edit("ctrl+v")), g.handle(RemoteEvent.Key("v", true), 6040))
        g.handle(RemoteEvent.Key("Control", false), 6050)
        assertEquals(listOf(Action.Text("v")), g.handle(RemoteEvent.Key("v", true), 6060))
        assertEquals(listOf(Action.Global("recents")), g.handle(RemoteEvent.Nav("recents"), 6070))
        assertEquals(listOf(Action.Volume(true)), g.handle(RemoteEvent.Key("AudioVolumeUp", true), 6080))
    }

    @Test
    fun textbearbeitung() {
        assertEquals(TextEdit.Result("Halo", 3), TextEdit.apply("Hallo", 4, 4, "Backspace"))
        assertEquals(TextEdit.Result("Hlo", 1), TextEdit.apply("Hallo", 1, 3, "Backspace"))
        assertNull(TextEdit.apply("Hallo", 0, 0, "Backspace"))
        assertEquals(TextEdit.Result("Ok", 2), TextEdit.apply("Ok😀", -1, -1, "Backspace"))
        assertEquals(TextEdit.Result("Hllo", 1), TextEdit.apply("Hallo", 1, 1, "Delete"))
        assertEquals(TextEdit.Result("Hallo Welt", 10), TextEdit.apply("Hallo", -1, -1, null, " Welt"))
        assertEquals(TextEdit.Result("Hi!", 2), TextEdit.apply("Hallo!", 1, 5, null, "i"))
        assertEquals(TextEdit.Result("ab", 0), TextEdit.apply("ab", 1, 1, "Home"))
        assertEquals(TextEdit.Result("ab", 1), TextEdit.apply("ab", 2, 2, "ArrowLeft"))
        assertEquals(TextEdit.Result("ab", 2), TextEdit.apply("ab", 2, 2, "ArrowRight"))
    }

    @Test
    fun touchAlsMaus() {
        val t = TouchMapper(1000f, 500f, slop = 20f, notch = 60f)
        // Direkt: Tippen = Klick an der Stelle
        assertEquals(emptyList<RemoteEvent>(), t.down(500f, 250f, 0))
        assertEquals(listOf(RemoteEvent.Move(0.5, 0.5), RemoteEvent.Button(true, 0, 0.5, 0.5), RemoteEvent.Button(false, 0, 0.5, 0.5)), t.up(500f, 250f, 80))
        // Ziehen = Maustaste gedrückt halten
        t.down(100f, 100f, 1000)
        assertEquals(emptyList<RemoteEvent>(), t.move(105f, 100f, 1010))
        assertEquals(listOf(RemoteEvent.Move(0.1, 0.2), RemoteEvent.Button(true, 0, 0.1, 0.2), RemoteEvent.Move(0.2, 0.2)), t.move(200f, 100f, 1050))
        assertEquals(listOf(RemoteEvent.Move(0.3, 0.2)), t.move(300f, 100f, 1100))
        assertEquals(listOf(RemoteEvent.Button(false, 0, 0.3, 0.2)), t.up(300f, 100f, 1150))
        // lange drücken = Rechtsklick
        t.down(250f, 250f, 2000)
        assertEquals(emptyList<RemoteEvent>(), t.tick(2300))
        assertEquals(listOf(RemoteEvent.Move(0.25, 0.5), RemoteEvent.Button(true, 2, 0.25, 0.5), RemoteEvent.Button(false, 2, 0.25, 0.5)), t.tick(2600))
        assertEquals(emptyList<RemoteEvent>(), t.up(250f, 250f, 2700))
        // zwei Finger: schieben = Mausrad (Finger hoch -> Inhalt runter), tippen = Rechtsklick
        t.down(400f, 300f, 3000)
        t.secondDown(450f, 300f, 3010)
        val w = t.move(450f, 180f, 3050).single() as RemoteEvent.Wheel
        assertEquals(2.0, w.dy, 1e-9)
        assertEquals(emptyList<RemoteEvent>(), t.up(450f, 180f, 3100))
        t.down(400f, 300f, 4000)
        t.secondDown(500f, 250f, 4010)
        assertEquals(RemoteEvent.Button(true, 2, 0.5, 0.5), t.up(500f, 250f, 4100)[1])
        // zwei Finger auseinander = Zoom (nur am Handy): nichts wird gesendet, auch kein Rechtsklick beim Loslassen
        t.down(400f, 250f, 4500)
        assertEquals(emptyList<RemoteEvent>(), t.secondDown(450f, 250f, 4510, spread = 200f))
        assertEquals(emptyList<RemoteEvent>(), t.move(452f, 250f, 4520, spread = 210f))
        assertTrue("5 % ist noch kein Zoom", !t.zooming)
        assertEquals(emptyList<RemoteEvent>(), t.move(455f, 250f, 4530, spread = 225f))
        assertTrue("Zoom erkannt", t.zooming)
        assertEquals(emptyList<RemoteEvent>(), t.move(470f, 230f, 4560, spread = 320f))
        assertEquals(emptyList<RemoteEvent>(), t.move(300f, 100f, 4600, spread = 330f))
        assertEquals(emptyList<RemoteEvent>(), t.up(300f, 100f, 4650))
        assertTrue(!t.zooming)
        // parallel schieben (Abstand gleich) bleibt Mausrad
        t.down(400f, 300f, 4700)
        t.secondDown(450f, 300f, 4710, spread = 200f)
        assertTrue(t.move(450f, 180f, 4750, spread = 204f).single() is RemoteEvent.Wheel)
        assertTrue(!t.zooming)
        t.up(450f, 180f, 4800)
        // Touchpad: relativ bewegen, Tippen = Klick am Zeiger, Doppeltippen + Ziehen = Ziehen
        t.mode = TouchMapper.Mode.TOUCHPAD
        t.sensitivity = 1.0
        t.down(500f, 250f, 5000)
        assertEquals(listOf(RemoteEvent.Rel(0.05, 0.0)), t.move(550f, 250f, 5020))
        assertEquals(listOf(RemoteEvent.Rel(0.05, 0.1)), t.move(600f, 300f, 5040))
        assertEquals(emptyList<RemoteEvent>(), t.up(600f, 300f, 5060))
        t.down(600f, 300f, 6000)
        assertEquals(listOf(RemoteEvent.Button(true, 0), RemoteEvent.Button(false, 0)), t.up(600f, 300f, 6050))
        assertEquals(listOf(RemoteEvent.Button(true, 0)), t.down(600f, 300f, 6200))
        assertEquals(listOf(RemoteEvent.Rel(0.1, 0.0)), t.move(700f, 300f, 6300))
        assertEquals(listOf(RemoteEvent.Button(false, 0)), t.up(700f, 300f, 6400))
    }

    @Test
    fun tastaturAmHandy() {
        assertEquals(listOf(RemoteEvent.Text("ö")), KeyMapper.map(KeyEvent.KEYCODE_SEMICOLON, true, 'ö'.code, ctrl = false, meta = false))
        assertEquals(emptyList<RemoteEvent>(), KeyMapper.map(KeyEvent.KEYCODE_SEMICOLON, false, 'ö'.code, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Text("@")), KeyMapper.map(KeyEvent.KEYCODE_Q, true, '@'.code, ctrl = false, meta = false)) // AltGr+Q
        assertEquals(listOf(RemoteEvent.Key("c", true)), KeyMapper.map(KeyEvent.KEYCODE_C, true, 'c'.code, ctrl = true, meta = false))
        assertEquals(listOf(RemoteEvent.Key("Control", false)), KeyMapper.map(KeyEvent.KEYCODE_CTRL_LEFT, false, 0, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Key("Enter", true)), KeyMapper.map(KeyEvent.KEYCODE_ENTER, true, '\n'.code, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Key("Backspace", true)), KeyMapper.map(KeyEvent.KEYCODE_DEL, true, 0, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Key("F4", true)), KeyMapper.map(KeyEvent.KEYCODE_F4, true, 0, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Key("Tab", true)), KeyMapper.map(KeyEvent.KEYCODE_TAB, true, '\t'.code, ctrl = false, meta = false))
        assertEquals(listOf(RemoteEvent.Key("r", true)), KeyMapper.map(KeyEvent.KEYCODE_R, true, 'r'.code, ctrl = false, meta = true)) // Win+R
        assertEquals(emptyList<RemoteEvent>(), KeyMapper.map(KeyEvent.KEYCODE_UNKNOWN, true, 0, ctrl = false, meta = false))
    }
}
