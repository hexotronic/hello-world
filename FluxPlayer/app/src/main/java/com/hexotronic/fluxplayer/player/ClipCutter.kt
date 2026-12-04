package com.hexotronic.fluxplayer.player

import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * „Ausschnitt speichern“: kopiert einen Zeitbereich ohne Neukodierung (Originalqualität, Sekunden statt Minuten).
 * Der Anfang liegt auf dem Schlüsselbild davor; das Ende auf dem letzten Bild bis „Bis“.
 * Reine Logik mit austauschbarer Quelle/Ziel (MediaExtractor/MediaMuxer in ClipExport.kt, Attrappen im Test).
 */
object ClipCutter {
    data class Track(
        val index: Int,
        val mime: String,
        val language: String? = null,
        val durationUs: Long = 0,
        val maxInputSize: Int = 0,
        val rotation: Int = 0,
        /** android.media.MediaFormat der echten Quelle (für den Muxer) */
        val format: Any? = null
    ) {
        val isVideo get() = mime.startsWith("video/")
        val isAudio get() = mime.startsWith("audio/")
    }

    enum class Container(val label: String) { MP4("MP4"), WEBM("WebM"), MP3("MP3") }

    data class Plan(
        val container: Container?,
        val video: Track?,
        val audio: Track?,
        /** Hinweise (z. B. Tonspur nicht übernehmbar) */
        val notes: List<String> = emptyList(),
        /** nicht möglich – Grund */
        val error: String? = null
    ) {
        val audioOnly get() = video == null && audio != null
        val extension: String
            get() = when (container) {
                Container.MP4 -> if (audioOnly) "m4a" else "mp4"
                Container.WEBM -> "webm"
                Container.MP3 -> "mp3"
                null -> ""
            }
        val mimeType: String
            get() = when (container) {
                Container.MP4 -> if (audioOnly) "audio/mp4" else "video/mp4"
                Container.WEBM -> if (audioOnly) "audio/webm" else "video/webm"
                Container.MP3 -> "audio/mpeg"
                null -> ""
            }
        val summary: String
            get() = if (container == null) "" else listOfNotNull(
                container.label, video?.let { codecName(it.mime) }, audio?.let { codecName(it.mime) }
            ).joinToString(" · ")
    }

    private val MP4_VIDEO = setOf("video/avc", "video/hevc", "video/mp4v-es", "video/3gpp")
    private val MP4_AUDIO = setOf("audio/mp4a-latm", "audio/3gpp", "audio/amr-wb")
    private val WEBM_VIDEO = setOf("video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9")
    private val WEBM_AUDIO = setOf("audio/opus", "audio/vorbis")

    fun codecName(mime: String): String = when (mime.lowercase()) {
        "video/avc" -> "H.264"
        "video/hevc" -> "H.265"
        "video/mp4v-es" -> "MPEG-4"
        "video/3gpp" -> "H.263"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/mpeg2", "video/mpeg" -> "MPEG-2"
        "video/dolby-vision" -> "Dolby Vision"
        "audio/mp4a-latm" -> "AAC"
        "audio/ac3" -> "AC-3"
        "audio/eac3", "audio/eac3-joc" -> "E-AC-3"
        "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
        "audio/true-hd" -> "TrueHD"
        "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/flac" -> "FLAC"
        "audio/raw" -> "PCM"
        "audio/3gpp", "audio/amr-wb" -> "AMR"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    private val BIBLIOGRAPHIC = mapOf(
        "ger" to "de", "fre" to "fr", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "per" to "fa", "rum" to "ro",
        "slo" to "sk", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka", "ice" to "is", "mac" to "mk",
        "mao" to "mi", "may" to "ms", "tib" to "bo", "wel" to "cy"
    )
    private val ISO3 by lazy {
        Locale.getISOLanguages().mapNotNull { l -> runCatching { Locale(l).isO3Language to l }.getOrNull() }.toMap()
    }

    /** „deu“, „ger“, „de“, „de-DE“ → „de“ */
    fun normLang(lang: String?): String? {
        val l = lang?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotEmpty() && it != "und" } ?: return null
        if (l.length == 2) return l
        return BIBLIOGRAPHIC[l] ?: ISO3[l] ?: l
    }

    private fun pickAudio(audios: List<Track>, allowed: Set<String>, preferredLang: String?, notes: MutableList<String>): Track? {
        if (audios.isEmpty()) return null
        val want = normLang(preferredLang)
        val preferred = audios.firstOrNull { want != null && normLang(it.language) == want } ?: audios.first()
        if (preferred.mime in allowed) return preferred
        val alt = audios.firstOrNull { it.mime in allowed && want != null && normLang(it.language) == want } ?: audios.firstOrNull { it.mime in allowed }
        if (alt != null) {
            notes += "Tonspur ${codecName(preferred.mime)} lässt sich ohne Umwandeln nicht übernehmen – es wird die ${codecName(alt.mime)}-Tonspur" +
                (langName(alt.language)?.let { " ($it)" } ?: "") + " gespeichert."
            return alt
        }
        notes += "Der Ton (${codecName(preferred.mime)}) lässt sich ohne Umwandeln nicht übernehmen – der Ausschnitt wird ohne Ton gespeichert."
        return null
    }

    private fun langName(lang: String?): String? = normLang(lang)?.let { Locale(it).getDisplayLanguage(Locale.GERMAN).takeIf { n -> n.isNotBlank() && n != it } }

    /** Was gespeichert wird. [sdk] für Formate, die erst neuere Android-Versionen schreiben können. */
    fun plan(tracks: List<Track>, audioOnly: Boolean, preferredLang: String? = null, sdk: Int = 34): Plan {
        val video = tracks.firstOrNull { it.isVideo }
        val audios = tracks.filter { it.isAudio }
        val notes = ArrayList<String>()
        if (audioOnly || video == null) {
            if (audios.isEmpty()) return Plan(null, null, null, error = if (video == null) "Die Datei enthält keine Video- oder Tonspur." else "Das Video hat keinen Ton.")
            val want = normLang(preferredLang)
            val a = audios.firstOrNull { want != null && normLang(it.language) == want } ?: audios.first()
            val all = MP4_AUDIO + WEBM_AUDIO + "audio/mpeg"
            val pick = if (a.mime in all) a else audios.firstOrNull { it.mime in all }?.also {
                notes += "Tonspur ${codecName(a.mime)} lässt sich ohne Umwandeln nicht speichern – es wird die ${codecName(it.mime)}-Tonspur genommen."
            }
            if (pick == null) return Plan(null, null, null, error = "Das Tonformat ${codecName(a.mime)} lässt sich ohne Umwandeln nicht speichern.")
            val c = when (pick.mime) {
                in MP4_AUDIO -> Container.MP4
                in WEBM_AUDIO -> Container.WEBM
                else -> Container.MP3
            }
            return Plan(c, null, pick, notes)
        }
        val mp4Video = MP4_VIDEO + if (sdk >= 34) setOf("video/av01") else emptySet()
        return when (video.mime) {
            in mp4Video -> Plan(Container.MP4, video, pickAudio(audios, MP4_AUDIO, preferredLang, notes), notes)
            in WEBM_VIDEO -> Plan(Container.WEBM, video, pickAudio(audios, WEBM_AUDIO, preferredLang, notes), notes)
            else -> Plan(
                null, null, null,
                error = "Das Videoformat ${codecName(video.mime)} lässt sich auf dem Handy nicht ohne Umwandeln schneiden. " +
                    "„Nur Ton“ geht, oder am PC mit „Clip exportieren“."
            )
        }
    }

    interface Source {
        fun select(index: Int)
        /** auf das Schlüsselbild an oder vor [us] */
        fun seekTo(us: Long)
        /** Spur des aktuellen Stücks, -1 am Ende */
        fun sampleTrack(): Int
        fun sampleTime(): Long
        fun isSync(): Boolean
        /** Größe oder -1; IllegalArgumentException, wenn der Puffer zu klein ist */
        fun read(buf: ByteBuffer): Int
        fun advance(): Boolean
    }

    interface Sink {
        /** liefert die Spurnummer im Ziel */
        fun addTrack(track: Track): Int
        fun start()
        fun write(track: Int, buf: ByteBuffer, size: Int, ptsUs: Long, sync: Boolean)
        fun finish()
        /** nach Abbruch/Fehler: Teil-Datei verwerfen */
        fun abort()
    }

    data class Result(val startUs: Long, val endUs: Long, val videoSamples: Int, val audioSamples: Int, val bytes: Long)

    class NothingInRange : IllegalStateException("Im gewählten Bereich wurden keine Daten gefunden.")

    /** Beginn bestimmen: Schlüsselbild an/vor [startUs] (Video) bzw. erstes Tonstück ab [startUs] */
    private fun findBase(src: Source, plan: Plan, startUs: Long): Long? {
        src.seekTo(startUs)
        val v = plan.video
        var lastSync: Long? = null
        var firstSyncAfter: Long? = null
        var sawAfter = false
        while (true) {
            val t = src.sampleTrack()
            if (t < 0) break
            val pts = src.sampleTime()
            if (v != null && t == v.index) {
                if (pts <= startUs) {
                    if (src.isSync()) lastSync = pts
                } else {
                    sawAfter = true
                    if (lastSync != null) break
                    if (src.isSync()) { firstSyncAfter = pts; break }
                }
            } else if (v == null && plan.audio != null && t == plan.audio.index && pts >= startUs) {
                return pts
            }
            if (!src.advance()) break
        }
        // Start hinter dem letzten Bild: nichts zu speichern
        if (v == null || !sawAfter) return null
        return lastSync ?: firstSyncAfter
    }

    fun cut(
        src: Source, sink: Sink, plan: Plan, startUs: Long, endUs: Long,
        cancelled: () -> Boolean = { false }, progress: (Float) -> Unit = {}
    ): Result {
        val v = plan.video
        val a = plan.audio
        var buf = ByteBuffer.allocate(maxOf(v?.maxInputSize ?: 0, a?.maxInputSize ?: 0, 1 shl 20))
        var ok = false
        var vCount = 0
        var aCount = 0
        var bytes = 0L
        try {
            require(plan.error == null && plan.container != null) { plan.error ?: "nicht möglich" }
            require(endUs > startUs) { "„Bis“ muss nach „Von“ liegen." }
            v?.let { src.select(it.index) }
            a?.let { src.select(it.index) }
            val base = findBase(src, plan, startUs) ?: throw NothingInRange()
            if (base > endUs) throw NothingInRange()
            var lastPts = base
            val outV = v?.let { sink.addTrack(it) } ?: -1
            val outA = a?.let { sink.addTrack(it) } ?: -1
            sink.start()
            src.seekTo(base)
            var videoOn = false
            var videoDone = v == null
            var audioDone = a == null
            var lastReport = -1f
            while (!(videoDone && audioDone)) {
                if (cancelled()) throw CancellationException("abgebrochen")
                val t = src.sampleTrack()
                if (t < 0) break
                val pts = src.sampleTime()
                val isV = v != null && t == v.index
                val isA = a != null && t == a.index
                val take = when {
                    isV && !videoDone -> {
                        if (!videoOn && src.isSync() && pts >= base) videoOn = true
                        when {
                            !videoOn -> false
                            pts > endUs -> { videoDone = true; false } // ab hier nichts mehr: alle Bezüge der geschriebenen Bilder sind dabei
                            pts < base -> false // führende Bilder des offenen GOP (beziehen sich auf den Abschnitt davor)
                            else -> true
                        }
                    }
                    isA && !audioDone -> when {
                        pts < base -> false
                        pts > endUs -> { audioDone = true; false }
                        else -> true
                    }
                    else -> false
                }
                if (take) {
                    var size: Int
                    while (true) {
                        try {
                            buf.clear()
                            size = src.read(buf)
                            break
                        } catch (e: IllegalArgumentException) {
                            if (buf.capacity() >= 64 shl 20) throw e
                            buf = ByteBuffer.allocate(buf.capacity() * 2)
                        }
                    }
                    if (size < 0) break
                    sink.write(if (isV) outV else outA, buf, size, pts - base, src.isSync())
                    bytes += size
                    if (isV) vCount++ else aCount++
                    if (pts > lastPts) lastPts = pts
                    val p = ((pts - base).toFloat() / (endUs - base)).coerceIn(0f, 1f)
                    if (p - lastReport >= 0.01f) { lastReport = p; progress(p) }
                }
                if (!src.advance()) break
            }
            if (vCount + aCount == 0 || (v != null && vCount == 0)) throw NothingInRange()
            sink.finish()
            ok = true
            progress(1f)
            return Result(base, lastPts, vCount, aCount, bytes)
        } finally {
            if (!ok) runCatching { sink.abort() }
        }
    }
}
