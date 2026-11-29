package io.github.hexotronic.lauscher.sync.core

import io.github.hexotronic.lauscher.analysis.core.Anchor
import io.github.hexotronic.lauscher.analysis.core.BookText
import io.github.hexotronic.lauscher.analysis.core.MiniJson
import io.github.hexotronic.lauscher.analysis.core.SceneCut
import io.github.hexotronic.lauscher.analysis.core.SceneMerger
import io.github.hexotronic.lauscher.analysis.core.TranscriptWindow
import io.github.hexotronic.lauscher.analysis.core.WindowMood
import io.github.hexotronic.lauscher.music.synth.Mood
import io.github.hexotronic.lauscher.music.synth.MusicCue
import io.github.hexotronic.lauscher.music.synth.Pace
import io.github.hexotronic.lauscher.music.synth.Setting
import kotlin.math.abs

/**
 * A book as another device knows it. The same audio files give the same title, length and number
 * of files everywhere, whatever folder they lie in – that is how analyses find their book.
 */
data class BookKey(val title: String, val author: String?, val durationMs: Long, val files: Int) {
    /** Score > 0 when [other] is the same recording; higher is surer. */
    fun match(other: BookKey): Int {
        if (files != other.files || durationMs <= 0 || other.durationMs <= 0) return 0
        // Durations read by different decoders differ by a few hundred milliseconds per file.
        val tolerance = maxOf(2_000L * files, durationMs / 500)
        if (abs(durationMs - other.durationMs) > tolerance) return 0
        val a = normalize(title)
        val b = normalize(other.title)
        return when {
            a == b -> 3
            a.isNotEmpty() && b.isNotEmpty() && (a.contains(b) || b.contains(a)) -> 2
            // Same length to the second with another title (tags edited on one device).
            abs(durationMs - other.durationMs) < 1_000 && files > 1 -> 1
            else -> 0
        }
    }

    companion object {
        fun normalize(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

        /** The entry of [candidates] that is the same book as [key], if any. */
        fun <T> best(key: BookKey, candidates: List<T>, keyOf: (T) -> BookKey): T? =
            candidates.map { it to key.match(keyOf(it)) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }
}

/** Everything the analysis found out about one book. */
data class BookAnalysis(
    val key: BookKey,
    val windows: List<WindowMood> = emptyList(),
    val transcripts: List<TranscriptWindow> = emptyList(),
    val cuts: List<SceneCut> = emptyList(),
    val story: String = "",
    val text: BookText? = null,
    val anchors: List<Anchor> = emptyList(),
    val textSource: String = "",
) {
    val isEmpty: Boolean get() = windows.isEmpty() && transcripts.isEmpty() && cuts.isEmpty() && story.isBlank() && text == null
    val corrections: Int get() = windows.count { it.source == SceneMerger.SOURCE_MANUAL }
}

/** What has to be written so the local analysis also holds what [BookAnalysis] brought in. */
data class MergeResult(
    val windows: List<WindowMood>,
    val transcripts: List<TranscriptWindow>,
    val cuts: List<SceneCut>,
    val story: String?,
    val text: BookText?,
    val anchors: List<Anchor>,
    val textSource: String,
) {
    val isEmpty: Boolean get() = windows.isEmpty() && transcripts.isEmpty() && cuts.isEmpty() && story == null && text == null
}

/**
 * Rules for joining the analyses of two devices:
 * - the listener's corrections ("manual") win over the AI, and local corrections are never replaced;
 * - otherwise the incoming side only fills gaps: a window or transcript is taken where nothing
 *   local overlaps it (the devices may analyse on different grids);
 * - refined scene changes, the story so far and the book text are taken when missing locally.
 */
object SyncMerge {
    fun merge(local: BookAnalysis, incoming: BookAnalysis): MergeResult {
        val localByStart = local.windows.associateBy { it.startMs }
        val windows = incoming.windows.filter { w ->
            val same = localByStart[w.startMs]
            when {
                same != null -> same.source != SceneMerger.SOURCE_MANUAL && w.source == SceneMerger.SOURCE_MANUAL && same.endMs == w.endMs
                else -> local.windows.none { overlaps(it.startMs, it.endMs, w.startMs, w.endMs) }
            }
        }
        val transcripts = incoming.transcripts.filter { t ->
            local.transcripts.none { overlaps(it.startMs, it.endMs, t.startMs, t.endMs) }
        }
        val cutStarts = local.cuts.map { it.afterMs }.toSet()
        val cuts = incoming.cuts.filter { it.afterMs !in cutStarts }
        val story = incoming.story.takeIf { local.story.isBlank() && it.isNotBlank() }
        val takeText = local.text == null && incoming.text != null
        return MergeResult(
            windows = windows,
            transcripts = transcripts,
            cuts = cuts,
            story = story,
            text = if (takeText) incoming.text else null,
            anchors = if (takeText) incoming.anchors else emptyList(),
            textSource = if (takeText) incoming.textSource else "",
        )
    }

    private fun overlaps(a0: Long, a1: Long, b0: Long, b1: Long): Boolean = a0 < b1 && b0 < a1
}

/** The content of the cloud file (lauscher-sync.json inside the ZIP). */
data class SyncPackage(
    val books: List<BookAnalysis>,
    /** Pieces of the music library the other device has, and which it likes or hides. */
    val musicInstalled: Set<String> = emptySet(),
    val musicLiked: Set<String> = emptySet(),
    val musicHidden: Set<String> = emptySet(),
    val exportedAt: Long = 0,
    val device: String = "",
) {
    fun toJson(): String = MiniJson.write(
        mapOf(
            "app" to APP,
            "version" to VERSION,
            "exportedAt" to exportedAt,
            "device" to device,
            "music" to mapOf(
                "installed" to musicInstalled.sorted(),
                "liked" to musicLiked.sorted(),
                "hidden" to musicHidden.sorted(),
            ),
            "books" to books.map(::bookJson),
        ),
    )

    companion object {
        const val APP = "Lauscher"
        const val VERSION = 1

        /** Name of the JSON inside the ZIP; music files lie under [MUSIC_DIR]. */
        const val ENTRY = "lauscher-sync.json"
        const val MUSIC_DIR = "musik/"

        private fun bookJson(b: BookAnalysis): Map<String, Any?> = mapOf(
            "title" to b.key.title,
            "author" to b.key.author,
            "durationMs" to b.key.durationMs,
            "files" to b.key.files,
            "windows" to b.windows.map { w ->
                mapOf(
                    "s" to w.startMs, "e" to w.endMs, "mood" to w.mood?.name, "level" to w.level, "title" to w.title,
                    "source" to w.source, "setting" to w.setting?.name, "cues" to MusicCue.toText(w.cues), "pace" to w.pace?.name,
                )
            },
            "transcripts" to b.transcripts.map { mapOf("s" to it.startMs, "e" to it.endMs, "text" to it.text) },
            "cuts" to b.cuts.map { listOf(it.afterMs, it.cutMs) },
            "story" to b.story,
            "text" to b.text?.let { t ->
                mapOf(
                    "text" to t.text,
                    "chapters" to t.chapters.map { listOf(it.start, it.title) },
                    "anchors" to b.anchors.map { listOf(it.timeMs, it.char) },
                    "source" to b.textSource,
                )
            },
        )

        fun fromJson(text: String): SyncPackage {
            val root = MiniJson.parse(text) as? Map<*, *> ?: error("Keine Lauscher-Abgleichsdatei")
            require(root["app"] == APP) { "Keine Lauscher-Abgleichsdatei" }
            val version = (root["version"] as? Number)?.toInt() ?: 0
            require(version in 1..VERSION) { "Diese Abgleichsdatei ist von einer neueren Lauscher-Version – bitte Lauscher aktualisieren" }
            val music = root["music"] as? Map<*, *>
            fun strings(v: Any?): Set<String> = (v as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()
            return SyncPackage(
                books = (root["books"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let(::book) },
                musicInstalled = strings(music?.get("installed")),
                musicLiked = strings(music?.get("liked")),
                musicHidden = strings(music?.get("hidden")),
                exportedAt = (root["exportedAt"] as? Number)?.toLong() ?: 0,
                device = root["device"] as? String ?: "",
            )
        }

        private fun long(v: Any?): Long = (v as? Number)?.toLong() ?: 0L
        private fun str(v: Any?): String? = v as? String

        private fun book(o: Map<*, *>): BookAnalysis? {
            val key = BookKey(str(o["title"]) ?: return null, str(o["author"]), long(o["durationMs"]), long(o["files"]).toInt())
            val windows = (o["windows"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>) }.map { w ->
                WindowMood(
                    startMs = long(w["s"]),
                    endMs = long(w["e"]),
                    mood = Mood.parse(str(w["mood"])),
                    level = long(w["level"]).toInt(),
                    title = str(w["title"]).orEmpty(),
                    source = str(w["source"]).orEmpty(),
                    setting = Setting.parse(str(w["setting"])),
                    cues = MusicCue.parseList(str(w["cues"])),
                    pace = Pace.parse(str(w["pace"])),
                )
            }
            val transcripts = (o["transcripts"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.map { t ->
                TranscriptWindow(long(t["s"]), long(t["e"]), str(t["text"]).orEmpty())
            }
            val cuts = (o["cuts"] as? List<*>).orEmpty().mapNotNull { c -> (c as? List<*>)?.takeIf { it.size == 2 } }
                .map { SceneCut(long(it[0]), long(it[1])) }
            val textObj = o["text"] as? Map<*, *>
            val text = textObj?.let { t ->
                BookText(
                    str(t["text"]).orEmpty(),
                    (t["chapters"] as? List<*>).orEmpty().mapNotNull { c -> (c as? List<*>)?.takeIf { it.size == 2 } }
                        .map { BookText.TextChapter(str(it[1]).orEmpty(), long(it[0]).toInt()) },
                )
            }
            val anchors = (textObj?.get("anchors") as? List<*>).orEmpty().mapNotNull { a -> (a as? List<*>)?.takeIf { it.size == 2 } }
                .map { Anchor(long(it[0]), long(it[1]).toInt()) }
            return BookAnalysis(
                key = key,
                windows = windows,
                transcripts = transcripts,
                cuts = cuts,
                story = str(o["story"]).orEmpty(),
                text = text,
                anchors = anchors,
                textSource = str(textObj?.get("source")).orEmpty(),
            )
        }
    }
}
