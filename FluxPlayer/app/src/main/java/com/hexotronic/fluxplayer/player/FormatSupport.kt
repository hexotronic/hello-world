package com.hexotronic.fluxplayer.player

import androidx.media3.common.C
import androidx.media3.common.Tracks

/**
 * Kann Android (MediaCodec + FFmpeg-Erweiterung) die Spuren eines Videos dekodieren?
 * ExoPlayer spielt eine Datei auch dann, wenn es die Videospur nicht kann – dann bleibt das Bild schwarz (Ton läuft),
 * bzw. ohne Ton, wenn nur die Tonspur fehlt. Das wird hier erkannt und benannt (für die VLC-Engine bzw. den Hinweis).
 */
object FormatSupport {
    /** Eine Spurgruppe: Typ (C.TRACK_TYPE_*), MIME, Codec-Angabe, ob irgendein Renderer sie dekodieren kann */
    data class Group(val type: Int, val mime: String?, val codecs: String?, val supported: Boolean)

    data class Verdict(val video: String?, val audio: String?) {
        val unsupported: Boolean get() = video != null || audio != null
        /** „Video im Format VC-1 (Windows Media Video 9) und Ton im Format WMA“ */
        fun describe(): String = listOfNotNull(video?.let { "Video im Format $it" }, audio?.let { "Ton im Format $it" }).joinToString(" und ")
    }

    fun groupsOf(tracks: Tracks): List<Group> = tracks.groups.map { g ->
        val f = if (g.length > 0) g.getTrackFormat(0) else null
        Group(g.type, f?.sampleMimeType, f?.codecs, g.isSupported)
    }

    /**
     * Video: es gibt Videospuren, aber keine ist abspielbar. Ton: es gibt Tonspuren, aber keine einzige ist abspielbar
     * (eine abspielbare Tonspur reicht – andere Sprachen in DTS sind dann egal).
     */
    fun verdict(groups: List<Group>): Verdict {
        val v = groups.filter { it.type == C.TRACK_TYPE_VIDEO && !isCoverArt(it) }
        val a = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        // Spuren ohne bekanntes Format (z. B. HLS ohne Codec-Angabe) nicht beurteilen
        val badVideo = v.isNotEmpty() && v.none { it.supported } && v.all { it.mime != null }
        val badAudio = a.isNotEmpty() && a.none { it.supported } && a.all { it.mime != null }
        return Verdict(
            if (badVideo) label(v.first().mime, v.first().codecs) else null,
            if (badAudio) label(a.first().mime, a.first().codecs) else null
        )
    }

    /** Titelbilder (MP3/MKV-Cover) sind keine Videospur */
    private fun isCoverArt(g: Group) = g.mime == "image/jpeg" || g.mime == "image/png"

    /** Lesbarer Name für ein Format */
    fun label(mime: String?, codecs: String? = null): String {
        val m = (mime ?: "").lowercase()
        LABELS[m]?.let { return it }
        val c = (codecs ?: "").lowercase()
        return when {
            c.startsWith("wvc1") || c.startsWith("wmv3") || c.contains("vc-1") -> "VC-1 (Windows Media Video 9)"
            c.startsWith("wmv") -> "Windows Media Video"
            c.startsWith("xvid") || c.startsWith("divx") || c.startsWith("dx50") || c.startsWith("mp4v") -> "MPEG-4 Part 2 (DivX/Xvid)"
            c.startsWith("rv") -> "RealVideo"
            m.startsWith("video/") && m != "video/x-unknown" -> m.removePrefix("video/").uppercase()
            m.startsWith("audio/") && m != "audio/x-unknown" -> m.removePrefix("audio/").uppercase()
            c.isNotBlank() -> c
            else -> "unbekannt"
        }
    }

    private val LABELS = mapOf(
        "video/wvc1" to "VC-1 (Windows Media Video 9)",
        "video/x-ms-wmv" to "Windows Media Video",
        "video/mp4v-es" to "MPEG-4 Part 2 (DivX/Xvid)",
        "video/divx" to "DivX",
        "video/3gpp" to "H.263",
        "video/mjpeg" to "Motion-JPEG",
        "video/x-motion-jpeg" to "Motion-JPEG",
        "video/mpeg" to "MPEG-1",
        "video/mpeg2" to "MPEG-2",
        "video/hevc" to "HEVC (H.265)",
        "video/dolby-vision" to "Dolby Vision",
        "video/av01" to "AV1",
        "video/x-vnd.on2.vp8" to "VP8",
        "video/x-vnd.on2.vp9" to "VP9",
        "video/x-flv" to "Flash-Video",
        "video/avc" to "H.264",
        "video/apv" to "APV",
        "audio/x-ms-wma" to "WMA",
        "audio/ac3" to "Dolby Digital (AC3)",
        "audio/eac3" to "Dolby Digital Plus (E-AC3)",
        "audio/eac3-joc" to "Dolby Atmos (E-AC3)",
        "audio/ac4" to "Dolby AC-4",
        "audio/true-hd" to "Dolby TrueHD",
        "audio/vnd.dts" to "DTS",
        "audio/vnd.dts.hd" to "DTS-HD",
        "audio/vnd.dts.uhd;profile=p2" to "DTS:X",
        "audio/mpeg-l2" to "MPEG-Audio Layer 2",
        "audio/alac" to "Apple Lossless (ALAC)",
        "audio/3gpp" to "AMR",
        "audio/amr-wb" to "AMR-WB",
        "audio/x-unknown" to "unbekannt"
    )
}
