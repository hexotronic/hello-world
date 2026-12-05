package com.hexotronic.fluxplayer

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.PlaylistHandoff
import com.hexotronic.fluxplayer.nas.KeystoreSecrets
import com.hexotronic.fluxplayer.nas.NasDiscovery
import com.hexotronic.fluxplayer.nas.NasEntry
import com.hexotronic.fluxplayer.nas.NasManager
import com.hexotronic.fluxplayer.nas.NasTrust
import com.hexotronic.fluxplayer.ui.home.NasForm
import com.hexotronic.fluxplayer.ui.home.NetworkScreen
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.InetSocketAddress

/** NAS-Ansicht im Netzwerk-Tab: suchen, einrichten (Fehler, Zertifikat), durchsuchen, abspielen, bearbeiten, entfernen – gegen echtes Samba/WsgiDAV */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NasUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private var mgr: NasManager? = null

    private fun manager(): NasManager {
        val sp = ctx.getSharedPreferences("nas_ui_" + System.nanoTime(), Context.MODE_PRIVATE)
        return NasManager(sp, KeystoreSecrets(ctx.getSharedPreferences("nas_ui_keys_" + System.nanoTime(), Context.MODE_PRIVATE))).also {
            mgr = it
            NasManager.setInstanceForTest(it)
        }
    }

    @After fun reset() { mgr?.close(); NasManager.setInstanceForTest(null) }

    companion object {
        @JvmStatic @AfterClass fun stop() = NasFixtures.stopAll()
    }

    private fun has(t: String, substring: Boolean = true) = rule.onAllNodesWithText(t, substring = substring).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(t: String, ms: Long = 20000) = rule.waitUntil(ms) { has(t) }
    private fun field(label: String): SemanticsNodeInteraction = rule.onNode(hasSetTextAction() and hasText(label))

    private fun shot(name: String, node: SemanticsNodeInteraction? = null) {
        val dir = System.getenv("FLUX_SHOTS") ?: return
        Thread.sleep(400)
        rule.waitForIdle()
        val bmp = (node ?: rule.onRoot()).captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun suchenEinrichtenDurchsuchenAbspielen() {
        val s = NasFixtures.samba()
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/Folge 10.mkv", ByteArray(1000) { 2 })
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/Folge 2.mkv", ByteArray(3000) { 1 })
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/Folge 2.en.srt", "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray())
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/Subs/Folge 2/3_German.srt", "1\n00:00:01,000 --> 00:00:02,000\nHallo\n".toByteArray())
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/Titelmusik.flac", ByteArray(10))
        NasFixtures.put(s.root, "serien/Serie #1/Staffel 1/notizen.txt", ByteArray(10))
        NasFixtures.mkdir(s.root, "serien/@eaDir")
        val fake = NasFixtures.fakeUgreen(s.port)
        try {
            val m = manager()
            m.discoverOptions = NasDiscovery.Options(
                timeoutMs = 800, mdnsTargets = listOf(InetSocketAddress("127.0.0.1", fake.mdnsPort)), scan = false,
                smbPort = s.port, ugosHttp = fake.webPort, ugosHttps = 0, webdavHttp = 0, webdavHttps = 0
            )
            rule.setContent { FluxTheme { Surface(color = MaterialTheme.colorScheme.background) { NetworkScreen() } } }
            rule.onNodeWithText("NAS (UGREEN & Co.)").performScrollTo()
            assertTrue(has("Noch nicht gesucht."))

            // Suche findet das UGREEN-NAS (mDNS + UGOS-Startseite)
            rule.onNodeWithContentDescription("NAS suchen").performClick()
            waitFor("DXP4800PLUS-1A2B")
            rule.waitUntil(20000) { has("DXP4800 Plus · 127.0.0.1 · SMB") }
            assertTrue(has("Gefunden – zum Einrichten antippen"))
            rule.onNodeWithText("NAS (UGREEN & Co.)").performScrollTo()
            shot("android-nas-gefunden.png")

            // Einrichten: Adresse + Port vorausgefüllt, falsches Passwort → Meldung, dann richtig
            rule.onNodeWithText("DXP4800PLUS-1A2B").performClick()
            waitFor("UGREEN-NAS einrichten (DXP4800 Plus)")
            assertTrue(has("127.0.0.1"))
            assertTrue(has(s.port.toString()))
            field("Benutzer").performTextInput(s.user)
            field("Passwort").performTextInput("falsch")
            rule.onNodeWithText("Verbinden").performClick()
            waitFor("Benutzername oder Passwort falsch")
            shot("android-nas-einrichten.png")
            field("Passwort").performTextClearance()
            field("Passwort").performTextInput(s.pass)
            rule.onNodeWithText("Verbinden").performClick()

            // gleich danach: Freigaben des NAS
            waitFor("3 Freigaben")
            assertEquals(1, m.entries().size)
            val e = m.entries()[0]
            assertEquals("DXP4800PLUS-1A2B", e.name)
            assertTrue(e.ugreen)
            assertEquals(s.port, e.port)
            assertTrue(m.hasPassword(e.id))
            assertTrue(has("Serien auf dem NAS")) // Kommentar der Freigabe
            rule.onNodeWithText("Serien").performClick()
            waitFor("Serie #1")
            assertFalse(has("@eaDir"))
            rule.onNodeWithText("Serie #1").performClick()
            waitFor("Staffel 1")
            rule.onNodeWithText("Staffel 1").performClick()
            waitFor("Folge 10")
            // Untertitel und andere Dateien erscheinen nicht als eigene Einträge
            assertTrue(has("4 Einträge"))
            assertFalse(has("Folge 2.en"))
            assertFalse(has("notizen"))
            assertTrue(has("Musik · 10 B"))
            shot("android-nas-ordner.png")

            // Abspielen: ganzer Ordner als Wiedergabeliste, Untertitel dazu (Deutsch aus Subs/ zuerst)
            rule.onNodeWithText("Folge 10").performClick()
            var got: Pair<List<com.hexotronic.fluxplayer.data.MediaEntry>, Int>? = null
            rule.waitUntil(20000) { got = got ?: PlaylistHandoff.take(); got != null }
            val (entries, index) = got!!
            assertEquals(1, index)
            assertEquals(listOf("Folge 2", "Folge 10", "Titelmusik"), entries.map { it.title })
            assertEquals("nas://${e.id}/Serien/Serie %231/Staffel 1/Folge 2.mkv", entries[0].uri)
            assertEquals(listOf("Deutsch · SRT", "Englisch · SRT"), entries[0].subtitles.map { it.label })
            assertEquals(listOf("Deutsch", "Englisch"), entries[0].subtitles.map { it.lang })
            assertTrue(entries[1].subtitles.isEmpty())

            // Anmeldung ändern: Passwort bleibt, neuer Name
            rule.onNodeWithContentDescription("Mehr").performClick()
            rule.onNodeWithText("Anmeldung ändern").performClick()
            waitFor("Anmeldung für „DXP4800PLUS-1A2B“ ändern")
            assertTrue(has("gespeicherte Passwort zu behalten"))
            field("Anzeigename (optional)").performTextClearance()
            field("Anzeigename (optional)").performTextInput("Wohnzimmer-NAS")
            rule.onNodeWithText("Speichern").performClick()
            rule.waitUntil(20000) { m.entries().firstOrNull()?.name == "Wohnzimmer-NAS" }
            waitFor("Wohnzimmer-NAS")
            assertTrue(m.hasPassword(e.id))

            // Entfernen mit Rückfrage → zurück im Netzwerk-Tab
            rule.onNodeWithContentDescription("Mehr").performClick()
            rule.onNodeWithText("NAS entfernen").performClick()
            waitFor("„Wohnzimmer-NAS“ entfernen?")
            rule.onNodeWithText("Entfernen").performClick()
            waitFor("NAS hinzufügen")
            assertTrue(m.entries().isEmpty())
            assertFalse(m.hasPassword(e.id))
        } finally { fake.close() }
    }

    @Test
    fun formularAdressen() {
        // WebDAV mit Unterpfad bleibt beim Bearbeiten erhalten
        val dav = NasForm.edit(NasEntry(id = "n1", proto = "webdav", url = "https://nas.example:5006/dav/", user = "max", trust = NasTrust("AA", "pem")), true)
        assertEquals("https://nas.example:5006/dav/", dav.toEntry().url)
        assertEquals("AA", dav.toEntry().trust!!.fingerprint)
        val plain = NasForm.edit(NasEntry(id = "n2", proto = "webdav", url = "http://1.2.3.4:5005/", user = "max"), false)
        assertEquals("1.2.3.4", plain.host); assertEquals("5005", plain.port); assertFalse(plain.https)
        assertEquals("http://1.2.3.4:5005/", plain.toEntry().url)
        assertEquals("https://nas.local:5006/", NasForm(proto = "webdav", host = "nas.local").toEntry().url)
        // SMB: Gast, Standard-Port leer, eigener Port bleibt
        val guest = NasForm.edit(NasEntry(id = "n3", host = "192.168.1.20", port = 445), false)
        assertTrue(guest.guest); assertEquals("", guest.port); assertEquals(445, guest.toEntry().port); assertEquals("", guest.toEntry().user)
        assertEquals(1445, NasForm.edit(NasEntry(id = "n4", host = "nas", port = 1445, user = "max"), true).toEntry().port)
    }

    @Test
    fun webdavZertifikatBestaetigen() {
        val s = NasFixtures.webdav("--https")
        NasFixtures.put(s.root, "Filme/Urlaub.mp4", ByteArray(100) { 1 })
        val m = manager()
        rule.setContent { FluxTheme { Surface(color = MaterialTheme.colorScheme.background) { NetworkScreen() } } }
        rule.onNodeWithText("NAS hinzufügen").performScrollTo().performClick()
        waitFor("NAS einrichten")
        rule.onNodeWithText("WebDAV – unterwegs").performClick()
        field("Adresse").performTextInput("127.0.0.1")
        field("Port").performTextInput(s.port.toString())
        field("Benutzer").performTextInput(s.user)
        field("Passwort").performTextInput(s.pass)
        rule.onNodeWithText("Verbinden").performClick()
        waitFor("Das NAS verwendet ein eigenes Zertifikat")
        assertTrue(m.entries().isEmpty())
        rule.onNodeWithText("Vertrauen und verbinden").performScrollTo()
        shot("android-nas-zertifikat.png")
        rule.onNodeWithText("Vertrauen und verbinden").performScrollTo().performClick()
        waitFor("Filme")
        val e = m.entries().single()
        assertTrue(e.isDav)
        assertEquals("https://127.0.0.1:${s.port}/", e.url)
        assertTrue(e.trust!!.fingerprint.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
        rule.onNodeWithText("Filme").performClick()
        waitFor("Urlaub")
        assertTrue(has("MP4 · 100 B"))
    }
}
