package com.hexotronic.fluxplayer.data

/** Ein abspielbarer Eintrag (lokal oder Netzwerk). Reines Kotlin, damit unit-testbar. */
data class MediaEntry(
    val uri: String,
    val title: String,
    val mimeType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val forceFfmpeg: Boolean = false,
    /** Untertitel vom Server (DLNA), wird als Spur mitgeladen */
    val subtitleUri: String? = null,
    /** Untertitel-Dateien neben dem Video (NAS): werden alle als Spuren angeboten, die erste ist vorgewählt */
    val subtitles: List<MediaSubtitle> = emptyList()
)

data class MediaSubtitle(val uri: String, val label: String, val lang: String = "")

/** Übergabe großer Playlists an den Player ohne Intent-Größenlimit (gleicher Prozess). */
object PlaylistHandoff {
    @Volatile private var entries: List<MediaEntry>? = null
    @Volatile private var startIndex: Int = 0

    fun put(list: List<MediaEntry>, index: Int) {
        entries = list
        startIndex = index
    }

    fun take(): Pair<List<MediaEntry>, Int>? {
        val e = entries ?: return null
        entries = null
        return e to startIndex
    }
}
