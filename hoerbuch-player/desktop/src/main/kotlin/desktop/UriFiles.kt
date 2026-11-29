package io.github.hexotronic.lauscher.desktop

import android.net.Uri
import java.io.File

/**
 * The file a Uri stands for: file:///C:/… (also a bare path, as the shared code sometimes
 * stores plain paths), or null for http(s) and other schemes.
 */
fun Uri.toFile(): File? {
    val s = toString()
    return when {
        scheme == "file" -> {
            var p = path ?: return null
            // "/C:/Users/…" → "C:/Users/…"
            if (DesktopPaths.isWindows && p.length >= 3 && p[0] == '/' && p[2] == ':') p = p.substring(1)
            File(p)
        }
        scheme == null && s.isNotEmpty() -> File(s)
        // "C:\Hörbücher\…" parses as scheme "c".
        DesktopPaths.isWindows && scheme?.length == 1 -> File(s)
        else -> null
    }
}

fun File.toUri(): Uri = Uri.fromFile(this)

/** How a stored folder or file URI is shown: as the path Windows Explorer shows. */
fun displayPath(uri: String): String = Uri.parse(uri).toFile()?.path ?: Uri.decode(uri)
