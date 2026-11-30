package com.hexotronic.fluxplayer.lan

/** FluxLink v1 – gemeinsame Konstanten (siehe docs/FluxLink.md, identisch zur Windows-Version). */
object LanProtocol {
    const val VERSION = 1
    const val DISCOVERY_PORT = 47820
    const val HTTP_PORT = 47821
    const val HTTP_PORT_MAX = 47830
    const val BEACON_MS = 5000L
    const val EXPIRE_MS = 16000L

    private val MIME = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "avi" to "video/x-msvideo", "ts" to "video/mp2t", "m2ts" to "video/mp2t",
        "mts" to "video/mp2t", "wmv" to "video/x-ms-wmv", "flv" to "video/x-flv", "3gp" to "video/3gpp",
        "mpg" to "video/mpeg", "mpeg" to "video/mpeg", "ogv" to "video/ogg",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac",
        "ogg" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/wav"
    )

    fun extOf(name: String): String = name.substringAfterLast('.', "").lowercase().takeIf { !it.contains('/') } ?: ""

    fun mimeFor(name: String): String = MIME[extOf(name)] ?: "application/octet-stream"

    fun isMedia(name: String): Boolean = extOf(name) in MIME
}

/** Ein Gerät im Netz (aus der Suche oder von Hand hinzugefügt). */
data class LanPeer(
    val id: String,
    val name: String,
    val platform: String,
    val version: String,
    val host: String,
    val port: Int,
    val lastSeen: Long,
    val manual: Boolean = false
)

/** Eintrag einer freigegebenen Bibliothek. */
data class LanItem(
    val id: String,
    val title: String,
    val size: Long,
    val mime: String,
    val folder: String,
    val modified: Long
)

/** Abrufbare Datei: [open] liefert einen Stream ab Byte-Position. */
class LanFile(val name: String, val mime: String, val length: Long, val open: (Long) -> java.io.InputStream)

interface LanLibrary {
    fun list(): List<LanItem>
    fun open(id: String): LanFile?
}
