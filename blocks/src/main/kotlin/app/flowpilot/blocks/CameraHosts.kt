package app.flowpilot.blocks

import app.flowpilot.engine.Choice
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Flash modes of Take picture and Video record; the Android host maps them to camera2 AE/flash modes. */
enum class FlashMode(val id: String, val label: String) {
    OFF("off", "Off"),
    AUTO("auto", "Auto"),
    ON("on", "On (always flash)"),
    TORCH("torch", "Torch"),
    RED_EYE("red_eye", "Auto with red-eye reduction"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Focus modes (camera2 CONTROL_AF_MODE_*; Infinity = manual focus at distance 0). */
enum class FocusMode(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    CONTINUOUS_PICTURE("continuous_picture", "Continuous picture"),
    CONTINUOUS_VIDEO("continuous_video", "Continuous video"),
    EDOF("edof", "Extended depth of field"),
    MACRO("macro", "Macro"),
    INFINITY("infinity", "Infinity"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Scene modes (camera2 CONTROL_SCENE_MODE_*), used only if the camera supports them. */
enum class SceneMode(val id: String, val label: String) {
    ACTION("action", "Action"),
    BARCODE("barcode", "Barcode"),
    BEACH("beach", "Beach"),
    CANDLELIGHT("candlelight", "Candlelight"),
    FACE_PRIORITY("face_priority", "Face priority"),
    FIREWORKS("fireworks", "Fireworks"),
    HDR("hdr", "HDR"),
    LANDSCAPE("landscape", "Landscape"),
    NIGHT("night", "Night"),
    NIGHT_PORTRAIT("night_portrait", "Night portrait"),
    PARTY("party", "Party"),
    PORTRAIT("portrait", "Portrait"),
    SNOW("snow", "Snow"),
    SPORTS("sports", "Sports"),
    STEADY_PHOTO("steadyphoto", "Steady photo"),
    SUNSET("sunset", "Sunset"),
    THEATRE("theatre", "Theatre"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** White balance (camera2 CONTROL_AWB_MODE_*). */
enum class WhiteBalance(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    INCANDESCENT("incandescent", "Incandescent"),
    FLUORESCENT("fluorescent", "Fluorescent"),
    WARM_FLUORESCENT("warm_fluorescent", "Warm fluorescent"),
    DAYLIGHT("daylight", "Daylight"),
    CLOUDY_DAYLIGHT("cloudy_daylight", "Cloudy daylight"),
    TWILIGHT("twilight", "Twilight"),
    SHADE("shade", "Shade"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Color effects (camera2 CONTROL_EFFECT_MODE_*). */
enum class ColorEffect(val id: String, val label: String) {
    NONE("none", "None"),
    MONO("mono", "Mono"),
    NEGATIVE("negative", "Negative"),
    SOLARIZE("solarize", "Solarize"),
    SEPIA("sepia", "Sepia"),
    POSTERIZE("posterize", "Posterize"),
    WHITEBOARD("whiteboard", "Whiteboard"),
    BLACKBOARD("blackboard", "Blackboard"),
    AQUA("aqua", "Aqua"),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/** Camcorder profiles of Video record ([code] = CamcorderProfile.QUALITY_*). */
enum class CamcorderQuality(val id: String, val label: String, val code: Int) {
    HIGH("high", "High", 1),
    LOW("low", "Low", 0),
    P2160("2160p", "2160p (4K)", 8),
    P1080("1080p", "1080p", 6),
    P720("720p", "720p", 5),
    P480("480p", "480p", 4),
    CIF("cif", "CIF (352 × 288)", 3),
    QVGA("qvga", "QVGA (320 × 240)", 7),
    QCIF("qcif", "QCIF (176 × 144)", 2),
    ;

    companion object {
        val CHOICES = entries.map { Choice(it.id, it.label) }

        fun byId(id: String?) = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

data class PictureSize(val width: Int, val height: Int) {
    override fun toString() = "${width}x$height"

    companion object {
        /** "1920x1080", "1920 × 1080" or an array [1920, 1080]; null if no size is given. */
        fun parse(value: Value): PictureSize? {
            if (value is Value.Null) return null
            if (value is Value.Arr) {
                if (value.items.size != 2) throw IllegalArgumentException("needs [width, height]")
                return of(value.items[0].toNumber(), value.items[1].toNumber())
            }
            val text = value.toText().trim()
            if (text.isEmpty()) return null
            val m = Regex("^(\\d+)\\s*[x×X*,]\\s*(\\d+)$").find(text) ?: throw IllegalArgumentException("needs width x height, e.g. 1920x1080")
            return of(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
        }

        private fun of(w: Double, h: Double): PictureSize {
            if (w.isNaN() || h.isNaN() || w < 1 || h < 1) throw IllegalArgumentException("width and height must be positive")
            return PictureSize(w.toInt(), h.toInt())
        }

        /** The available size closest to [wanted]: same aspect first, then nearest pixel count. */
        fun closest(wanted: PictureSize, available: List<PictureSize>): PictureSize? = available.minWithOrNull(
            compareBy<PictureSize> { abs(it.width.toDouble() / it.height - wanted.width.toDouble() / wanted.height) > 0.01 }
                .thenBy { abs(it.width.toLong() * it.height - wanted.width.toLong() * wanted.height) },
        )
    }
}

/** Orientation math of the camera blocks. */
object CameraRotation {
    /** [degrees] rounded to the nearest multiple of 90 and normalized to 0, 90, 180 or 270. */
    fun nearest90(degrees: Double): Int = Math.floorMod((degrees / 90).roundToInt() * 90, 360)

    /**
     * Clockwise rotation to apply to the sensor image so it looks upright for a device turned by
     * [deviceDegrees] (0 = natural portrait, 90 = turned left into landscape …); a front camera mirrors.
     */
    fun imageRotation(sensorOrientation: Int, deviceDegrees: Int, frontFacing: Boolean): Int =
        if (frontFacing) Math.floorMod(sensorOrientation + deviceDegrees, 360) else Math.floorMod(sensorOrientation - deviceDegrees, 360)
}

data class PictureSpec(
    val cameraId: String?,
    val size: PictureSize?,
    val jpegQuality: Int?,
    /** Device rotation in degrees (0/90/180/270); null = current screen orientation. */
    val rotation: Int?,
    /** Zoom 0 … 1 of the camera's zoom range. */
    val zoom: Double,
    val flash: FlashMode?,
    val focus: FocusMode?,
    val scene: SceneMode?,
    val whiteBalance: WhiteBalance?,
    val effect: ColorEffect?,
    val shutterDelayMillis: Long,
    val latitude: Double?,
    val longitude: Double?,
    val file: File,
    val quiet: Boolean,
)

data class VideoSpec(
    val cameraId: String?,
    /** Null = no audio track. */
    val audioSource: AudioSource?,
    val quality: CamcorderQuality,
    val rotation: Int?,
    val zoom: Double,
    val flash: FlashMode?,
    val focus: FocusMode?,
    val whiteBalance: WhiteBalance?,
    val effect: ColorEffect?,
    val stabilization: Boolean,
    val maxMillis: Long?,
    val maxBytes: Long?,
    val file: File,
    val audioFocus: AudioFocus,
    val quiet: Boolean,
)

/** Camera pictures and videos without user interaction, and screen captures. */
interface CameraHost {
    suspend fun takePicture(spec: PictureSpec): File

    /** Starts a recording keyed by the fiber; with [wait] returns when it ended (maximum reached or stopped). */
    suspend fun recordVideo(key: String, spec: VideoSpec, wait: Boolean): File

    fun stopVideo(key: String): Boolean

    /** Picture sizes of a camera (null = default camera), largest first. */
    fun pictureSizes(cameraId: String?): List<PictureSize>

    /** SurfaceFlinger id of a logical display (for `screencap -d`), null if unknown. */
    fun physicalDisplayId(displayId: Int): Long?

    /** Screenshot of the primary display as PNG through a media projection (asks the user). */
    suspend fun captureScreen(file: File)
}

object CameraPermissions {
    const val CAMERA = SoundPermissions.CAMERA

    internal val camera = PermissionSpec(CAMERA, "take pictures and record video")
}
