package com.hexotronic.fluxplayer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Was für ein einzelnes Video gewählt wurde: Tonspur, Untertitel (oder bewusst aus) und Untertitel-Versatz.
 * Spuren werden über „Sprache|Name|Nummer“ wiedererkannt (siehe [TrackKey]).
 */
data class FileState(
    val audio: String? = null,
    val text: String? = null,
    val textOff: Boolean = false,
    val subDelayMs: Long = 0L,
    /** Lesezeichen (sortiert) – werden immer gespeichert, auch wenn „Spuren pro Video merken“ aus ist */
    val bookmarks: List<Bookmark> = emptyList()
)

/** Lesezeichen: Stelle in ms und Name */
data class Bookmark(val ms: Long, val name: String)

/** Schlüssel einer Spur und Wiederfinden in einer Liste (gleiche Sprache + Name, sonst gleiche Sprache, sonst Nummer). */
object TrackKey {
    fun of(language: String?, label: String?, index: Int): String = listOf(language.orEmpty(), label.orEmpty(), index.toString()).joinToString("|")

    /** [candidates]: (Sprache, Name) in Spur-Reihenfolge -> Index oder -1 */
    fun find(key: String?, candidates: List<Pair<String?, String?>>): Int {
        if (key.isNullOrEmpty() || candidates.isEmpty()) return -1
        val p = key.split("|")
        if (p.size < 3) return -1
        val lang = p[0]
        val label = p[1]
        val idx = p[2].toIntOrNull() ?: -1
        candidates.forEachIndexed { i, (l, n) -> if (l.orEmpty() == lang && n.orEmpty() == label && (lang.isNotEmpty() || label.isNotEmpty())) return i }
        if (lang.isNotEmpty()) candidates.forEachIndexed { i, (l, _) -> if (l.orEmpty() == lang) return i }
        return if (idx in candidates.indices) idx else -1
    }
}

class FileStateStore(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("flux_file_state", Context.MODE_PRIVATE)

    @Synchronized
    fun get(uri: String): FileState? {
        val o = load().optJSONObject(uri) ?: return null
        return FileState(
            o.optString("a").ifEmpty { null },
            o.optString("t").ifEmpty { null },
            o.optBoolean("off"),
            o.optLong("d"),
            o.optJSONArray("bm")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { b -> Bookmark(b.optLong("t"), b.optString("n")) } }.sortedBy { it.ms }
            }.orEmpty()
        )
    }

    @Synchronized
    fun update(uri: String, change: (FileState) -> FileState) {
        val all = load()
        val cur = get(uri) ?: FileState()
        val n = change(cur)
        all.remove(uri)
        val o = JSONObject()
        n.audio?.let { o.put("a", it) }
        n.text?.let { o.put("t", it) }
        if (n.textOff) o.put("off", true)
        if (n.subDelayMs != 0L) o.put("d", n.subDelayMs)
        if (n.bookmarks.isNotEmpty()) o.put("bm", JSONArray().apply { n.bookmarks.forEach { put(JSONObject().put("t", it.ms).put("n", it.name)) } })
        // ältestes zuerst entfernen (Einfügereihenfolge von JSONObject ist nicht garantiert -> Zeitstempel)
        o.put("l", System.currentTimeMillis())
        all.put(uri, o)
        if (all.length() > MAX) {
            // Videos mit Lesezeichen zuletzt entfernen
            val keys = all.keys().asSequence().toList().sortedWith(compareBy({ if (all.optJSONObject(it)?.has("bm") == true) 1 else 0 }, { all.optJSONObject(it)?.optLong("l") ?: 0L }))
            keys.take(all.length() - MAX).forEach { all.remove(it) }
        }
        sp.edit().putString(KEY, all.toString()).apply()
    }

    @Synchronized
    fun clear() = sp.edit().remove(KEY).apply()

    private fun load(): JSONObject = try {
        JSONObject(sp.getString(KEY, null) ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    private companion object {
        const val KEY = "files"
        const val MAX = 300
    }
}
