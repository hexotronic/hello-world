package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")
private val WHEN_COMPLETE = ProceedMode("when_complete", "When complete", "Pause until the recording has completed.")

private fun BlockContext.textOrNull(id: String) = text(id)?.trim()?.ifEmpty { null }

internal fun fileStamp(now: Long) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now))

/** A file for [path]: a directory (existing or ending with /) gets [autoName]; no path → [directory]/[autoName]. */
internal fun fileTarget(storage: StorageHost, path: String?, directory: String, autoName: String): File {
    if (path == null) return File(File(storage.root, directory), autoName)
    val file = storage.resolve(path)
    return if (path.endsWith("/") || file.isDirectory) File(file, autoName) else file
}

/** A content URI as is, a file path resolved on the shared storage (needs "access all files"). */
private fun contentArgument(storage: StorageHost, text: String): String =
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(text)) {
        text
    } else {
        storage.checkAccess()
        storage.resolve(text).path
    }

private fun BlockContext.percent(id: String, label: String, default: Double): Double {
    val v = number(id, label) ?: return default
    if (v < 0 || v > 100) invalidArgument(label, "must be 0 to 100 %")
    return v / 100
}

private fun numbers(values: List<Double>) = Value.Arr(values.mapTo(ArrayList()) { Value.of(it) })

private fun round1(v: Double) = (v * 10).roundToInt() / 10.0

// ---------------------------------------------------------------- audio

/** Audio record: records audio into a file. */
class AudioRecordBlock(private val media: MediaHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "sound.audio_record"
    override val displayName = "Audio record"
    override val description = "Records audio into a file. With When complete the fiber pauses until the recording has " +
        "completed. A recording ends at the maximum duration, with an Audio record stop block of the same fiber, or " +
        "when the fiber stops. The path may name a new or existing file, or a directory for a file with an automatic " +
        "name. Recording phone calls (Voice call, uplink, downlink) is illegal in many countries and doesn't work on " +
        "most devices."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_COMPLETE)
    override val permissions = listOf(MediaPermissions.recordAudio, ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("source", "Audio source", ParamType.CHOICE, Value.Text(AudioSource.DEFAULT.id), choices = AudioSource.RECORD_CHOICES,
            help = "Audio source to record; default is Default."),
        ParamSpec("device", "Audio device", ParamType.NUMBER,
            help = "Id of the input device (see Audio device connected?), not stable over reboots; default depends on the source. Android 9+."),
        ParamSpec("encoding", "Audio encoding", ParamType.CHOICE, Value.Text(AudioEncoding.AAC_LC.id), choices = AudioEncoding.CHOICES,
            help = "Encoding and file format; default is AAC-LC."),
        ParamSpec("quality", "Audio quality", ParamType.NUMBER, Value.of(100), help = "Quality of the encoding; default is 100 %.", unit = "%"),
        ParamSpec("duration", "Maximum duration", ParamType.DURATION, help = "Maximum length of the recording; default is no limit."),
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER,
            help = "File or directory for the audio file; default is a file in the Notifications directory."),
        ParamSpec("focus", "Audio focus", ParamType.CHOICE, Value.Text(AudioFocus.TRANSIENT_EXCLUSIVE.id), choices = AudioFocus.CHOICES,
            help = "Audio focus to request; default is Transient exclusive."),
        ParamSpec("channel", "Notification channel", ParamType.TEXT, help = "Notification channel during the recording (not supported yet)."),
    )
    override val outputs = listOf(OutputSpec("file", "Audio file", "Path of the audio file."))
    override val notice = "After a start at boot, Android 14+ may deny the microphone until FlowPilot was opened once, " +
        "unless the \"appear on top\" privilege is granted."

    override fun summary(block: Block) = block.paramText("path")?.let { "Record to $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val sourceId = ctx.textOrNull("source")
        val source = AudioSource.byId(sourceId ?: "default")?.takeIf { it != AudioSource.OUTPUT_MIX }
            ?: invalidArgument("Audio source", "unknown '$sourceId'")
        val encodingId = ctx.textOrNull("encoding")
        val encoding = AudioEncoding.byId(encodingId ?: AudioEncoding.AAC_LC.id) ?: invalidArgument("Audio encoding", "unknown '$encodingId'")
        val focusId = ctx.textOrNull("focus")
        val focus = AudioFocus.byId(focusId ?: AudioFocus.TRANSIENT_EXCLUSIVE.id) ?: invalidArgument("Audio focus", "unknown '$focusId'")
        val duration = ctx.number("duration", "Maximum duration")
        if (duration != null && duration <= 0) invalidArgument("Maximum duration", "must be greater than 0")
        storage.checkAccess()
        val file = fileTarget(storage, ctx.textOrNull("path"), "Notifications", "recording_${fileStamp(ctx.currentTimeMillis())}.${encoding.extension}")
        val spec = RecordSpec(
            source = source,
            deviceId = ctx.number("device", "Audio device")?.toInt(),
            encoding = encoding,
            quality = ctx.percent("quality", "Audio quality", 1.0),
            maxMillis = duration?.let { (it * 1000).toLong() },
            file = file,
            focus = focus,
        )
        val key = ctx.fiberUri
        ctx.onFiberStop(STOP_KEY) { media.stopRecording(key) }
        val written = if (ctx.proceed == WHEN_COMPLETE.id) ctx.waitFor { media.record(key, spec, true) } else ctx.waitFor { media.record(key, spec, false) }
        ctx.setOutput("file", Value.Text(written.path))
        return Port.OK
    }

    internal companion object {
        const val STOP_KEY = "sound.audio_record"
    }
}

/** Audio record stop: stops the fiber's recording. */
class AudioRecordStopBlock(private val media: MediaHost) : BlockDefinition {
    override val typeId = "sound.audio_record_stop"
    override val displayName = "Audio record stop"
    override val description = "Stops the audio recording started by Audio record. Only recordings of the current fiber are stopped."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        media.stopRecording(ctx.fiberUri)
        ctx.removeOnFiberStop(AudioRecordBlock.STOP_KEY)
        return Port.OK
    }
}

/** Sound level?: loudness of the surroundings or of what the device plays. */
class SoundLevelBlock(private val media: MediaHost) : BlockDefinition {
    override val typeId = "sound.sound_level"
    override val displayName = "Sound level?"
    override val description = "Checks the sound level in decibel. With minimum and maximum it must be within the range, " +
        "with one of them at least/at most; with neither it is only assigned (YES). With When changed the fiber pauses " +
        "until the level entered or left the range (without a range: until it changed). The microphone isn't " +
        "calibrated, so only compare levels measured on the same device. Continuous use costs a lot of battery; use " +
        "Device keep awake for uninterrupted sampling."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val permissions = listOf(MediaPermissions.recordAudio)
    override val params = listOf(
        ParamSpec("source", "Audio source", ParamType.CHOICE, Value.Text(AudioSource.DEFAULT.id), choices = AudioSource.LEVEL_CHOICES,
            help = "Audio source; Output mix measures what the device plays. Default is Default."),
        ParamSpec("device", "Audio device", ParamType.NUMBER, help = "Id of the input device, ignored with Output mix; default depends on the source."),
        ParamSpec("minimum", "Minimum level", ParamType.NUMBER, help = "Minimum sound level in decibel.", unit = "dB"),
        ParamSpec("maximum", "Maximum level", ParamType.NUMBER, help = "Maximum sound level in decibel.", unit = "dB"),
    )
    override val outputs = listOf(OutputSpec("level", "Current level", "Sound level in decibel."))
    override val notice = "After a start at boot, Android 14+ may deny the microphone until FlowPilot was opened once."

    override fun liveValues(block: Block): Flow<List<CurrentValue>> =
        media.soundLevels(AudioSource.DEFAULT, null).map { listOf(CurrentValue("Sound level", round1(it).toString(), "dB")) }.catch { }

    private fun inRange(v: Double, min: Double?, max: Double?) = (min == null || v >= min) && (max == null || v <= max)

    override suspend fun execute(ctx: BlockContext): Port {
        val sourceId = ctx.textOrNull("source")
        val source = AudioSource.byId(sourceId ?: "default") ?: invalidArgument("Audio source", "unknown '$sourceId'")
        val device = ctx.number("device", "Audio device")?.toInt()
        val min = ctx.number("minimum", "Minimum level")
        val max = ctx.number("maximum", "Maximum level")
        val levels = media.soundLevels(source, device).map { round1(it) }
        var level = ctx.waitFor { levels.first() }
        if (ctx.proceed == WHEN_CHANGED.id) {
            val initial = level
            val initialIn = inRange(level, min, max)
            level = ctx.waitFor {
                levels.first { if (min == null && max == null) it != initial else inRange(it, min, max) != initialIn }
            }
        }
        ctx.setOutput("level", Value.of(level))
        return if (inRange(level, min, max)) Port.YES else Port.NO
    }
}

/** Speech recognition: transcribes what the user says. */
class SpeechRecognitionBlock(private val media: MediaHost) : BlockDefinition {
    override val typeId = "sound.speech_recognition"
    override val displayName = "Speech recognition"
    override val description = "Records speech and transcribes it into text. The fiber pauses until the user stops " +
        "speaking. Spoken texts holds alternative interpretations, the most likely first; confidence scores holds a " +
        "score per interpretation (1 high, 0 low, -1 unknown). Not every device has a speech recognition engine; if " +
        "the language isn't installed, FlowPilot tries the other engines on the phone and asks for its download."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(MediaPermissions.recordAudio)
    override val params = listOf(
        ParamSpec("language", "Language", ParamType.TEXT, help = "IETF language tag, e.g. de-DE; default is the device language.", picker = ParamPicker.LANGUAGE),
        ParamSpec("model", "Model", ParamType.CHOICE, Value.Text("free_form"),
            choices = listOf(Choice("free_form", "Free form"), Choice("web_search", "Web search")),
            help = "Language model; default is Free form."),
        ParamSpec("formatting", "Formatting", ParamType.BOOLEAN, Value.FALSE,
            help = "Add punctuation and capitalization, if the engine supports it. Android 13+."),
        ParamSpec("silence", "Maximum silence duration", ParamType.DURATION,
            help = "Silence that ends the speech; default (or 0) depends on the engine, about 0.5 s."),
        ParamSpec("offline", "Offline", ParamType.BOOLEAN, Value.FALSE, help = "Use only on-device recognition, if the engine supports it."),
    )
    override val outputs = listOf(
        OutputSpec("texts", "Spoken texts", "Array of interpretations, most likely first."),
        OutputSpec("scores", "Confidence scores", "Array of confidence scores, one per interpretation."),
    )
    override val notice = "After a start at boot, Android 14+ may deny the microphone until FlowPilot was opened once."

    override suspend fun execute(ctx: BlockContext): Port {
        val silence = ctx.number("silence", "Maximum silence duration")
        if (silence != null && silence < 0) invalidArgument("Maximum silence duration", "must not be negative")
        val model = ctx.textOrNull("model") ?: "free_form"
        if (model != "free_form" && model != "web_search") invalidArgument("Model", "unknown '$model'")
        val spec = SpeechRecognitionSpec(
            language = ctx.textOrNull("language"),
            webSearch = model == "web_search",
            formatting = ctx.param("formatting").truthy,
            silenceMillis = silence?.takeIf { it > 0 }?.let { (it * 1000).toLong() },
            offline = ctx.param("offline").truthy,
        )
        val results = ctx.waitFor { media.recognizeSpeech(spec) }
        ctx.setOutput("texts", Value.Arr(results.mapTo(ArrayList()) { Value.Text(it.text) }))
        ctx.setOutput("scores", numbers(results.map { it.confidence }))
        return Port.OK
    }
}

/** Audio device recording?: whether some app records audio. */
class AudioDeviceRecordingBlock(private val media: MediaHost) : BlockDefinition {
    override val typeId = "sound.audio_device_recording"
    override val displayName = "Audio device recording?"
    override val description = "Checks whether an audio device is recording, by any app. With When changed the fiber " +
        "pauses until a matching recording has started or stopped."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, WHEN_CHANGED)
    override val params = listOf(
        ParamSpec("type", "Device type", ParamType.CHOICE, choices = AudioDeviceType.CHOICES, help = "Type of audio device; default is any."),
        ParamSpec("brand", "Device brand", ParamType.TEXT, help = "Brand/product name of the device, may contain * and ?; default is any."),
        ParamSpec("source", "Audio source", ParamType.CHOICE, choices = AudioSource.RECORD_CHOICES, help = "Audio source being recorded; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("type", "Recording device type", "Type of the recording device."),
        OutputSpec("brand", "Recording device brand", "Brand/product name of the recording device."),
        OutputSpec("source", "Recorded audio stream", "Audio source being recorded (MediaRecorder.AudioSource number)."),
    )
    override val notice = "Android 7+."

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        emit(read())
        media.recordingChanges().collect { emit(read()) }
    }.catch { }

    private fun read(): List<CurrentValue> {
        val r = media.recordings()
        return listOf(
            CurrentValue("Recordings", if (r.isEmpty()) "none" else r.joinToString { listOfNotNull(it.source?.label, it.deviceName ?: it.deviceType?.label).joinToString(" · ") }),
        )
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val typeId = ctx.textOrNull("type")
        val type = typeId?.let { AudioDeviceType.byId(it) ?: invalidArgument("Device type", "unknown '$it'") }
        val brand = ctx.textOrNull("brand")
        val sourceId = ctx.textOrNull("source")
        val source = sourceId?.let { AudioSource.byId(it) ?: invalidArgument("Audio source", "unknown '$it'") }
        fun matching() = media.recordings().firstOrNull {
            (type == null || it.deviceType == type) && (brand == null || globMatches(brand, it.deviceName)) && (source == null || it.source == source)
        }
        var found = matching()
        if (ctx.proceed == WHEN_CHANGED.id) {
            val before = found != null
            found = ctx.waitFor {
                media.recordingChanges().first { (matching() != null) != before }
                matching()
            }
        }
        ctx.setOutput("type", Value.of(found?.deviceType?.id))
        ctx.setOutput("brand", Value.of(found?.deviceName))
        ctx.setOutput("source", found?.source?.let { Value.of(it.code) } ?: Value.Null)
        return if (found != null) Port.YES else Port.NO
    }
}

// ---------------------------------------------------------------- images

private const val IMAGE_STOP_KEY = "media.image"

private fun BlockContext.image(store: ImageStore): Raster =
    store[fiberUri] ?: throw BlockFailure("No image loaded in this fiber; use Image load first")

private fun sizeOutputs() = listOf(
    OutputSpec("width", "Result width", "Width of the image afterwards, in pixels."),
    OutputSpec("height", "Result height", "Height of the image afterwards, in pixels."),
)

private fun BlockContext.store(store: ImageStore, raster: Raster) {
    store[fiberUri] = raster
    setOutput("width", Value.of(raster.width))
    setOutput("height", Value.of(raster.height))
}

/** Image load: decodes an image file into memory. */
class ImageLoadBlock(private val media: MediaHost, private val store: ImageStore, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.image_load"
    override val displayName = "Image load"
    override val description = "Loads an image file into memory, for Image crop, flip, rescale, rotate, sample color and " +
        "Image write. The fiber pauses until it has been loaded. The image stays in memory until Image unload or until " +
        "the fiber stops; decoded images use a lot of memory. The Exif orientation is ignored: use Media tags read and " +
        "Image flip/rotate to correct it."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(ParamSpec("uri", "Content URI", ParamType.TEXT, help = "Content URI or path of the image (JPEG, PNG, WebP …).", picker = ParamPicker.FILE))
    override val outputs = listOf(
        OutputSpec("width", "Width", "Width of the image, in pixels."),
        OutputSpec("height", "Height", "Height of the image, in pixels."),
        OutputSpec("mimeType", "MIME type", "MIME type of the image."),
    )

    override fun summary(block: Block) = block.paramText("uri")?.let { "Load ${it.substringAfterLast('/')}" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = contentArgument(storage, ctx.textOrNull("uri") ?: invalidArgument("Content URI", "is required"))
        val raster = ctx.waitFor { media.loadImage(uri) }
        ctx.store(store, raster)
        ctx.setOutput("mimeType", Value.Text(raster.mimeType))
        val key = ctx.fiberUri
        ctx.onFiberStop(IMAGE_STOP_KEY) { store.remove(key) }
        return Port.OK
    }
}

/** Image unload: frees the loaded image. */
class ImageUnloadBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_unload"
    override val displayName = "Image unload"
    override val description = "Frees the memory of the image loaded by Image load. Later image blocks fail until another image is loaded."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        store.remove(ctx.fiberUri)
        ctx.removeOnFiberStop(IMAGE_STOP_KEY)
        return Port.OK
    }
}

/** Image write: encodes the loaded image into a file. */
class ImageWriteBlock(private val media: MediaHost, private val store: ImageStore, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.image_write"
    override val displayName = "Image write"
    override val description = "Writes the image loaded by Image load into a JPEG, PNG or WebP file. The fiber pauses " +
        "until it has been written. The image stays in memory; use Image unload when it's no longer needed."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the image; default is a file in the DCIM directory."),
        ParamSpec("mimeType", "MIME type", ParamType.CHOICE, choices = WRITE_TYPES,
            help = "Image type to write; default is that of the loaded image (PNG if it can't be written)."),
        ParamSpec("quality", "Quality", ParamType.NUMBER, Value.of(100), help = "Quality of the compression; default is 100 %.", unit = "%"),
    )
    override val outputs = listOf(OutputSpec("file", "Image file", "Path of the image file."))

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        val given = ctx.textOrNull("mimeType")
        val type = if (given != null) {
            ImageTypes.normalize(given)?.takeIf { it in ImageTypes.WRITABLE } ?: invalidArgument("MIME type", "can't write '$given'")
        } else {
            raster.mimeType.takeIf { it in ImageTypes.WRITABLE } ?: ImageTypes.PNG
        }
        val quality = (ctx.percent("quality", "Quality", 1.0) * 100).roundToInt()
        storage.checkAccess()
        val file = fileTarget(storage, ctx.textOrNull("path"), "DCIM", "IMG_${fileStamp(ctx.currentTimeMillis())}.${ImageTypes.extension(type)}")
        ctx.waitFor { media.writeImage(raster, type, quality, file) }
        ctx.setOutput("file", Value.Text(file.path))
        return Port.OK
    }

    internal companion object {
        val WRITE_TYPES = listOf(Choice(ImageTypes.JPEG, "JPEG"), Choice(ImageTypes.PNG, "PNG"), Choice(ImageTypes.WEBP, "WebP"))
    }
}

/** Image crop: cuts the loaded image. */
class ImageCropBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_crop"
    override val displayName = "Image crop"
    override val description = "Crops the image loaded by Image load."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("left", "Crop left", ParamType.NUMBER, help = "Pixels to cut off the left side; default is 0.", unit = "px"),
        ParamSpec("top", "Crop top", ParamType.NUMBER, help = "Pixels to cut off the top; default is 0.", unit = "px"),
        ParamSpec("width", "Cropped width", ParamType.NUMBER, help = "Pixels to keep right of Crop left; default is all.", unit = "px"),
        ParamSpec("height", "Cropped height", ParamType.NUMBER, help = "Pixels to keep below Crop top; default is all.", unit = "px"),
    )
    override val outputs = sizeOutputs()

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        val left = ctx.number("left", "Crop left")?.toInt() ?: 0
        val top = ctx.number("top", "Crop top")?.toInt() ?: 0
        if (left !in 0 until raster.width) invalidArgument("Crop left", "must be 0 to ${raster.width - 1}")
        if (top !in 0 until raster.height) invalidArgument("Crop top", "must be 0 to ${raster.height - 1}")
        val width = ctx.number("width", "Cropped width")?.toInt() ?: (raster.width - left)
        val height = ctx.number("height", "Cropped height")?.toInt() ?: (raster.height - top)
        if (width !in 1..raster.width - left) invalidArgument("Cropped width", "must be 1 to ${raster.width - left}")
        if (height !in 1..raster.height - top) invalidArgument("Cropped height", "must be 1 to ${raster.height - top}")
        ctx.store(store, raster.crop(left, top, width, height))
        return Port.OK
    }
}

/** Image flip: mirrors the loaded image. */
class ImageFlipBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_flip"
    override val displayName = "Image flip"
    override val description = "Flips the image loaded by Image load vertically, horizontally or both. As a number: " +
        "0 none, 1 vertically, 2 horizontally, 3 both."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("flip", "Flip", ParamType.CHOICE, Value.Text("none"), choices = CHOICES, help = "How to flip; default is no flip."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        val text = ctx.textOrNull("flip") ?: "none"
        val index = CHOICES.indexOfFirst { it.id == text }.takeIf { it >= 0 } ?: text.toDoubleOrNull()?.toInt()?.takeIf { it in 0..3 }
            ?: invalidArgument("Flip", "unknown '$text'")
        store[ctx.fiberUri] = raster.flip(vertical = index and 1 != 0, horizontal = index and 2 != 0)
        return Port.OK
    }

    private companion object {
        val CHOICES = listOf(Choice("none", "No flip"), Choice("vertical", "Vertically"), Choice("horizontal", "Horizontally"), Choice("both", "Both"))
    }
}

/** Image rescale: scales the loaded image. */
class ImageRescaleBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_rescale"
    override val displayName = "Image rescale"
    override val description = "Rescales the image loaded by Image load. Whole-number enlargements keep edges sharp " +
        "(e.g. a QR code times 4), reductions average the pixels."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("width", "Scaled width", ParamType.NUMBER, help = "New width; default is the current width.", unit = "px"),
        ParamSpec("height", "Scaled height", ParamType.NUMBER, help = "New height; default is the current height.", unit = "px"),
    )
    override val outputs = sizeOutputs()

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        val width = ctx.number("width", "Scaled width")?.toInt() ?: raster.width
        val height = ctx.number("height", "Scaled height")?.toInt() ?: raster.height
        if (width !in 1..MAX_SIDE) invalidArgument("Scaled width", "must be 1 to $MAX_SIDE")
        if (height !in 1..MAX_SIDE) invalidArgument("Scaled height", "must be 1 to $MAX_SIDE")
        if (width.toLong() * height > MAX_PIXELS) invalidArgument("Scaled width", "image larger than ${MAX_PIXELS / 1_000_000} megapixels")
        ctx.store(store, raster.rescale(width, height))
        return Port.OK
    }

    internal companion object {
        const val MAX_SIDE = 32_768
        const val MAX_PIXELS = 40_000_000L
    }
}

/** Image rotate: turns the loaded image by multiples of 90°. */
class ImageRotateBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_rotate"
    override val displayName = "Image rotate"
    override val description = "Rotates the image loaded by Image load clockwise, by 90°, 180° or 270°."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("rotation", "Rotation", ParamType.NUMBER, Value.of(0), help = "Angle in degrees, rounded to the nearest 90°; default is 0.", unit = "°"),
    )
    override val outputs = sizeOutputs()

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        ctx.store(store, raster.rotate(ctx.number("rotation", "Rotation") ?: 0.0))
        return Port.OK
    }
}

/** Image sample color: average color of an area of the loaded image. */
class ImageSampleColorBlock(private val store: ImageStore) : BlockDefinition {
    override val typeId = "media.image_sample_color"
    override val displayName = "Image sample color"
    override val description = "Samples the color of the image loaded by Image load: the average of the square around " +
        "the point. FlowPilot always gives the RGB color model, components and alpha normalized to 0 … 1."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("x", "Sample X", ParamType.NUMBER, help = "Horizontal center of the area, in pixels.", unit = "px"),
        ParamSpec("y", "Sample Y", ParamType.NUMBER, help = "Vertical center of the area, in pixels.", unit = "px"),
        ParamSpec("size", "Sample size", ParamType.NUMBER, Value.of(1), help = "Side of the square area, odd; default is 1.", unit = "px"),
    )
    override val outputs = listOf(
        OutputSpec("model", "Color model", "Name of the color model, always RGB."),
        OutputSpec("components", "Sampled color components", "Array of the average color components, 0 … 1."),
        OutputSpec("alpha", "Sampled alpha", "Average alpha, 0 (transparent) … 1 (opaque)."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val raster = ctx.image(store)
        val x = ctx.number("x", "Sample X")?.toInt() ?: invalidArgument("Sample X", "is required")
        val y = ctx.number("y", "Sample Y")?.toInt() ?: invalidArgument("Sample Y", "is required")
        if (x !in 0 until raster.width) invalidArgument("Sample X", "must be 0 to ${raster.width - 1}")
        if (y !in 0 until raster.height) invalidArgument("Sample Y", "must be 0 to ${raster.height - 1}")
        val size = ctx.number("size", "Sample size")?.toInt() ?: 1
        if (size < 1 || size % 2 == 0) invalidArgument("Sample size", "must be an odd number")
        val sample = raster.sample(x, y, size)
        ctx.setOutput("model", Value.Text(sample.model))
        ctx.setOutput("components", numbers(sample.components))
        ctx.setOutput("alpha", Value.of(sample.alpha))
        return Port.OK
    }
}

// ---------------------------------------------------------------- media store, tags, QR code

/** Media store add: lets Gallery and music apps see new files. */
class MediaStoreAddBlock(private val media: MediaHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.media_store_add"
    override val displayName = "Media store add"
    override val description = "Adds files to the media store so they show up in Gallery and music apps. A directory is " +
        "scanned with all subdirectories. The fiber pauses until all files have been scanned."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(ParamSpec("path", "Path", ParamType.TEXT, help = "File, or directory to scan recursively.", picker = ParamPicker.PATH))

    override fun summary(block: Block) = block.paramText("path")?.let { "Add $it to media store" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val path = ctx.textOrNull("path") ?: invalidArgument("Path", "is required")
        storage.checkAccess()
        val root = storage.resolve(path)
        if (!root.exists()) throw BlockFailure("No such file or directory: ${root.path}", "FileNotFoundException")
        val files = if (root.isDirectory) root.walkTopDown().filter { it.isFile }.toList() else listOf(root)
        if (files.isNotEmpty()) ctx.waitFor { media.scanMedia(files) }
        return Port.OK
    }
}

/** Media tags read: metadata of audio, video and images. */
class MediaTagsReadBlock(private val media: MediaHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.media_tags_read"
    override val displayName = "Media tags read"
    override val description = "Reads metadata tags of audio, video or image content. Tags that are missing are null. " +
        "Orientation: 1 normal, 2 flipped horizontally, 3 rotated 180°, 4 flipped vertically, 5 transposed, 6 rotated " +
        "90° clockwise, 7 transversed, 8 rotated 270° clockwise."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val params = listOf(ParamSpec("uri", "Content URI", ParamType.TEXT, help = "Content URI or path of the media.", picker = ParamPicker.FILE))
    override val outputs = listOf(
        OutputSpec("title", "Media title", "Title."),
        OutputSpec("album", "Media album", "Album."),
        OutputSpec("artist", "Media artist", "Artist."),
        OutputSpec("genre", "Media genre", "Genre."),
        OutputSpec("duration", "Media duration", "Duration in seconds."),
        OutputSpec("track", "Media track number", "Track number."),
        OutputSpec("date", "Media release date", "Release or creation date as Unix timestamp."),
        OutputSpec("latitude", "Media latitude", "Latitude."),
        OutputSpec("longitude", "Media longitude", "Longitude."),
        OutputSpec("orientation", "Media orientation", "Image/video orientation, see the description."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = contentArgument(storage, ctx.textOrNull("uri") ?: invalidArgument("Content URI", "is required"))
        val t = ctx.waitFor { media.mediaTags(uri) }
        ctx.setOutput("title", Value.of(t.title))
        ctx.setOutput("album", Value.of(t.album))
        ctx.setOutput("artist", Value.of(t.artist))
        ctx.setOutput("genre", Value.of(t.genre))
        ctx.setOutput("duration", t.durationSeconds?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("track", t.track?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("date", t.date?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("latitude", t.latitude?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("longitude", t.longitude?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("orientation", t.orientation?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** QR code generate: writes a QR code image. */
class QrCodeGenerateBlock(private val media: MediaHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.qr_code_generate"
    override val displayName = "QR code generate"
    override val description = "Writes an image of a QR code. The fiber pauses until the image has been written. PNG, " +
        "JPEG and WebP use one pixel per module: enlarge with Image rescale (e.g. times 4) so viewers don't blur it, " +
        "or write SVG, which scales freely."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("content", "Content", ParamType.TEXT, multiline = true, help = "Content of the QR code, e.g. a URL."),
        ParamSpec("ecc", "Error correction", ParamType.CHOICE, Value.Text(QrCode.Ecc.MEDIUM.id), choices = QrCode.Ecc.CHOICES,
            help = "Level of error correction; default is Medium."),
        ParamSpec("padding", "Padding", ParamType.NUMBER, Value.of(1), help = "Light border around the code, in modules; default is 1.", unit = "px"),
        ParamSpec("mimeType", "MIME type", ParamType.CHOICE, Value.Text(ImageTypes.PNG), choices = TYPES, help = "Image type; default is PNG."),
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the image; default is a file in the DCIM directory."),
    )
    override val outputs = listOf(OutputSpec("file", "Image file", "Path of the QR code image file."))

    override fun summary(block: Block) = block.paramText("content")?.let { "QR code $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val content = ctx.param("content").let { if (it == Value.Null) invalidArgument("Content", "is required") else it.toText() }
        val eccId = ctx.textOrNull("ecc")
        val ecc = QrCode.Ecc.byId(eccId ?: QrCode.Ecc.MEDIUM.id) ?: invalidArgument("Error correction", "unknown '$eccId'")
        val padding = ctx.number("padding", "Padding")?.toInt() ?: 1
        if (padding !in 0..100) invalidArgument("Padding", "must be 0 to 100")
        val given = ctx.textOrNull("mimeType")
        val type = ImageTypes.normalize(given ?: ImageTypes.PNG)?.takeIf { it == ImageTypes.SVG || it in ImageTypes.WRITABLE }
            ?: invalidArgument("MIME type", "unknown '$given'")
        val qr = QrCode.encode(content, ecc)
        storage.checkAccess()
        val file = fileTarget(storage, ctx.textOrNull("path"), "DCIM", "qrcode_${fileStamp(ctx.currentTimeMillis())}.${ImageTypes.extension(type)}")
        ctx.waitFor {
            if (type == ImageTypes.SVG) {
                file.parentFile?.mkdirs()
                file.writeText(qr.toSvg(padding))
            } else {
                media.writeImage(qr.toRaster(padding, type), type, 100, file)
            }
        }
        ctx.setOutput("file", Value.Text(file.path))
        return Port.OK
    }

    private companion object {
        val TYPES = listOf(Choice(ImageTypes.PNG, "PNG"), Choice(ImageTypes.SVG, "SVG"), Choice(ImageTypes.JPEG, "JPEG"), Choice(ImageTypes.WEBP, "WebP"))
    }
}

// ---------------------------------------------------------------- camera app

/** Capture image? / Capture video?: the camera app takes a picture or video into a file. */
abstract class CaptureBlock(ui: UiHosts, private val storage: StorageHost) : DialogBlock(ui) {
    override val category = BlockCategory.CAMERA_SOUND
    override val permissions = listOf(ContentPermissions.allFiles)

    protected abstract val action: String
    protected abstract val prefix: String
    protected abstract val extension: String

    protected val tail = listOf(
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the result; default is a file in the DCIM directory."),
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE, help = "Package of the camera app to use; default is the system's preferred camera app."),
    ) + DIALOG_TAIL

    protected open fun extras(ctx: BlockContext, extras: Value.Dict) = Unit

    override fun request(ctx: BlockContext): DialogRequest {
        storage.checkAccess()
        val file = fileTarget(storage, ctx.textOrNull("path"), "DCIM", "${prefix}_${fileStamp(ctx.currentTimeMillis())}.$extension")
        file.parentFile?.mkdirs()
        ctx.state = Value.Text(file.path)
        val extras = Value.Dict()
        extras.entries[EXTRA_OUTPUT] = Value.Text(file.path)
        extras.convTypes[EXTRA_OUTPUT] = ExtraType.URI.id
        extras(ctx, extras)
        return DialogRequest.ActivityStart(
            displayName.removeSuffix("?"),
            IntentSpec(packageName = ctx.textOrNull("package"), action = action, extras = extras, flags = setOf("grant_write_uri", "grant_read_uri")),
            null,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val file = File((ctx.state as? Value.Text)?.value ?: return Port.NO)
        val r = result as? DialogResult.ActivityResult
        if (r == null || r.code != RESULT_OK || !file.isFile || file.length() == 0L) return Port.NO
        ctx.setOutput("file", Value.Text(file.path))
        return Port.YES
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val port = super.execute(ctx)
        val path = (ctx.state as? Value.Text)?.value
        ctx.state = Value.Null
        // the camera app leaves an empty file behind when cancelled
        if (port == Port.NO && path != null) File(path).takeIf { it.isFile && it.length() == 0L }?.delete()
        return port
    }

    internal companion object {
        const val EXTRA_OUTPUT = "output"
        const val RESULT_OK = -1
    }
}

class CaptureImageBlock(ui: UiHosts, storage: StorageHost) : CaptureBlock(ui, storage) {
    override val typeId = "media.capture_image"
    override val displayName = "Capture image?"
    override val description = "Opens a camera app to let the user take a picture. The fiber pauses until the picture " +
        "has been taken (YES), or the user cancelled or the timeout expired (NO). Use Take picture for pictures without " +
        "the user."
    override val action = "android.media.action.IMAGE_CAPTURE"
    override val prefix = "IMG"
    override val extension = "jpg"
    override val params get() = tail
    override val outputs = listOf(OutputSpec("file", "Image file", "Path of the JPEG image file."))
}

class CaptureVideoBlock(ui: UiHosts, storage: StorageHost) : CaptureBlock(ui, storage) {
    override val typeId = "media.capture_video"
    override val displayName = "Capture video?"
    override val description = "Opens a camera app to let the user record a video. The fiber pauses until the camera app " +
        "has finished recording (YES), or the user cancelled or the timeout expired (NO)."
    override val action = "android.media.action.VIDEO_CAPTURE"
    override val prefix = "VID"
    override val extension = "mp4"
    override val params
        get() = listOf(
            ParamSpec("quality", "Video quality", ParamType.NUMBER,
                help = "Quality in %: below 50 low, from 50 high; default is decided by the camera app.", unit = "%"),
            ParamSpec("duration", "Maximum duration", ParamType.DURATION, help = "Maximum length; default is decided by the camera app."),
            ParamSpec("size", "Maximum file size", ParamType.NUMBER, help = "Maximum size in bytes; default is decided by the camera app.", unit = "B"),
        ) + tail
    override val outputs = listOf(OutputSpec("file", "Video file", "Path of the video file."))

    override fun extras(ctx: BlockContext, extras: Value.Dict) {
        ctx.number("quality", "Video quality")?.let {
            extras.entries["android.intent.extra.videoQuality"] = Value.of(if (it >= 50) 1 else 0)
            extras.convTypes["android.intent.extra.videoQuality"] = ExtraType.INT.id
        }
        ctx.number("duration", "Maximum duration")?.let {
            if (it <= 0) invalidArgument("Maximum duration", "must be greater than 0")
            extras.entries["android.intent.extra.durationLimit"] = Value.of(kotlin.math.ceil(it).toInt())
            extras.convTypes["android.intent.extra.durationLimit"] = ExtraType.INT.id
        }
        ctx.number("size", "Maximum file size")?.let {
            if (it <= 0) invalidArgument("Maximum file size", "must be greater than 0")
            extras.entries["android.intent.extra.sizeLimit"] = Value.of(it.toLong())
            extras.convTypes["android.intent.extra.sizeLimit"] = ExtraType.LONG.id
        }
    }
}
