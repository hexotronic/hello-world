package io.github.hexotronic.lauscher.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import io.github.hexotronic.lauscher.music.MusicSettingsStore
import io.github.hexotronic.lauscher.music.library.MusicLibrary
import io.github.hexotronic.lauscher.music.library.core.MusicCatalog
import io.github.hexotronic.lauscher.sync.core.BookAnalysis
import io.github.hexotronic.lauscher.sync.core.BookKey
import io.github.hexotronic.lauscher.sync.core.SyncMerge
import io.github.hexotronic.lauscher.sync.core.SyncPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class CloudSyncState(
    /** Name of the linked cloud file ("Lauscher-Abgleich.zip"), null when none is linked. */
    val linkedName: String? = null,
    val linkedUri: String? = null,
    val lastSyncAt: Long = 0,
    /** Sync when the app opens and closes. */
    val auto: Boolean = true,
    /** What it is doing right now, null when idle. */
    val running: String? = null,
    val lastResult: String? = null,
    val lastError: String? = null,
    /** Music pieces the other device has and this one does not (they can be loaded from their source). */
    val missingMusic: Set<String> = emptySet(),
)

/**
 * Shares the scene analyses (windows, transcripts, corrections, refined scene changes, story so far,
 * book texts) with other devices through one file in the cloud – a ZIP in Google Drive, picked in
 * the system's file dialog (on a PC: the Google Drive folder). Syncing reads the file, merges what
 * other devices put there (see [SyncMerge]) and writes back everything this device knows plus what
 * it could not use (books it does not have), so no device loses another's work.
 *
 * Music pieces travel in a file of their own ([exportMusic] / [importFile]), as they are large.
 */
class CloudSync(
    private val context: Context,
    private val repo: LibraryRepository,
    private val music: MusicLibrary,
    private val musicSettings: MusicSettingsStore,
) {
    private val prefs = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val mutex = Mutex()
    private val _state = MutableStateFlow(
        CloudSyncState(
            linkedName = prefs.getString(KEY_NAME, null),
            linkedUri = prefs.getString(KEY_URI, null),
            lastSyncAt = prefs.getLong(KEY_LAST, 0),
            auto = prefs.getBoolean(KEY_AUTO, true),
            lastResult = prefs.getString(KEY_RESULT, null),
        ),
    )
    val state: StateFlow<CloudSyncState> = _state.asStateFlow()

    /** Links the cloud file [uri] (just created, or made by another device) and syncs with it. */
    suspend fun link(uri: Uri): String {
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "Keine dauerhafte Freigabe für $uri", it) }
        val name = displayName(uri) ?: "Lauscher-Abgleich.zip"
        prefs.edit().putString(KEY_URI, uri.toString()).putString(KEY_NAME, name).apply()
        _state.update { it.copy(linkedUri = uri.toString(), linkedName = name, lastError = null) }
        return sync()
    }

    fun unlink() {
        val uri = _state.value.linkedUri
        if (uri != null) runCatching { resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        prefs.edit().remove(KEY_URI).remove(KEY_NAME).remove(KEY_RESULT).apply()
        _state.update { CloudSyncState(auto = it.auto) }
    }

    fun setAuto(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, on).apply()
        _state.update { it.copy(auto = on) }
    }

    /** Automatic sync (app opened or closed): only when linked, switched on and not done just now. */
    suspend fun syncIfDue(minIntervalMs: Long = AUTO_INTERVAL_MS) {
        val s = _state.value
        if (s.linkedUri == null || !s.auto || s.running != null) return
        if (System.currentTimeMillis() - s.lastSyncAt < minIntervalMs) return
        runCatching { sync() }
    }

    /** Reads the linked file, merges it in and writes the joined state back. Returns a summary. */
    suspend fun sync(): String = mutex.withLock {
        val uri = _state.value.linkedUri?.let(Uri::parse) ?: error("Keine Cloud-Datei verbunden")
        withContext(Dispatchers.IO) {
            try {
                busy("Cloud-Datei wird gelesen …")
                val incoming = read(uri)
                busy("Analysen werden zusammengeführt …")
                val merged = mergeIn(incoming?.books.orEmpty())
                incoming?.let { adoptMusicChoices(it) }
                busy("Cloud-Datei wird geschrieben …")
                val local = localAnalyses()
                val pkg = SyncPackage(
                    books = local + merged.unmatched,
                    musicInstalled = music.installed.value,
                    musicLiked = musicSettings.current.likedTracks,
                    musicHidden = musicSettings.current.hiddenTracks,
                    exportedAt = System.currentTimeMillis(),
                    device = Build.MODEL,
                )
                write(uri) { out -> writeZip(out, pkg, includeMusic = false) }
                val summary = merged.summary(local.size, incoming?.device)
                val missing = incoming?.musicInstalled.orEmpty() - music.installed.value
                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST, now).putString(KEY_RESULT, summary).apply()
                _state.update { it.copy(running = null, lastSyncAt = now, lastResult = summary, lastError = null, missingMusic = missing) }
                Log.i(TAG, "Abgleich: $summary")
                summary
            } catch (e: Exception) {
                Log.w(TAG, "Abgleich fehlgeschlagen", e)
                _state.update { it.copy(running = null, lastError = e.message ?: e::class.simpleName) }
                throw e
            }
        }
    }

    /** Writes all music pieces (with their files) into [target], for another device's [importFile]. */
    suspend fun exportMusic(target: Uri): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                busy("Musikstücke werden gepackt …")
                val pkg = SyncPackage(
                    books = emptyList(),
                    musicInstalled = music.installed.value,
                    musicLiked = musicSettings.current.likedTracks,
                    musicHidden = musicSettings.current.hiddenTracks,
                    exportedAt = System.currentTimeMillis(),
                    device = Build.MODEL,
                )
                write(target) { out -> writeZip(out, pkg, includeMusic = true) }
                _state.update { it.copy(running = null) }
                "${pkg.musicInstalled.size} Musikstücke gespeichert"
            } catch (e: Exception) {
                _state.update { it.copy(running = null) }
                throw e
            }
        }
    }

    /** Takes everything from a Lauscher file once: analyses are merged in, music pieces copied. */
    suspend fun importFile(source: Uri): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                busy("Datei wird eingespielt …")
                var pieces = 0
                val pkg = read(source) { name, input -> if (music.importFile(name, input)) pieces++ }
                    ?: error("Keine Lauscher-Datei")
                if (pieces > 0) music.reload()
                val merged = mergeIn(pkg.books)
                adoptMusicChoices(pkg)
                _state.update { it.copy(running = null) }
                buildList {
                    if (pkg.books.isNotEmpty()) add(merged.summary(null, pkg.device))
                    if (pieces > 0) add("$pieces Musikdateien übernommen")
                    if (isEmpty()) add("Nichts Neues in der Datei")
                }.joinToString(" · ")
            } catch (e: Exception) {
                _state.update { it.copy(running = null) }
                throw e
            }
        }
    }

    /** Starts downloading the pieces the other device has (from their original sources). */
    fun loadMissingMusic() {
        val ids = _state.value.missingMusic
        if (ids.isNotEmpty()) music.download(ids)
        _state.update { it.copy(missingMusic = emptySet()) }
    }

    fun missingMusicBytes(): Long = _state.value.missingMusic.mapNotNull { MusicCatalog.byId(it) }.sumOf { it.bytes }

    // ------------------------------------------------------------------ merging

    private class Merged(val books: Int, val windows: Int, val transcripts: Int, val texts: Int, val unmatched: List<BookAnalysis>) {
        fun summary(localBooks: Int?, device: String?): String = buildList {
            val from = device?.takeIf { it.isNotBlank() }?.let { " von „$it“" }.orEmpty()
            if (windows + transcripts + texts == 0) {
                add("Nichts Neues$from")
            } else {
                add("$books ${if (books == 1) "Buch" else "Bücher"} ergänzt$from: $windows Abschnitte, $transcripts Abschriften" + if (texts > 0) ", $texts Buchtexte" else "")
            }
            if (unmatched.isNotEmpty()) add("${unmatched.size} ${if (unmatched.size == 1) "Buch fehlt" else "Bücher fehlen"} hier")
            if (localBooks != null) add("$localBooks ${if (localBooks == 1) "Buch" else "Bücher"} hochgeladen")
        }.joinToString(" · ")
    }

    private fun keyOf(b: Book) = BookKey(b.title, b.author, b.durationMs, b.fileCount)

    private suspend fun mergeIn(incoming: List<BookAnalysis>): Merged {
        val books = repo.allBooksIncludingMissing()
        var touched = 0
        var windows = 0
        var transcripts = 0
        var texts = 0
        val unmatched = ArrayList<BookAnalysis>()
        for (other in incoming) {
            val book = BookKey.best(other.key, books, ::keyOf)
            if (book == null) {
                unmatched += other
                continue
            }
            val r = SyncMerge.merge(analysisOf(book), other)
            if (r.isEmpty) continue
            touched++
            if (r.windows.isNotEmpty()) repo.saveWindowMoods(book.id, r.windows, keepManual = true)
            r.transcripts.forEach { repo.saveTranscript(book.id, it) }
            r.cuts.forEach { repo.saveSceneCut(book.id, it) }
            r.story?.let { repo.saveStory(book.id, it) }
            r.text?.let {
                repo.saveBookText(book.id, it, r.textSource)
                if (r.anchors.isNotEmpty()) repo.saveAnchors(book.id, r.anchors)
                texts++
            }
            windows += r.windows.size
            transcripts += r.transcripts.size
        }
        return Merged(touched, windows, transcripts, texts, unmatched)
    }

    private suspend fun analysisOf(book: Book): BookAnalysis {
        val text = repo.bookText(book.id)
        return BookAnalysis(
            key = keyOf(book),
            windows = repo.analysedWindows(book.id),
            transcripts = repo.transcripts(book.id),
            cuts = repo.sceneCuts(book.id),
            story = repo.story(book.id),
            text = text?.text,
            anchors = text?.anchors.orEmpty(),
            textSource = text?.source.orEmpty(),
        )
    }

    /** Every local book with something analysed. */
    private suspend fun localAnalyses(): List<BookAnalysis> =
        repo.allBooksIncludingMissing().map { analysisOf(it) }.filter { !it.isEmpty }

    /** Liked and hidden pieces are the listener's taste: joined from all devices. */
    private fun adoptMusicChoices(pkg: SyncPackage) {
        val s = musicSettings.current
        val liked = s.likedTracks + pkg.musicLiked
        val hidden = s.hiddenTracks + (pkg.musicHidden - liked)
        if (liked != s.likedTracks || hidden != s.hiddenTracks) {
            musicSettings.update { it.copy(likedTracks = liked, hiddenTracks = hidden) }
        }
    }

    // ------------------------------------------------------------------ files

    private fun busy(what: String) = _state.update { it.copy(running = what, lastError = null) }

    /**
     * Reads a Lauscher ZIP; music entries go to [onMusic] as they come. Returns null for an
     * empty file (a cloud file just created) and fails for anything that is not a Lauscher file.
     */
    private fun read(uri: Uri, onMusic: ((String, java.io.InputStream) -> Unit)? = null): SyncPackage? {
        val input = resolver.openInputStream(uri) ?: error("Die Cloud-Datei ist nicht erreichbar")
        return input.use { raw ->
            val buffered = BufferedInputStream(raw)
            buffered.mark(4)
            val head = ByteArray(4)
            val n = buffered.read(head)
            if (n <= 0) return@use null
            buffered.reset()
            require(n == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) { "Das ist keine Lauscher-Abgleichsdatei" }
            var pkg: SyncPackage? = null
            ZipInputStream(buffered).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.name == SyncPackage.ENTRY -> pkg = SyncPackage.fromJson(zip.readBytes().toString(Charsets.UTF_8))
                        entry.name.startsWith(SyncPackage.MUSIC_DIR) && onMusic != null ->
                            onMusic(entry.name.removePrefix(SyncPackage.MUSIC_DIR).substringAfterLast('/'), NoClose(zip))
                    }
                    zip.closeEntry()
                }
            }
            pkg ?: error("Das ist keine Lauscher-Abgleichsdatei")
        }
    }

    private fun writeZip(out: OutputStream, pkg: SyncPackage, includeMusic: Boolean) {
        ZipOutputStream(out).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(ZipEntry(SyncPackage.ENTRY))
            zip.write(pkg.toJson().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (includeMusic) {
                // Ogg and MP3 are compressed already.
                zip.setLevel(Deflater.NO_COMPRESSION)
                for ((name, file) in music.exportFiles()) {
                    if (!file.isFile) continue
                    zip.putNextEntry(ZipEntry(SyncPackage.MUSIC_DIR + name))
                    file.inputStream().use { it.copyTo(zip, 64 * 1024) }
                    zip.closeEntry()
                }
            }
        }
    }

    /** Some document providers (cloud drives) refuse "wt"; "w" replaces the file there too. */
    private fun write(uri: Uri, block: (OutputStream) -> Unit) {
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: error("Die Cloud-Datei kann nicht geschrieben werden")
        out.use(block)
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /** Lets a consumer read one ZIP entry without closing the whole archive. */
    private class NoClose(private val inner: java.io.InputStream) : java.io.FilterInputStream(inner) {
        override fun close() = Unit
    }

    companion object {
        private const val TAG = "LauscherCloud"
        private const val KEY_URI = "uri"
        private const val KEY_NAME = "name"
        private const val KEY_LAST = "last"
        private const val KEY_AUTO = "auto"
        private const val KEY_RESULT = "result"
        /** An automatic sync at most this often. */
        const val AUTO_INTERVAL_MS = 10 * 60_000L
    }
}
