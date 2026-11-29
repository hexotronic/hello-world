package android.media

import android.content.Context
import android.net.Uri
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import io.github.hexotronic.lauscher.desktop.toFile

/** Android's tag reader, answered by ffprobe. */
class MediaMetadataRetriever : AutoCloseable {
    private var input: String? = null
    private val probe by lazy { input?.let { Ffmpeg.probe(it) } }

    fun setDataSource(path: String) {
        input = path
    }

    fun setDataSource(path: String, headers: Map<String, String>) {
        input = path
    }

    fun setDataSource(context: Context, uri: Uri) {
        input = uri.toFile()?.absolutePath ?: uri.toString()
    }

    fun extractMetadata(keyCode: Int): String? {
        val p = probe ?: return null
        return when (keyCode) {
            METADATA_KEY_DURATION -> p.durationMs.takeIf { it > 0 }?.toString()
            METADATA_KEY_TITLE -> p.tag("title")
            METADATA_KEY_ARTIST -> p.tag("artist")
            METADATA_KEY_ALBUM -> p.tag("album")
            METADATA_KEY_ALBUMARTIST -> p.tag("album_artist", "albumartist")
            METADATA_KEY_AUTHOR -> p.tag("author")
            METADATA_KEY_COMPOSER -> p.tag("composer")
            METADATA_KEY_WRITER -> p.tag("lyricist", "writer")
            METADATA_KEY_DATE -> p.tag("date")
            METADATA_KEY_YEAR -> p.tag("year", "date")?.take(4)
            METADATA_KEY_GENRE -> p.tag("genre")
            METADATA_KEY_CD_TRACK_NUMBER -> p.tag("track")
            METADATA_KEY_HAS_AUDIO -> if (p.codec != null) "yes" else null
            METADATA_KEY_HAS_VIDEO -> if (p.hasVideo) "yes" else null
            METADATA_KEY_BITRATE -> p.bitRate.takeIf { it > 0 }?.toString()
            METADATA_KEY_SAMPLERATE -> p.sampleRate.takeIf { it > 0 }?.toString()
            METADATA_KEY_MIMETYPE -> p.formatName
            else -> null
        }
    }

    val embeddedPicture: ByteArray? get() = input?.takeIf { probe?.hasCover == true }?.let { Ffmpeg.cover(it) }

    fun release() = Unit

    override fun close() = Unit

    companion object {
        const val METADATA_KEY_CD_TRACK_NUMBER = 0
        const val METADATA_KEY_ALBUM = 1
        const val METADATA_KEY_ARTIST = 2
        const val METADATA_KEY_AUTHOR = 3
        const val METADATA_KEY_COMPOSER = 4
        const val METADATA_KEY_DATE = 5
        const val METADATA_KEY_GENRE = 6
        const val METADATA_KEY_TITLE = 7
        const val METADATA_KEY_YEAR = 8
        const val METADATA_KEY_DURATION = 9
        const val METADATA_KEY_WRITER = 11
        const val METADATA_KEY_MIMETYPE = 12
        const val METADATA_KEY_ALBUMARTIST = 13
        const val METADATA_KEY_HAS_AUDIO = 16
        const val METADATA_KEY_HAS_VIDEO = 17
        const val METADATA_KEY_BITRATE = 20
        const val METADATA_KEY_SAMPLERATE = 38
    }
}
