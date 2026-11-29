package io.github.hexotronic.lauscher.desktop

import java.io.File

/** Where the desktop app keeps its data and finds the tools shipped with it. */
object DesktopPaths {
    val isWindows: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")

    /**
     * User data: %LOCALAPPDATA%\Lauscher on Windows (models are large, so not the roaming profile),
     * ~/.local/share/lauscher elsewhere. LAUSCHER_HOME overrides both (tests, portable use).
     */
    val home: File by lazy {
        val custom = System.getenv("LAUSCHER_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        val dir = custom ?: if (isWindows) {
            File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Lauscher")
        } else {
            File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "lauscher")
        }
        dir.apply { mkdirs() }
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
