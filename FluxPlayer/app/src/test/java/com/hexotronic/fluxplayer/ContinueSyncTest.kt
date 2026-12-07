package com.hexotronic.fluxplayer

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.lan.ContinueSync
import com.hexotronic.fluxplayer.lan.LanDevice
import com.hexotronic.fluxplayer.lan.LanManager
import com.hexotronic.fluxplayer.lan.PairingStore
import com.hexotronic.fluxplayer.ui.home.ContinueRow
import com.hexotronic.fluxplayer.ui.home.RemoteCard
import com.hexotronic.fluxplayer.ui.theme.FluxTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** „Weiterschauen“ zwischen Handy und PC: gleiche Regeln wie am PC (gemeinsame Testfälle), Verlauf, Angebote */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContinueSyncTest {
    @get:Rule val rule = createComposeRule()

    private val fixture: JSONObject by lazy {
        val f = listOf(File("../desktop/test/fixtures/continue-sync.json"), File("desktop/test/fixtures/continue-sync.json")).first { it.exists() }
        JSONObject(f.readText())
    }

    private fun JSONObject.nullableString(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null

    @Test
    fun schluesselUndAdressenWieAmPc() {
        val keys = fixture.getJSONArray("syncKey")
        for (i in 0 until keys.length()) {
            val c = keys.getJSONObject(i)
            assertEquals(c.toString(), c.getString("key"), ContinueSync.syncKey(c.getString("src"), c.getString("title")))
        }
        val urls = fixture.getJSONArray("sharableUrl")
        for (i in 0 until urls.length()) {
            val c = urls.getJSONObject(i)
            assertEquals(c.getString("src"), c.nullableString("url"), ContinueSync.sharableUrl(c.getString("src")))
        }
        assertEquals("Urlaub_2025", ContinueSync.displayTitle("Urlaub_2025.mp4"))
        assertEquals("Ohne Endung", ContinueSync.displayTitle(" Ohne Endung "))
        assertTrue(keys.length() >= 14)
    }

    @Test
    fun abgleichsplanWieAmPc() {
        val cases = fixture.getJSONArray("plan")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val local = c.getJSONArray("local").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map {
                    ContinueSync.Local(it.getString("key"), it.getString("src"), it.getLong("position"), it.getLong("duration"), it.getLong("updated"), it.optBoolean("done"))
                }
            }
            val remote = ContinueSync.parseItems(c.getJSONArray("remote"))
            val plan = ContinueSync.plan(local, remote)
            val wantUpdates = c.getJSONArray("updates").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map {
                    ContinueSync.Update(it.getString("src"), it.getLong("position"), it.getLong("duration"), it.getLong("updated"), it.getBoolean("done"))
                }
            }
            assertEquals(c.getString("name"), wantUpdates, plan.updates)
            val wantExtras = ContinueSync.parseItems(c.getJSONArray("extras"))
            assertEquals(c.getString("name"), wantExtras, plan.extras)
        }
        assertTrue(cases.length() >= 5)
        // JSON hin und zurück
        val item = ContinueSync.Item("a b", "A.B.mkv", 61_000, 90_000, 1_765_000_000_000, media = "v3")
        assertEquals(item, ContinueSync.Item.fromJson(JSONObject(item.toJson().toString())))
        assertFalse(item.toJson().has("url"))
        assertFalse(item.toJson().has("done"))
    }

    @Test
    fun eintraegeAusDemVerlauf() {
        val now = 1_765_000_000_000L
        val history = listOf(
            HistoryEntry("content://media/external/video/media/12", "Serie.S01E02.mkv", 600_000, 1_500_000, now),
            HistoryEntry("content://media/external/video/media/13", "Serie.S01E01.mkv", 1_499_000, 1_500_000, now - 1000, watched = true),
            HistoryEntry("https://cdn.example.com/clip.mp4", "Clip", 30_000, 0, now - 2000),
            HistoryEntry("http://192.168.1.5:47821/media/abc?t=x", "Vom PC", 90_000, 0, now - 3000, syncKey = "film vom pc", peer = "pc-1", media = "abc"),
            HistoryEntry("content://media/external/video/media/14", "kurz.mp4", 3_000, 60_000, now - 4000),
            HistoryEntry("file:///sdcard/Download/Doku.mkv", "Doku", 120_000, 3_000_000, now - 5000)
        )
        val items = ContinueSync.localItems(history) { uri -> Regex("/video/media/(\\d+)$").find(uri)?.let { "v" + it.groupValues[1] } }
        assertEquals(listOf("serie s01e02", "serie s01e01", "clip", "film vom pc", "doku"), items.map { it.key })
        assertEquals("v12", items[0].media)
        assertEquals(600_000L, items[0].position)
        assertTrue(items[1].done)
        assertEquals(0L, items[1].position)
        assertNull(items[1].media)
        assertEquals("https://cdn.example.com/clip.mp4", items[2].url)
        // Video vom PC: Schlüssel von dort, keine Adresse (die /media-Adresse gilt nur für dieses Handy)
        assertNull(items[3].url)
        assertNull(items[3].media)
        assertNull(items[4].media)
        assertNull(items[4].url)
        // höchstens 20
        val many = (1..30).map { HistoryEntry("content://media/external/video/media/$it", "f$it.mp4", 10_000, 60_000, now - it) }
        assertEquals(20, ContinueSync.localItems(many) { null }.size)
    }

    @Test
    fun verlaufUebernimmtStandVomAnderenGeraet() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = HistoryStore(ctx)
        store.clear()
        store.save("content://media/external/video/media/1", "Alt.mp4", 50_000, 100_000)
        store.save("content://media/external/video/media/2", "Neu.mp4", 20_000, 100_000)
        // Stand vom PC: Zeitpunkt von dort, Reihenfolge nach Zeitpunkt
        store.applySync("content://media/external/video/media/2", "x", 80_000, 0, 1000L, false)
        val all = store.all()
        assertEquals(listOf("content://media/external/video/media/1", "content://media/external/video/media/2"), all.map { it.uri })
        assertEquals(80_000L, all[1].position)
        assertEquals(100_000L, all[1].duration)
        assertEquals(1000L, all[1].lastPlayed)
        assertEquals("Neu.mp4", all[1].title)
        // fertig gesehen
        store.applySync("content://media/external/video/media/1", "Alt.mp4", 0, 100_000, 2000L, true)
        assertTrue(store.get("content://media/external/video/media/1")!!.watched)
        // Video vom PC: Schlüssel/Gerät bleiben beim normalen Speichern erhalten; neue Adresse übernimmt alles
        store.applySync("http://10.0.0.2:47821/media/abc?t=1", "Film", 60_000, 900_000, 3000L, false, "film", "pc-1", "abc")
        store.save("http://10.0.0.2:47821/media/abc?t=1", "Film", 65_000, 900_000)
        store.rename("http://10.0.0.2:47821/media/abc?t=1", "http://10.0.0.9:47821/media/abc?t=1")
        val e = store.get("http://10.0.0.9:47821/media/abc?t=1")!!
        assertEquals(65_000L, e.position)
        assertEquals("film", e.syncKey)
        assertEquals("pc-1", e.peer)
        assertEquals("abc", e.media)
        assertTrue(e.remote)
        assertNull(store.get("http://10.0.0.2:47821/media/abc?t=1"))
        store.clear()
    }

    @Test
    fun abgleichAmHandyUndAngebotAbspielen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        LanManager.init(app)
        val ctx = LanManager.appContext
        val prefs = Prefs(ctx)
        prefs.continueDismissed = emptyMap()
        val history = HistoryStore(ctx)
        history.clear()
        // am Handy bis 2:00 gesehen, am PC (neuer) bis 10:00
        history.save("content://media/external/video/media/5", "Serie.S01E02.mkv", 120_000, 1_500_000)
        val before = history.get("content://media/external/video/media/5")!!.lastPlayed
        val pc = LanDevice("pc-1", "Büro-PC", "windows", "127.0.0.1", 47821, true, true)
        LanManager.store.setPeer(PairingStore.Paired("pc-1", "Büro-PC", "windows", "0123456789abcdef", "127.0.0.1", 47821))
        val items = listOf(
            ContinueSync.Item("serie s01e02", "Serie.S01E02", 600_000, 1_500_000, before + 60_000),
            ContinueSync.Item("film", "Film.mkv", 300_000, 5_400_000, before + 30_000, media = "f00d"),
            ContinueSync.Item("nur am pc", "Nur am PC", 300_000, 5_400_000, before + 40_000)
        )
        assertTrue(LanManager.applyContinue(listOf(pc to items)))
        val h = history.get("content://media/external/video/media/5")!!
        assertEquals(600_000L, h.position)
        assertEquals(before + 60_000, h.lastPlayed)
        assertEquals(listOf("film"), LanManager.remoteContinue.map { it.item.key })
        // gleicher Stand noch einmal: nichts ändert sich
        assertFalse(LanManager.applyContinue(listOf(pc to items)))

        // „Hier nicht mehr anbieten“, bis dort weitergeschaut wird
        LanManager.dismissRemote(LanManager.remoteContinue.single())
        assertTrue(LanManager.remoteContinue.isEmpty())
        LanManager.applyContinue(listOf(pc to items))
        assertTrue(LanManager.remoteContinue.isEmpty())
        val later = items.map { if (it.key == "film") it.copy(position = 400_000, updated = it.updated + 10_000) else it }
        LanManager.applyContinue(listOf(pc to later))
        val offer = LanManager.remoteContinue.single()

        // abspielen: Verlauf mit Position/Zeitpunkt von dort, Schlüssel und Gerät; Player startet an der Stelle
        LanManager.playRemote(app, offer)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        val url = started.getStringExtra("flux.url")!!
        assertTrue(url, url.startsWith("http://127.0.0.1:47821/media/f00d?t="))
        assertEquals("Film", started.getStringExtra("flux.title"))
        assertEquals(400_000L, started.getLongExtra("flux.start", 0))
        val e = history.get(url)!!
        assertEquals("film", e.syncKey)
        assertEquals("pc-1", e.peer)
        assertEquals("f00d", e.media)
        assertEquals(400_000L, e.position)
        assertTrue(LanManager.remoteContinue.isEmpty())
        // nächster Abgleich: jetzt ein eigener Eintrag (kein Angebot mehr), PC bekommt ihn mit dem Schlüssel von dort
        LanManager.applyContinue(listOf(pc to later))
        assertTrue(LanManager.remoteContinue.isEmpty())
        val mine = ContinueSync.localItems(history.all()) { null }.first { it.key == "film" }
        assertNull(mine.url)
        // Gerät hat eine neue Adresse: Verlauf zieht mit
        LanManager.store.setPeer(PairingStore.Paired("pc-1", "Büro-PC", "windows", "0123456789abcdef", "127.0.0.2", 47821))
        val fresh = LanManager.refreshRemoteUrl(url, "pc-1", "f00d")
        assertTrue(fresh.startsWith("http://127.0.0.2:47821/media/f00d"))
        assertEquals(400_000L, history.get(fresh)!!.position)
        LanManager.store.removePeer("pc-1")
        history.clear()
        prefs.continueDismissed = emptyMap()
    }

    @Test
    fun weiterschauenZeigtKartenVomPc() {
        val now = System.currentTimeMillis()
        val cards = listOf(
            RemoteCard("Film", "Büro-PC", "windows", 300_000, 5_400_000, now, offer = LanManager.RemoteContinue("pc-1", "Büro-PC", "windows",
                ContinueSync.Item("film", "Film.mkv", 300_000, 5_400_000, now, media = "f00d"))),
            RemoteCard("Folge 3", "Pixel", "android", 60_000, 0, now - 1000, entry = HistoryEntry("http://x/media/1?t=1", "Folge 3", 60_000, 0, now - 1000, peer = "p", media = "1"))
        )
        rule.setContent { FluxTheme { ContinueRow(emptyList(), onRemove = {}, remote = cards) } }
        rule.onNodeWithText("Weiterschauen").assertIsDisplayed()
        rule.onNodeWithText("Film").assertIsDisplayed()
        rule.onNodeWithText("Vom PC · Büro-PC · Noch 1 Std. 25 Min.").assertIsDisplayed()
        rule.onNodeWithText("Vom Handy · Pixel · Bei 01:00").assertIsDisplayed()
    }
}
