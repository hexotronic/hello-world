package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.roundToInt

private val RECORD_COMPLETE = ProceedMode("when_complete", "When complete", "Pause until the recording has completed.")

private fun BlockContext.optText(id: String) = text(id)?.trim()?.ifEmpty { null }

private inline fun <T> BlockContext.choice(id: String, label: String, find: (String) -> T?): T? =
    optText(id)?.let { find(it) ?: invalidArgument(label, "unknown '$it'") }

private fun BlockContext.zoom(): Double {
    val v = number("zoom", "Zoom") ?: return 0.0
    if (v < 0 || v > 100) invalidArgument("Zoom", "must be 0 to 100 %")
    return v / 100
}

private fun BlockContext.rotation(): Int? = number("rotation", "Rotation")?.let { CameraRotation.nearest90(it) }

private val CAMERA_PARAM = ParamSpec("camera", "Camera", ParamType.TEXT, picker = ParamPicker.CAMERA,
    help = "Camera id, see Camera available?; default is the first back-facing camera.")
private val ZOOM_PARAM = ParamSpec("zoom", "Zoom", ParamType.NUMBER, help = "Zoom within the camera's range; default is 0 %.", unit = "%")
private val ROTATION_PARAM = ParamSpec("rotation", "Rotation", ParamType.NUMBER,
    help = "Device orientation in degrees, rounded to the nearest 90°; default is the screen orientation.", unit = "°")
private val FLASH_PARAM = ParamSpec("flash", "Flash mode", ParamType.CHOICE, choices = FlashMode.CHOICES, help = "Flash mode; default is the camera's default.")
private val FOCUS_PARAM = ParamSpec("focus", "Focus mode", ParamType.CHOICE, choices = FocusMode.CHOICES, help = "Focus mode; default is continuous.")
private val BALANCE_PARAM = ParamSpec("whiteBalance", "White balance", ParamType.CHOICE, choices = WhiteBalance.CHOICES,
    help = "White balance, if the camera supports it; default is Auto.")
private val EFFECT_PARAM = ParamSpec("effect", "Color effect", ParamType.CHOICE, choices = ColorEffect.CHOICES,
    help = "Color effect, if the camera supports it; default is none.")
private val QUIET_PARAM = ParamSpec("quiet", "Quiet", ParamType.BOOLEAN, Value.FALSE,
    help = "Don't play the shutter sound; some countries require it anyway.")

/** Take picture: a picture from a camera without user interaction. */
class TakePictureBlock(private val camera: CameraHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.take_picture"
    override val displayName = "Take picture"
    override val description = "Takes a JPEG picture with a camera without user interaction. The fiber pauses until " +
        "the picture has been taken. Leave camera options unset to use the camera's defaults; options a camera doesn't " +
        "support are ignored. The picture isn't added to the media store, use Media store add for that. Fails if " +
        "another app or face unlock uses the camera. Use Capture image? to let the user take the picture."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(CameraPermissions.camera, ContentPermissions.allFiles)
    override val params = listOf(
        CAMERA_PARAM,
        ParamSpec("size", "Picture size", ParamType.TEXT,
            help = "Resolution as width x height, e.g. 1920x1080, see Current values; the closest supported size is used; default is the largest."),
        ParamSpec("quality", "JPEG quality", ParamType.NUMBER, help = "Quality of the compression; default is the camera's default.", unit = "%"),
        ROTATION_PARAM,
        ZOOM_PARAM,
        FLASH_PARAM,
        FOCUS_PARAM,
        ParamSpec("scene", "Scene mode", ParamType.CHOICE, choices = SceneMode.CHOICES, help = "Scene mode, if the camera supports it; default is none."),
        BALANCE_PARAM,
        EFFECT_PARAM,
        ParamSpec("delay", "Shutter delay", ParamType.DURATION, help = "Time between focusing and taking the picture; default is no delay."),
        ParamSpec("latitude", "Exif latitude", ParamType.NUMBER, help = "Latitude written into the Exif data.", unit = "°"),
        ParamSpec("longitude", "Exif longitude", ParamType.NUMBER, help = "Longitude written into the Exif data.", unit = "°"),
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the picture; default is a JPEG file in the DCIM directory."),
        QUIET_PARAM,
    )
    override val outputs = listOf(OutputSpec("file", "Image file", "Path of the JPEG image file."))
    override val notice = "After a start at boot, Android 15+ may deny the camera until FlowPilot was opened once, " +
        "unless the \"appear on top\" privilege is granted."

    override fun summary(block: Block) = block.paramText("path")?.let { "Picture to $it" } ?: displayName

    override fun liveValues(block: Block): Flow<List<CurrentValue>> = flow {
        val sizes = runCatching { camera.pictureSizes(block.paramText("camera")?.trim()?.ifEmpty { null }) }.getOrDefault(emptyList())
        emit(listOf(CurrentValue("Picture sizes", sizes.take(MAX_SIZES).joinToString().ifEmpty { "unknown" })))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val size = try {
            PictureSize.parse(ctx.param("size"))
        } catch (e: IllegalArgumentException) {
            invalidArgument("Picture size", e.message ?: "invalid")
        }
        val quality = ctx.number("quality", "JPEG quality")?.let {
            if (it < 0 || it > 100) invalidArgument("JPEG quality", "must be 0 to 100 %")
            it.roundToInt()
        }
        val delay = ctx.number("delay", "Shutter delay") ?: 0.0
        if (delay < 0) invalidArgument("Shutter delay", "must not be negative")
        val latitude = ctx.number("latitude", "Exif latitude")
        val longitude = ctx.number("longitude", "Exif longitude")
        if (latitude != null && latitude !in -90.0..90.0) invalidArgument("Exif latitude", "must be -90 to 90")
        if (longitude != null && longitude !in -180.0..180.0) invalidArgument("Exif longitude", "must be -180 to 180")
        if ((latitude == null) != (longitude == null)) invalidArgument("Exif latitude", "needs both latitude and longitude")
        val spec = PictureSpec(
            cameraId = ctx.optText("camera"),
            size = size,
            jpegQuality = quality,
            rotation = ctx.rotation(),
            zoom = ctx.zoom(),
            flash = ctx.choice("flash", "Flash mode") { FlashMode.byId(it) },
            focus = ctx.choice("focus", "Focus mode") { FocusMode.byId(it) },
            scene = ctx.choice("scene", "Scene mode") { SceneMode.byId(it) },
            whiteBalance = ctx.choice("whiteBalance", "White balance") { WhiteBalance.byId(it) },
            effect = ctx.choice("effect", "Color effect") { ColorEffect.byId(it) },
            shutterDelayMillis = (delay * 1000).toLong(),
            latitude = latitude,
            longitude = longitude,
            file = run {
                storage.checkAccess()
                fileTarget(storage, ctx.optText("path"), "DCIM", "IMG_${fileStamp(ctx.currentTimeMillis())}.jpg")
            },
            quiet = ctx.param("quiet").truthy,
        )
        val written = ctx.waitFor { camera.takePicture(spec) }
        ctx.setOutput("file", Value.Text(written.path))
        return Port.OK
    }

    private companion object {
        const val MAX_SIZES = 12
    }
}

/** Video record: records video (and audio) from a camera into an MPEG-4 file. */
class VideoRecordBlock(private val camera: CameraHost, private val storage: StorageHost) : BlockDefinition {
    override val typeId = "media.video_record"
    override val displayName = "Video record"
    override val description = "Records video from a camera into an MPEG-4 file. With When complete the fiber pauses " +
        "until the recording has completed. A recording ends at the maximum duration or size, with a Video record stop " +
        "block of the same fiber, or when the fiber stops. The path may name a new or existing file, or a directory " +
        "for a file with an automatic name. If recording fails, try another camcorder profile."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, RECORD_COMPLETE)
    override val permissions = listOf(CameraPermissions.camera, MediaPermissions.recordAudio, ContentPermissions.allFiles)
    override val params = listOf(
        CAMERA_PARAM,
        ParamSpec("source", "Audio source", ParamType.CHOICE, Value.Text(AudioSource.CAMCORDER.id),
            choices = listOf(app.flowpilot.engine.Choice(NO_AUDIO, "No audio")) + AudioSource.RECORD_CHOICES,
            help = "Audio source to record; default is Camcorder."),
        ParamSpec("profile", "Camcorder profile", ParamType.CHOICE, Value.Text(CamcorderQuality.HIGH.id), choices = CamcorderQuality.CHOICES,
            help = "Video size and encoding; default is High."),
        ROTATION_PARAM,
        ZOOM_PARAM,
        FLASH_PARAM.copy(help = "Flash mode; only Torch lights during a video; default is off."),
        FOCUS_PARAM,
        BALANCE_PARAM,
        EFFECT_PARAM,
        ParamSpec("stabilization", "Stabilization", ParamType.BOOLEAN, Value.FALSE, help = "Use video stabilization to reduce shaking."),
        ParamSpec("duration", "Maximum duration", ParamType.DURATION, help = "Maximum length of the recording; default is no limit."),
        ParamSpec("size", "Maximum file size", ParamType.NUMBER, help = "Maximum size of the file; default is no limit.", unit = "B"),
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the video; default is an MP4 file in the DCIM directory."),
        ParamSpec("audioFocus", "Audio focus", ParamType.CHOICE, Value.Text(AudioFocus.TRANSIENT_EXCLUSIVE.id), choices = AudioFocus.CHOICES,
            help = "Audio focus to request; default is Transient exclusive."),
        ParamSpec("channel", "Notification channel", ParamType.TEXT, help = "Notification channel during the recording (not supported yet)."),
        QUIET_PARAM.copy(help = "Don't play the start and stop sounds; some countries require them anyway."),
    )
    override val outputs = listOf(OutputSpec("file", "Video file", "Path of the video file."))
    override val notice = "After a start at boot, Android 14+ may deny the microphone and Android 15+ the camera until " +
        "FlowPilot was opened once, unless the \"appear on top\" privilege is granted."

    override fun summary(block: Block) = block.paramText("path")?.let { "Video to $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val sourceId = ctx.optText("source") ?: AudioSource.CAMCORDER.id
        val source = if (sourceId.equals(NO_AUDIO, ignoreCase = true)) {
            null
        } else {
            AudioSource.byId(sourceId)?.takeIf { it != AudioSource.OUTPUT_MIX } ?: invalidArgument("Audio source", "unknown '$sourceId'")
        }
        val duration = ctx.number("duration", "Maximum duration")
        if (duration != null && duration <= 0) invalidArgument("Maximum duration", "must be greater than 0")
        val maxBytes = ctx.number("size", "Maximum file size")
        if (maxBytes != null && maxBytes < 1) invalidArgument("Maximum file size", "must be at least 1 byte")
        val spec = VideoSpec(
            cameraId = ctx.optText("camera"),
            audioSource = source,
            quality = ctx.choice("profile", "Camcorder profile") { CamcorderQuality.byId(it) } ?: CamcorderQuality.HIGH,
            rotation = ctx.rotation(),
            zoom = ctx.zoom(),
            flash = ctx.choice("flash", "Flash mode") { FlashMode.byId(it) },
            focus = ctx.choice("focus", "Focus mode") { FocusMode.byId(it) },
            whiteBalance = ctx.choice("whiteBalance", "White balance") { WhiteBalance.byId(it) },
            effect = ctx.choice("effect", "Color effect") { ColorEffect.byId(it) },
            stabilization = ctx.param("stabilization").truthy,
            maxMillis = duration?.let { (it * 1000).toLong() },
            maxBytes = maxBytes?.toLong(),
            file = run {
                storage.checkAccess()
                fileTarget(storage, ctx.optText("path"), "DCIM", "VID_${fileStamp(ctx.currentTimeMillis())}.mp4")
            },
            audioFocus = ctx.choice("audioFocus", "Audio focus") { AudioFocus.byId(it) } ?: AudioFocus.TRANSIENT_EXCLUSIVE,
            quiet = ctx.param("quiet").truthy,
        )
        val key = ctx.fiberUri
        ctx.onFiberStop(STOP_KEY) { camera.stopVideo(key) }
        val wait = ctx.proceed == RECORD_COMPLETE.id
        val written = ctx.waitFor { camera.recordVideo(key, spec, wait) }
        ctx.setOutput("file", Value.Text(written.path))
        return Port.OK
    }

    internal companion object {
        const val STOP_KEY = "media.video_record"
        const val NO_AUDIO = "none"
    }
}

/** Video record stop: stops the fiber's video recording. */
class VideoRecordStopBlock(private val camera: CameraHost) : BlockDefinition {
    override val typeId = "media.video_record_stop"
    override val displayName = "Video record stop"
    override val description = "Stops the video recording started by a Video record block of the same fiber. The fiber " +
        "proceeds immediately."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION

    override suspend fun execute(ctx: BlockContext): Port {
        camera.stopVideo(ctx.fiberUri)
        ctx.removeOnFiberStop(VideoRecordBlock.STOP_KEY)
        return Port.OK
    }
}

/** Screenshot: captures the screen into a PNG file. */
class ScreenshotBlock(
    private val camera: CameraHost,
    private val storage: StorageHost,
    private val privileged: PrivilegedHost,
) : BlockDefinition {
    override val typeId = "media.screenshot"
    override val displayName = "Screenshot"
    override val description = "Takes a screenshot into a PNG file. The fiber proceeds when the screenshot has been " +
        "taken. With the privileged service it uses the screencap command without asking. Without it, " +
        "Android asks for permission to record the screen before every screenshot, and the block fails if that is " +
        "denied; FlowPilot must be allowed to start activities (\"appear on top\") when the flow runs in the background."
    override val category = BlockCategory.CAMERA_SOUND
    override val kind = BlockKind.ACTION
    override val permissions = listOf(ContentPermissions.allFiles)
    override val params = listOf(
        ParamSpec("display", "Display id", ParamType.NUMBER,
            help = "Id of the display to capture; other than the primary display needs the privileged service. Android 11+."),
        ParamSpec("path", "Destination path", ParamType.TEXT, picker = ParamPicker.FILE_FOLDER, help = "File or directory for the image; default is a PNG file in the DCIM directory."),
    )
    override val outputs = listOf(OutputSpec("file", "Image file", "Path of the PNG image file."))

    override fun summary(block: Block) = block.paramText("path")?.let { "Screenshot to $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val display = ctx.number("display", "Display id")?.let {
            if (it < 0 || it != Math.floor(it)) invalidArgument("Display id", "must be a whole number from 0")
            it.toInt()
        }
        storage.checkAccess()
        val file = fileTarget(storage, ctx.optText("path"), "DCIM", "Screenshot_${fileStamp(ctx.currentTimeMillis())}.png")
        file.parentFile?.mkdirs()
        if (privileged.state() == PrivilegedState.READY) {
            val command = mutableListOf("screencap", "-p")
            if (display != null && display != 0) {
                val physical = camera.physicalDisplayId(display) ?: throw BlockFailure("No display with id $display")
                command += listOf("-d", physical.toString())
            }
            command += file.path
            val result = ctx.waitFor { privileged.exec(command) }
            if (result.exitCode != 0 || !file.isFile) {
                throw BlockFailure("screencap failed: ${result.error.trim().ifEmpty { "exit code ${result.exitCode}" }}")
            }
        } else {
            if (display != null && display != 0) throw BlockFailure("Screenshots of other displays need the privileged service")
            ctx.waitFor { camera.captureScreen(file) }
        }
        ctx.setOutput("file", Value.Text(file.path))
        return Port.OK
    }
}
