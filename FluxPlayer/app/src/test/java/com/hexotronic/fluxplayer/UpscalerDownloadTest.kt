package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.net.UpscalerDownloader
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class UpscalerDownloadTest {

    private val shader = "//!HOOK MAIN\n//!BIND HOOKED\n//!WIDTH HOOKED.w 2 *\n//!HEIGHT HOOKED.h 2 *\n" +
        "vec4 hook() { return HOOKED_tex(HOOKED_pos); }\n"

    @Test
    fun normalizesWebsiteLinks() {
        assertEquals(
            "https://raw.githubusercontent.com/bjin/mpv-prescalers/master/ravu-lite-r3.hook",
            UpscalerDownloader.normalizeUrl("https://github.com/bjin/mpv-prescalers/blob/master/ravu-lite-r3.hook")
        )
        assertEquals(
            "https://raw.githubusercontent.com/bloc97/Anime4K/master/glsl/Upscale/Anime4K_Upscale_CNN_x2_UL.glsl",
            UpscalerDownloader.normalizeUrl("Schau mal: https://github.com/bloc97/Anime4K/raw/master/glsl/Upscale/Anime4K_Upscale_CNN_x2_UL.glsl")
        )
        assertEquals(
            "https://gist.githubusercontent.com/agyild/82219c545228d70c5604f865ce0b0ce5/raw",
            UpscalerDownloader.normalizeUrl("https://gist.github.com/agyild/82219c545228d70c5604f865ce0b0ce5")
        )
        assertEquals(
            "https://gitlab.com/a/b/-/raw/main/x.glsl",
            UpscalerDownloader.normalizeUrl("https://gitlab.com/a/b/-/blob/main/x.glsl")
        )
        assertEquals(
            "https://codeberg.org/a/b/raw/branch/main/x.glsl",
            UpscalerDownloader.normalizeUrl("https://codeberg.org/a/b/src/branch/main/x.glsl")
        )
        // direkte Links bleiben
        val direct = "https://github.com/igv/FSRCNN-TensorFlow/releases/download/1.1/FSRCNNX_x2_8-0-4-1.glsl"
        assertEquals(direct, UpscalerDownloader.normalizeUrl(direct))
    }

    @Test
    fun recognizesSharedShaderLinksAndNamesFiles() {
        assertTrue(UpscalerDownloader.looksLikeShader("https://example.org/a/ravu-lite-r3.hook"))
        assertTrue(UpscalerDownloader.looksLikeShader("Link: https://github.com/x/y/blob/main/s.glsl?raw=1"))
        assertFalse(UpscalerDownloader.looksLikeShader("https://example.org/video.mp4"))
        assertEquals("ravu-lite-r3.glsl", UpscalerDownloader.fileNameFor("https://x/ravu-lite-r3.hook"))
        assertEquals("Anime4K_Upscale_Denoise_CNN_x2_S.glsl", UpscalerDownloader.fileNameFor("https://x/Upscale%2BDenoise/Anime4K_Upscale_Denoise_CNN_x2_S.glsl"))
        assertEquals("a_b.glsl", UpscalerDownloader.fileNameFor("https://x/a%20b"))
    }

    @Test
    fun downloadsValidatesAndSaves() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, code: Int, type: String, body: String) = server.createContext(path) { ex ->
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        route("/ok/test.hook", 200, "text/plain", shader)
        route("/page.glsl", 200, "text/html", "<!DOCTYPE html><html>GitHub</html>")
        route("/broken.glsl", 200, "text/plain", "//!HOOK CHROMA\n//!BIND HOOKED\nvec4 hook() { return vec4(0); }\n")
        route("/missing.glsl", 404, "text/plain", "nope")
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        val dir = Files.createTempDirectory("ups").toFile()
        try {
            var lastProgress = 0f
            val ok = UpscalerDownloader.download("$base/ok/test.hook", dir) { lastProgress = it }
            assertNull(ok.error)
            assertEquals("test.glsl", ok.fileName)
            assertEquals(shader, File(dir, "test.glsl").readText())
            assertEquals(1f, lastProgress, 1e-6f)
            assertTrue("keine Reste", dir.listFiles()!!.none { it.name.endsWith(".part") })

            val html = UpscalerDownloader.download("$base/page.glsl", dir)
            assertNotNull(html.error)
            assertTrue(html.error!!.contains("Webseite"))

            val broken = UpscalerDownloader.download("$base/broken.glsl", dir)
            assertTrue(broken.error!!.contains("Läuft in diesem Player nicht"))
            assertFalse(File(dir, "broken.glsl").exists())

            val missing = UpscalerDownloader.download("$base/missing.glsl", dir)
            assertTrue(missing.error!!.contains("404"))

            assertTrue(UpscalerDownloader.download("ftp://x/y.glsl", dir).error!!.contains("Internet-Adresse"))
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun catalogIsConsistent() {
        val ids = UpscalerCatalog.ENTRIES.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val files = UpscalerCatalog.ENTRIES.map { it.fileName }
        assertEquals(files.size, files.toSet().size)
        for (e in UpscalerCatalog.ENTRIES) {
            assertTrue(e.fileName, e.fileName.endsWith(".glsl"))
            assertTrue(e.url, e.url.startsWith("https://"))
            // Dateiname im Katalog entspricht dem, was der Downloader aus der Adresse machen würde
            assertEquals(e.fileName, UpscalerDownloader.fileNameFor(e.url))
            assertTrue(e.cost > 0f && e.sizeKb > 0)
        }
        assertEquals("RAVU-Lite AR (r4)", UpscalerCatalog.displayName("ravu-lite-ar-r4.glsl"))
        assertEquals("eigen.glsl", UpscalerCatalog.displayName("eigen.glsl"))
    }

    /** Lädt den ganzen Katalog wirklich aus dem Internet (nur mit FLUX_CATALOG_ONLINE=1). */
    @Test
    fun catalogDownloadsOnline() {
        assumeTrue(System.getenv("FLUX_CATALOG_ONLINE") == "1")
        val dir = Files.createTempDirectory("cat").toFile()
        val report = StringBuilder()
        try {
            for (e in UpscalerCatalog.ENTRIES) {
                val r = UpscalerDownloader.download(e.url, dir, e.fileName)
                val size = File(dir, e.fileName).takeIf { it.exists() }?.length() ?: 0
                report.append("${e.id}: ${r.error ?: "ok"} (${size / 1024} KB, Katalog ${e.sizeKb} KB)\n")
                assertNull("${e.id}: ${r.error}", r.error)
                assertTrue("${e.id} Größe", kotlin.math.abs(size / 1024 - e.sizeKb) <= e.sizeKb / 10 + 2)
            }
        } finally {
            File("build/catalog-online.txt").writeText(report.toString())
            dir.deleteRecursively()
        }
    }
}
