package android.content

import android.database.Cursor
import android.database.RowsCursor
import android.net.Uri
import android.provider.OpenableColumns
import io.github.hexotronic.lauscher.desktop.toFile
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/**
 * Opens what a Uri points to. On the desktop every Uri the app hands out is a file
 * (file:///C:/…), so this mostly opens files; http(s) is read directly.
 */
class ContentResolver private constructor() {
    fun openInputStream(uri: Uri): InputStream? {
        uri.toFile()?.let { return if (it.isFile) it.inputStream() else null }
        return when (uri.scheme) {
            "http", "https" -> URI(uri.toString()).toURL().openStream()
            else -> null
        }
    }

    fun openOutputStream(uri: Uri): OutputStream? = openOutputStream(uri, "w")

    fun openOutputStream(uri: Uri, mode: String): OutputStream? {
        val file = uri.toFile() ?: return null
        file.parentFile?.mkdirs()
        return FileOutputStream(file, mode.contains('a'))
    }

    fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val file = uri.toFile() ?: return null
        if (!file.exists()) return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = Array<Any?>(columns.size) { i ->
            when (columns[i]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        return RowsCursor(columns, listOf(row))
    }

    fun getType(uri: Uri): String? {
        val name = uri.toFile()?.name ?: uri.lastPathSegment ?: return null
        return mimeOf(name)
    }

    fun takePersistableUriPermission(uri: Uri, modeFlags: Int) = Unit

    fun releasePersistableUriPermission(uri: Uri, modeFlags: Int) = Unit

    companion object {
        val instance = ContentResolver()

        private val types = mapOf(
            "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "aac" to "audio/aac", "mp4" to "video/mp4",
            "m4v" to "video/mp4", "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/opus", "flac" to "audio/flac",
            "wav" to "audio/wav", "wma" to "audio/x-ms-wma", "webm" to "video/webm", "mkv" to "video/x-matroska",
            "avi" to "video/x-msvideo", "mov" to "video/quicktime", "3gp" to "video/3gpp", "txt" to "text/plain",
            "html" to "text/html", "htm" to "text/html", "xhtml" to "application/xhtml+xml", "epub" to "application/epub+zip",
            "json" to "application/json", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
            "webp" to "image/webp", "gguf" to "application/octet-stream", "bin" to "application/octet-stream",
        )

        fun mimeOf(name: String): String? = types[name.substringAfterLast('.', "").lowercase()]

        fun isAudioOrVideo(file: File): Boolean = mimeOf(file.name)?.let { it.startsWith("audio/") || it.startsWith("video/") } == true
    }
}
