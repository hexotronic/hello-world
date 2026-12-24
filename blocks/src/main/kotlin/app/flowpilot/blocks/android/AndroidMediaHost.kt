package app.flowpilot.blocks.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.icu.util.ULocale
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.flowpilot.blocks.AudioEncoding
import app.flowpilot.blocks.AudioFocus
import app.flowpilot.blocks.AudioSource
import app.flowpilot.blocks.ImageTypes
import app.flowpilot.blocks.MediaHost
import app.flowpilot.blocks.MediaTagParsers
import app.flowpilot.blocks.MediaTags
import app.flowpilot.blocks.Raster
import app.flowpilot.blocks.RecordSpec
import app.flowpilot.blocks.RecordingInfo
import app.flowpilot.blocks.SoundLevel
import app.flowpilot.blocks.SpeechAlternative
import app.flowpilot.blocks.SpeechLanguages
import app.flowpilot.blocks.SpeechRecognitionSpec
import app.flowpilot.engine.BlockFailure
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Audio recording, sound level, speech recognition, images and media tags from Android (RESEARCH §28). */
class AndroidMediaHost(context: Context) : MediaHost {
    private val context = context.applicationContext
    private val audio: AudioManager get() = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** Running recordings per fiber. */
    private val recordings = ConcurrentHashMap<String, Recording>()

    // ---------------------------------------------------------------- audio record

    private inner class Recording(val recorder: MediaRecorder, val file: File, val focus: AudioFocusRequest?) {
        val done = CompletableDeferred<File>()

        /** Stops the recorder; a recording without data is removed. */
        fun finish(error: Throwable? = null) {
            if (done.isCompleted) return
            val stopped = runCatching { recorder.stop() }
            runCatching { recorder.release() }
            focus?.let { audio.abandonAudioFocusRequest(it) }
            when {
                error != null -> {
                    file.delete()
                    done.completeExceptionally(error)
                }
                stopped.isFailure -> {
                    file.delete()
                    done.completeExceptionally(BlockFailure("The recording ended before any audio was captured", "RuntimeException"))
                }
                else -> done.complete(file)
            }
        }
    }

    override suspend fun record(key: String, spec: RecordSpec, wait: Boolean): File {
        stopRecording(key)
        val recording = withContext(Dispatchers.Main) { start(spec) }
        recordings[key] = recording
        recording.done.invokeOnCompletion { recordings.remove(key, recording) }
        if (!wait) return recording.file
        return try {
            recording.done.await()
        } catch (e: CancellationException) {
            if (recordings.remove(key, recording)) recording.finish()
            throw e
        }
    }

    /** Runs on the main thread so the recorder's info and error events arrive there. */
    private fun start(spec: RecordSpec): Recording {
        if (spec.encoding.minSdk > Build.VERSION.SDK_INT) throw BlockFailure("${spec.encoding.label} needs a newer Android version")
        if (spec.source.minSdk > Build.VERSION.SDK_INT) throw BlockFailure("Audio source ${spec.source.label} needs a newer Android version")
        spec.file.parentFile?.mkdirs()
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        val focus = requestFocus(spec.focus)
        lateinit var recording: Recording
        try {
            recorder.setAudioSource(spec.source.code)
            when (spec.encoding) {
                AudioEncoding.AAC_LC, AudioEncoding.HE_AAC, AudioEncoding.AAC_ELD -> recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                AudioEncoding.AMR_NB -> recorder.setOutputFormat(MediaRecorder.OutputFormat.AMR_NB)
                AudioEncoding.AMR_WB -> recorder.setOutputFormat(MediaRecorder.OutputFormat.AMR_WB)
                AudioEncoding.OPUS -> recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            }
            recorder.setAudioEncoder(
                when (spec.encoding) {
                    AudioEncoding.AAC_LC -> MediaRecorder.AudioEncoder.AAC
                    AudioEncoding.HE_AAC -> MediaRecorder.AudioEncoder.HE_AAC
                    AudioEncoding.AAC_ELD -> MediaRecorder.AudioEncoder.AAC_ELD
                    AudioEncoding.AMR_NB -> MediaRecorder.AudioEncoder.AMR_NB
                    AudioEncoding.AMR_WB -> MediaRecorder.AudioEncoder.AMR_WB
                    AudioEncoding.OPUS -> MediaRecorder.AudioEncoder.OPUS
                },
            )
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(spec.encoding.sampleRate)
            recorder.setAudioEncodingBitRate(spec.encoding.bitRate(spec.quality))
            spec.maxMillis?.let { recorder.setMaxDuration(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            if (spec.deviceId != null && Build.VERSION.SDK_INT >= 28) {
                val device = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == spec.deviceId }
                    ?: throw BlockFailure("No audio input device with ID ${spec.deviceId}")
                recorder.setPreferredDevice(device)
            }
            recorder.setOutputFile(spec.file.path)
            recording = Recording(recorder, spec.file, focus)
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) {
                    recording.finish()
                }
            }
            recorder.setOnErrorListener { _, what, extra ->
                recording.finish(BlockFailure("The recorder failed (error $what, $extra)", "MediaRecorder"))
            }
            recorder.prepare()
            recorder.start()
            return recording
        } catch (e: Exception) {
            runCatching { recorder.release() }
            focus?.let { audio.abandonAudioFocusRequest(it) }
            spec.file.delete()
            throw when (e) {
                is BlockFailure -> e
                is SecurityException -> BlockFailure("Microphone access missing, see Settings → Privileges (${e.message})", "SecurityException", e)
                else -> BlockFailure("The recording could not start: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName, e)
            }
        }
    }

    override fun stopRecording(key: String): Boolean {
        val recording = recordings.remove(key) ?: return false
        if (Looper.myLooper() == Looper.getMainLooper()) recording.finish() else main.post { recording.finish() }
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

    // ---------------------------------------------------------------- sound level

    override fun soundLevels(source: AudioSource, deviceId: Int?): Flow<Double> =
        if (source == AudioSource.OUTPUT_MIX) outputLevels() else inputLevels(source, deviceId)

    /** Samples the microphone in blocks of a quarter second and emits each block's level. */
    private fun inputLevels(source: AudioSource, deviceId: Int?): Flow<Double> = flow {
        if (source.minSdk > Build.VERSION.SDK_INT) throw BlockFailure("Audio source ${source.label} needs a newer Android version")
        val rate = SAMPLE_RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw BlockFailure("The device can't sample audio at $rate Hz")
        val block = rate / 4
        val record = try {
            AudioRecord(source.code, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, block * 2))
        } catch (e: SecurityException) {
            throw BlockFailure("Microphone access missing, see Settings → Privileges (${e.message})", "SecurityException", e)
        }
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) throw BlockFailure("The microphone is not available")
            if (deviceId != null) {
                val device = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == deviceId }
                    ?: throw BlockFailure("No audio input device with ID $deviceId")
                record.preferredDevice = device
            }
            record.startRecording()
            val samples = ShortArray(block)
            while (currentCoroutineContext().isActive) {
                var filled = 0
                while (filled < block) {
                    val n = record.read(samples, filled, block - filled)
                    if (n < 0) throw BlockFailure("Reading the microphone failed (error $n)")
                    filled += n
                }
                emit(SoundLevel.decibel(samples, filled))
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }.flowOn(Dispatchers.IO)

    /** The level of everything played, measured by a visualizer on the output mix (session 0). */
    private fun outputLevels(): Flow<Double> = flow {
        val visualizer = try {
            Visualizer(0)
        } catch (e: RuntimeException) {
            throw BlockFailure("The output mix can't be measured: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName, e)
        }
        try {
            visualizer.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
            visualizer.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            visualizer.enabled = true
            val measurement = Visualizer.MeasurementPeakRms()
            while (currentCoroutineContext().isActive) {
                delay(LEVEL_MILLIS)
                if (visualizer.getMeasurementPeakRms(measurement) == Visualizer.SUCCESS) emit(SoundLevel.fromMillibel(measurement.mRms))
            }
        } finally {
            runCatching { visualizer.enabled = false }
            visualizer.release()
        }
    }.flowOn(Dispatchers.IO)

    // ---------------------------------------------------------------- speech recognition

    /** A recognition service refused the language; [missing] = it knows it, but its data isn't installed. */
    private class LanguageFailure(val missing: Boolean) : Exception()

    /** The recognition services to try, the user's own choice (null) first. FlowPilot's own can't recognize anything (RESEARCH §44). */
    private fun recognitionServices(): List<ComponentName?> {
        val chosen = Settings.Secure.getString(context.contentResolver, "voice_recognition_service")?.let(ComponentName::unflattenFromString)
        val others = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != context.packageName && it != chosen }
            // Google's app recognizes online and knows languages that aren't downloaded
            .sortedByDescending { it.packageName == "com.google.android.googlequicksearchbox" }
        return if (chosen?.packageName == context.packageName) others else listOf(null) + others
    }

    /**
     * Recognizes with the chosen service. If it lacks the language, the other services of the phone
     * are tried; if all of them do, Android is asked to download it (RESEARCH §65).
     */
    override suspend fun recognizeSpeech(spec: SpeechRecognitionSpec): List<SpeechAlternative> = withContext(Dispatchers.Main) {
        val tag = spec.language?.let { text -> SpeechLanguages.tag(text) { ULocale.addLikelySubtags(ULocale.forLanguageTag(it)).country } }
        val intent = recognitionIntent(spec, tag)
        val attempts = buildList<() -> SpeechRecognizer> {
            if (spec.offline && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                add { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
            }
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                recognitionServices().forEach { service -> add { SpeechRecognizer.createSpeechRecognizer(context, service) } }
            }
        }
        if (attempts.isEmpty()) throw BlockFailure("No speech recognition service installed")
        var downloadable: (() -> SpeechRecognizer)? = null
        for (create in attempts) {
            try {
                return@withContext listen(create(), intent)
            } catch (e: LanguageFailure) {
                if (e.missing && downloadable == null) downloadable = create
            }
        }
        val language = Locale.forLanguageTag(tag ?: Locale.getDefault().toLanguageTag()).displayName
        val download = downloadable
        if (download != null && Build.VERSION.SDK_INT >= 33) {
            val recognizer = download()
            runCatching { recognizer.triggerModelDownload(intent) }
            // the request is sent in the background and would be lost with the recognizer
            main.postDelayed({ recognizer.destroy() }, DOWNLOAD_REQUEST_MILLIS)
            throw BlockFailure(
                "Speech recognition: $language isn't installed. Its download was requested, try again in some minutes. Otherwise install it in " +
                    "Android's settings under Speech Recognition & Synthesis from Google → On-device recognition, or update the Google app",
                "SpeechRecognizer",
            )
        }
        throw BlockFailure("Speech recognition: no engine on this phone knows $language. Install or update the Google app", "SpeechRecognizer")
    }

    private fun recognitionIntent(spec: SpeechRecognitionSpec, tag: String?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(
            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            if (spec.webSearch) RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH else RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
        )
        tag?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_ALTERNATIVES)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (spec.offline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        spec.silenceMillis?.let { putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, it) }
        if (spec.formatting && Build.VERSION.SDK_INT >= 33) {
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        }
    }

    private suspend fun listen(recognizer: SpeechRecognizer, intent: Intent): List<SpeechAlternative> {
        try {
            return suspendCancellableCoroutine { cont ->
                recognizer.setRecognitionListener(
                    object : RecognitionListener {
                        override fun onResults(results: Bundle?) {
                            val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                            val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                            val list = texts.mapIndexed { i, t -> SpeechAlternative(t, scores?.getOrNull(i)?.toDouble() ?: -1.0) }
                            if (cont.isActive) cont.resume(list)
                        }

                        override fun onError(error: Int) {
                            if (!cont.isActive) return
                            when (error) {
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> cont.resume(emptyList())
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> cont.resumeWithException(
                                    BlockFailure("Microphone access missing, see Settings → Privileges", "SecurityException"),
                                )
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> cont.resumeWithException(LanguageFailure(missing = false))
                                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> cont.resumeWithException(LanguageFailure(missing = true))
                                else -> cont.resumeWithException(BlockFailure("Speech recognition failed: ${speechError(error)}", "SpeechRecognizer"))
                            }
                        }

                        override fun onReadyForSpeech(params: Bundle?) = Unit

                        override fun onBeginningOfSpeech() = Unit

                        override fun onRmsChanged(rmsdB: Float) = Unit

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() = Unit

                        override fun onPartialResults(partialResults: Bundle?) = Unit

                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    },
                )
                recognizer.startListening(intent)
                cont.invokeOnCancellation { main.post { runCatching { recognizer.cancel() } } }
            }
        } finally {
            main.post { recognizer.destroy() }
        }
    }

    override suspend fun pdfText(file: File): String = withContext(Dispatchers.IO) {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            try {
                when {
                    Build.VERSION.SDK_INT >= 35 -> PdfRenderer(fd).use { pdf ->
                        (0 until pdf.pageCount).map { i ->
                            currentCoroutineContext().ensureActive()
                            pdf.openPage(i).use { page -> page.textContents.joinToString("\n") { it.text } }
                        }.joinToString("\n\n")
                    }
                    Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> PdfRendererPreV(fd).use { pdf ->
                        (0 until pdf.pageCount).map { i ->
                            currentCoroutineContext().ensureActive()
                            pdf.openPage(i).use { page -> page.textContents.joinToString("\n") { it.text } }
                        }.joinToString("\n\n")
                    }
                    else -> throw BlockFailure("Reading PDF files needs Android 15, or an updated Android 12 to 14")
                }
            } catch (e: SecurityException) {
                throw BlockFailure("${file.name} is protected with a password", "SecurityException", e)
            }
        }
    }

    private fun speechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
        SpeechRecognizer.ERROR_NETWORK -> "network error"
        SpeechRecognizer.ERROR_AUDIO -> "audio recording error"
        SpeechRecognizer.ERROR_SERVER -> "server error"
        SpeechRecognizer.ERROR_CLIENT -> "client error"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "service disconnected"
        else -> "error $code"
    }

    // ---------------------------------------------------------------- recording devices

    override fun recordings(): List<RecordingInfo> = audio.activeRecordingConfigurations.map { c ->
        val device = c.audioDevice
        RecordingInfo(
            deviceType = device?.let { audioDeviceType(it.type) },
            deviceName = device?.productName?.toString()?.takeIf { it.isNotBlank() },
            source = if (Build.VERSION.SDK_INT >= 29) AudioSource.byCode(c.clientAudioSource) else null,
        )
    }

    override fun recordingChanges(): Flow<Unit> = callbackFlow {
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                trySend(Unit)
            }
        }
        audio.registerAudioRecordingCallback(callback, main)
        awaitClose { audio.unregisterAudioRecordingCallback(callback) }
    }

    // ---------------------------------------------------------------- images

    private fun open(uri: String): InputStream = try {
        if (uri.startsWith("/")) {
            File(uri).inputStream()
        } else {
            context.contentResolver.openInputStream(Uri.parse(uri)) ?: throw BlockFailure("No content at $uri", "FileNotFoundException")
        }
    } catch (e: java.io.FileNotFoundException) {
        throw BlockFailure("No content at $uri", "FileNotFoundException", e)
    } catch (e: SecurityException) {
        throw BlockFailure("No permission to read $uri", "SecurityException", e)
    }

    override suspend fun loadImage(uri: String): Raster = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BlockFailure("Not a supported image: $uri")
        if (bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) {
            throw BlockFailure("The image is too large (${bounds.outWidth} × ${bounds.outHeight})")
        }
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val bitmap = open(uri).use { BitmapFactory.decodeStream(it, null, options) } ?: throw BlockFailure("Not a supported image: $uri")
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            Raster(bitmap.width, bitmap.height, pixels, bounds.outMimeType ?: ImageTypes.PNG)
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun writeImage(raster: Raster, mimeType: String, quality: Int, file: File) = withContext(Dispatchers.IO) {
        val format = when (mimeType) {
            ImageTypes.JPEG -> Bitmap.CompressFormat.JPEG
            ImageTypes.PNG -> Bitmap.CompressFormat.PNG
            ImageTypes.WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            else -> throw BlockFailure("Can't write images of type $mimeType")
        }
        val bitmap = Bitmap.createBitmap(raster.pixels, raster.width, raster.height, Bitmap.Config.ARGB_8888)
        try {
            file.parentFile?.mkdirs()
            val ok = FileOutputStream(file).use { bitmap.compress(format, quality.coerceIn(0, 100), it) }
            if (!ok) {
                file.delete()
                throw BlockFailure("The image could not be encoded as $mimeType")
            }
        } finally {
            bitmap.recycle()
        }
    }

    // ---------------------------------------------------------------- media store

    override suspend fun scanMedia(files: List<File>) {
        if (files.isEmpty()) return
        val paths = files.map { it.path }.toTypedArray()
        suspendCancellableCoroutine { cont ->
            val left = AtomicInteger(paths.size)
            MediaScannerConnection.scanFile(context, paths, null) { _, _ ->
                if (left.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
            }
        }
    }

    override suspend fun mediaTags(uri: String): MediaTags = withContext(Dispatchers.IO) {
        val fromRetriever = runCatching { retrieverTags(uri) }.getOrNull()
        val fromExif = runCatching { exifTags(uri) }.getOrNull()
        if (fromRetriever == null && fromExif == null) {
            open(uri).close() // a missing file or a denied read fails here with its own message
            throw BlockFailure("No media tags can be read from $uri")
        }
        val r = fromRetriever ?: MediaTags()
        val e = fromExif ?: MediaTags()
        MediaTags(
            title = r.title,
            album = r.album,
            artist = r.artist,
            genre = r.genre,
            durationSeconds = r.durationSeconds,
            track = r.track,
            date = r.date ?: e.date,
            latitude = r.latitude ?: e.latitude,
            longitude = r.longitude ?: e.longitude,
            orientation = e.orientation ?: r.orientation,
        )
    }

    private fun retrieverTags(uri: String): MediaTags {
        val retriever = MediaMetadataRetriever()
        try {
            if (uri.startsWith("/")) retriever.setDataSource(uri) else retriever.setDataSource(context, Uri.parse(uri))
            fun key(k: Int) = retriever.extractMetadata(k)?.takeIf { it.isNotBlank() }
            val location = MediaTagParsers.iso6709(key(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            return MediaTags(
                title = key(MediaMetadataRetriever.METADATA_KEY_TITLE),
                album = key(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                artist = key(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: key(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                genre = key(MediaMetadataRetriever.METADATA_KEY_GENRE),
                durationSeconds = key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { it / 1000.0 },
                track = MediaTagParsers.track(key(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)),
                date = MediaTagParsers.retrieverDate(key(MediaMetadataRetriever.METADATA_KEY_DATE)),
                latitude = location?.first,
                longitude = location?.second,
                orientation = MediaTagParsers.orientationOfRotation(key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()),
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun exifTags(uri: String): MediaTags = open(uri).use { input ->
        val exif = ExifInterface(input)
        val latLong = FloatArray(2)
        val located = exif.getLatLong(latLong)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        MediaTags(
            date = MediaTagParsers.exifDate(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)),
            latitude = if (located) latLong[0].toDouble() else null,
            longitude = if (located) latLong[1].toDouble() else null,
            orientation = orientation.takeIf { it != ExifInterface.ORIENTATION_UNDEFINED },
        )
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
        const val LEVEL_MILLIS = 250L
        const val DOWNLOAD_REQUEST_MILLIS = 15_000L
        const val MAX_ALTERNATIVES = 5
        const val MAX_PIXELS = 40_000_000L
    }
}
