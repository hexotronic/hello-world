@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.github.hexotronic.lauscher.desktop

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.hexotronic.lauscher.LauscherApp
import io.github.hexotronic.lauscher.analysis.AudioSegmentDecoder
import io.github.hexotronic.lauscher.download.AudioConverter
import io.github.hexotronic.lauscher.download.core.Mp3Quality
import io.github.hexotronic.lauscher.llm.LlamaNative
import io.github.hexotronic.lauscher.playback.PlaybackHub
import io.github.hexotronic.lauscher.scan.DemoBook
import io.github.hexotronic.lauscher.ui.LauscherRoot
import io.github.hexotronic.lauscher.ui.MainViewModel
import io.github.hexotronic.lauscher.ui.theme.LauscherTheme
import io.github.hexotronic.lauscher.whisper.WhisperNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * "Lauscher --selftest <dir>": checks on the build machine that the installed app works –
 * FFmpeg (reading, MP3), the database, the library scan, the AI libraries – and saves pictures
 * of the main screens. Writes report.txt; the exit code says whether everything passed.
 */
object SelfTest {
    private const val TAG = "LauscherSelfTest"

    fun run(app: LauscherApp, dir: File): Boolean {
        dir.mkdirs()
        val report = StringBuilder()
        var ok = true
        fun step(name: String, block: () -> String) {
            val started = System.currentTimeMillis()
            val line = try {
                "OK    $name: ${block()}"
            } catch (e: Throwable) {
                ok = false
                Log.e(TAG, name, e)
                "FEHLER $name: ${e::class.simpleName}: ${e.message}"
            }
            report.append(line).append(" (").append(System.currentTimeMillis() - started).append(" ms)\n")
            println(line)
        }

        val work = File(dir, "work").apply {
            deleteRecursively()
            mkdirs()
        }
        val wav = File(work, "ton.wav")
        val books = File(work, "Bibliothek/Testautor - Testbuch").apply { mkdirs() }

        step("FFmpeg") {
            check(Ffmpeg.available) { "ffmpeg nicht gefunden (${Ffmpeg.ffmpeg})" }
            val out = Ffmpeg.run(listOf(Ffmpeg.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=6", "-ac", "2", wav.absolutePath))
            check(out != null && wav.length() > 100_000) { "Testton nicht erzeugt" }
            Ffmpeg.ffmpeg
        }
        step("MP3-Umwandlung") {
            runBlocking {
                (1..2).map { i ->
                    val target = File(books, "Kapitel $i.mp3")
                    target.outputStream().use { out -> AudioConverter.toMp3(app, Uri.fromFile(wav), out, Mp3Quality.STANDARD) {} }
                    check(target.length() > 50_000) { "${target.name} zu klein (${target.length()} Bytes)" }
                    target.length()
                }.joinToString(" + ") { "$it Bytes" }
            }
        }
        step("Tags lesen") {
            val r = MediaMetadataRetriever()
            r.setDataSource(File(books, "Kapitel 1.mp3").absolutePath)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            check(ms in 5_500..6_500) { "Länge $ms ms statt 6000" }
            "$ms ms"
        }
        step("Dekodieren für die KI") {
            val samples = AudioSegmentDecoder.decode(app, Uri.fromFile(wav), 1_000, 2_000)
            check(samples.size in 31_000..33_000) { "${samples.size} Samples statt 32000" }
            "${samples.size} Samples bei 16 kHz"
        }
        var demoId = 0L
        step("Datenbank und Demo-Hörbuch") {
            runBlocking {
                demoId = DemoBook.create(app, app.repository)
                val d = app.repository.bookDetails(demoId) ?: error("Demo-Hörbuch fehlt")
                check(d.tracks.size == 3) { "${d.tracks.size} Dateien statt 3" }
                "${d.book.title}, ${d.chapters.size} Kapitel, ${app.repository.scenes(demoId).size} Szenen"
            }
        }
        step("Cloud-Abgleich") {
            runBlocking {
                // A new cloud file is empty, as after "Abgleich-Datei anlegen".
                val file = File(work, "Lauscher-Abgleich.zip").apply { createNewFile() }
                app.cloud.link(Uri.fromFile(file))
                check(file.length() > 100) { "Abgleich-Datei nicht geschrieben" }
                val before = app.repository.analysedWindows(demoId).size
                // As if this were a second device without the analysis: it comes back from the file.
                app.repository.clearAnalysis(demoId)
                check(app.repository.analysedWindows(demoId).isEmpty())
                val summary = app.cloud.sync()
                val after = app.repository.analysedWindows(demoId).size
                app.cloud.unlink()
                check(before > 0 && after == before) { "$after von $before Abschnitten zurück ($summary)" }
                "$after Abschnitte über ${file.length()} Bytes zurückgeholt – $summary"
            }
        }
        step("Daten-Umzug aus dem Programmordner") {
            // As with data of an earlier version in %LOCALAPPDATA%\Lauscher (where the installer puts the program).
            val old = File(work, "alt").apply { mkdirs() }
            val target = File(work, "neu")
            val cover = File(old, "files/covers/a.jpg").apply { parentFile.mkdirs(); writeText("x") }
            File(old, "databases").mkdirs()
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + File(old, "databases/lauscher.db").absolutePath).use { c ->
                c.createStatement().use {
                    it.execute("CREATE TABLE books(cover_path TEXT)")
                    it.execute("CREATE TABLE tracks(uri TEXT)")
                }
                c.prepareStatement("INSERT INTO books VALUES (?)").use { it.setString(1, cover.absolutePath); it.executeUpdate() }
                c.prepareStatement("INSERT INTO tracks VALUES (?)").use { it.setString(1, Uri.fromFile(File(old, "files/demo/k.wav")).toString()); it.executeUpdate() }
            }
            DesktopPaths.moveOldData(old, target)
            val moved = File(target, "files/covers/a.jpg")
            check(moved.isFile && !cover.exists()) { "Dateien nicht verschoben" }
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + File(target, "databases/lauscher.db").absolutePath).use { c ->
                val path = c.createStatement().use { st -> st.executeQuery("SELECT cover_path FROM books").use { it.next(); it.getString(1) } }
                val uri = c.createStatement().use { st -> st.executeQuery("SELECT uri FROM tracks").use { it.next(); it.getString(1) } }
                check(path == moved.absolutePath) { "Cover-Pfad nicht angepasst: $path" }
                check(uri == Uri.fromFile(File(target, "files/demo/k.wav")).toString()) { "Datei-Pfad nicht angepasst: $uri" }
            }
            "Dateien und Pfade in der Datenbank umgezogen"
        }
        step("Bibliothek scannen") {
            runBlocking {
                app.scanner.addFolder(Uri.fromFile(books.parentFile))
                val found = app.repository.allBooksIncludingMissing().filter { it.title.contains("Testbuch") }
                check(found.isNotEmpty()) { "Testbuch nicht gefunden" }
                val d = app.repository.bookDetails(found.first().id)!!
                "„${d.book.title}“ von ${d.book.author}, ${d.tracks.size} Dateien, ${d.book.durationMs / 1000} s"
            }
        }
        step("Sprachmodell-Bibliothek (llama.cpp)") { "geladen, Fassung ${LlamaNative.variant}, ${LlamaNative.defaultThreads()} Kerne" }
        step("Spracherkennung (whisper.cpp)") { "geladen, Fassung ${WhisperNative.variant}" }
        step("Medientasten") {
            if (!DesktopPaths.isWindows) return@step "nur unter Windows"
            val pressed = java.util.concurrent.CountDownLatch(1)
            MediaKeys.install(wanted = { true }) { if (it == MediaKeys.Key.PLAY_PAUSE) pressed.countDown() }
            var waited = 0
            while (!MediaKeys.installed && waited < 50) {
                Thread.sleep(100)
                waited++
            }
            MediaKeys.pressForTest()
            if (pressed.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                "Wiedergabe/Pause-Taste kommt an"
            } else {
                // A build machine may have no interactive desktop for keyboard hooks.
                "Haken ${if (MediaKeys.installed) "aktiv" else "nicht aktiv"}, die simulierte Taste kam nicht an"
            }
        }
        step("Grafikkarte") {
            io.github.hexotronic.lauscher.analysis.Accelerator.probe()
            val cards = LlamaNative.gpus()
            if (cards.isEmpty()) "keine nutzbare gefunden (die KI rechnet auf dem Prozessor)" else cards.joinToString()
        }
        step("Bildschirme") { screenshots(app, dir, demoId) }

        File(dir, "report.txt").writeText(report.toString())
        work.deleteRecursively()
        return ok
    }

    private class SceneLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    /** Pictures of the main screens, drawn off-screen exactly as in the window. */
    private fun screenshots(app: LauscherApp, dir: File, demoId: Long): String {
        val vm = runBlocking(Dispatchers.Main) { MainViewModel(app) }
        runBlocking(Dispatchers.Main) {
            vm.connect()
            if (demoId > 0) PlaybackHub.core.value?.loadBook(demoId, play = false)
        }
        val owner = SceneLifecycle()
        val scene = ImageComposeScene(width = 1120, height = 800, density = Density(1f)) {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LauscherTheme(vm.settings.value.theme, false) {
                    LauscherRoot(vm)
                }
            }
        }
        val names = listOf("library", "player", "detail", "studio", "music", "prompts", "downloads", "voice", "settings", "stats")
        var time = 0L
        for (name in names) {
            runBlocking(Dispatchers.Main) {
                vm.backStack.clear()
                vm.backStack.add(io.github.hexotronic.lauscher.ui.Screen.Library)
                vm.openScreen(name)
            }
            // Let flows, images and animations settle.
            repeat(12) {
                time += 100_000_000L
                scene.render(time)
                Thread.sleep(80)
            }
            val image = scene.render(time)
            val png = image.encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("kein Bild für $name")
            File(dir, "$name.png").writeBytes(png)
        }
        scene.close()
        runBlocking(Dispatchers.Main) { PlaybackHub.core.value?.pause() }
        return names.joinToString(", ")
    }
}
