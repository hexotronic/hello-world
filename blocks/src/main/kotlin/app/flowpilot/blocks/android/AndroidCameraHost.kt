package app.flowpilot.blocks.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.CamcorderProfile
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import app.flowpilot.blocks.AudioFocus
import app.flowpilot.blocks.CameraHost
import app.flowpilot.blocks.CameraRotation
import app.flowpilot.blocks.ColorEffect
import app.flowpilot.blocks.FlashMode
import app.flowpilot.blocks.FocusMode
import app.flowpilot.blocks.PictureSize
import app.flowpilot.blocks.PictureSpec
import app.flowpilot.blocks.SceneMode
import app.flowpilot.blocks.VideoSpec
import app.flowpilot.blocks.WhiteBalance
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Take picture, Video record and Screenshot with camera2, MediaRecorder and MediaProjection (RESEARCH §29). */
class AndroidCameraHost(context: Context) : CameraHost {
    private val context = context.applicationContext
    private val cameraManager: CameraManager get() = context.getSystemService(CameraManager::class.java)
    private val audio: AudioManager get() = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** Running video recordings per fiber. */
    private val videos = ConcurrentHashMap<String, Video>()

    // ---------------------------------------------------------------- cameras

    private fun cameraId(wanted: String?): String {
        val ids = try {
            cameraManager.cameraIdList.toList()
        } catch (e: CameraAccessException) {
            throw BlockFailure("Cameras can't be listed: ${e.message}", "CameraAccessException", e)
        }
        if (wanted != null) return wanted.takeIf { it in ids } ?: throw BlockFailure("No camera with id $wanted")
        return ids.firstOrNull { cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: ids.firstOrNull() ?: throw BlockFailure("The device has no camera")
    }

    override fun pictureSizes(cameraId: String?): List<PictureSize> {
        val chars = cameraManager.getCameraCharacteristics(cameraId(cameraId))
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        return map.getOutputSizes(ImageFormat.JPEG).orEmpty()
            .map { PictureSize(it.width, it.height) }
            .sortedByDescending { it.width.toLong() * it.height }
    }

    /** Runs camera callbacks on its own thread; [block] gets the thread's handler, the thread ends afterwards. */
    private suspend fun <T> onCameraThread(block: suspend (Handler) -> T): T {
        val thread = HandlerThread("FlowPilot camera").apply { start() }
        try {
            return block(Handler(thread.looper))
        } finally {
            thread.quitSafely()
        }
    }

    private suspend fun open(id: String, handler: Handler, onLost: (String) -> Unit = {}): CameraDevice =
        suspendCancellableCoroutine { cont ->
            val callback = object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (cont.isActive) cont.resume(camera) else camera.close()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (cont.isActive) {
                        cont.resumeWithException(BlockFailure("The camera is used by another app", "CameraAccessException"))
                    } else {
                        onLost("the camera was taken by another app")
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    val reason = when (error) {
                        ERROR_CAMERA_IN_USE, ERROR_MAX_CAMERAS_IN_USE -> "The camera is used by another app"
                        ERROR_CAMERA_DISABLED -> "The camera is disabled by a device policy"
                        else -> "The camera failed (error $error)"
                    }
                    if (cont.isActive) cont.resumeWithException(BlockFailure(reason, "CameraAccessException")) else onLost(reason)
                }
            }
            try {
                cameraManager.openCamera(id, callback, handler)
            } catch (e: SecurityException) {
                cont.resumeWithException(BlockFailure("Camera access missing, see Settings → Privileges (${e.message})", "SecurityException", e))
            } catch (e: CameraAccessException) {
                cont.resumeWithException(BlockFailure("The camera can't be opened: ${e.message}", "CameraAccessException", e))
            }
        }

    @Suppress("DEPRECATION")
    private suspend fun session(camera: CameraDevice, surfaces: List<Surface>, handler: Handler): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            try {
                camera.createCaptureSession(
                    surfaces,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (cont.isActive) cont.resume(session) else session.close()
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            if (cont.isActive) cont.resumeWithException(BlockFailure("The camera doesn't support this configuration"))
                        }
                    },
                    handler,
                )
            } catch (e: CameraAccessException) {
                cont.resumeWithException(BlockFailure("The camera can't be used: ${e.message}", "CameraAccessException", e))
            }
        }

    /** Camera options shared by pictures and videos; options the camera lacks are left out. */
    private fun CaptureRequest.Builder.options(
        chars: CameraCharacteristics,
        flash: FlashMode?,
        focus: FocusMode?,
        scene: SceneMode?,
        whiteBalance: WhiteBalance?,
        effect: ColorEffect?,
        zoom: Double,
        video: Boolean,
    ) {
        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
        val af = when (focus ?: if (video) FocusMode.CONTINUOUS_VIDEO else FocusMode.CONTINUOUS_PICTURE) {
            FocusMode.AUTO -> CameraMetadata.CONTROL_AF_MODE_AUTO
            FocusMode.CONTINUOUS_PICTURE -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            FocusMode.CONTINUOUS_VIDEO -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            FocusMode.EDOF -> CameraMetadata.CONTROL_AF_MODE_EDOF
            FocusMode.MACRO -> CameraMetadata.CONTROL_AF_MODE_MACRO
            FocusMode.INFINITY -> CameraMetadata.CONTROL_AF_MODE_OFF
        }
        if (af in afModes) {
            set(CaptureRequest.CONTROL_AF_MODE, af)
            if (af == CameraMetadata.CONTROL_AF_MODE_OFF) set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
        }
        val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        if (hasFlash && flash != null) {
            when (flash) {
                FlashMode.OFF -> set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                FlashMode.TORCH -> set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                FlashMode.AUTO -> if (!video) set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
                FlashMode.ON -> if (!video) set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                FlashMode.RED_EYE -> if (!video) set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE)
            }
        }
        whiteBalance?.let { wb ->
            val mode = when (wb) {
                WhiteBalance.AUTO -> CameraMetadata.CONTROL_AWB_MODE_AUTO
                WhiteBalance.INCANDESCENT -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
                WhiteBalance.FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
                WhiteBalance.WARM_FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT
                WhiteBalance.DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
                WhiteBalance.CLOUDY_DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
                WhiteBalance.TWILIGHT -> CameraMetadata.CONTROL_AWB_MODE_TWILIGHT
                WhiteBalance.SHADE -> CameraMetadata.CONTROL_AWB_MODE_SHADE
            }
            if (chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.contains(mode) == true) set(CaptureRequest.CONTROL_AWB_MODE, mode)
        }
        effect?.let { e ->
            val mode = when (e) {
                ColorEffect.NONE -> CameraMetadata.CONTROL_EFFECT_MODE_OFF
                ColorEffect.MONO -> CameraMetadata.CONTROL_EFFECT_MODE_MONO
                ColorEffect.NEGATIVE -> CameraMetadata.CONTROL_EFFECT_MODE_NEGATIVE
                ColorEffect.SOLARIZE -> CameraMetadata.CONTROL_EFFECT_MODE_SOLARIZE
                ColorEffect.SEPIA -> CameraMetadata.CONTROL_EFFECT_MODE_SEPIA
                ColorEffect.POSTERIZE -> CameraMetadata.CONTROL_EFFECT_MODE_POSTERIZE
                ColorEffect.WHITEBOARD -> CameraMetadata.CONTROL_EFFECT_MODE_WHITEBOARD
                ColorEffect.BLACKBOARD -> CameraMetadata.CONTROL_EFFECT_MODE_BLACKBOARD
                ColorEffect.AQUA -> CameraMetadata.CONTROL_EFFECT_MODE_AQUA
            }
            if (chars.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)?.contains(mode) == true) set(CaptureRequest.CONTROL_EFFECT_MODE, mode)
        }
        scene?.let { s ->
            val mode = when (s) {
                SceneMode.ACTION -> CameraMetadata.CONTROL_SCENE_MODE_ACTION
                SceneMode.BARCODE -> CameraMetadata.CONTROL_SCENE_MODE_BARCODE
                SceneMode.BEACH -> CameraMetadata.CONTROL_SCENE_MODE_BEACH
                SceneMode.CANDLELIGHT -> CameraMetadata.CONTROL_SCENE_MODE_CANDLELIGHT
                SceneMode.FACE_PRIORITY -> CameraMetadata.CONTROL_SCENE_MODE_FACE_PRIORITY
                SceneMode.FIREWORKS -> CameraMetadata.CONTROL_SCENE_MODE_FIREWORKS
                SceneMode.HDR -> CameraMetadata.CONTROL_SCENE_MODE_HDR
                SceneMode.LANDSCAPE -> CameraMetadata.CONTROL_SCENE_MODE_LANDSCAPE
                SceneMode.NIGHT -> CameraMetadata.CONTROL_SCENE_MODE_NIGHT
                SceneMode.NIGHT_PORTRAIT -> CameraMetadata.CONTROL_SCENE_MODE_NIGHT_PORTRAIT
                SceneMode.PARTY -> CameraMetadata.CONTROL_SCENE_MODE_PARTY
                SceneMode.PORTRAIT -> CameraMetadata.CONTROL_SCENE_MODE_PORTRAIT
                SceneMode.SNOW -> CameraMetadata.CONTROL_SCENE_MODE_SNOW
                SceneMode.SPORTS -> CameraMetadata.CONTROL_SCENE_MODE_SPORTS
                SceneMode.STEADY_PHOTO -> CameraMetadata.CONTROL_SCENE_MODE_STEADYPHOTO
                SceneMode.SUNSET -> CameraMetadata.CONTROL_SCENE_MODE_SUNSET
                SceneMode.THEATRE -> CameraMetadata.CONTROL_SCENE_MODE_THEATRE
            }
            if (chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.contains(mode) == true) {
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
                set(CaptureRequest.CONTROL_SCENE_MODE, mode)
            }
        }
        if (zoom > 0) {
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val max = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            if (active != null && max > 1f) {
                val factor = 1 + (max - 1) * zoom
                val w = (active.width() / factor).toInt()
                val h = (active.height() / factor).toInt()
                val left = (active.width() - w) / 2
                val top = (active.height() - h) / 2
                set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + w, top + h))
            }
        }
    }

    /** Clockwise rotation for the picture or video of [chars]' camera; [rotation] is a device orientation or null for the screen's. */
    private fun imageRotation(chars: CameraCharacteristics, rotation: Int?): Int {
        val device = rotation ?: when (context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val front = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return CameraRotation.imageRotation(sensor, device, front)
    }

    private fun sound(sound: Int, quiet: Boolean) {
        val must = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && MediaActionSound.mustPlayShutterSound()
        if (quiet && !must) return
        val player = MediaActionSound()
        player.play(sound)
        main.postDelayed({ player.release() }, SOUND_RELEASE_MILLIS)
    }

    // ---------------------------------------------------------------- take picture

    override suspend fun takePicture(spec: PictureSpec): File = onCameraThread { handler ->
        val id = cameraId(spec.cameraId)
        val chars = cameraManager.getCameraCharacteristics(id)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: throw BlockFailure("The camera has no outputs")
        val sizes = map.getOutputSizes(ImageFormat.JPEG).orEmpty().map { PictureSize(it.width, it.height) }
        val size = (spec.size?.let { PictureSize.closest(it, sizes) } ?: sizes.maxByOrNull { it.width.toLong() * it.height })
            ?: throw BlockFailure("The camera can't take JPEG pictures")
        // a small stream lets auto exposure, white balance and focus settle before the picture
        val previewSize = map.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            .minByOrNull { kotlin.math.abs(it.width.toLong() * it.height - PREVIEW_PIXELS) } ?: throw BlockFailure("The camera has no preview stream")
        val jpeg = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1)
        val preview = ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2)
        preview.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
        var camera: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            camera = open(id, handler)
            session = session(camera, listOf(preview.surface, jpeg.surface), handler)
            val latest = MutableStateFlow<CaptureResult?>(null)
            val listener = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    latest.value = result
                }
            }
            val repeating = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(preview.surface)
                options(chars, spec.flash, spec.focus, spec.scene, spec.whiteBalance, spec.effect, spec.zoom, video = false)
            }
            session.setRepeatingRequest(repeating.build(), listener, handler)
            withTimeoutOrNull(SETTLE_MILLIS) { latest.first { it != null && settled(it) } }
            val af = repeating.build().get(CaptureRequest.CONTROL_AF_MODE)
            if (af == CameraMetadata.CONTROL_AF_MODE_AUTO || af == CameraMetadata.CONTROL_AF_MODE_MACRO) {
                repeating.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(repeating.build(), listener, handler)
                repeating.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                withTimeoutOrNull(SETTLE_MILLIS) {
                    latest.first {
                        val state = it?.get(CaptureResult.CONTROL_AF_STATE)
                        state == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED || state == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                    }
                }
            }
            val ae = repeating.build().get(CaptureRequest.CONTROL_AE_MODE)
            if (ae == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH || ae == CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH ||
                ae == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE
            ) {
                // the precapture sequence measures with the flash
                repeating.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                session.capture(repeating.build(), listener, handler)
                repeating.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
                withTimeoutOrNull(SETTLE_MILLIS) {
                    latest.first { it?.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_PRECAPTURE }
                }
                withTimeoutOrNull(SETTLE_MILLIS) {
                    latest.first { it?.get(CaptureResult.CONTROL_AE_STATE) != CameraMetadata.CONTROL_AE_STATE_PRECAPTURE }
                }
            }
            if (spec.shutterDelayMillis > 0) delay(spec.shutterDelayMillis)
            val still = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(jpeg.surface)
                options(chars, spec.flash, spec.focus, spec.scene, spec.whiteBalance, spec.effect, spec.zoom, video = false)
                set(CaptureRequest.JPEG_ORIENTATION, imageRotation(chars, spec.rotation))
                spec.jpegQuality?.let { set(CaptureRequest.JPEG_QUALITY, it.coerceIn(1, 100).toByte()) }
                if (spec.latitude != null && spec.longitude != null) {
                    set(CaptureRequest.JPEG_GPS_LOCATION, Location("flowpilot").apply {
                        latitude = spec.latitude
                        longitude = spec.longitude
                        time = System.currentTimeMillis()
                    })
                }
            }
            val bytes = CompletableDeferred<ByteArray>()
            jpeg.setOnImageAvailableListener({ r ->
                r.acquireNextImage()?.use { image ->
                    val buffer = image.planes[0].buffer
                    bytes.complete(ByteArray(buffer.remaining()).also { buffer.get(it) })
                }
            }, handler)
            session.stopRepeating()
            sound(MediaActionSound.SHUTTER_CLICK, spec.quiet)
            session.capture(still.build(), null, handler)
            val data = withTimeoutOrNull(CAPTURE_MILLIS) { bytes.await() } ?: throw BlockFailure("The camera didn't deliver the picture")
            withContext(Dispatchers.IO) {
                spec.file.parentFile?.mkdirs()
                FileOutputStream(spec.file).use { it.write(data) }
            }
            spec.file
        } catch (e: CameraAccessException) {
            throw BlockFailure("The camera failed: ${e.message}", "CameraAccessException", e)
        } finally {
            runCatching { session?.close() }
            runCatching { camera?.close() }
            jpeg.close()
            preview.close()
        }
    }

    private fun settled(result: CaptureResult): Boolean {
        val ae = result.get(CaptureResult.CONTROL_AE_STATE)
        val af = result.get(CaptureResult.CONTROL_AF_STATE)
        val aeDone = ae == null || ae != CameraMetadata.CONTROL_AE_STATE_SEARCHING
        val afDone = af == null || af != CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN
        return aeDone && afDone
    }

    // ---------------------------------------------------------------- video record

    private class Profile(
        val width: Int,
        val height: Int,
        val frameRate: Int,
        val videoBitRate: Int,
        val videoCodec: Int,
        val audioCodec: Int,
        val audioBitRate: Int,
        val audioSampleRate: Int,
        val audioChannels: Int,
    )

    private fun profile(cameraId: String, quality: Int): Profile {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val all = CamcorderProfile.getAll(cameraId, quality)
            val v = all?.videoProfiles?.firstOrNull()
            if (v != null) {
                val a = all.audioProfiles.firstOrNull()
                return Profile(v.width, v.height, v.frameRate, v.bitrate, v.codec,
                    a?.codec ?: MediaRecorder.AudioEncoder.AAC, a?.bitrate ?: 128_000, a?.sampleRate ?: 48_000, a?.channels ?: 1)
            }
        }
        val numeric = cameraId.toIntOrNull() ?: throw BlockFailure("No camcorder profiles for camera $cameraId")
        if (!CamcorderProfile.hasProfile(numeric, quality)) throw BlockFailure("Camera $cameraId doesn't support this camcorder profile")
        @Suppress("DEPRECATION")
        val p = CamcorderProfile.get(numeric, quality)
        return Profile(p.videoFrameWidth, p.videoFrameHeight, p.videoFrameRate, p.videoBitRate, p.videoCodec,
            p.audioCodec, p.audioBitRate, p.audioSampleRate, p.audioChannels)
    }

    private inner class Video(
        val recorder: MediaRecorder,
        val file: File,
        val focus: AudioFocusRequest?,
        val thread: HandlerThread,
        val quiet: Boolean,
    ) {
        var camera: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val done = CompletableDeferred<File>()
        private var finished = false

        fun finish(error: Throwable? = null) {
            synchronized(this) {
                if (finished) return
                finished = true
            }
            runCatching { session?.stopRepeating() }
            val stopped = runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { session?.close() }
            runCatching { camera?.close() }
            thread.quitSafely()
            focus?.let { audio.abandonAudioFocusRequest(it) }
            when {
                error != null -> {
                    file.delete()
                    done.completeExceptionally(error)
                }
                stopped.isFailure -> {
                    file.delete()
                    done.completeExceptionally(BlockFailure("The recording ended before any video was captured", "RuntimeException"))
                }
                else -> {
                    sound(MediaActionSound.STOP_VIDEO_RECORDING, quiet)
                    done.complete(file)
                }
            }
        }
    }

    override suspend fun recordVideo(key: String, spec: VideoSpec, wait: Boolean): File {
        stopVideo(key)
        val video = start(spec)
        videos[key] = video
        video.done.invokeOnCompletion { videos.remove(key, video) }
        if (!wait) return video.file
        return try {
            video.done.await()
        } catch (e: CancellationException) {
            if (videos.remove(key, video)) video.finish()
            throw e
        }
    }

    private suspend fun start(spec: VideoSpec): Video {
        val id = cameraId(spec.cameraId)
        val chars = cameraManager.getCameraCharacteristics(id)
        val profile = profile(id, spec.quality.code)
        spec.file.parentFile?.mkdirs()
        val thread = HandlerThread("FlowPilot video").apply { start() }
        val handler = Handler(thread.looper)
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        val focus = if (spec.audioSource != null) requestFocus(spec.audioFocus) else null
        val video = Video(recorder, spec.file, focus, thread, spec.quiet)
        try {
            spec.audioSource?.let { recorder.setAudioSource(it.code) }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(profile.videoCodec)
            recorder.setVideoSize(profile.width, profile.height)
            recorder.setVideoFrameRate(profile.frameRate)
            recorder.setVideoEncodingBitRate(profile.videoBitRate)
            if (spec.audioSource != null) {
                recorder.setAudioEncoder(profile.audioCodec)
                recorder.setAudioEncodingBitRate(profile.audioBitRate)
                recorder.setAudioSamplingRate(profile.audioSampleRate)
                recorder.setAudioChannels(profile.audioChannels)
            }
            recorder.setOrientationHint(imageRotation(chars, spec.rotation))
            spec.maxMillis?.let { recorder.setMaxDuration(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            spec.maxBytes?.let { recorder.setMaxFileSize(it) }
            recorder.setOutputFile(spec.file.path)
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    video.finish()
                }
            }
            recorder.setOnErrorListener { _, what, extra -> video.finish(BlockFailure("The recorder failed (error $what, $extra)", "MediaRecorder")) }
            recorder.prepare()
            val camera = open(id, handler) { reason -> video.finish(BlockFailure("The recording stopped: $reason", "CameraAccessException")) }
            video.camera = camera
            val session = session(camera, listOf(recorder.surface), handler)
            video.session = session
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(recorder.surface)
                options(chars, spec.flash, spec.focus, null, spec.whiteBalance, spec.effect, spec.zoom, video = true)
                if (spec.stabilization &&
                    chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
                ) {
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                }
            }
            session.setRepeatingRequest(request.build(), null, handler)
            sound(MediaActionSound.START_VIDEO_RECORDING, spec.quiet)
            recorder.start()
            return video
        } catch (e: Throwable) {
            val failure = when (e) {
                is BlockFailure -> e
                is CancellationException -> e
                is SecurityException -> BlockFailure("Camera or microphone access missing, see Settings → Privileges (${e.message})", "SecurityException", e)
                else -> BlockFailure("The recording could not start: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName, e)
            }
            video.finish(failure)
            throw failure
        }
    }

    override fun stopVideo(key: String): Boolean {
        val video = videos.remove(key) ?: return false
        video.finish()
        return true
    }

    private fun requestFocus(focus: AudioFocus): AudioFocusRequest? {
        val gain = when (focus) {
            AudioFocus.NONE -> return null
            AudioFocus.NORMAL -> AudioManager.AUDIOFOCUS_GAIN
            AudioFocus.TRANSIENT -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            AudioFocus.TRANSIENT_MAY_DUCK -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            AudioFocus.TRANSIENT_EXCLUSIVE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        }
        val request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setOnAudioFocusChangeListener({ }, main)
            .build()
        audio.requestAudioFocus(request)
        return request
    }

    // ---------------------------------------------------------------- screenshot

    override fun physicalDisplayId(displayId: Int): Long? {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return runCatching {
            val address = HiddenApiBypass.invoke(Display::class.java, display, "getAddress") ?: return null
            HiddenApiBypass.invoke(address.javaClass, address, "getPhysicalDisplayId") as? Long
        }.getOrNull()
    }

    override suspend fun captureScreen(file: File) {
        val (code, data) = askForProjection()
        if (code != Activity.RESULT_OK || data == null) throw BlockFailure("Screen capture was denied", "SecurityException")
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        if (type != 0 && !withContext(Dispatchers.Main) { ForegroundTypes.add(type) }) {
            throw BlockFailure("Screen capture needs FlowPilot's foreground service, which Android didn't allow right now")
        }
        try {
            val bitmap = withContext(Dispatchers.Main) { grab(code, data) }
            try {
                withContext(Dispatchers.IO) {
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            if (type != 0) withContext(Dispatchers.Main) { ForegroundTypes.remove(type) }
        }
    }

    /** Shows Android's screen capture request; the answer is the activity result. */
    private suspend fun askForProjection(): Pair<Int, Intent?> {
        val started = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Pair<Int, Intent?>>()
        withContext(Dispatchers.Main) {
            ScreenCaptureActivity.answer?.complete(Activity.RESULT_CANCELED to null)
            ScreenCaptureActivity.started = started
            ScreenCaptureActivity.answer = answer
            context.startActivity(
                Intent(context, ScreenCaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }
        // a start from the background is refused silently without "appear on top"
        withTimeoutOrNull(START_MILLIS) { started.await() }
            ?: throw BlockFailure("Android didn't show the screen capture request; allow \"appear on top\" in Settings → Privileges")
        return answer.await()
    }

    /** Runs on the main thread: one frame of the primary display. */
    private suspend fun grab(code: Int, data: Intent): Bitmap {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        val projection = manager.getMediaProjection(code, data) ?: throw BlockFailure("Screen capture is not available")
        val (width, height, dpi) = screenSize()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var display: VirtualDisplay? = null
        val stopped = CompletableDeferred<Unit>()
        try {
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopped.complete(Unit)
                }
            }, main)
            display = projection.createVirtualDisplay(
                "FlowPilot screenshot", width, height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, main,
            )
            val image = withTimeout(FRAME_MILLIS) {
                suspendCancellableCoroutine { cont ->
                    reader.setOnImageAvailableListener({ r ->
                        val image = r.acquireLatestImage()
                        if (image != null && cont.isActive) cont.resume(image) else image?.close()
                    }, main)
                    stopped.invokeOnCompletion { if (cont.isActive) cont.resumeWithException(BlockFailure("Screen capture was stopped")) }
                }
            }
            image.use {
                val plane = it.planes[0]
                val rowPixels = plane.rowStride / plane.pixelStride
                val padded = Bitmap.createBitmap(rowPixels, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                if (rowPixels == width) return padded
                val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                padded.recycle()
                return cropped
            }
        } finally {
            display?.release()
            reader.close()
            projection.stop()
        }
    }

    private fun screenSize(): Triple<Int, Int, Int> {
        val dpi = context.resources.configuration.densityDpi
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return Triple(bounds.width(), bounds.height(), dpi)
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, dpi)
    }

    private companion object {
        const val PREVIEW_PIXELS = 640L * 480
        const val SETTLE_MILLIS = 3_000L
        const val CAPTURE_MILLIS = 10_000L
        const val START_MILLIS = 5_000L
        const val FRAME_MILLIS = 5_000L
        const val SOUND_RELEASE_MILLIS = 3_000L
    }
}
