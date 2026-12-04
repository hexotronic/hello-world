package com.hexotronic.fluxplayer

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasSetTextAction
import com.hexotronic.fluxplayer.data.PlaylistHandoff
import com.hexotronic.fluxplayer.lan.Dlna
import com.hexotronic.fluxplayer.ui.home.DlnaBrowser
import com.hexotronic.fluxplayer.ui.home.dlnaFold
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** Medienserver im Heimnetz: Kotlin-Client, Kreuztest gegen den Node-Testserver (gleiche Ergebnisse wie am PC), Ansicht. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DlnaTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun xmlLeser() {
        val doc = Dlna.parseXml(
            "<?xml version=\"1.0\"?><!-- x --><a:root xmlns:a=\"u\"><dc:title>Tom &amp; Jerry &#228;&#x00FC; &lt;b&gt;</dc:title>" +
                "<x attr='1 &quot;2&quot;' other=\"z\"/><![CDATA[<roh>]]><y>eins<z>zwei</z></y><kaputt></root>"
        )
        val root = doc.children[0]
        assertEquals("root", root.name)
        assertEquals("title", root.children[0].name)
        assertEquals("Tom & Jerry äü <b>", root.children[0].text.toString())
        assertEquals("1 \"2\"", root.children[1].attrs["attr"])
        assertTrue(root.text.contains("<roh>"))
        assertEquals("zwei", root.children[2].children[0].text.toString())
        // völlig kaputt: kein Absturz
        Dlna.parseXml("<<<&&&")
    }

    @Test
    fun ssdpUndAuswahl() {
        val m = Dlna.mSearch(Dlna.MEDIA_SERVER)
        assertTrue(m.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(m.contains("\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\n"))
        assertTrue(m.endsWith("\r\n\r\n"))
        assertEquals(
            "http://192.168.178.1:49000/MediaServerDevDesc.xml",
            Dlna.parseSsdp("HTTP/1.1 200 OK\r\nLocation: http://192.168.178.1:49000/MediaServerDevDesc.xml\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\nUSN: uuid:x\r\n\r\n")
        )
        assertNull(Dlna.parseSsdp("HTTP/1.1 200 OK\r\nLOCATION: http://1.2.3.4/x.xml\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"))
        assertNull(Dlna.parseSsdp("NOTIFY * HTTP/1.1\r\nLOCATION: http://1.2.3.4/x.xml\r\nNT: urn:schemas-upnp-org:device:MediaServer:1\r\nNTS: ssdp:byebye\r\n\r\n"))
        assertNotNull(Dlna.parseSsdp("NOTIFY * HTTP/1.1\r\nLOCATION: http://1.2.3.4/x.xml\r\nNT: urn:schemas-upnp-org:service:ContentDirectory:1\r\nNTS: ssdp:alive\r\n\r\n"))
        assertNull(Dlna.parseSsdp("HTTP/1.1 200 OK\r\nLOCATION: file:///etc/passwd\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\n\r\n"))

        assertEquals(3723.5, Dlna.parseDuration("1:02:03.500"), 0.001)
        assertEquals(2.0, Dlna.parseDuration("0:00:02"), 0.001)
        assertEquals(0.0, Dlna.parseDuration(""), 0.001)
        assertEquals(Triple("http-get", "video/mp4", true), Dlna.parseProtocolInfo("http-get:*:video/mp4:DLNA.ORG_PN=AVC;DLNA.ORG_CI=1"))
        fun r(url: String, mime: String, conv: Boolean, res: String = "") = Dlna.Res(url, "http-get", mime, conv, 0, 0.0, res)
        val best = Dlna.pickResource(listOf(r("a", "video/mp4", true, "1920x1080"), r("b", "video/mp4", false, "640x360"), r("c", "video/mp4", false, "1280x720"), r("d", "text/srt", false)))
        assertEquals("Original vor Umwandlung, dann höchste Auflösung", "c", best?.url)

        assertEquals(listOf("http://nas:8200/rootDesc.xml"), Dlna.manualCandidates("http://nas:8200/rootDesc.xml"))
        val c = Dlna.manualCandidates("192.168.178.1:49000")
        assertTrue(c.contains("http://192.168.178.1:49000/rootDesc.xml"))
        assertTrue(c.all { it.startsWith("http://192.168.178.1:49000/") })
        val d = Dlna.manualCandidates("nas.local")
        assertTrue(d.contains("http://nas.local:8200/rootDesc.xml"))
        assertTrue(d.contains("http://nas.local:49000/description.xml"))
        assertTrue(Dlna.manualCandidates("  ").isEmpty())

        assertEquals("avi", Dlna.extensionFor("video/x-msvideo", "http://nas/MediaItems/22.bin"))
        assertEquals("wmv", Dlna.extensionFor("video/x-ms-wmv", "http://nas/x"))
        assertEquals("mkv", Dlna.extensionFor("application/octet-stream", "http://nas/film.mkv?x=1"))
        assertEquals("groesste hits", dlnaFold("Größte Hits"))
        assertEquals("cafe", dlnaFold("Café"))

        // Speichern/Laden der Server
        val s = Dlna.Server("id1", "NAS & Co", "M 1", "Hersteller", "http://nas/i.png", "http://nas:8200/rootDesc.xml", "http://nas:8200/ctl")
        assertEquals(s, Dlna.Server.fromJson(s.toJson(true)))
        assertNull(Dlna.Server.fromJson(s.toJson().put("controlUrl", "file:///x")))
        assertEquals("nas:8200", s.host)
    }

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "test/fixtures/fake-dlna.js").exists() }

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    private fun <T> withNodeServer(name: String, block: (base: String, ssdp: Int) -> T): T {
        val dir = desktopDir()
        assumeTrue("Node/Desktop-Quellen nicht vorhanden", dir != null && nodeAvailable())
        val proc = ProcessBuilder("node", "test/fixtures/fake-dlna.js", name).directory(dir).redirectErrorStream(true).start()
        try {
            val hello = JSONObject(BufferedReader(InputStreamReader(proc.inputStream)).readLine())
            return block(hello.getString("base"), hello.getInt("ssdp"))
        } finally {
            proc.outputStream.close()
            proc.waitFor(5, TimeUnit.SECONDS)
            proc.destroy()
        }
    }

    @Test
    fun kreuztestGegenNodeServer() = withNodeServer("Wohnzimmer-NAS & Co") { base, ssdp ->
        val seen = ArrayList<String>()
        val found = Dlna.discover(timeoutMs = 1500, targets = listOf(Dlna.Target("127.0.0.1", ssdp)), multicast = false) { seen += it.name }
        assertEquals("beide Suchbegriffe antworten, aber nur ein Server", 1, found.size)
        val s = found[0]
        assertEquals(listOf("Wohnzimmer-NAS & Co"), seen)
        assertEquals("4d696e69-444c-164e-9d41-b827eb000001", s.id)
        assertEquals("$base/ctl/ContentDir", s.controlUrl)
        assertEquals("$base/icons/lrg.png", s.icon)
        assertEquals("FakeDLNA 1.0", s.model)

        val root = Dlna.browseAll(s, "0")
        assertEquals(listOf(Triple("1", "Filme", 4), Triple("2", "Serien", 1), Triple("9", "Leer", 0)), root.folders.map { Triple(it.id, it.title, it.count) })

        val filme = Dlna.browseAll(s, "1")
        assertEquals("Bilder werden ausgelassen", 3, filme.items.size)
        assertFalse("ausgelassene Bilder sind kein abgeschnittener Ordner", filme.truncated)
        val (urlaub, tom, lied) = filme.items
        assertEquals("Original statt umgewandelter Fassung", "$base/media/urlaub.mp4", urlaub.url)
        assertEquals("1920x1080", urlaub.resolution)
        assertEquals(1080, urlaub.height)
        assertEquals("$base/art/urlaub.jpg", urlaub.thumb)
        assertEquals("$base/sub/urlaub.srt", urlaub.subtitle)
        assertEquals("Tom & Jerry – Größte Hits", tom.title)
        assertEquals("video/x-matroska", tom.mime)
        assertEquals(3723.5, tom.durationSec, 0.001)
        assertEquals("audio", lied.kind)

        val staffel = Dlna.browseAll(s, "3")
        assertEquals("alle Seiten (Server liefert je 100)", 230, staffel.items.size)
        assertEquals("Folge 230", staffel.items[229].title)
        assertEquals(230, staffel.items[229].episode)
        assertFalse(staffel.truncated)
        assertTrue(Dlna.browseAll(s, "3", max = 150, page = 100).truncated)

        val e = runCatching { Dlna.browse(s, "gibtsnicht") }.exceptionOrNull()
        assertTrue(e?.message, e?.message?.contains("Fehler 500: No such object") == true)
        assertEquals(s.id, Dlna.describeManual(base.removePrefix("http://")).id)
        val bad = runCatching { Dlna.describeManual("127.0.0.1:1") }.exceptionOrNull()
        assertTrue(bad?.message, bad?.message?.contains("kein Medienserver") == true)
    }

    @Test
    fun ansichtDurchsuchenUndAbspielen() = withNodeServer("Wohnzimmer-NAS") { base, ssdp ->
        val s = Dlna.discover(timeoutMs = 1500, targets = listOf(Dlna.Target("127.0.0.1", ssdp)), multicast = false).single()
        var closed = false
        rule.setContent { FluxTheme { DlnaBrowser(s) { closed = true } } }
        fun has(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
        rule.waitUntil(15000) { has("Filme") }
        assertTrue(has("4 Einträge"))
        assertTrue(has("3 Einträge"))
        rule.onNodeWithText("Serien").performClick()
        rule.waitUntil(15000) { has("Staffel 1") }
        rule.onNodeWithText("Staffel 1").performClick()
        rule.waitUntil(15000) { has("230 Einträge") }
        // Suche erscheint bei vielen Einträgen
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Folge 23")
        rule.waitUntil(5000) { rule.onAllNodesWithText("2 Einträge").fetchSemanticsNodes().isNotEmpty() } // Folge 23 und Folge 230
        // Brotkrume zurück zur Wurzel
        rule.onNodeWithText("Wohnzimmer-NAS").performClick()
        rule.waitUntil(15000) { has("Filme") }
        rule.onNodeWithText("Filme").performClick()
        rule.waitUntil(15000) { has("Urlaub am Meer") }
        assertTrue(has("1080p · Untertitel"))
        assertTrue(has("1:02:03 · 720p"))
        assertTrue(has("Musik"))
        assertFalse(has("Foto"))
        rule.waitForIdle()
        System.getenv("FLUX_SHOTS")?.let { dir ->
            Thread.sleep(500)
            rule.waitForIdle()
            val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
            File(dir).mkdirs()
            File(dir, "android-heimnetz-server.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // Abspielen: ganzer Ordner als Wiedergabeliste, mit Untertitel vom Server
        rule.onNodeWithText("Tom & Jerry – Größte Hits").performClick()
        val (entries, index) = PlaylistHandoff.take()!!
        assertEquals(1, index)
        assertEquals(listOf("Urlaub am Meer", "Tom & Jerry – Größte Hits", "Lied"), entries.map { it.title })
        assertEquals("$base/media/urlaub.mp4", entries[0].uri)
        assertEquals("$base/sub/urlaub.srt", entries[0].subtitleUri)
        assertEquals("video/x-matroska", entries[1].mimeType)
        assertNull(entries[1].subtitleUri)
        assertFalse(closed)
    }
}
