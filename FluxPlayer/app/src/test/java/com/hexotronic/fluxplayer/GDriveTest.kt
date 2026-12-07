package com.hexotronic.fluxplayer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.PlaylistHandoff
import com.hexotronic.fluxplayer.gdrive.GDrive
import com.hexotronic.fluxplayer.gdrive.GdEndpoints
import com.hexotronic.fluxplayer.gdrive.GdException
import com.hexotronic.fluxplayer.nas.KeystoreSecrets
import com.hexotronic.fluxplayer.nas.NasDataSource
import com.hexotronic.fluxplayer.net.StreamResolver
import com.hexotronic.fluxplayer.ui.home.GDriveBrowser
import com.hexotronic.fluxplayer.ui.home.GdNav
import com.hexotronic.fluxplayer.ui.home.NetworkScreen
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Google Drive auf dem Handy: Kreuztest gegen denselben nachgebauten Drive-Server wie am PC (desktop/test/fixtures/
 * gdrive-mock.js) – Adressen gleich wie am PC, Anmeldung (PKCE, Rückkehr über 127.0.0.1), Ordner, Lesen mit Spulen,
 * Schlüssel erneuern/abgelaufen, Untertitel, öffentliche Links (Bestätigungsseite), Link im Adressfeld, Ansicht.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GDriveTest {
    @get:Rule
    val rule = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val opened = ArrayList<String>()

    @After fun reset() { GDrive.setInstanceForTest(null) }

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "test/fixtures/gdrive-mock.js").exists() }

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS)
    } catch (_: Exception) {
        false
    }

    /** Nachgebauter Drive-Server; [cmd] schickt Befehle (expire, revoke, deny on|off, counts) und liefert die Antwort */
    private class Mock(val base: String, private val proc: Process, private val rd: BufferedReader) {
        private val w = OutputStreamWriter(proc.outputStream)
        fun cmd(c: String): JSONObject { w.write(c + "\n"); w.flush(); return JSONObject(rd.readLine()) }
        fun counts(): JSONObject = cmd("counts").getJSONObject("counts")
        fun close() { runCatching { proc.outputStream.close() }; proc.waitFor(5, TimeUnit.SECONDS); proc.destroy() }
    }

    private fun <T> withMock(pageMax: Int = 1000, block: (Mock) -> T): T {
        val dir = desktopDir()
        assumeTrue("desktop/ und node nötig", dir != null && nodeAvailable())
        val pb = ProcessBuilder("node", "test/fixtures/gdrive-mock.js").directory(dir)
        pb.environment()["GD_PAGE_MAX"] = pageMax.toString()
        val proc = pb.start()
        val rd = BufferedReader(InputStreamReader(proc.inputStream))
        val m = Mock(JSONObject(rd.readLine()).getString("base"), proc, rd)
        try { return block(m) } finally { m.close() }
    }

    private fun drive(m: Mock): GDrive {
        val sp = ctx.getSharedPreferences("gd_test_" + System.nanoTime(), Context.MODE_PRIVATE)
        val sec = KeystoreSecrets(ctx.getSharedPreferences("gd_keys_" + System.nanoTime(), Context.MODE_PRIVATE))
        return GDrive(sp, sec, GdEndpoints.at(m.base)).also { GDrive.setInstanceForTest(it) }
    }

    /** spielt den Browser: Google-Seite aufrufen, Weiterleitungen folgen (bis zur Rückkehr-Adresse auf 127.0.0.1) */
    private val browser = OkHttpClient.Builder().followRedirects(true).build()
    private fun openBrowser(url: String) {
        opened += url
        thread(isDaemon = true) { runCatching { browser.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() } } }
    }

    private fun readAll(g: GDrive, src: String): ByteArray = g.open(src).use { r ->
        val out = ByteArrayOutputStream()
        val b = ByteArray(200_000)
        var pos = 0L
        while (true) { val n = r.read(pos, b, 0, b.size); if (n <= 0) break; out.write(b, 0, n); pos += n }
        out.toByteArray()
    }

    /** über die Player-Datenquelle lesen (ab [from], [len] Bytes oder bis zum Ende) */
    private fun viaDataSource(g: GDrive, src: String, from: Long, len: Long = C.LENGTH_UNSET.toLong()): ByteArray {
        val ds = NasDataSource { g.open(it) }
        try {
            ds.open(DataSpec.Builder().setUri(Uri.parse(src)).setPosition(from).setLength(len).build())
            val out = ByteArrayOutputStream()
            val b = ByteArray(65536)
            while (true) { val n = ds.read(b, 0, b.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(b, 0, n) }
            return out.toByteArray()
        } finally { ds.close() }
    }

    private val pan: ByteArray get() = File(desktopDir(), "test/fixtures/pan.webm").readBytes()

    @Test
    fun adressenWieAmPc() {
        val dir = desktopDir()
        assumeTrue(dir != null && nodeAvailable())
        val id = "1AbCdEfGhIjKlMnOpQrStUvWxYz_-012"
        val links = listOf(
            "https://drive.google.com/file/d/$id/view?usp=sharing",
            "https://drive.google.com/file/d/$id/view?usp=drive_link&resourcekey=0-AbC_d",
            "drive.google.com/drive/folders/$id?usp=sharing",
            "https://drive.google.com/drive/u/1/folders/$id",
            "https://drive.google.com/open?id=$id",
            "https://drive.google.com/uc?id=$id&export=download",
            "https://drive.usercontent.google.com/download?id=$id&export=download",
            "https://drive.google.com/folderview?id=$id",
            "https://docs.google.com/file/d/$id/edit",
            id,
            "https://example.com/file/d/$id",
            "https://drive.google.com/file/d/../view",
            "hallo welt"
        )
        val names = listOf("Ordner/Datei ä%.mkv", "Tom & Jerry #1?.mp4", "a\\b.webm", "Grüße 100%.mkv")
        val emails = listOf("test.nutzer@example.com", "  Max.Muster@Example.COM ")
        // Eingaben über stdin (UTF-8) – Befehlszeilen-Argumente verlieren Umlaute je nach Gebietsschema
        val script = """
            const G = require('./src/main/gdrive');
            let s = '';
            process.stdin.setEncoding('utf8').on('data', (d) => { s += d; }).on('end', () => {
              const { links, names, emails } = JSON.parse(s);
              console.log(JSON.stringify({
                links: links.map((l) => G.parseLink(l)),
                srcs: names.map((n, i) => G.makeSrc('g' + i, 'abc_DEF-' + i, i % 2 ? '0-key' : '', n)),
                ids: emails.map((e) => G.acctIdFor(e)),
                disp: [G.dispositionName(`attachment; filename="Gro_.mkv"; filename*=UTF-8''Gro%C3%9F.mkv`), G.dispositionName('attachment; filename="a b.mp4"')]
              }));
            });
        """.trimIndent()
        val proc = ProcessBuilder("node", "-e", script).directory(dir).redirectErrorStream(true).start()
        proc.outputStream.use { it.write(JSONObject().put("links", JSONArray(links)).put("names", JSONArray(names)).put("emails", JSONArray(emails)).toString().toByteArray(Charsets.UTF_8)) }
        val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue(proc.waitFor(20, TimeUnit.SECONDS))
        val js = JSONObject(out.trim().lines().last())
        val jl = js.getJSONArray("links")
        links.forEachIndexed { i, l ->
            val k = GDrive.parseLink(l)
            val o = jl.opt(i)
            if (o == null || o == JSONObject.NULL) assertNull(l, k)
            else {
                val jo = o as JSONObject
                assertNotNull(l, k)
                assertEquals(l, listOf(jo.getString("id"), jo.getString("rk"), jo.getString("kind")), listOf(k!!.id, k.rk, k.kind))
            }
        }
        names.forEachIndexed { i, n ->
            val s = GDrive.makeSrc("g$i", "abc_DEF-$i", if (i % 2 == 1) "0-key" else "", n)
            assertEquals(js.getJSONArray("srcs").getString(i), s)
            val p = GDrive.parseSrc(s)
            assertEquals(listOf("g$i", "abc_DEF-$i", if (i % 2 == 1) "0-key" else "", n), listOf(p.acct, p.id, p.rk, p.name))
        }
        emails.forEachIndexed { i, e -> assertEquals(js.getJSONArray("ids").getString(i), GDrive.acctIdFor(e)) }
        assertEquals(js.getJSONArray("disp").getString(0), GDrive.dispositionName("attachment; filename=\"Gro_.mkv\"; filename*=UTF-8''Gro%C3%9F.mkv"))
        assertEquals("a b.mp4", GDrive.dispositionName("attachment; filename=\"a b.mp4\""))
        try { GDrive.parseSrc("gdrive://g1/../x.mkv"); fail() } catch (e: GdException) { assertEquals("EINVAL", e.code) }
        assertTrue(GDrive.isGdrive("gdrive://g1/x/y.mkv") && !GDrive.isGdrive("nas://x/y"))
        val fv = GDrive.parseFolderView(
            "<div class=\"flip-entry\" id=\"entry-abc123\" tabindex=\"0\"><a href=\"https://drive.google.com/file/d/abc123/view?usp=drive_web&amp;resourcekey=0-k\"><div class=\"flip-entry-title\">Tom &amp; Jerry.mp4</div></a></div>" +
                "<div class=\"flip-entry\" id=\"entry-dir9\"><a href=\"https://drive.google.com/drive/folders/dir9\"><div class=\"flip-entry-title\">Ordner</div></a></div>"
        )
        assertEquals(listOf(listOf("abc123", "0-k", "Tom & Jerry.mp4", false), listOf("dir9", "", "Ordner", true)), fv.map { listOf(it.id, it.rk, it.name, it.dir) })
    }

    @Test
    fun anmeldenDurchsuchenLesenErneuern() = withMock(pageMax = 3) { m ->
        val g = drive(m)
        try { g.login(::openBrowser, 5000); fail() } catch (e: GdException) { assertEquals("ENOCLIENT", e.code) }
        try { g.setClient("nicht-gültig", null); fail() } catch (e: GdException) { assertEquals("EINVAL", e.code) }
        g.setClient("1234-test.apps.googleusercontent.com", "GOCSPX-test")
        assertTrue(g.hasSecret)
        val acct = g.login(::openBrowser, 20000)
        assertEquals("test.nutzer@example.com", acct.email)
        assertEquals(GDrive.acctIdFor("test.nutzer@example.com"), acct.id)
        val q = opened[0].toHttpUrl()
        assertEquals("S256", q.queryParameter("code_challenge_method"))
        assertEquals(GDrive.SCOPE, q.queryParameter("scope"))
        assertTrue(Regex("^http://127\\.0\\.0\\.1:\\d+$").matches(q.queryParameter("redirect_uri")!!))
        assertEquals("offline", q.queryParameter("access_type"))
        assertFalse(g.loggingIn)

        val root = g.list(acct.id, "root")
        assertEquals(listOf("Filme", "Serie", "Viele"), root.folders.map { it.name })
        val l = g.list(acct.id, GDrive.parseSrc(root.folders[0].src).id)
        assertEquals(listOf("Subs"), l.folders.map { it.name })
        assertEquals(
            listOf("Aufnahme ohne Endung.webm" to "video", "Film A.de.srt" to "sub", "Film A.webm" to "video", "Verknüpfung zu Film A.webm" to "video"),
            l.files.map { it.name to it.kind }
        )
        assertEquals(1, l.hidden)
        val filmA = l.files.first { it.name == "Film A.webm" }
        assertEquals(pan.size.toLong(), filmA.size)
        assertEquals(2.0, filmA.duration, 0.001)
        assertEquals(GDrive.parseSrc(filmA.src).id, GDrive.parseSrc(l.files[3].src).id)
        val viele = g.list(acct.id, GDrive.parseSrc(root.folders[2].src).id)
        assertEquals(7, viele.files.size)
        assertEquals("Clip 7.mp4", viele.files[6].name)
        assertEquals(listOf("Urlaub.mp4"), g.list(acct.id, "_shared").files.map { it.name })
        val drives = g.list(acct.id, "_drives")
        assertEquals(listOf("Team"), drives.folders.map { it.name })
        assertEquals(listOf("Team-Video.mp4"), g.list(acct.id, GDrive.parseSrc(drives.folders[0].src).id).files.map { it.name })

        // Lesen: ganz, über die Player-Datenquelle mit Spulen (1-MB-Stücke über Teilstück-Grenzen)
        assertArrayEquals(pan, readAll(g, filmA.src))
        val serie = g.list(acct.id, GDrive.parseSrc(root.folders[1].src).id)
        val f1 = serie.files[0]
        val big = readAll(g, f1.src)
        assertEquals(3 * 1024 * 1024 + 123, big.size)
        assertArrayEquals(big.copyOfRange(1_000_000, 2_000_000), viaDataSource(g, f1.src, 1_000_000, 1_000_000))
        assertArrayEquals(big.copyOfRange(big.size - 100, big.size), viaDataSource(g, f1.src, big.size - 100L))
        assertArrayEquals(big, viaDataSource(g, f1.src, 0))
        assertEquals((big.size.toLong()) to java.time.Instant.parse("2026-11-20T10:00:00.000Z").toEpochMilli(), g.stat(f1.src))
        assertTrue(m.counts().getJSONArray("ranges").length() > 0)

        // Zugriffsschlüssel abgelaufen: still erneuern (nur einmal)
        val before = m.counts().getInt("refresh")
        m.cmd("expire")
        assertArrayEquals(pan.copyOfRange(0, 10), viaDataSource(g, filmA.src, 0, 10))
        assertEquals(3, g.list(acct.id, "root").folders.size)
        assertEquals(before + 1, m.counts().getInt("refresh"))

        // Untertitel (daneben und im Subs-Ordner), Nachbarn, Vorschaubild
        val subs = g.subtitlesFor(filmA.src)
        assertEquals(listOf("Film A.de.srt" to "Deutsch", "Film A.en.srt" to "Englisch"), subs.map { it.name to it.lang })
        assertTrue(String(g.readFile(subs[0].src)).contains("Grüße"))
        assertEquals(listOf("Folge 1.mkv", "Folge 2.mkv"), g.siblings(f1.src).map { it.name })
        val png = g.thumb(filmA.src)
        assertNotNull(png)
        assertEquals(0x89.toByte(), png!![0])

        // Link mit Anmeldung: über die API
        val viaApi = g.openLink("https://drive.google.com/file/d/fClip000000000000000000001/view?usp=sharing&resourcekey=0-clipKey")
        assertEquals("file", viaApi.kind)
        assertEquals(acct.id, viaApi.acct)
        assertArrayEquals(pan, readAll(g, viaApi.src))
        assertEquals("Clip.webm", g.links()[0].name)

        // widerrufen: klare Meldung, Konto abgelaufen; erneut anmelden → gleiches Konto
        m.cmd("revoke")
        try { g.list(acct.id, "root"); fail() } catch (e: GdException) {
            // auch der Zugriffsschlüssel ist ungültig → erneuern scheitert
            assertEquals("EAUTH", e.code)
            assertTrue(e.message!!.contains("erneut"))
        }
        assertTrue(g.accounts()[0].expired)
        val again = g.login(::openBrowser, 20000)
        assertEquals(acct.id, again.id)
        assertEquals(1, g.accounts().size)
        assertFalse(g.accounts()[0].expired)
        g.logout(acct.id)
        assertEquals(1, m.counts().getInt("revoke"))
        assertTrue(g.accounts().isEmpty())
    }

    @Test
    fun anmeldungAbgelehntFalscherSchluessel() = withMock { m ->
        val g = drive(m)
        g.setClient("1234-test.apps.googleusercontent.com", "falsch")
        try { g.login(::openBrowser, 20000); fail() } catch (e: GdException) { assertEquals("ECLIENT", e.code) }
        g.setClient("1234-test.apps.googleusercontent.com", "GOCSPX-test")
        m.cmd("deny on")
        try { g.login(::openBrowser, 20000); fail() } catch (e: GdException) { assertEquals("ECANCEL", e.code) }
        assertFalse(g.loggingIn)
        // abbrechen, während auf den Browser gewartet wird
        m.cmd("deny off")
        val t = thread { Thread.sleep(400); g.cancelLogin() }
        try { g.login({ opened += it }, 20000); fail() } catch (e: GdException) { assertEquals("ECANCEL", e.code) }
        t.join()
        assertFalse(g.loggingIn)
    }

    @Test
    fun oeffentlicheLinksOhneAnmeldung() = withMock { m ->
        val g = drive(m)
        val folder = g.openLink("https://drive.google.com/drive/folders/fPub000000000000000000001?usp=sharing&resourcekey=0-pubKey")
        assertEquals("folder", folder.kind)
        assertEquals(GDrive.LINK, folder.acct)
        assertEquals("Öffentlich & Co", folder.name)
        val listing = folder.listing!!
        assertEquals(listOf("Mehr"), listing.folders.map { it.name })
        assertEquals(listOf("Clip.de.srt", "Clip.webm"), listing.files.map { it.name })
        val clip = listing.files[1]
        assertEquals("0-clipKey", GDrive.parseSrc(clip.src).rk)
        assertTrue(clip.thumb)
        assertArrayEquals(pan, readAll(g, clip.src))
        assertArrayEquals(pan.copyOfRange(100, 200), viaDataSource(g, clip.src, 100, 100))
        assertEquals(listOf("Clip.de.srt"), g.subtitlesFor(clip.src).map { it.name })
        assertTrue(String(g.readFile(g.subtitlesFor(clip.src)[0].src)).contains("Hallo"))
        assertEquals(listOf("Clip 2.mp4"), g.list(GDrive.LINK, GDrive.parseSrc(listing.folders[0].src).id).files.map { it.name })
        assertNotNull(g.thumb(clip.src))

        // große Datei: Bestätigungsseite einmal, danach Spulen
        val big = g.openLink("https://drive.google.com/file/d/fGross00000000000000000001/view?usp=sharing")
        assertEquals("file", big.kind)
        assertEquals("Groß.mkv", GDrive.parseSrc(big.src).name)
        assertEquals(100, viaDataSource(g, big.src, 2_000_000, 100).size)
        assertEquals(1, m.counts().getInt("confirmPages"))
        assertEquals(3L * 1024 * 1024 + 123, g.stat(big.src).first)

        val plain = g.openLink("https://drive.google.com/open?id=fClip2000000000000000000001")
        assertEquals("file", plain.kind)
        assertEquals("Clip 2.mp4", GDrive.parseSrc(plain.src).name)
        try { g.openLink("https://drive.google.com/file/d/fPrivat00000000000000000001/view"); fail() } catch (e: GdException) {
            assertEquals("EPRIVATE", e.code); assertTrue(e.message!!.contains("nicht öffentlich"))
        }
        try { g.openLink("https://drive.google.com/drive/folders/fPub000000000000000000001"); fail() } catch (e: GdException) { assertEquals("EPRIVATE", e.code) }
        try { g.openLink("https://example.com/x"); fail() } catch (e: GdException) { assertEquals("EBADLINK", e.code) }
        try { g.open(GDrive.makeSrc(GDrive.LINK, "fPrivat00000000000000000001", "", "Privat.mp4")); fail() } catch (e: GdException) { assertEquals("EPRIVATE", e.code) }
        assertEquals(listOf("Clip 2.mp4", "Groß.mkv", "Öffentlich & Co"), g.links().map { it.name })
        g.forgetLink(plain.src)
        assertEquals(2, g.links().size)

        // Drive-Link ins normale Adressfeld: Ordner wird zur Wiedergabeliste mit Untertitel
        val r = StreamResolver(ctx, "test").resolve("https://drive.google.com/drive/folders/fPub000000000000000000001?resourcekey=0-pubKey", emptyMap())
        assertTrue(r.toString(), r is StreamResolver.Result.Play)
        val entries = (r as StreamResolver.Result.Play).entries
        assertEquals(listOf("Clip"), entries.map { it.title })
        assertEquals(listOf("Deutsch · SRT"), entries[0].subtitles.map { it.label })
        val single = StreamResolver(ctx, "test").resolve("https://drive.google.com/file/d/fGross00000000000000000001/view", emptyMap()) as StreamResolver.Result.Play
        assertTrue(single.entries[0].uri.startsWith("gdrive://link/fGross"))
        val bad = StreamResolver(ctx, "test").resolve("https://drive.google.com/file/d/fPrivat00000000000000000001/view", emptyMap())
        assertTrue(bad is StreamResolver.Result.Failed)
    }

    private fun has(t: String) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        Thread.sleep(400)
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun ansichtNetzwerkTabUndOrdner() = withMock { m ->
        val g = drive(m)
        g.setClient("1234-test.apps.googleusercontent.com", "GOCSPX-test")
        val acct = g.login(::openBrowser, 20000)
        g.openLink("https://drive.google.com/drive/folders/fPub000000000000000000001?resourcekey=0-pubKey")
        rule.setContent { FluxTheme { Surface(color = MaterialTheme.colorScheme.background) { NetworkScreen() } } }
        rule.waitUntil(10000) { has("test.nutzer@example.com") }
        assertTrue(has("Meine Ablage") && has("Für mich freigegeben") && has("Geteilte Ablagen"))
        assertTrue(has("Öffentlich & Co"))
        shot("android-gdrive-karte.png")
        rule.onAllNodesWithText("Meine Ablage").onFirst().performScrollTo().performClick()
        rule.waitUntil(20000) { has("Filme") }
        rule.onAllNodesWithText("Filme").onFirst().performClick()
        rule.waitUntil(20000) { has("Film A") }
        assertTrue(has("4 Einträge · 1 Untertitel")) // Subs-Ordner + 3 Videos, Untertitel nur gezählt
        shot("android-gdrive-ordner.png")
        rule.onAllNodesWithText("Film A").onFirst().performClick()
        var got: Pair<List<com.hexotronic.fluxplayer.data.MediaEntry>, Int>? = null
        rule.waitUntil(20000) { got = got ?: PlaylistHandoff.take(); got != null }
        val (entries, index) = got!!
        assertEquals(listOf("Aufnahme ohne Endung", "Film A", "Verknüpfung zu Film A"), entries.map { it.title })
        assertEquals(1, index)
        assertTrue(entries[1].uri.startsWith("gdrive://${acct.id}/fFilmA"))
        assertEquals(listOf("Deutsch", "Englisch"), entries[1].subtitles.map { it.lang })
    }

    @Test
    fun einrichtungsSeite() {
        val sp = ctx.getSharedPreferences("gd_setup_" + System.nanoTime(), Context.MODE_PRIVATE)
        val g = GDrive(sp, KeystoreSecrets(ctx.getSharedPreferences("gd_setup_k_" + System.nanoTime(), Context.MODE_PRIVATE)))
        GDrive.setInstanceForTest(g)
        rule.setContent { FluxTheme { Surface(color = MaterialTheme.colorScheme.background) { NetworkScreen() } } }
        rule.waitUntil(10000) { has("Anmeldung einrichten") }
        assertFalse(has("Bei Google anmelden"))
        rule.onAllNodesWithText("Anmeldung einrichten").onFirst().performScrollTo().performClick()
        rule.waitUntil(10000) { has("Desktop-App") }
        shot("android-gdrive-einrichtung.png")
    }
}
