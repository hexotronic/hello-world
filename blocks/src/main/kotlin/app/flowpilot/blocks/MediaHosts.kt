package app.flowpilot.blocks

import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.log10
import kotlin.math.sqrt

/** Audio sources of Audio record and Sound level: Android's MediaRecorder.AudioSource numbers. */
enum class AudioSource(val id: String, val label: String, val code: Int, val minSdk: Int = 1) {
    DEFAULT("default", "Default", 0),
    MIC("mic", "Microphone", 1),
    VOICE_UPLINK("voice_uplink", "Voice uplink", 2),
    VOICE_DOWNLINK("voice_downlink", "Voice downlink", 3),
    VOICE_CALL("voice_call", "Voice call", 4),
    CAMCORDER("camcorder", "Camcorder", 5),
    VOICE_RECOGNITION("voice_recognition", "Voice recognition", 6),
    VOICE_COMMUNICATION("voice_communication", "Voice communication", 7),
    UNPROCESSED("unprocessed", "Unprocessed", 9, 24),
    VOICE_PERFORMANCE("voice_performance", "Voice performance", 10, 29),

    /** Sound level only: what the device plays (Visualizer on the output mix). */
    OUTPUT_MIX("output_mix", "Output mix", -1),
    ;

    companion object {
        val RECORD = entries.filter { it != OUTPUT_MIX }
        val RECORD_CHOICES = RECORD.map { Choice(it.id, it.label) }
        val LEVEL_CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

        fun byCode(code: Int) = entries.firstOrNull { it.code == code && it != OUTPUT_MIX }
    }
}

/** Encodings of Audio record: container, encoder, file extension, sample rate and highest bit rate. */
enum class AudioEncoding(
    val id: String,
    val label: String,
    val extension: String,
    val sampleRate: Int,
    val maxBitRate: Int,
    val minBitRate: Int,
    val minSdk: Int = 1,
) {
    AAC_LC("aac_lc", "AAC-LC (.m4a)", "m4a", 44_100, 256_000, 32_000),
    HE_AAC("he_aac", "HE-AAC (.m4a)", "m4a", 44_100, 64_000, 16_000),
    AAC_ELD("aac_eld", "AAC-ELD (.m4a)", "m4a", 44_100, 128_000, 24_000),
    AMR_NB("amr_nb", "AMR-NB (.3gp)", "3gp", 8_000, 12_200, 4_750),
    AMR_WB("amr_wb", "AMR-WB (.3gp)", "3gp", 16_000, 23_850, 6_600),
    OPUS("opus", "Opus (.ogg)", "ogg", 48_000, 128_000, 16_000, 29),
    ;

    /** Bit rate for [quality] 0..1 between the lowest and highest rate. */
    fun bitRate(quality: Double): Int = (minBitRate + (maxBitRate - minBitRate) * quality.coerceIn(0.0, 1.0)).toInt()

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** A recording of Audio record. [maxMillis] null = until stopped. */
data class RecordSpec(
    val source: AudioSource,
    val deviceId: Int?,
    val encoding: AudioEncoding,
    val quality: Double,
    val maxMillis: Long?,
    val file: File,
    val focus: AudioFocus,
)

/** Speech recognition arguments; [silenceMillis] null = the engine's default. */
data class SpeechRecognitionSpec(
    val language: String?,
    val webSearch: Boolean,
    val formatting: Boolean,
    val silenceMillis: Long?,
    val offline: Boolean,
)

/** One interpretation of the spoken words; [confidence] -1 if the engine gives none. */
data class SpeechAlternative(val text: String, val confidence: Double)

/** An ongoing recording of any app (Audio device recording?). */
data class RecordingInfo(val deviceType: AudioDeviceType?, val deviceName: String?, val source: AudioSource?)

/** Metadata tags of Media tags read; null where a tag is missing. [date] in Unix seconds. */
data class MediaTags(
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val genre: String? = null,
    val durationSeconds: Double? = null,
    val track: Int? = null,
    val date: Long? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val orientation: Int? = null,
)

/** Audio recording, speech, media store and images for the second Camera & sound package (RESEARCH §28). */
interface MediaHost {
    /**
     * Records audio under [key] (the fiber); returns the file when recording has started
     * ([wait] false) or when it has ended by [stopRecording], the maximum duration or an error.
     */
    suspend fun record(key: String, spec: RecordSpec, wait: Boolean): File

    /** Stops the recording of [key]; false if there is none. */
    fun stopRecording(key: String): Boolean

    /** Sound levels in dB about every 250 ms while collected. */
    fun soundLevels(source: AudioSource, deviceId: Int?): Flow<Double>

    /** Recognizes speech; an empty list if nothing was understood. */
    suspend fun recognizeSpeech(spec: SpeechRecognitionSpec): List<SpeechAlternative>

    /** The text of a PDF [file]. */
    suspend fun pdfText(file: File): String = throw app.flowpilot.engine.BlockFailure("PDF files can't be read here")

    /** Recordings currently running on the device (Android 7+). */
    fun recordings(): List<RecordingInfo>

    fun recordingChanges(): Flow<Unit>

    /** Decodes an image from a file path or content URI. */
    suspend fun loadImage(uri: String): Raster

    /** Encodes [raster] as [mimeType] ([ImageTypes.WRITABLE]) into [file]. */
    suspend fun writeImage(raster: Raster, mimeType: String, quality: Int, file: File)

    /** Adds [files] to the media store and waits until they were scanned. */
    suspend fun scanMedia(files: List<File>)

    /** Reads metadata of audio, video or images from a file path or content URI. */
    suspend fun mediaTags(uri: String): MediaTags
}

/** Permissions of the media blocks. */
object MediaPermissions {
    const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"

    internal val recordAudio = PermissionSpec(RECORD_AUDIO, "record audio")
}

object SoundLevel {
    /** Level of 16-bit samples in dB relative to one step of the sample (0 … ~90.3 dB). */
    fun decibel(samples: ShortArray, count: Int = samples.size): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / count)
        return if (rms < 1.0) 0.0 else 20 * log10(rms)
    }

    /** Visualizer RMS in millibel (−9600 … 0) on the same scale as [decibel]. */
    fun fromMillibel(mb: Int): Double = (mb / 100.0 + 20 * log10(32768.0)).coerceAtLeast(0.0)
}

/** Parsers for the strings Android's metadata readers return. */
object MediaTagParsers {
    /** "+37.4220-122.0841/" (ISO 6709, MediaMetadataRetriever) to latitude and longitude. */
    fun iso6709(text: String?): Pair<Double, Double>? {
        val m = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(text ?: return null) ?: return null
        return m.groupValues[1].toDouble() to m.groupValues[2].toDouble()
    }

    /** "20230101T120000.000Z" or "20230101T120000" (MediaMetadataRetriever) to Unix seconds, UTC. */
    fun retrieverDate(text: String?): Long? {
        val m = Regex("(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2})").find(text ?: return null) ?: return null
        val v = m.groupValues.drop(1).map { it.toInt() }
        if (v[0] <= 1904) return null // "19040101T000000.000Z" means unknown in MP4 files
        return epoch(v, TimeZone.getTimeZone("UTC"))
    }

    /** "2023:01:01 12:00:00" (Exif, local time of the camera) to Unix seconds in [zone]. */
    fun exifDate(text: String?, zone: TimeZone = TimeZone.getDefault()): Long? {
        val m = Regex("(\\d{4}):(\\d{2}):(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2})").find(text ?: return null) ?: return null
        return epoch(m.groupValues.drop(1).map { it.toInt() }, zone)
    }

    private fun epoch(v: List<Int>, zone: TimeZone): Long = Calendar.getInstance(zone).run {
        clear()
        set(v[0], v[1] - 1, v[2], v[3], v[4], v[5])
        timeInMillis / 1000
    }

    /** "3/12" or "3" to 3. */
    fun track(text: String?): Int? = text?.substringBefore('/')?.trim()?.toIntOrNull()

    /** Video rotation in degrees to the Exif orientation (1, 6, 3, 8). */
    fun orientationOfRotation(degrees: Int?): Int? = when (degrees?.let { Math.floorMod(it, 360) }) {
        null -> null
        0 -> 1
        90 -> 6
        180 -> 3
        270 -> 8
        else -> null
    }
}

/**
 * Bitmaps held in memory per fiber between Image load and Image unload (or the end of the fiber).
 */
class ImageStore {
    private val images = java.util.concurrent.ConcurrentHashMap<String, Raster>()

    operator fun get(key: String): Raster? = images[key]

    operator fun set(key: String, raster: Raster) {
        images[key] = raster
    }

    fun remove(key: String): Raster? = images.remove(key)
}
