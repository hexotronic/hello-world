package com.hexotronic.fluxplayer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryEntry(
    val uri: String,
    val title: String,
    val position: Long,
    val duration: Long,
    val lastPlayed: Long,
    /** bis (fast) zum Ende gesehen */
    val watched: Boolean = false,
    /** Abgleich „Weiterschauen“: Schlüssel vom anderen Gerät (sonst aus Adresse/Titel) */
    val syncKey: String = "",
    /** Video eines gekoppelten Geräts: dessen Kennung und die Datei in seiner Bibliothek (Adresse wird neu geholt) */
    val peer: String = "",
    val media: String = ""
) {
    val remote: Boolean get() = peer.isNotEmpty() && media.isNotEmpty()
    val progress: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    /** angefangen, aber nicht fertig -> „Weiterschauen“ */
    val inProgress: Boolean get() = !watched && position >= 5000 && (duration <= 0 || position < duration - 8000)
}

/** Verlauf mit Wiedergabepositionen (für „Fortsetzen“). */
class HistoryStore(context: Context) {
    private val app = context.applicationContext
    private val sp = app.getSharedPreferences("flux_history", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<HistoryEntry> {
        val raw = sp.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                HistoryEntry(
                    o.getString("u"), o.optString("t"), o.optLong("p"), o.optLong("d"), o.optLong("l"), o.optBoolean("w"),
                    o.optString("k"), o.optString("pe"), o.optString("m")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun get(uri: String): HistoryEntry? = all().firstOrNull { it.uri == uri }

    @Synchronized
    fun save(uri: String, title: String, position: Long, duration: Long, watched: Boolean = false) {
        // einmal fertig gesehen bleibt „gesehen“, bis erneut ein gutes Stück geschaut wird
        val before = get(uri)
        val w = watched || (before?.watched == true && (duration <= 0 || position < duration * 0.1 || position > duration - 8000))
        val entry = HistoryEntry(uri, title, position, duration, System.currentTimeMillis(), w, before?.syncKey ?: "", before?.peer ?: "", before?.media ?: "")
        write(listOf(entry) + all().filter { it.uri != uri })
    }

    /**
     * Stand von einem gekoppelten Gerät übernehmen („Weiterschauen“): Position bzw. fertig gesehen mit dem Zeitpunkt
     * von dort (nicht jetzt – sonst ginge es beim nächsten Abgleich hin und her). Ohne Eintrag wird einer angelegt.
     */
    @Synchronized
    fun applySync(uri: String, title: String, position: Long, duration: Long, updated: Long, done: Boolean,
                  syncKey: String = "", peer: String = "", media: String = "") {
        val before = get(uri)
        val entry = HistoryEntry(
            uri, before?.title?.takeIf { it.isNotEmpty() } ?: title, if (done) 0 else position,
            if (duration > 0) duration else before?.duration ?: 0, updated, done,
            syncKey.ifEmpty { before?.syncKey ?: "" }, peer.ifEmpty { before?.peer ?: "" }, media.ifEmpty { before?.media ?: "" }
        )
        write((all().filter { it.uri != uri } + entry).sortedByDescending { it.lastPlayed })
    }

    /** Neue Adresse für einen Eintrag (Video eines gekoppelten Geräts, dessen IP sich geändert hat) */
    @Synchronized
    fun rename(from: String, to: String) {
        if (from == to) return
        val list = all()
        val e = list.firstOrNull { it.uri == from } ?: return
        write(list.filter { it.uri != to }.map { if (it === e) e.copy(uri = to) else it })
    }

    @Synchronized
    fun remove(uri: String) = write(all().filter { it.uri != uri })

    @Synchronized
    fun clear() {
        sp.edit().remove(KEY).apply()
        com.hexotronic.fluxplayer.widget.ContinueWidget.requestUpdate(app)
    }

    private fun write(list: List<HistoryEntry>) {
        val arr = JSONArray()
        for (e in list.take(MAX)) {
            arr.put(
                JSONObject().put("u", e.uri).put("t", e.title).put("p", e.position)
                    .put("d", e.duration).put("l", e.lastPlayed).apply {
                        if (e.watched) put("w", true)
                        if (e.syncKey.isNotEmpty()) put("k", e.syncKey)
                        if (e.peer.isNotEmpty()) put("pe", e.peer)
                        if (e.media.isNotEmpty()) put("m", e.media)
                    }
            )
        }
        sp.edit().putString(KEY, arr.toString()).apply()
        // Startbildschirm-Widget „Weiterschauen“ nachziehen
        com.hexotronic.fluxplayer.widget.ContinueWidget.requestUpdate(app)
    }

    private companion object {
        const val KEY = "entries"
        const val MAX = 300
    }
}
