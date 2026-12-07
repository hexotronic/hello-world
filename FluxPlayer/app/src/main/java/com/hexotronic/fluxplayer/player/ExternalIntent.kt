package com.hexotronic.fluxplayer.player

import android.content.Intent
import android.net.Uri
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.data.MediaSubtitle

/**
 * Videos aus anderen Apps (Downloader wie VidGrab, Browser, Anime-/Stream-Apps): Was sie einem externen Player
 * mitgeben, folgt meist den Konventionen von MX Player bzw. VLC. Hier wird alles davon ausgelesen – Titel,
 * Kopfzeilen (Referer/User-Agent/Cookie, ohne die viele Links mit 403 abgelehnt werden), Startposition,
 * Untertitel und ganze Listen.
 */
object ExternalIntent {
    /** Kopfzeilen: MX „headers“ (String[] Name, Wert, Name, Wert …), Browser.EXTRA_HEADERS (Bundle), einzelne Extras */
    fun headers(intent: Intent): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching {
            intent.getStringArrayExtra("headers")?.let { arr ->
                var i = 0
                while (i + 1 < arr.size) {
                    val k = arr[i]?.trim().orEmpty()
                    if (k.isNotEmpty() && arr[i + 1] != null) out[k] = arr[i + 1]
                    i += 2
                }
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            (intent.getBundleExtra("com.android.browser.headers") ?: intent.getBundleExtra("android.media.intent.extra.HTTP_HEADERS"))?.let { b ->
                for (k in b.keySet()) b.getString(k)?.let { if (k.isNotBlank()) out[k] = it }
            }
        }
        // einzelne Angaben mancher Apps
        for ((extra, header) in listOf("User-Agent" to "User-Agent", "user_agent" to "User-Agent", "Referer" to "Referer", "referer" to "Referer", "Cookie" to "Cookie", "cookie" to "Cookie")) {
            runCatching { intent.getStringExtra(extra) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { v ->
                if (out.keys.none { it.equals(header, true) }) out[header] = v
            }
        }
        return out
    }

    /** Titel: „title“ (MX/VLC/mpv), Intent.EXTRA_TITLE, „filename“ */
    fun title(intent: Intent): String? = listOf("title", Intent.EXTRA_TITLE, "filename", "name", "android.intent.extra.SUBJECT")
        .firstNotNullOfOrNull { k -> runCatching { intent.getStringExtra(k) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } }

    /** Startposition in ms: „position“ (MX: int, VLC: long); VLC „from_start“ = von vorne */
    fun startMs(intent: Intent): Long {
        if (intent.getBooleanExtra("from_start", false)) return 0L
        val v = intent.extras?.let { b ->
            @Suppress("DEPRECATION")
            when (val p = b.get("position")) {
                is Int -> p.toLong()
                is Long -> p
                is String -> p.toLongOrNull()
                else -> null
            }
        } ?: 0L
        return v.coerceAtLeast(0L)
    }

    /** Untertitel: MX „subs“ (Uri[]) + „subs.name“ (String[]), „subs.enable“ (vorgewählt); VLC „subtitles_location“ */
    fun subtitles(intent: Intent): List<MediaSubtitle> {
        val subs = uris(intent, "subs")
        val names = runCatching { intent.getStringArrayExtra("subs.name") }.getOrNull()
        val enabled = uris(intent, "subs.enable").map { it.toString() }.toSet()
        val list = subs.mapIndexed { i, u ->
            MediaSubtitle(u.toString(), names?.getOrNull(i)?.takeIf { it.isNotBlank() } ?: (u.lastPathSegment ?: "Untertitel ${i + 1}"))
        }.sortedByDescending { it.uri in enabled }.toMutableList()
        runCatching { intent.getStringExtra("subtitles_location") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { loc ->
            val u = if (loc.startsWith("/")) Uri.fromFile(java.io.File(loc)).toString() else loc
            if (list.none { it.uri == u }) list.add(0, MediaSubtitle(u, Uri.parse(u).lastPathSegment ?: "Untertitel"))
        }
        return list
    }

    /**
     * Ganze Liste: MX „video_list“ (Uri[]) + „video_list.name“ (String[]). Das übergebene Video ([current]) ist
     * darin enthalten; Rückgabe null, wenn keine Liste dabei ist.
     */
    fun playlist(intent: Intent, current: String, headers: Map<String, String>): Pair<List<MediaEntry>, Int>? {
        val uris = uris(intent, "video_list")
        if (uris.size < 2) return null
        val names = runCatching { intent.getStringArrayExtra("video_list.name") }.getOrNull()
        val entries = uris.mapIndexed { i, u ->
            MediaEntry(u.toString(), names?.getOrNull(i)?.takeIf { it.isNotBlank() } ?: (u.lastPathSegment ?: "Video ${i + 1}"), headers = headers)
        }
        val idx = entries.indexOfFirst { it.uri == current }.takeIf { it >= 0 } ?: return null
        return entries to idx
    }

    /** Mehrere geteilte Dateien (ACTION_SEND_MULTIPLE) */
    fun streams(intent: Intent): List<Uri> = uris(intent, Intent.EXTRA_STREAM)

    private fun uris(intent: Intent, key: String): List<Uri> = runCatching {
        @Suppress("DEPRECATION")
        val raw: Any? = intent.extras?.get(key)
        when (raw) {
            is Uri -> listOf(raw)
            is Array<*> -> raw.mapNotNull { it as? Uri ?: (it as? String)?.let(Uri::parse) }
            is ArrayList<*> -> raw.mapNotNull { it as? Uri ?: (it as? String)?.let(Uri::parse) }
            is String -> listOf(Uri.parse(raw))
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}
