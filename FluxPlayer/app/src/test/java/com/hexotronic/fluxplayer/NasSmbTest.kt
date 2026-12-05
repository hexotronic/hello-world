package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.nas.FluxSecurityProvider
import com.hexotronic.fluxplayer.nas.NasCrypto
import com.hexotronic.fluxplayer.nas.NasException
import com.hexotronic.fluxplayer.nas.NasSmbClient
import com.hexotronic.fluxplayer.nas.SmbPeekProbe
import com.hexotronic.fluxplayer.nas.Srvsvc
import com.hierynomus.security.Cipher
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.util.Random
import java.util.concurrent.TimeUnit
import javax.crypto.spec.GCMParameterSpec

/** NAS über SMB: eigene Krypto gegen Normvektoren, smbj-Hülle gegen einen echten Samba-Server (wie UGOS). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NasSmbTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ Krypto
    @Test
    fun md4_rfc1320() {
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", NasCrypto.md4(ByteArray(0)).hex())
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", NasCrypto.md4("abc".toByteArray()).hex())
        assertEquals("d9130a8164549fe818874806e1c7014b", NasCrypto.md4("message digest".toByteArray()).hex())
        assertEquals("e33b4ddc9c38f2199c3e7b164fcc0536", NasCrypto.md4("12345678901234567890123456789012345678901234567890123456789012345678901234567890".toByteArray()).hex())
        // NT-Hash von „password“ (bekannter Wert)
        assertEquals("8846f7eaee8fb117ad06bdd830b7586c", NasCrypto.md4("password".toByteArray(Charsets.UTF_16LE)).hex())
        val d = FluxSecurityProvider().getDigest("MD4")
        d.update("mess".toByteArray()); d.update("age digest".toByteArray())
        assertEquals("d9130a8164549fe818874806e1c7014b", d.digest().hex())
    }

    @Test
    fun rc4_and_cmac_rfc4493() {
        val rc = FluxSecurityProvider().getCipher("RC4")
        rc.init(Cipher.CryptMode.ENCRYPT, "Key".toByteArray())
        val out = ByteArray(9)
        rc.update("Plaintext".toByteArray(), 0, 9, out, 0)
        assertEquals("bbf316e8d940af0ad3", out.hex())

        val key = hex("2b7e151628aed2a6abf7158809cf4f3c")
        val msg = hex("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e5130c81c46a35ce411e5fbc1191a0a52eff69f2445df4f9b17ad2b417be66c3710")
        assertEquals("bb1d6929e95937287fa37d129b756746", NasCrypto.cmac(key, ByteArray(0)).hex())
        assertEquals("070a16b46b4d4144f79bdd9dd04a287c", NasCrypto.cmac(key, msg.copyOf(16)).hex())
        assertEquals("dfa66747de9ae63030ca32611497c827", NasCrypto.cmac(key, msg.copyOf(40)).hex())
        assertEquals("51f0bebf7e3b9d92fc49741779363cfe", NasCrypto.cmac(key, msg).hex())
        // in krummen Stücken wie bei der SMB-Signatur, Mac wiederverwendbar
        val mac = FluxSecurityProvider().getMac("AesCmac")
        mac.init(key)
        for (round in 0 until 2) {
            var o = 0
            for (n in intArrayOf(1, 15, 3, 16, 17, 12)) { mac.update(msg, o, n); o += n }
            assertEquals("51f0bebf7e3b9d92fc49741779363cfe", mac.doFinal().hex())
        }
        // große Pakete: gleich wie am Stück
        val big = ByteArray(300_001) { (it * 31).toByte() }
        mac.update(big, 0, 100_000); mac.update(big, 100_000, 200_001)
        assertEquals(NasCrypto.cmac(key, big).hex(), mac.doFinal().hex())
    }

    @Test
    fun ccm_rfc3610_and_smb_layout() {
        // RFC 3610 Paket 1 (M = 8, 13-Byte-Nonce)
        val k = hex("c0c1c2c3c4c5c6c7c8c9cacbcccdcecf")
        val nonce = hex("00000003020100a0a1a2a3a4a5")
        val aad = hex("0001020304050607")
        val pt = hex("08090a0b0c0d0e0f101112131415161718191a1b1c1d1e")
        val ct = NasCrypto.ccmEncrypt(k, nonce, aad, pt, 8)
        assertEquals("588c979a61c663d2f066d0c2c0f989806d5f6b61dac38417e8d12cfdf926e0", ct.hex())
        assertArrayEquals(pt, NasCrypto.ccmDecrypt(k, nonce, aad, ct, 8))

        // SMB 3.0: 11-Byte-Nonce, 16-Byte-Tag, Vergleichswert aus Node (aes-128-ccm)
        val key = hex("000102030405060708090a0b0c0d0e0f")
        val n11 = hex("101112131415161718191a")
        val aad32 = hex("fd534d42" + "aa".repeat(28))
        val plain = ByteArray(77) { ((it * 7 + 3) and 255).toByte() }
        val want = "4f656cc3df9b7c9fb54ea033753dfbc2521259d1c04be74b41f23fc35a360736ea208542bc4462748351e8b3d0751f2b27a41a3a67812559c6aeafe2fbb707fd0a8d7d9c5a3f5c784be74db00104a022fd6f20d607d8a8a079d5836e34"
        val p = FluxSecurityProvider()
        val enc = p.getAEADBlockCipher("AES/CCM/NoPadding")
        enc.init(Cipher.CryptMode.ENCRYPT, key, GCMParameterSpec(128, n11))
        enc.updateAAD(aad32, 0, aad32.size)
        assertEquals(want, enc.doFinal(plain, 0, plain.size).hex())
        // Entschlüsseln wie smbj: update(Chiffretext) + doFinal(Signatur)
        val all = hex(want)
        val dec = p.getAEADBlockCipher("AES/CCM/NoPadding")
        dec.init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(128, n11))
        dec.updateAAD(aad32, 0, aad32.size)
        val a = dec.update(all, 0, 77)
        val b = dec.doFinal(all, 77, 16)
        assertArrayEquals(plain, a + b)
        // manipuliert → Fehler
        all[3] = (all[3].toInt() xor 1).toByte()
        dec.init(Cipher.CryptMode.DECRYPT, key, GCMParameterSpec(128, n11))
        dec.updateAAD(aad32, 0, aad32.size)
        try { dec.doFinal(all, 0, all.size); fail("Manipulation nicht erkannt") } catch (_: com.hierynomus.security.SecurityException) {}
    }

    @Test
    fun srvsvc_packets_match_desktop() {
        // gleiche Bytes wie desktop/src/main/nas/srvsvc.js
        assertEquals("c84f324b7016d30112785a47bf6ee188", Srvsvc.uuidBytes("4b324fc8-1670-01d3-1278-5a47bf6ee188").hex())
        val b = Srvsvc.bind(1)
        assertEquals(72, b.size)
        assertEquals("05000b0310000000480000000100000", b.hex().substring(0, 31))
        assertTrue(Srvsvc.complete(b))
        assertFalse(Srvsvc.complete(b.copyOf(40)))
        val e = Srvsvc.netShareEnum(2, "nas")
        assertEquals(0, e[2].toInt()) // REQUEST
        assertEquals(15, e[22].toInt()) // opnum
        val neg = SmbPeekProbe.negotiateMessage()
        assertEquals("4e544c4d5353500001000000158288e2", neg.hex().substring(0, 32))
    }

    // ------------------------------------------------------------------ gegen Samba
    private class Samba(val proc: Process, val port: Int, val root: File, val user: String, val pass: String) {
        fun stop() {
            runCatching { ProcessBuilder("kill", "-INT", proc.pid().toString()).start().waitFor(5, TimeUnit.SECONDS) }
            if (!proc.waitFor(8, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
    }

    companion object {
        private val running = ArrayList<Samba>()

        @JvmStatic
        @AfterClass
        fun stopAll() { running.forEach { it.stop() }; running.clear() }
    }

    private fun desktopDir(): File? = listOf(File("../desktop"), File("desktop"), File("FluxPlayer/desktop")).firstOrNull { File(it, "test/fixtures/samba.js").exists() }

    private fun startSamba(vararg args: String): Samba {
        val dir = desktopDir()
        val ok = dir != null && runCatching {
            ProcessBuilder("node", "--version").start().waitFor(10, TimeUnit.SECONDS) &&
                ProcessBuilder("smbd", "--version").start().waitFor() == 0 &&
                ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim() == "0"
        }.getOrDefault(false)
        assumeTrue("Samba/Node/Root nicht vorhanden", ok)
        val proc = ProcessBuilder(listOf("node", "test/fixtures/samba.js") + args).directory(dir).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val line = BufferedReader(InputStreamReader(proc.inputStream)).readLine() ?: error("Samba startet nicht")
        val j = JSONObject(line)
        return Samba(proc, j.getInt("port"), File(j.getString("root")), j.getString("user"), j.getString("pass")).also { running.add(it) }
    }

    /** Dateien über Node anlegen: die Test-JVM läuft evtl. ohne UTF-8-Locale und würde Umlaute in Namen zerstören */
    private fun put(s: Samba, rel: String, data: ByteArray) {
        val tmp = File.createTempFile("nas", ".bin").apply { writeBytes(data) }
        val esc = (s.root.path + "/" + rel).map { if (it.code < 128 && it != '"' && it != '\\') it.toString() else "\\u%04x".format(it.code) }.joinToString("")
        val js = "const fs=require('fs'),p=require('path');const t=\"$esc\";fs.mkdirSync(p.dirname(t),{recursive:true});fs.copyFileSync(process.argv[1],t);fs.chmodSync(t,0o644);"
        assertEquals(0, ProcessBuilder("node", "-e", js, tmp.path).redirectErrorStream(true).start().waitFor())
        tmp.delete()
    }

    private fun fill(s: Samba): ByteArray {
        val data = ByteArray(3_500_123).also { Random(7).nextBytes(it) }
        put(s, "filme/Größe & Co #1/Film 50% (2024).mkv", data)
        put(s, "filme/Größe & Co #1/Film 50% (2024).de.srt", "1\n00:00:01,000 --> 00:00:02,000\nHallo\n".toByteArray())
        put(s, "filme/.versteckt", "x".toByteArray())
        put(s, "filme/klein.mp4", ByteArray(10) { it.toByte() })
        put(s, "public/Öffentlich.mp4", data.copyOf(70_000))
        ProcessBuilder("chmod", "-R", "a+rX", s.root.path).start().waitFor()
        return data
    }

    private fun checkAll(s: Samba, data: ByteArray, expectEncrypted: Boolean? = null, expectDialect: String? = null) {
        NasSmbClient("127.0.0.1", s.port, s.user, s.pass, timeoutMs = 10000).use { c ->
            val info = c.connect()
            if (expectEncrypted != null) assertEquals("verschlüsselt", expectEncrypted, info.encrypted)
            if (expectDialect != null) assertEquals(expectDialect, info.dialect)
            assertFalse(info.guest)
            assertEquals(32, info.serverGuid.length)

            val shares = c.shares().map { it.name }.sorted()
            assertEquals(listOf("Filme", "Serien", "Öffentlich"), shares)
            assertEquals("Filme auf dem NAS", c.shares().first { it.name == "Filme" }.comment)

            val top = c.readdir("Filme")
            assertTrue(top.any { it.name == "Größe & Co #1" && it.dir })
            assertTrue(top.first { it.name == ".versteckt" }.hidden)
            assertEquals(10L, top.first { it.name == "klein.mp4" }.size)
            val inner = c.readdir("Filme", "Größe & Co #1")
            assertEquals(listOf("Film 50% (2024).de.srt", "Film 50% (2024).mkv"), inner.map { it.name }.sorted())
            assertTrue(inner.all { it.mtime > 1_600_000_000_000L })

            val st = c.stat("Filme", "Größe & Co #1/Film 50% (2024).mkv")
            assertEquals(data.size.toLong(), st.size)
            assertFalse(st.dir)
            assertTrue(c.stat("Filme", "Größe & Co #1").dir)

            c.open("Filme", "Größe & Co #1/Film 50% (2024).mkv").use { f ->
                assertEquals(data.size.toLong(), f.size)
                // ganze Datei in großen Stücken
                val all = ByteArray(data.size)
                var pos = 0
                while (pos < all.size) { val n = f.read(pos.toLong(), all, pos, minOf(1_300_000, all.size - pos)); assertTrue(n > 0); pos += n }
                assertArrayEquals(data, all)
                // Spulen: zufällige Stellen, auch über Stückgrenzen, Dateiende
                val r = Random(3)
                repeat(20) {
                    val off = r.nextInt(data.size)
                    val len = 1 + r.nextInt(200_000)
                    val b = ByteArray(len)
                    val n = f.read(off.toLong(), b, 0, len)
                    assertEquals(minOf(len, data.size - off), n)
                    assertArrayEquals(data.copyOfRange(off, off + n), b.copyOf(n))
                }
                assertEquals(-1, f.read(data.size.toLong(), ByteArray(10), 0, 10))
                // Verbindung weg (WLAN-Wechsel, NAS-Neustart) → Datei öffnet sich selbst neu
                c.drop()
                val b = ByteArray(4096)
                assertEquals(4096, f.read(1_000_000, b, 0, 4096))
                assertArrayEquals(data.copyOfRange(1_000_000, 1_004_096), b)
            }
            val sub = c.open("Filme", "Größe & Co #1/Film 50% (2024).de.srt").use { it.readAll() }
            assertTrue(String(sub).contains("Hallo"))

            try { c.readdir("Filme", "gibt es nicht"); fail() } catch (e: NasException) { assertEquals("Datei oder Ordner nicht gefunden", e.message); assertEquals("SMB_c0000034", e.code) }
            try { c.readdir("Nix"); fail() } catch (e: NasException) { assertEquals("Freigabe nicht gefunden", e.message); assertEquals("SMB_c00000cc", e.code) }
        }
    }

    @Test
    fun samba_default_wrongPassword_guest_peek() {
        val s = startSamba()
        val data = fill(s)
        checkAll(s, data)

        // falsches Passwort → klare Meldung + Code wie am PC
        try {
            NasSmbClient("127.0.0.1", s.port, s.user, "falsch").use { it.connect() }
            fail("Anmeldung trotz falschem Passwort")
        } catch (e: NasException) {
            assertEquals("SMB_c000006d", e.code)
            assertEquals("Benutzername oder Passwort falsch", e.message)
        }

        // Gast: nur die öffentliche Freigabe
        NasSmbClient("127.0.0.1", s.port).use { g ->
            val info = g.connect()
            assertTrue(info.guest)
            assertTrue(g.shares().any { it.name == "Öffentlich" })
            val items = g.readdir("Öffentlich")
            assertEquals(listOf("Öffentlich.mp4"), items.map { it.name })
            g.open("Öffentlich", "Öffentlich.mp4").use { f ->
                val b = ByteArray(70_000)
                assertEquals(70_000, f.read(0, b, 0, b.size))
                assertArrayEquals(data.copyOf(70_000), b)
            }
            try { g.readdir("Filme"); fail("Gast darf nicht in „Filme“") } catch (e: NasException) { assertTrue(e.code, e.code.startsWith("SMB_c0000")) }
        }

        // ohne Anmeldung: Name + GUID (Suche, NAS nach IP-Wechsel wiederfinden)
        val p = SmbPeekProbe.peek("127.0.0.1", s.port)
        assertEquals("UGREEN-TEST", p.name)
        assertTrue(p.domain.isNotEmpty()) // eigenständiger Samba meldet hier seinen eigenen Namen
        val guid = NasSmbClient("127.0.0.1", s.port, s.user, s.pass).use { it.connect().serverGuid }
        assertEquals(guid, p.serverGuid)

        // nichts auf dem Port → ECONNREFUSED mit deutscher Meldung
        try {
            NasSmbClient("127.0.0.1", 1, s.user, s.pass).use { it.connect() }
            fail()
        } catch (e: NasException) {
            assertEquals("ECONNREFUSED", e.code)
            assertTrue(e.message!!.contains("lehnt die Verbindung ab"))
        }
    }

    @Test
    fun samba_signing_required() {
        val s = startSamba("--signing")
        checkAll(s, fill(s))
    }

    @Test
    fun samba_encryption_gcm_311() {
        val s = startSamba("--encrypt")
        checkAll(s, fill(s), expectEncrypted = true, expectDialect = "3.1.1")
    }

    @Test
    fun samba_encryption_ccm_30() {
        val s = startSamba("--encrypt", "--max=SMB3_00")
        checkAll(s, fill(s), expectEncrypted = true, expectDialect = "3.0")
    }

    @Test
    fun samba_smb21_without_smb3() {
        val s = startSamba("--max=SMB2_10")
        checkAll(s, fill(s), expectEncrypted = false, expectDialect = "2.1")
    }
}
