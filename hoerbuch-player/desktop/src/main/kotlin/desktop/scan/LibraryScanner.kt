package io.github.hexotronic.lauscher.scan

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import io.github.hexotronic.lauscher.data.Chapter
import io.github.hexotronic.lauscher.data.LibraryRepository
import io.github.hexotronic.lauscher.data.Track
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import io.github.hexotronic.lauscher.desktop.toFile
import io.github.hexotronic.lauscher.scan.core.BookCandidate
import io.github.hexotronic.lauscher.scan.core.FsEntry
import io.github.hexotronic.lauscher.scan.core.Id3ChapterParser
import io.github.hexotronic.lauscher.scan.core.LibraryGrouping
import io.github.hexotronic.lauscher.scan.core.Mp4ChapterParser
import io.github.hexotronic.lauscher.scan.core.RandomAccessSource
import io.github.hexotronic.lauscher.scan.core.RawChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

sealed interface ScanState {
    data object Idle : ScanState
    data class Running(val folder: String, val done: Int, val total: Int, val current: String) : ScanState
    data class Finished(val books: Int, val added: Int, val errors: Int) : ScanState
}

/**
 * Walks the library folders on disk, groups audio files into audiobooks and reads durations,
 * tags, chapters and covers (FFmpeg). Books whose files did not change are skipped, so re-scans
 * are fast. Folders are stored as file:///… URIs, files by their path.
 */
class LibraryScanner(private val context: Context, private val repo: LibraryRepository) {
    private val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val mutex = Mutex()
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    suspend fun addFolder(treeUri: Uri) {
        val dir = treeUri.toFile() ?: return
        repo.addFolder(Uri.fromFile(dir).toString(), dir.name.ifBlank { dir.absolutePath })
        scanAll(force = false)
    }

    suspend fun removeFolder(uri: String) {
        repo.removeFolder(uri)
    }

    /** Imports single files (e.g. one .m4b) as books. */
    suspend fun addFiles(uris: List<Uri>): Long? = mutex.withLock {
        withContext(Dispatchers.IO) {
            var lastId: Long? = null
            for (uri in uris) {
                val file = uri.toFile()
                val name = file?.name ?: uri.lastPathSegment ?: "Hörbuch"
                val entry = FsEntry(id = uri.toString(), name = name, isDirectory = false, size = file?.length() ?: 0, lastModified = file?.lastModified() ?: 0)
                val candidate = BookCandidate("doc:$uri", name.substringBeforeLast('.'), null, listOf(entry), emptyList())
                lastId = runCatching { importBook(candidate, uri.toString()) { Uri.parse(it.id) } }
                    .onFailure { Log.w(TAG, "Import failed for $uri", it) }
                    .getOrNull()
            }
            lastId
        }
    }

    /**
     * Imports downloaded or converted [files] (in this order) as one book named exactly [title]
     * by [author], whatever the files' own tags say; [cover] is an optional image file. [rootUri]
     * is the library folder the files lie in, if any.
     */
    suspend fun importFiles(
        key: String,
        title: String,
        author: String?,
        files: List<Pair<Uri, String>>,
        cover: File?,
        rootUri: String? = null,
    ): Long? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val entries = files.map { (uri, name) -> FsEntry(id = uri.toString(), name = name, isDirectory = false) }
            val images = listOfNotNull(
                cover?.takeIf { it.length() > 0 }?.let { FsEntry(id = Uri.fromFile(it).toString(), name = "cover.jpg", isDirectory = false, size = it.length()) },
            )
            val candidate = BookCandidate(key, title, null, entries, images)
            runCatching { importBook(candidate, rootUri ?: ROOT_DOWNLOADS) { Uri.parse(it.id) } }
                .onFailure { Log.w(TAG, "Import failed for $title", it) }
                .getOrNull()
                ?.also { id -> repo.updateInfo(id, title, author, null) }
        }
    }

    /**
     * The library folder (its URI) that contains the folder [docId] (a path on the desktop), if
     * any – books saved there get the key a later scan of that folder would give them.
     */
    suspend fun libraryFolderOf(docId: String): String? {
        val dir = File(docId).absoluteFile
        return repo.folderList().firstOrNull { folder ->
            val root = Uri.parse(folder.uri).toFile()?.absoluteFile ?: return@firstOrNull false
            dir.path == root.path || dir.path.startsWith(root.path + File.separator)
        }?.uri
    }

    suspend fun scanAll(force: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            var books = 0
            var added = 0
            var errors = 0
            for (folder in repo.folderList()) {
                _state.value = ScanState.Running(folder.name, 0, 0, "Ordner werden gelesen …")
                val dir = Uri.parse(folder.uri).toFile()
                if (dir == null || !dir.isDirectory) {
                    Log.w(TAG, "Cannot read ${folder.uri}")
                    errors++
                    continue
                }
                val root = FsEntry(dir.absolutePath, dir.name, isDirectory = true, children = children(dir, 0))
                val candidates = LibraryGrouping.group(root)
                val present = HashSet<String>()
                candidates.forEachIndexed { i, candidate ->
                    _state.value = ScanState.Running(folder.name, i, candidates.size, candidate.title)
                    present.add(candidate.key)
                    val existing = repo.bookBySourceKey(candidate.key)
                    if (!force && existing != null && existing.signature == candidate.signature && !existing.missing) {
                        books++
                        return@forEachIndexed
                    }
                    try {
                        importBook(candidate, folder.uri) { entry -> Uri.fromFile(File(entry.id)) }
                        books++
                        if (existing == null) added++
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to import ${candidate.title}", e)
                        errors++
                    }
                }
                repo.markMissing(folder.uri, present)
            }
            _state.value = ScanState.Finished(books, added, errors)
        }
    }

    fun clearFinishedState() {
        if (_state.value is ScanState.Finished) _state.value = ScanState.Idle
    }

    private fun children(dir: File, depth: Int): List<FsEntry> {
        if (depth > MAX_DEPTH) return emptyList()
        val list = dir.listFiles()?.filter { !it.isHidden && !it.name.startsWith(".") } ?: return emptyList()
        return list.map { f ->
            if (f.isDirectory) {
                FsEntry(f.absolutePath, f.name, isDirectory = true, children = children(f, depth + 1))
            } else {
                FsEntry(f.absolutePath, f.name, isDirectory = false, mimeType = ContentResolver.mimeOf(f.name), size = f.length(), lastModified = f.lastModified())
            }
        }
    }

    // ---------------------------------------------------------------- import

    private suspend fun importBook(candidate: BookCandidate, rootUri: String, uriOf: (FsEntry) -> Uri): Long {
        val tracks = ArrayList<Track>()
        val chapters = ArrayList<Chapter>()
        var album: String? = null
        var artist: String? = null
        var albumArtist: String? = null
        var narrator: String? = null
        var year: String? = null
        var description: String? = null
        var embeddedPicture: ByteArray? = null
        var start = 0L

        candidate.files.forEachIndexed { index, entry ->
            val uri = uriOf(entry)
            val path = uri.toFile()?.absolutePath ?: uri.toString()
            val probe = Ffmpeg.probe(path)
            val duration = probe?.durationMs ?: 0L
            val trackTitle = probe?.tag("title")
            if (index == 0 && probe != null) {
                album = probe.tag("album")
                artist = probe.tag("artist")
                albumArtist = probe.tag("album_artist", "albumartist")
                narrator = probe.tag("composer", "narrator")
                year = probe.tag("year")?.take(4) ?: probe.tag("date")?.take(4)
                description = probe.tag("lyricist", "description", "comment")
            }
            if (embeddedPicture == null && index < 3 && probe?.hasCover == true) {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(path)
                embeddedPicture = retriever.embeddedPicture
            }

            val fileName = entry.name.substringBeforeLast('.')
            val title = trackTitle?.takeIf { it.isNotBlank() && candidate.files.size > 1 } ?: fileName
            tracks.add(Track(0, index, uri.toString(), title, duration, start))

            val embedded = (readEmbeddedChapters(path, entry.name).ifEmpty { probe?.chapters?.map { RawChapter(it.startMs, it.title) }.orEmpty() })
                .filter { it.startMs < duration || duration == 0L }
            if (embedded.size > 1 || (embedded.size == 1 && candidate.files.size == 1)) {
                embedded.forEachIndexed { i, ch ->
                    val end = embedded.getOrNull(i + 1)?.startMs ?: duration
                    val name = ch.title.ifBlank { "Kapitel ${chapters.size + 1}" }
                    chapters.add(Chapter(0, chapters.size, name, start + ch.startMs, start + end))
                }
            } else {
                chapters.add(Chapter(0, chapters.size, title, start, start + duration))
            }
            start += duration
        }

        val (title, author) = LibraryGrouping.guessTitleAndAuthor(
            candidate,
            album.takeIf { candidate.files.size > 1 || !album.isNullOrBlank() },
            artist,
            albumArtist,
        )
        val coverPath = saveCover(candidate, uriOf, embeddedPicture)
        return repo.saveScannedBook(
            sourceKey = candidate.key,
            rootUri = rootUri,
            title = title,
            author = author,
            narrator = narrator?.takeIf { it != author },
            year = year,
            description = description,
            coverPath = coverPath,
            signature = candidate.signature,
            tracks = tracks,
            chapters = chapters,
        )
    }

    private fun readEmbeddedChapters(path: String, name: String): List<RawChapter> {
        val parser: ((RandomAccessSource) -> List<RawChapter>)? = when (LibraryGrouping.extension(name)) {
            "m4b", "m4a", "mp4", "aac", "3gp" -> Mp4ChapterParser::parse
            "mp3" -> Id3ChapterParser::parse
            else -> null
        }
        val file = File(path)
        if (parser == null || !file.isFile) return emptyList()
        return runCatching {
            RandomAccessFile(file, "r").use { raf -> parser(FileSource(raf)) }
        }.getOrElse {
            Log.w(TAG, "Chapter parsing failed for $name", it)
            emptyList()
        }
    }

    private fun saveCover(candidate: BookCandidate, uriOf: (FsEntry) -> Uri, embedded: ByteArray?): String? {
        val target = File(coverDir, sha1(candidate.key) + ".jpg")
        val image = LibraryGrouping.bestCoverImage(candidate.images)
        val bytes = image?.let { img -> runCatching { uriOf(img).toFile()?.readBytes() }.getOrNull() }
        val jpeg = bytes?.let(::scaledJpeg) ?: embedded?.let(::scaledJpeg)
        if (jpeg == null) return if (target.exists()) target.absolutePath else null
        target.writeBytes(jpeg)
        return target.absolutePath
    }

    /** Copies a user-picked image as custom cover. */
    suspend fun setCustomCover(bookId: Long, sourceKey: String, image: Uri): Boolean = withContext(Dispatchers.IO) {
        val bytes = runCatching { image.toFile()?.readBytes() }.getOrNull() ?: return@withContext false
        val jpeg = scaledJpeg(bytes) ?: return@withContext false
        val target = File(coverDir, sha1(sourceKey) + "_custom_" + System.currentTimeMillis() + ".jpg")
        target.writeBytes(jpeg)
        repo.setCover(bookId, target.absolutePath, custom = true)
        true
    }

    /** Any image (JPEG, PNG, WebP …) as JPEG, at most [MAX_COVER_PX] on the longer side. */
    private fun scaledJpeg(bytes: ByteArray): ByteArray? = runCatching {
        val img = Image.makeFromEncoded(bytes)
        val longest = maxOf(img.width, img.height)
        val scale = if (longest > MAX_COVER_PX) MAX_COVER_PX.toFloat() / longest else 1f
        val w = (img.width * scale).toInt().coerceAtLeast(1)
        val h = (img.height * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap()
        bmp.allocN32Pixels(w, h, true)
        Canvas(bmp).drawImageRect(img, Rect.makeWH(w.toFloat(), h.toFloat()))
        Image.makeFromBitmap(bmp).encodeToData(EncodedImageFormat.JPEG, 90)?.bytes
    }.getOrNull()

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private class FileSource(private val raf: RandomAccessFile) : RandomAccessSource {
        override val length: Long = raf.length()
        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            raf.seek(position)
            return raf.read(buffer, offset, count)
        }
    }

    private companion object {
        const val TAG = "LibraryScanner"
        const val MAX_DEPTH = 10
        const val MAX_COVER_PX = 1000

        /** Root of books that Lauscher downloaded or converted itself. */
        const val ROOT_DOWNLOADS = "lauscher:downloads"
    }
}
