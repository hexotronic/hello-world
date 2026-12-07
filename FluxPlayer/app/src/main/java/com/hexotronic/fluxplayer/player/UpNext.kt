package com.hexotronic.fluxplayer.player

/**
 * Countdown „Nächstes Video“ (wie am PC, PlayerFeatures.upNextWindow): Mit Abspann-Kapitel im letzten Teil läuft er ab
 * dessen Beginn [seconds] lang, danach geht es gleich weiter (der Rest des Abspanns wird übersprungen); sonst in den
 * letzten [seconds] Sekunden bis zum Ende. Aus (≤ 0) oder bei kurzen Videos (unter 1 min bzw. 3·Countdown): null.
 */
object UpNext {
    data class Window(val startMs: Long, val endMs: Long, val credits: Boolean)

    fun window(durationMs: Long, chapters: List<Chapter>, seconds: Int): Window? {
        val n = seconds * 1000L
        if (n <= 0 || durationMs <= 0 || durationMs < maxOf(60_000L, n * 3)) return null
        for (c in chapters.asReversed()) {
            if (ChapterReader.skipKind(c.title) == ChapterReader.Skip.CREDITS && c.startMs >= durationMs * 0.6 && c.startMs <= durationMs - n) {
                return Window(c.startMs, minOf(durationMs, c.startMs + n), true)
            }
        }
        return Window(durationMs - n, durationMs, false)
    }
}
