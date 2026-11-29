package io.github.hexotronic.lauscher.download

import android.content.Context
import android.net.Uri
import io.github.hexotronic.lauscher.desktop.Ffmpeg
import io.github.hexotronic.lauscher.desktop.toFile
import io.github.hexotronic.lauscher.download.core.Mp3Quality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** What a conversion to MP3 did, for the log. */
data class Mp3Result(val durationMs: Long, val pieces: Int, val roughJoints: Int)

/**
 * Turns the sound of any audio or video file into MP3 (FFmpeg with LAME), or copies it unchanged.
 * Each conversion is one FFmpeg process; [threads] of them run at the same time.
 */
object AudioConverter {
    /** Conversions running at the same time: all cores but one, at most four. */
    val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
    private val encoders = Semaphore(threads)

    private fun inputOf(source: Uri): String = source.toFile()?.absolutePath ?: source.toString()

    /** MIME type of the first audio track, or null if there is none. */
    fun audioMime(context: Context, source: Uri): String? {
        val codec = Ffmpeg.probe(inputOf(source))?.codec ?: return null
        return when (codec) {
            "aac" -> "audio/mp4a-latm"
            "mp3" -> "audio/mpeg"
            "opus" -> "audio/opus"
            "vorbis" -> "audio/vorbis"
            "flac" -> "audio/flac"
            else -> if (codec.startsWith("pcm")) "audio/raw" else "audio/$codec"
        }
    }

    /** Decodes the first audio track of [source] and writes it as MP3 frames to [out]; [onLength] gets the sound's length in ms. */
    suspend fun toMp3(
        context: Context,
        source: Uri,
        out: OutputStream,
        quality: Mp3Quality,
        lameQuality: Int = 5,
        onLength: (Long) -> Unit = {},
        onProgress: (Float) -> Unit,
    ): Mp3Result = encoders.withPermit {
        withContext(Dispatchers.IO) {
            val input = inputOf(source)
            val length = Ffmpeg.probe(input)?.durationMs ?: 0L
            onLength(length)
            val args = arrayListOf(
                Ffmpeg.ffmpeg, "-v", "error", "-nostdin", "-i", input, "-vn", "-sn", "-dn", "-map_metadata", "-1",
                "-c:a", "libmp3lame", "-b:a", "${quality.kbps}k", "-compression_level", lameQuality.coerceIn(0, 9).toString(),
            )
            if (quality.mono) args += listOf("-ac", "1")
            args += listOf("-id3v2_version", "0", "-write_id3v1", "0", "-write_xing", "0", "-progress", "pipe:2", "-f", "mp3", "pipe:1")
            val p = ProcessBuilder(args).start()
            var doneMs = 0L
            val progress = Thread({
                runCatching {
                    p.errorStream.bufferedReader().forEachLine { line ->
                        val v = line.substringAfter("out_time_ms=", "")
                        if (v.isNotEmpty() && length > 0) {
                            doneMs = (v.toLongOrNull() ?: 0L) / 1000
                            onProgress((doneMs.toFloat() / length).coerceIn(0f, 1f))
                        }
                    }
                }
            }, "LauscherMp3Progress").apply {
                isDaemon = true
                start()
            }
            try {
                val buf = ByteArray(1 shl 16)
                val stdout = p.inputStream
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stdout.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) throw IOException("MP3-Umwandlung fehlgeschlagen")
                progress.join(2_000)
                onProgress(1f)
                Mp3Result(if (length > 0) length else doneMs, 1, 0)
            } finally {
                p.destroy()
            }
        }
    }

    /**
     * Copies the audio track of [source] into [target] without re-encoding (AAC → M4A,
     * Opus and Vorbis → WebM). Returns the file extension, or null for other codecs.
     */
    suspend fun extractAudio(context: Context, source: Uri, target: File): String? = withContext(Dispatchers.IO) {
        val input = inputOf(source)
        val (format, extension) = when (Ffmpeg.probe(input)?.codec) {
            "aac" -> "ipod" to "m4a"
            "opus", "vorbis" -> "webm" to "webm"
            else -> return@withContext null
        }
        val p = ProcessBuilder(
            Ffmpeg.ffmpeg, "-v", "error", "-nostdin", "-y", "-i", input, "-vn", "-sn", "-dn", "-map", "0:a:0",
            "-c:a", "copy", "-f", format, target.absolutePath,
        ).redirectErrorStream(true).start()
        try {
            p.inputStream.readBytes()
            while (!p.waitFor(200, TimeUnit.MILLISECONDS)) currentCoroutineContext().ensureActive()
            if (p.exitValue() == 0 && target.length() > 0) extension else null
        } finally {
            p.destroy()
        }
    }
}
