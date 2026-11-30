package io.github.hexotronic.lauscher.desktop

import java.io.File

/** Where the desktop app keeps its data and finds the tools shipped with it. */
object DesktopPaths {
    val isWindows: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")

    /**
     * User data: %LOCALAPPDATA%\LauscherDaten on Windows (models are large, so not the roaming
     * profile), ~/.local/share/lauscher elsewhere. LAUSCHER_HOME overrides both (tests, portable use).
     *
     * Not %LOCALAPPDATA%\Lauscher: the installer puts the program there, and an update replaces
     * that folder – the models, the library and the settings must survive it.
     */
    val home: File by lazy {
        val custom = System.getenv("LAUSCHER_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        val dir = custom ?: if (isWindows) {
            val local = File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"))
            File(local, "LauscherDaten").also { moveOldData(File(local, "Lauscher"), it) }
        } else {
            File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "lauscher")
        }
        dir.apply { mkdirs() }
    }

    /** Data of earlier versions lay in the program folder; it moves out once (same drive: instant). */
    internal fun moveOldData(old: File, target: File) {
        val parts = listOf("files", "databases", "prefs", "cache", "lauscher.log")
        if (target.exists() || parts.none { File(old, it).exists() }) return
        target.mkdirs()
        for (name in parts) {
            val from = File(old, name)
            if (!from.exists()) continue
            runCatching { java.nio.file.Files.move(from.toPath(), File(target, name).toPath()) }
                .onFailure { System.err.println("Lauscher: $from konnte nicht verschoben werden: ${it.message}") }
        }
        // Covers and the demo book are stored with their full path.
        val db = File(target, "databases/lauscher.db")
        if (!db.isFile) return
        runCatching {
            Class.forName("org.sqlite.JDBC")
            java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.absolutePath).use { conn ->
                fun rewrite(sql: String, from: String, to: String) = conn.prepareStatement(sql).use {
                    it.setString(1, from)
                    it.setString(2, to)
                    it.setString(3, from)
                    it.executeUpdate()
                }
                val oldFiles = File(old, "files").absolutePath
                val newFiles = File(target, "files").absolutePath
                rewrite("UPDATE books SET cover_path = replace(cover_path, ?, ?) WHERE substr(cover_path, 1, length(?3)) = ?3", oldFiles, newFiles)
                val oldUri = android.net.Uri.fromFile(File(old, "files")).toString()
                val newUri = android.net.Uri.fromFile(File(target, "files")).toString()
                rewrite("UPDATE tracks SET uri = replace(uri, ?, ?) WHERE substr(uri, 1, length(?3)) = ?3", oldUri, newUri)
            }
        }.onFailure { System.err.println("Lauscher: Pfade in der Datenbank nicht angepasst: ${it.message}") }
    }

    val files: File get() = File(home, "files").apply { mkdirs() }
    val cache: File get() = File(home, "cache").apply { mkdirs() }
    val prefs: File get() = File(home, "prefs").apply { mkdirs() }
    val databases: File get() = File(home, "databases").apply { mkdirs() }

    /** The folder with ffmpeg and the native libraries that ship with the installed app. */
    val resources: File? by lazy {
        System.getProperty("compose.application.resources.dir")?.let(::File)?.takeIf { it.isDirectory }
            ?: System.getenv("LAUSCHER_NATIVE")?.let(::File)?.takeIf { it.isDirectory }
    }

    /** An executable shipped with the app (ffmpeg, ffprobe), otherwise the one on the PATH. */
    fun tool(name: String): String {
        val exe = if (isWindows) "$name.exe" else name
        resources?.let { File(it, exe) }?.takeIf { it.isFile }?.let { return it.absolutePath }
        return exe
    }

    /** A native library shipped with the app (lauscher_llm.dll …), or null. */
    fun library(name: String): File? {
        val file = System.mapLibraryName(name)
        return listOfNotNull(resources, File(System.getProperty("user.dir"))).map { File(it, file) }.firstOrNull { it.isFile }
    }

    val userHome: File get() = File(System.getProperty("user.home"))
    val userMusic: File get() = File(userHome, "Music")
    val userDownloads: File get() = File(userHome, "Downloads")
}
