package com.hexotronic.fluxplayer.player

import java.util.Locale

/**
 * Qualitätsstufen eines Videos für die Schnellwahl in der Steuerleiste: Stufen eines HLS/DASH-Streams
 * (Videospuren mit verschiedenen Auflösungen) oder mehrere Fassungen desselben Videos von einer Webseite.
 */
object Quality {
    /** Eine Spur bzw. Fassung: Höhe in Pixeln, Bitrate (bit/s, ≤0 = unbekannt), Bildrate (≤0 = unbekannt) */
    data class Track(val height: Int, val width: Int, val bitrate: Int, val fps: Float, val key: Any?)

    /**
     * Wählbare Stufen: je Höhe die Spur mit der höchsten Bitrate, absteigend sortiert. Weniger als zwei
     * verschiedene Höhen -> keine Auswahl (leere Liste).
     */
    fun levels(tracks: List<Track>): List<Track> {
        val byHeight = tracks.filter { it.height > 0 }.groupBy { it.height }
            .map { (_, list) -> list.maxBy { it.bitrate } }
            .sortedByDescending { it.height }
        return if (byHeight.size >= 2) byHeight else emptyList()
    }

    /** „2160p (4K)“, „1080p60“, „720p“ */
    fun label(height: Int, fps: Float = 0f): String {
        val p = "${height}p" + if (fps > 32f) Math.round(fps).toString() else ""
        return when {
            height >= 2000 -> "$p (4K)"
            height >= 1400 -> "$p (2K)"
            else -> p
        }
    }

    /** Kurz für den Knopf: „4K“, „1080p“, „720p“ */
    fun short(height: Int): String = if (height >= 2000) "4K" else "${height}p"

    /** „5,2 Mbit/s“ */
    fun bitrate(bps: Int): String? = when {
        bps <= 0 -> null
        bps >= 1_000_000 -> String.format(Locale.GERMANY, "%.1f Mbit/s", bps / 1_000_000.0)
        else -> "${bps / 1000} kbit/s"
    }

    /**
     * Bevorzugte Stufe: die höchste, die [maxHeight] nicht überschreitet (sonst die niedrigste).
     * [levels] absteigend sortiert; Ergebnis Index oder -1 ([maxHeight] ≤ 0 = Automatisch).
     */
    fun pick(levels: List<Track>, maxHeight: Int): Int {
        if (maxHeight <= 0 || levels.isEmpty()) return -1
        val i = levels.indexOfFirst { it.height <= maxHeight }
        return if (i >= 0) i else levels.lastIndex
    }

    private val hint = Regex("""(?i)(?<![0-9])(4320|2160|1440|1080|720|576|540|480|360|240|144)(p|_?hd)?(?![0-9])""")
    private val hint4k = Regex("""(?i)(?<![a-z0-9])(4k|uhd)(?![a-z0-9])""")

    /** Auflösung aus einer Adresse/Beschriftung ablesen („…/video_720p.mp4“, „1080.mp4“, „…-4k.m3u8“) */
    fun heightHint(text: String): Int? {
        val path = text.substringBefore('?').substringAfterLast('/')
        // zuerst der Dateiname, dann der ganze Pfad (…/720/index.m3u8)
        for (s in listOf(path, text.substringBefore('?'))) {
            val m = hint.findAll(s).lastOrNull()
            if (m != null) return m.groupValues[1].toInt()
            if (hint4k.containsMatchIn(s)) return 2160
        }
        return null
    }
}
