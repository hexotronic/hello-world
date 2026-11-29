package io.github.hexotronic.lauscher.download

import android.content.Context
import android.net.Uri
import io.github.hexotronic.lauscher.desktop.DesktopPaths
import io.github.hexotronic.lauscher.desktop.toFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Where downloaded books are saved, one subfolder per book: by default "Musik\Hörbücher\Lauscher"
 * in the user's profile, or a folder the listener picked (for example their audiobook folder).
 */
class DownloadStore(private val context: Context) {
    /**
     * A file being written; [finish] makes it final, [discard] removes it. [folderDocId] is the
     * path of the book's folder.
     */
    class Target(
        val uri: Uri,
        val name: String,
        val folderDocId: String?,
        private val open: () -> OutputStream,
        private val done: () -> Unit,
        private val drop: () -> Unit,
    ) {
        fun openStream(): OutputStream = open()
        fun finish() = done()
        fun discard() = drop()
    }

    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    /** The folder the listener picked, or null for the default. */
    val treeUri: Uri?
        get() = prefs.getString(KEY_TREE, null)?.let(Uri::parse)

    fun useFolder(tree: Uri) {
        prefs.edit().putString(KEY_TREE, tree.toString()).apply()
    }

    fun useDefault() {
        prefs.edit().remove(KEY_TREE).apply()
    }

    private val base: File
        get() = treeUri?.toFile() ?: File(DesktopPaths.userMusic, BASE)

    val location: String get() = base.absolutePath

    fun create(folder: String, name: String, mime: String): Target {
        val dir = File(base, folder)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException(
                if (treeUri != null) "Der Speicherordner ist nicht erreichbar – bitte unter „Herunterladen“ neu wählen" else "Ordner ${dir.absolutePath} kann nicht angelegt werden",
            )
        }
        var file = File(dir, name)
        var n = 1
        while (file.exists()) file = File(dir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.')).also { n++ }
        val part = File(dir, file.name + ".part")
        val final = file
        return Target(
            Uri.fromFile(final),
            final.name,
            folderDocId = dir.absolutePath,
            open = { FileOutputStream(part) },
            done = {
                if (!part.renameTo(final)) {
                    part.copyTo(final, overwrite = true)
                    part.delete()
                }
            },
            drop = {
                part.delete()
                final.delete()
            },
        )
    }

    companion object {
        val BASE = "Hörbücher" + File.separator + "Lauscher"
        private const val KEY_TREE = "tree"

        fun mimeOf(extension: String): String = when (extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "m4b", "mp4", "aac" -> "audio/mp4"
            "webm" -> "audio/webm"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            else -> "audio/*"
        }
    }
}
