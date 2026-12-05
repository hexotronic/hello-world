package com.hexotronic.fluxplayer

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import com.hexotronic.fluxplayer.nas.KeystoreSecrets
import com.hexotronic.fluxplayer.nas.NasCertException
import com.hexotronic.fluxplayer.nas.NasDataSource
import com.hexotronic.fluxplayer.nas.NasDiscovery
import com.hexotronic.fluxplayer.nas.NasEntry
import com.hexotronic.fluxplayer.nas.NasException
import com.hexotronic.fluxplayer.nas.NasManager
import com.hexotronic.fluxplayer.nas.NasMediaDataSource
import com.hexotronic.fluxplayer.nas.NasTrust
import com.hexotronic.fluxplayer.nas.NasWebDavClient
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Random
import kotlin.concurrent.thread

/** NAS auf dem Handy: Adressen wie am PC, Speicher, WebDAV (Digest, Zertifikat), Verwaltung + Datenquelle gegen Samba, Suche. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NasManagerTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun manager(): NasManager {
        val sp = ctx.getSharedPreferences("nas_test_" + System.nanoTime(), Context.MODE_PRIVATE)
        return NasManager(sp, KeystoreSecrets(ctx.getSharedPreferences("nas_keys_" + System.nanoTime(), Context.MODE_PRIVATE)))
    }

    private val made = ArrayList<NasManager>()
    @After fun closeManagers() { made.forEach { it.close() }; made.clear() }

    companion object {
        @JvmStatic @AfterClass fun stop() = NasFixtures.stopAll()
    }

    // ------------------------------------------------------------------ Adressen, Namen, Speicher
    @Test
    fun nasAddresses_matchDesktop() {
        // gleiche Kodierung wie nasSrc() im Renderer und makeSrc() in desktop/src/main/nas/index.js
        val src = NasManager.makeSrc("n1", listOf("Öffentlich", "Filme 50% #1", "a/b?.mkv"))
        assertEquals("nas://n1/Öffentlich/Filme 50%25 %231/a%2Fb%3F.mkv", src)
        assertEquals("n1" to listOf("Öffentlich", "Filme 50% #1", "a/b?.mkv"), NasManager.parseSrc(src))
        assertEquals("a/b?", NasManager.titleOf(src))
        assertEquals("100%zz", NasManager.dec("100%zz")) // ungültig → unverändert (wie am PC)
        try { NasManager.parseSrc("nas://n1/a/../b"); fail() } catch (e: NasException) { assertEquals("EINVAL", e.code) }
        assertTrue(NasManager.isNas("NAS://x/y")); assertFalse(NasManager.isNas("http://x"))
        // Android-Uri behält die Adresse unverändert
        assertEquals(src, Uri.parse(src).toString())
        assertEquals("nas", Uri.parse(src).scheme)
    }

    @Test
    fun normalize_subtitleLabels_sorting() {
        val n = NasManager.normalize(NasEntry(host = "\\\\192.168.1.20\\Filme", user = " max "))
        assertEquals("192.168.1.20", n.host); assertEquals(445, n.port); assertEquals("max", n.user); assertEquals("192.168.1.20", n.name)
        assertEquals(1445, NasManager.normalize(NasEntry(host = "smb://nas.local:1445/")).port)
        val d = NasManager.normalize(NasEntry(proto = "webdav", host = "dxp4800.local"))
        assertEquals("https://dxp4800.local:5006/", d.url)
        assertEquals("http://1.2.3.4:5005/dav/", NasManager.normalize(NasEntry(proto = "webdav", url = "http://1.2.3.4:5005/dav/")).url)
        try { NasManager.normalize(NasEntry(host = " ")); fail() } catch (e: NasException) { assertEquals("EINVAL", e.code) }

        assertEquals(Triple("Deutsch", false, "Deutsch · SRT"), NasManager.subtitleLabel("Film", "Film.de.srt"))
        assertEquals(Triple("Englisch", true, "Englisch (erzwungen) · ASS"), NasManager.subtitleLabel("Film", "Film.English.forced.ass"))
        assertEquals(Triple("", false, "Film · SRT"), NasManager.subtitleLabel("Film", "Film.srt")) // wie am PC

        assertEquals(listOf("Ärger", "Folge 1", "Folge 2", "Folge 10"), listOf("Folge 10", "Ärger", "Folge 2", "Folge 1").sortedWith(NasManager.natural))
        assertFalse(NasManager.visible(com.hexotronic.fluxplayer.nas.NasItem("#recycle", true)))
        assertFalse(NasManager.visible(com.hexotronic.fluxplayer.nas.NasItem("@eaDir", true)))
        assertTrue(NasManager.visible(com.hexotronic.fluxplayer.nas.NasItem("Filme", true)))
    }

    @Test
    fun passwords_encrypted() {
        val sp = ctx.getSharedPreferences("keys_enc", Context.MODE_PRIVATE)
        val s = KeystoreSecrets(sp)
        s.set("n1", "Geheim-Ü!")
        assertEquals("Geheim-Ü!", s.get("n1"))
        assertFalse(sp.all.values.any { it.toString().contains("Geheim") })
        assertEquals("Geheim-Ü!", KeystoreSecrets(sp).get("n1")) // nach Neustart
        s.set("n1", null)
        assertNull(s.get("n1"))
    }

    // ------------------------------------------------------------------ WebDAV
    private fun davFiles(root: java.io.File): ByteArray {
        val data = ByteArray(2_345_678).also { Random(5).nextBytes(it) }
        NasFixtures.put(root, "Filme/Serie #1 (50%)/Folge 1.mkv", data)
        NasFixtures.put(root, "Filme/Serie #1 (50%)/Folge 1.de.srt", "1\n00:00:01,000 --> 00:00:02,000\nHallo\n".toByteArray())
        NasFixtures.put(root, "Filme/Ärger & Co.mp4", ByteArray(100) { 1 })
        NasFixtures.put(root, "Filme/.hidden", ByteArray(1))
        NasFixtures.mkdir(root, "#recycle")
        return data
    }

    @Test
    fun webdav_digest_list_ranges() {
        val s = NasFixtures.webdav()
        val data = davFiles(s.root)
        NasWebDavClient(s.url, s.user, s.pass).use { c ->
            assertEquals(listOf("#recycle", "Filme"), c.list().map { it.name }.sorted())
            val f = c.list(listOf("Filme"))
            assertTrue(f.any { it.name == "Serie #1 (50%)" && it.dir })
            assertTrue(f.first { it.name == ".hidden" }.hidden)
            assertEquals(100L, f.first { it.name == "Ärger & Co.mp4" }.size)
            val segs = listOf("Filme", "Serie #1 (50%)", "Folge 1.mkv")
            assertEquals(data.size.toLong(), c.stat(segs).size)
            assertTrue(c.stat(segs).mtime > 1_600_000_000_000L)
            val (st, total) = c.get(segs, 1_000_000)
            assertEquals(data.size.toLong(), total)
            val b = st.use { it.readNBytes(5000) }
            assertArrayEquals(data.copyOfRange(1_000_000, 1_005_000), b)
            assertTrue(String(c.readAll(listOf("Filme", "Serie #1 (50%)", "Folge 1.de.srt"))).contains("Hallo"))
            try { c.list(listOf("gibt es nicht")); fail() } catch (e: NasException) { assertEquals("ENOENT", e.code) }
        }
        try { NasWebDavClient(s.url, s.user, "falsch").use { it.list() }; fail() } catch (e: NasException) { assertEquals("EAUTH", e.code); assertEquals("Benutzername oder Passwort falsch", e.message) }
        try { NasWebDavClient(s.url).use { it.list() }; fail() } catch (e: NasException) { assertEquals("EAUTH", e.code); assertTrue(e.message!!.startsWith("Anmeldung nötig")) }
    }

    @Test
    fun webdav_basic_only() {
        val s = NasFixtures.webdav("--no-digest")
        davFiles(s.root)
        NasWebDavClient(s.url, s.user, s.pass).use { c -> assertTrue(c.list().any { it.name == "Filme" }) }
    }

    @Test
    fun webdav_https_certificate_prompt_trust_and_change() {
        val s = NasFixtures.webdav("--https")
        davFiles(s.root)
        // 1. eigenes Zertifikat → Rückfrage mit Fingerabdruck
        val cert = try { NasWebDavClient(s.url, s.user, s.pass).use { it.list() }; fail(); null } catch (e: NasCertException) {
            assertEquals("CERT_UNTRUSTED", e.code); e.cert
        }!!
        assertEquals("UGREEN-NAS", cert.subject)
        assertTrue(cert.fingerprint.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
        assertTrue(cert.pem.startsWith("-----BEGIN CERTIFICATE-----"))
        // 2. vertraut → klappt (auch wenn der Name nicht zur IP passt)
        NasWebDavClient(s.url, s.user, s.pass, NasTrust(cert.fingerprint, cert.pem)).use { c -> assertTrue(c.list().any { it.name == "Filme" }) }
        // 3. anderes Zertifikat (NAS neu eingerichtet / Angriff) → Warnung „geändert“
        val other = NasFixtures.webdav("--https")
        try {
            NasWebDavClient(other.url, other.user, other.pass, NasTrust(cert.fingerprint, cert.pem)).use { it.list() }; fail()
        } catch (e: NasCertException) {
            assertEquals("CERT_CHANGED", e.code)
            assertNotEquals(cert.fingerprint, e.cert!!.fingerprint)
        }
    }

    // ------------------------------------------------------------------ Verwaltung + Datenquelle gegen Samba
    private fun sambaFiles(root: java.io.File): ByteArray {
        val data = ByteArray(5_432_100).also { Random(9).nextBytes(it) }
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/Folge 10.mkv", ByteArray(1000) { 2 })
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/Folge 2.mkv", data)
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/Folge 2.en.srt", "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray())
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/Subs/Folge 2/3_German.srt", "1\n00:00:01,000 --> 00:00:02,000\nHallo\n".toByteArray())
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/Musik.flac", ByteArray(10))
        NasFixtures.put(root, "serien/Serie #1/Staffel 1/notizen.txt", ByteArray(10))
        NasFixtures.mkdir(root, "serien/@eaDir")
        NasFixtures.mkdir(root, "serien/#recycle")
        return data
    }

    @Test
    fun manager_add_browse_subtitles_play_remove() {
        val s = NasFixtures.samba()
        val data = sambaFiles(s.root)
        val m = manager().also { made.add(it) }
        val input = NasEntry(host = "127.0.0.1", port = s.port, user = s.user, name = "DXP4800 Plus", ugreen = true, model = "DXP4800 Plus")
        try { m.add(input, "falsch"); fail() } catch (e: NasException) { assertEquals("SMB_c000006d", e.code) }
        assertTrue(m.entries().isEmpty())
        val (e, roots) = m.add(input, s.pass)
        assertEquals(listOf("Filme", "Serien", "Öffentlich"), roots.map { it.name }.sorted())
        assertEquals(32, e.serverGuid.length)
        assertTrue(m.hasPassword(e.id))
        assertTrue(e.ugreen)

        // Freigaben → Ordner → Dateien (natürlich sortiert, Systemordner versteckt, nur Medien + Untertitel)
        val top = m.list(e.id)
        assertTrue(top.share)
        assertEquals(listOf("Filme", "Öffentlich", "Serien"), top.folders.map { it.name })
        val serien = m.list(e.id, listOf("Serien"))
        assertEquals(listOf("Serie #1"), serien.folders.map { it.name })
        assertEquals(2, serien.hidden)
        val st1 = m.list(e.id, listOf("Serien", "Serie #1", "Staffel 1"))
        assertEquals(listOf("Subs"), st1.folders.map { it.name })
        assertEquals(listOf("Folge 2.en.srt", "Folge 2.mkv", "Folge 10.mkv", "Musik.flac"), st1.files.map { it.name })
        assertEquals(listOf("sub", "video", "video", "audio"), st1.files.map { it.kind })
        val ep2 = st1.files.first { it.name == "Folge 2.mkv" }.src
        assertEquals("nas://${e.id}/Serien/Serie %231/Staffel 1/Folge 2.mkv", ep2)

        // Untertitel: Deutsch (aus Subs/<Folge>/) zuerst, dann Englisch
        val subs = m.subtitlesFor(ep2)
        assertEquals(listOf("3_German.srt", "Folge 2.en.srt"), subs.map { it.name })
        assertEquals(listOf("Deutsch", "Englisch"), subs.map { it.lang })
        assertTrue(String(m.readFile(subs[0].src)).contains("Hallo"))
        assertEquals(listOf("Folge 2.mkv", "Folge 10.mkv", "Musik.flac"), m.siblings(ep2).map { it.name })
        assertEquals(data.size.toLong(), m.stat(ep2).size)

        // Player-Datenquelle: ganze Datei, dann Spulen mitten hinein
        val ds = NasDataSource(m)
        assertEquals(data.size.toLong(), ds.open(DataSpec(Uri.parse(ep2))))
        val all = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        while (true) { val n = ds.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; all.write(buf, 0, n) }
        ds.close()
        assertArrayEquals(data, all.toByteArray())
        assertEquals(1000L, ds.open(DataSpec.Builder().setUri(Uri.parse(ep2)).setPosition(3_000_000).setLength(1000).build()))
        val part = ByteArray(1000); var got = 0
        while (got < 1000) { val n = ds.read(part, got, 1000 - got); if (n < 0) break; got += n }
        ds.close()
        assertArrayEquals(data.copyOfRange(3_000_000, 3_001_000), part)
        // MediaExtractor-Anbindung (Ausschnitt speichern)
        NasMediaDataSource(m.open(ep2)).use { md ->
            assertEquals(data.size.toLong(), md.size)
            val b = ByteArray(4096)
            assertEquals(4096, md.readAt(4_000_000, b, 0, 4096))
            assertArrayEquals(data.copyOfRange(4_000_000, 4_004_096), b)
            assertEquals(-1, md.readAt(data.size.toLong(), b, 0, 10))
        }
        // „An Gerät senden“: Strom ab Stelle
        m.inputStream(ep2, 5_000_000).use { assertArrayEquals(data.copyOfRange(5_000_000, 5_000_100), it.readNBytes(100)) }
        // fehlende Datei → verständliche Meldung, Player-Fehlercode „Datei nicht gefunden“
        try { NasDataSource(m).open(DataSpec(Uri.parse("nas://${e.id}/Serien/weg.mkv"))); fail() } catch (x: androidx.media3.datasource.DataSourceException) {
            assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, x.reason)
            assertEquals("Datei oder Ordner nicht gefunden", x.message)
        }

        // Bearbeiten ohne neues Passwort behält das alte; Entfernen löscht es
        val (e2, _) = m.add(e.copy(name = "Wohnzimmer-NAS"), null)
        assertEquals("Wohnzimmer-NAS", e2.name)
        assertEquals(1, m.list(e.id).folders.count { it.name == "Filme" })
        m.remove(e.id)
        assertTrue(m.entries().isEmpty())
        assertFalse(m.hasPassword(e.id))
    }

    @Test
    fun manager_guest_and_relocate_after_ip_change() {
        val s = NasFixtures.samba()
        NasFixtures.put(s.root, "public/Trailer.mp4", ByteArray(5000) { 3 })
        val m = manager().also { made.add(it) }
        val (g, roots) = m.add(NasEntry(host = "127.0.0.1", port = s.port), "")
        assertTrue(g.guest)
        assertTrue(roots.any { it.name == "Öffentlich" })
        assertEquals(listOf("Trailer.mp4"), m.list(g.id, listOf("Öffentlich")).files.map { it.name })
        assertFalse(m.hasPassword(g.id))

        // NAS hat eine neue IP bekommen: gespeichert ist eine Adresse ohne Server → über die GUID wiederfinden
        m.discoverOptions = NasDiscovery.Options(scan = false, extra = listOf("127.0.0.1"), mdnsTargets = listOf(InetSocketAddress("127.0.0.1", 9)), skipUgos = true, webdavHttp = 0, webdavHttps = 0)
        m.update(g.id) { it.copy(host = "127.0.0.2") }
        assertEquals(listOf("Trailer.mp4"), m.list(g.id, listOf("Öffentlich")).files.map { it.name })
        assertEquals("127.0.0.1", m.entry(g.id).host)
    }

    // ------------------------------------------------------------------ Suche
    private fun dnsName(out: ByteArrayOutputStream, n: String) { for (p in n.split('.')) { val b = p.toByteArray(); out.write(b.size); out.write(b) }; out.write(0) }
    private fun rr(out: ByteArrayOutputStream, name: String, type: Int, data: ByteArray) {
        dnsName(out, name); out.write(0); out.write(type); out.write(0x80); out.write(1); out.write(byteArrayOf(0, 0, 0, 120))
        out.write(data.size shr 8); out.write(data.size and 255); out.write(data)
    }
    private fun mdnsAnswer(id: ByteArray, smbPort: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id); out.write(byteArrayOf(0x84.toByte(), 0, 0, 0, 0, 4, 0, 0, 0, 0))
        val inst = "DXP4800PLUS-1A2B._smb._tcp.local"
        rr(out, "_smb._tcp.local", 12, ByteArrayOutputStream().also { dnsName(it, inst) }.toByteArray())
        rr(out, inst, 33, ByteArrayOutputStream().also { it.write(byteArrayOf(0, 0, 0, 0, (smbPort shr 8).toByte(), smbPort.toByte())); dnsName(it, "dxp4800plus-1a2b.local") }.toByteArray())
        rr(out, "dxp4800plus-1a2b.local", 1, byteArrayOf(127, 0, 0, 1))
        val txt = "model=DXP4800 Plus".toByteArray()
        rr(out, inst, 16, byteArrayOf(txt.size.toByte()) + txt)
        return out.toByteArray()
    }

    @Test
    fun discovery_mdns_ugos_smbName() {
        val s = NasFixtures.samba()
        // falsches mDNS-Gerät antwortet wie ein UGREEN-NAS (Legacy-Unicast)
        val udp = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            val b = ByteArray(1500)
            runCatching { while (true) { val p = DatagramPacket(b, b.size); udp.receive(p); val a = mdnsAnswer(b.copyOf(2), s.port); udp.send(DatagramPacket(a, a.size, p.socketAddress)) } }
        }
        // falsche UGOS-Weboberfläche
        val web = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val c = web.accept()
                    thread(isDaemon = true) {
                        runCatching {
                            c.use { sock ->
                                val r = sock.getInputStream().bufferedReader()
                                while (r.readLine()?.isNotEmpty() == true) { }
                                val body = "<html><head><title>UGOS Pro</title></head><body>UGREEN NASync DXP4800 Plus</body></html>"
                                sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                            }
                        }
                    }
                }
            }
        }
        try {
            val recs = NasDiscovery.mdns(800, listOf(InetSocketAddress("127.0.0.1", udp.localPort)))
            val devs = NasDiscovery.devicesFromRecords(recs)
            assertEquals(1, devs.size)
            assertEquals("DXP4800PLUS-1A2B", devs[0].name); assertEquals("127.0.0.1", devs[0].address); assertEquals("DXP4800 Plus", devs[0].model)

            val ugos = NasDiscovery.ugosCheck("127.0.0.1", web.localPort, 0)
            assertEquals("DXP4800 Plus", ugos!!.second)

            val seen = ArrayList<String>()
            val found = NasDiscovery.discover(
                NasDiscovery.Options(timeoutMs = 800, mdnsTargets = listOf(InetSocketAddress("127.0.0.1", udp.localPort)), scan = false,
                    smbPort = s.port, ugosHttp = web.localPort, ugosHttps = 0, webdavHttp = 0, webdavHttps = 0)
            ) { synchronized(seen) { seen.add(it.address) } }
            assertEquals(1, found.size)
            val d = found[0]
            assertTrue(d.smb); assertTrue(d.ugreen)
            assertEquals("DXP4800PLUS-1A2B", d.name) // Name aus mDNS hat Vorrang
            assertEquals("DXP4800 Plus", d.model)
            assertEquals(32, d.serverGuid.length)
            assertTrue(d.web.endsWith(":${web.localPort}/"))
            assertTrue(seen.isNotEmpty())

            // ohne mDNS: Name aus der NTLM-Begrüßung
            val p = NasDiscovery.probe("127.0.0.1", NasDiscovery.Options(smbPort = s.port, skipUgos = true, webdavHttp = 0, webdavHttps = 0))
            assertEquals("UGREEN-TEST", p.name)
            assertTrue(p.smb); assertTrue(p.ugreen) // Name enthält „UGREEN“
        } finally { udp.close(); web.close() }
    }
}
