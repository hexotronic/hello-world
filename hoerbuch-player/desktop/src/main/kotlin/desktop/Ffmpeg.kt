package io.github.hexotronic.lauscher.desktop

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * FFmpeg does on the desktop what MediaExtractor/MediaCodec/MediaMetadataRetriever do on Android:
 * it reads every audio and video format (MP3, M4B/AAC, Opus, FLAC, WMA …), tags, chapters and
 * covers, and writes MP3. The Windows build ships ffmpeg.exe and ffprobe.exe next to the app.
 */
object Ffmpeg {
    private const val TAG = "LauscherFfmpeg"

    val ffmpeg: String get() = DesktopPaths.tool("ffmpeg")
    val ffprobe: String get() = DesktopPaths.tool("ffprobe")

    data class Chapter(val title: String, val startMs: Long, val endMs: Long)

    data class Probe(
        val durationMs: Long,
        /** Format and audio-stream tags, keys in lower case ("title", "artist", "album" …). */
        val tags: Map<String, String>,
        val chapters: List<Chapter>,
        val sampleRate: Int,
        val channels: Int,
        val codec: String?,
        val bitRate: Long,
        val hasVideo: Boolean,
        val hasCover: Boolean,
        val formatName: String?,
    ) {
        fun tag(vararg names: String): String? = names.firstNotNullOfOrNull { n -> tags[n]?.trim()?.takeIf { it.isNotEmpty() } }
    }

    val available: Boolean by lazy {
        runCatching {
            val p = ProcessBuilder(ffmpeg, "-hide_banner", "-version").redirectErrorStream(true).start()
            p.inputStream.readBytes()
            p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)
    }

    fun start(args: List<String>, errorsToLog: Boolean = true): Process {
        val pb = ProcessBuilder(args)
        if (!errorsToLog) pb.redirectError(ProcessBuilder.Redirect.DISCARD)
        val p = pb.start()
        if (errorsToLog) {
            Thread({
                runCatching {
                    p.errorStream.bufferedReader().forEachLine { line -> if (line.isNotBlank()) Log.w(TAG, line.take(300)) }
                }
            }, "LauscherFfmpegLog").apply { isDaemon = true }.start()
        }
        return p
    }

    /** Runs a command to its end; returns stdout, or null when it failed. */
    fun run(args: List<String>, timeoutSeconds: Long = 120): ByteArray? = runCatching {
        val p = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = p.inputStream.readBytes()
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return null
        }
        if (p.exitValue() != 0) null else out
    }.getOrNull()

    /** Length, tags and chapters of a file or URL. */
    fun probe(input: String): Probe? {
        val out = run(
            listOf(ffprobe, "-v", "error", "-print_format", "json", "-show_format", "-show_streams", "-show_chapters", input),
            timeoutSeconds = 60,
        ) ?: return null
        return runCatching { parseProbe(JSONObject(String(out, Charsets.UTF_8))) }.getOrNull()
    }

    fun probe(file: File): Probe? = probe(file.absolutePath)

    internal fun parseProbe(json: JSONObject): Probe {
        val format = json.optJSONObject("format") ?: JSONObject()
        val tags = HashMap<String, String>()
        fun addTags(o: JSONObject?) {
            o ?: return
            for (k in o.keys()) tags.putIfAbsent(k.lowercase(), o.optString(k))
        }
        addTags(format.optJSONObject("tags"))
        val streams = json.optJSONArray("streams")
        var rate = 0
        var channels = 0
        var codec: String? = null
        var video = false
        var cover = false
        var streamDuration = 0.0
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val s = streams.getJSONObject(i)
                when (s.optString("codec_type")) {
                    "audio" -> if (codec == null) {
                        codec = s.optString("codec_name")
                        rate = s.optString("sample_rate").toIntOrNull() ?: 0
                        channels = s.optInt("channels")
                        streamDuration = s.optString("duration").toDoubleOrNull() ?: 0.0
                        addTags(s.optJSONObject("tags"))
                    }
                    "video" -> {
                        val attached = s.optJSONObject("disposition")?.optInt("attached_pic") == 1
                        if (attached) cover = true else video = true
                    }
                }
            }
        }
        val seconds = format.optString("duration").toDoubleOrNull()?.takeIf { it > 0 } ?: streamDuration
        val chapters = ArrayList<Chapter>()
        json.optJSONArray("chapters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                val start = ((c.optString("start_time").toDoubleOrNull() ?: 0.0) * 1000).toLong()
                val end = ((c.optString("end_time").toDoubleOrNull() ?: 0.0) * 1000).toLong()
                val title = c.optJSONObject("tags")?.optString("title").orEmpty()
                chapters.add(Chapter(title, start, end))
            }
        }
        return Probe(
            durationMs = (seconds * 1000).toLong(),
            tags = tags,
            chapters = chapters,
            sampleRate = rate,
            channels = channels,
            codec = codec,
            bitRate = format.optString("bit_rate").toLongOrNull() ?: 0L,
            hasVideo = video,
            hasCover = cover,
            formatName = format.optString("format_name").takeIf { it.isNotEmpty() },
        )
    }

    /** The embedded cover picture as PNG, or null. */
    fun cover(input: String): ByteArray? =
        run(listOf(ffmpeg, "-v", "error", "-nostdin", "-i", input, "-an", "-map", "0:v:0", "-frames:v", "1", "-c:v", "png", "-f", "image2pipe", "pipe:1"), 60)
            ?.takeIf { it.size > 100 }

    /**
     * Starts decoding [input] from [startMs] (for [durationMs], if given) into signed 16-bit
     * little-endian PCM with [channels] channels at [rate] Hz on the process's stdout.
     */
    fun decoder(input: String, startMs: Long, durationMs: Long?, rate: Int, channels: Int, filter: String? = null): Process {
        val args = arrayListOf(ffmpeg, "-v", "error", "-nostdin")
        if (startMs > 0) args += listOf("-ss", seconds(startMs))
        args += listOf("-i", input)
        if (durationMs != null) args += listOf("-t", seconds(durationMs))
        args += listOf("-vn", "-sn", "-dn", "-ac", channels.toString(), "-ar", rate.toString())
        if (!filter.isNullOrBlank()) args += listOf("-af", filter)
        args += listOf("-f", "s16le", "-acodec", "pcm_s16le", "pipe:1")
        return start(args)
    }

    fun seconds(ms: Long): String = String.format(java.util.Locale.ROOT, "%.3f", ms / 1000.0)

    /** ffmpeg's atempo filter takes 0.5–2.0 per stage; larger changes are chained. */
    fun tempoFilter(speed: Float): String? {
        if (kotlin.math.abs(speed - 1f) < 0.005f) return null
        val parts = ArrayList<String>()
        var s = speed.toDouble()
        while (s > 2.0) {
            parts += "atempo=2.0"
            s /= 2.0
        }
        while (s < 0.5) {
            parts += "atempo=0.5"
            s /= 0.5
        }
        parts += "atempo=" + String.format(java.util.Locale.ROOT, "%.4f", s)
        return parts.joinToString(",")
    }

    /** Reads exactly [buf].size bytes unless the stream ends first; returns the count read. */
    fun readFully(input: InputStream, buf: ByteArray, len: Int = buf.size): Int {
        var n = 0
        while (n < len) {
            val r = input.read(buf, n, len - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    /** Decodes a whole range into mono floats at [rate] (speech recognition, analysis). */
    fun decodeMono(input: String, startMs: Long, durationMs: Long?, rate: Int): FloatArray {
        val p = decoder(input, startMs, durationMs, rate, 1)
        return try {
            val bytes = p.inputStream.readBytes()
            p.waitFor(30, TimeUnit.SECONDS)
            val n = bytes.size / 2
            FloatArray(n) { i ->
                val lo = bytes[2 * i].toInt() and 0xFF
                val hi = bytes[2 * i + 1].toInt()
                ((hi shl 8) or lo).toShort() / 32768f
            }
        } finally {
            p.destroy()
        }
    }
}
