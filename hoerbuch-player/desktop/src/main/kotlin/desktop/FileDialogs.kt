package io.github.hexotronic.lauscher.desktop

import java.awt.FileDialog
import java.awt.Frame
import java.awt.Window
import java.io.File
import javax.swing.JFileChooser

/** The system's open/save dialogs (Windows Explorer dialogs) for files and folders. */
object FileDialogs {
    /** The main window, parent of every dialog (set by main()). */
    @Volatile
    var window: Window? = null

    private var lastDir: File? = null

    private val extensions = mapOf(
        "audio" to listOf("mp3", "m4b", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "mp4", "webm"),
        "video" to listOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "3gp", "flv", "wmv", "ts"),
        "image" to listOf("jpg", "jpeg", "png", "webp", "bmp", "gif"),
        "text/plain" to listOf("txt"),
        "text/html" to listOf("html", "htm"),
        "application/xhtml+xml" to listOf("xhtml", "html"),
        "application/epub+zip" to listOf("epub"),
        "application/json" to listOf("json"),
        "application/zip" to listOf("zip"),
        "application/x-zip-compressed" to listOf("zip"),
    )

    /** File extensions for Android-style MIME filters (audio/ with a star, application/json …); empty means all. */
    fun extensionsFor(mimeTypes: Array<out String>): List<String> {
        if (mimeTypes.any { it == "*/*" || it == "application/octet-stream" }) return emptyList()
        return mimeTypes.flatMap { m ->
            extensions[m] ?: extensions[m.substringBefore('/')]?.takeIf { m.endsWith("/*") } ?: emptyList()
        }.distinct()
    }

    private fun frame(): Frame? = window as? Frame

    fun openFiles(title: String, mimeTypes: Array<out String>, multiple: Boolean): List<File> {
        val dialog = FileDialog(frame(), title, FileDialog.LOAD)
        dialog.isMultipleMode = multiple
        lastDir?.let { dialog.directory = it.absolutePath }
        val ext = extensionsFor(mimeTypes)
        if (ext.isNotEmpty()) {
            // Windows filters by the file name pattern; other systems use the filter below.
            if (DesktopPaths.isWindows) dialog.file = ext.joinToString(";") { "*.$it" }
            dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in ext }
        }
        dialog.isVisible = true
        val files = dialog.files?.toList().orEmpty().filter { it.exists() }
        files.firstOrNull()?.parentFile?.let { lastDir = it }
        return files
    }

    fun openFolder(title: String): File? {
        val chooser = JFileChooser(lastDir ?: DesktopPaths.userHome)
        chooser.dialogTitle = title
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        chooser.isAcceptAllFileFilterUsed = false
        val result = chooser.showOpenDialog(window)
        if (result != JFileChooser.APPROVE_OPTION) return null
        return chooser.selectedFile?.also { lastDir = it.parentFile ?: it }
    }

    fun saveFile(title: String, suggestedName: String): File? {
        val dialog = FileDialog(frame(), title, FileDialog.SAVE)
        dialog.directory = (lastDir ?: DesktopPaths.userDownloads.takeIf { it.isDirectory } ?: DesktopPaths.userHome).absolutePath
        dialog.file = suggestedName
        dialog.isVisible = true
        val name = dialog.file ?: return null
        val dir = dialog.directory ?: return null
        return File(dir, name).also { lastDir = it.parentFile }
    }
}
