package com.hexotronic.fluxplayer.lan

import com.hexotronic.fluxplayer.data.HistoryEntry
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer
import kotlin.math.abs

/**
 * „Weiterschauen“ zwischen Handy und PC (FluxLink, GET /api/continue). Gegenstück zu
 * desktop/src/renderer/player/continue-sync.js – gleiche Testfälle in desktop/test/fixtures/continue-sync.json.
 * Dasselbe Video hat auf beiden Geräten andere Adressen; verglichen wird über einen Schlüssel aus dem Dateinamen.
 */
object ContinueSync {
    const val MIN_POS = 5000L
    const val MAX_ITEMS = 20

    private val MEDIA_EXT = Regex(
        "\\.(mkv|mp4|m4v|avi|mov|wmv|webm|flv|ts|m2ts|mts|mpg|mpeg|vob|ogv|3gp|rmvb|rm|divx|asf|m3u8|mpd|mp3|m4a|flac|ogg|opus|wav|aac)$",
        RegexOption.IGNORE_CASE
    )
    private val SEPARATORS = Regex("(?U)[\\s._-]+")
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val FLUX_PATH = Regex("/(media|cast)/[^/]+$")

    /** Eintrag für /api/continue (Zeiten in ms). [done] = fertig gesehen. */
    data class Item(
        val key: String, val title: String, val position: Long, val duration: Long, val updated: Long,
        val done: Boolean = false, val media: String? = null, val url: String? = null
    ) {
        fun toJson(): JSONObject = JSONObject().put("key", key).put("title", title).put("position", position)
            .put("duration", duration).put("updated", updated).apply {
                if (done) put("done", true)
                if (media != null) put("media", media)
                if (url != null) put("url", url)
            }

        companion object {
            fun fromJson(o: JSONObject) = Item(
                o.optString("key"), o.optString("title"), o.optDouble("position", 0.0).toLong(),
                o.optDouble("duration", 0.0).toLong(), o.optDouble("updated", 0.0).toLong(), o.optBoolean("done", false),
                o.optString("media").takeIf { it.isNotEmpty() && !o.isNull("media") },
                o.optString("url").takeIf { it.isNotEmpty() && !o.isNull("url") }
            )
        }
    }

    /** Eigenes Video für den Abgleich ([src] = Adresse im Verlauf) */
    data class Local(val key: String, val src: String, val position: Long, val duration: Long, val updated: Long, val done: Boolean = false)

    data class Update(val src: String, val position: Long, val duration: Long, val updated: Long, val done: Boolean)

    data class Plan(val updates: List<Update>, val extras: List<Item>)

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        s
    }

    /** Vergleichsschlüssel: Dateiname ohne Endung, sonst Titel (ohne Endung); klein, Trennzeichen vereinheitlicht */
    fun syncKey(src: String?, title: String?): String {
        val s = src ?: ""
        val isUrl = SCHEME.containsMatchIn(s)
        val path = if (isUrl) s.split('?', '#')[0] else s
        // FluxLink-Adressen (/media/<id>, /cast/<key>) haben keinen Dateinamen
        val base = if (isUrl && FLUX_PATH.containsMatchIn(path)) "" else decode(path.split('/', '\\').last())
        var stem = if (MEDIA_EXT.containsMatchIn(base)) base.replace(MEDIA_EXT, "") else ""
        if (stem.isEmpty()) stem = (title ?: "").trim().replace(MEDIA_EXT, "")
        return Normalizer.normalize(stem, Normalizer.Form.NFC).lowercase().replace(SEPARATORS, " ").trim()
    }

    /** Titel zum Anzeigen: ohne Dateiendung */
    fun displayTitle(title: String?): String {
        val t = (title ?: "").trim()
        return t.replace(MEDIA_EXT, "").ifEmpty { t }
    }

    /** Adresse, die ein anderes Gerät selbst öffnen kann (Internet/Heimnetz), sonst null */
    fun sharableUrl(src: String?): String? {
        val s = src ?: return null
        if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(s)) return null
        val u = try {
            URI(s)
        } catch (_: Exception) {
            return null
        }
        val h = (u.host ?: return null).removePrefix("[").removeSuffix("]").lowercase()
        if (h == "localhost" || h.startsWith("127.") || h == "::1" || h == "0:0:0:0:0:0:0:1") return null
        if (Regex("^/(media|cast|mirror|remote)/").containsMatchIn(u.rawPath ?: "")) return null
        return s
    }

    /** Lokale Einträge aus dem Verlauf des Handys (neueste zuerst) */
    fun localList(history: List<HistoryEntry>): List<Local> = history.sortedByDescending { it.lastPlayed }.map {
        Local(it.syncKey.ifEmpty { syncKey(it.uri, it.title) }, it.uri, it.position, it.duration, it.lastPlayed, it.watched)
    }

    /**
     * Einträge für /api/continue: angefangene und fertig gesehene Videos aus dem Verlauf (höchstens 20, neueste zuerst).
     * [mediaIdFor] = Kennung in der FluxLink-Bibliothek dieses Geräts oder null.
     */
    fun localItems(history: List<HistoryEntry>, mediaIdFor: (String) -> String?): List<Item> {
        val out = ArrayList<Item>()
        val seen = HashSet<String>()
        for (h in history.sortedByDescending { it.lastPlayed }) {
            if (!seen.add(h.uri)) continue
            val key = h.syncKey.ifEmpty { syncKey(h.uri, h.title) }
            if (key.isEmpty()) continue
            val item = when {
                h.watched -> Item(key, h.title, 0, h.duration, h.lastPlayed, done = true)
                h.inProgress -> {
                    val media = mediaIdFor(h.uri)
                    Item(key, h.title, h.position, h.duration, h.lastPlayed, media = media, url = if (media == null) sharableUrl(h.uri) else null)
                }
                else -> null
            } ?: continue
            out += item
            if (out.size >= MAX_ITEMS) break
        }
        return out
    }

    /** Abgleich mit den Einträgen eines anderen Geräts – wie plan() in continue-sync.js */
    fun plan(local: List<Local>, remote: List<Item>): Plan {
        val byKey = LinkedHashMap<String, Local>()
        for (l in local) if (l.key.isNotEmpty() && !byKey.containsKey(l.key)) byKey[l.key] = l
        val updates = ArrayList<Update>()
        val extras = ArrayList<Item>()
        val done = HashSet<String>()
        val list = remote.filter { it.key.isNotEmpty() && (it.done || it.position >= MIN_POS) }.sortedByDescending { it.updated }
        for (r in list) {
            if (!done.add(r.key)) continue
            val l = byKey[r.key]
            if (l != null) {
                // Zeitpunkt hier unbekannt (ältere Version) mit Position: nicht überschreiben
                if (l.updated <= 0 && l.position >= MIN_POS) continue
                if (r.updated <= l.updated + 2000) continue
                val duration = if (r.duration > 0) r.duration else l.duration
                if (r.done) {
                    if (!l.done) updates += Update(l.src, 0, duration, r.updated, true)
                } else if (l.done || abs(r.position - l.position) > 3000) {
                    updates += Update(l.src, r.position, duration, r.updated, false)
                }
            } else if (!r.done && (r.media != null || r.url != null)) {
                extras += Item(r.key, r.title.ifEmpty { r.key }, r.position, r.duration, r.updated, media = r.media, url = if (r.media == null) r.url else null)
            }
        }
        return Plan(updates, extras)
    }

    fun itemsJson(items: List<Item>): JSONArray = JSONArray().apply { items.take(MAX_ITEMS).forEach { put(it.toJson()) } }

    fun parseItems(arr: JSONArray?): List<Item> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Item::fromJson) }
    }
}
