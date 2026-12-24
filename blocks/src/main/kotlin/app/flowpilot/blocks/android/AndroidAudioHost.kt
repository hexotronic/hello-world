package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.AudioDevice
import app.flowpilot.blocks.AudioDeviceType
import app.flowpilot.blocks.AudioFocus
import app.flowpilot.blocks.AudioHost
import app.flowpilot.blocks.AudioStream
import app.flowpilot.blocks.CameraEntry
import app.flowpilot.blocks.MediaInfo
import app.flowpilot.blocks.PlayerCommand
import app.flowpilot.blocks.PlayerMethod
import app.flowpilot.blocks.SoundSpec
import app.flowpilot.blocks.SpeechSpec
import app.flowpilot.blocks.TtsEngine
import app.flowpilot.blocks.VoiceModels
import app.flowpilot.blocks.WavFormat
import app.flowpilot.engine.BlockFailure
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Audio, speech, vibration, flashlight and camera state from Android (RESEARCH §26). */
class AndroidAudioHost(context: Context, private val voices: VoiceModels? = null) : AudioHost {
    private val context = context.applicationContext
    private val audio: AudioManager get() = context.getSystemService(AudioManager::class.java)
    private val cameraManager: CameraManager get() = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** Running sound playbacks and tones per fiber. */
    private val sounds = ConcurrentHashMap<String, MutableList<Playback>>()
    private val tones = ConcurrentHashMap<String, ToneGenerator>()

    // ---------------------------------------------------------------- volume

    private fun AudioStream.code(): Int = when (this) {
        AudioStream.VOICE_CALL -> AudioManager.STREAM_VOICE_CALL
        AudioStream.SYSTEM -> AudioManager.STREAM_SYSTEM
        AudioStream.RING -> AudioManager.STREAM_RING
        AudioStream.MUSIC -> AudioManager.STREAM_MUSIC
        AudioStream.ALARM -> AudioManager.STREAM_ALARM
        AudioStream.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
        AudioStream.DTMF -> AudioManager.STREAM_DTMF
        AudioStream.ACCESSIBILITY -> AudioManager.STREAM_ACCESSIBILITY
    }

    private fun minIndex(stream: Int) = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(stream) else 0

    override fun volume(stream: AudioStream): Int {
        val code = stream.code()
        val min = minIndex(code)
        val max = audio.getStreamMaxVolume(code)
        if (max <= min) return 0
        return ((audio.getStreamVolume(code) - min) * 100.0 / (max - min)).roundToInt()
    }

    private fun flags(popup: Boolean, testSound: Boolean) =
        (if (popup) AudioManager.FLAG_SHOW_UI else 0) or (if (testSound) AudioManager.FLAG_PLAY_SOUND else 0)

    override fun setVolume(stream: AudioStream, percent: Double, popup: Boolean, testSound: Boolean) {
        val code = stream.code()
        val min = minIndex(code)
        val max = audio.getStreamMaxVolume(code)
        val index = (min + (max - min) * percent / 100).roundToInt().coerceIn(min, max)
        dndGuard { audio.setStreamVolume(code, index, flags(popup, testSound)) }
    }

    /** Ring and notification changes may touch Do Not Disturb, which needs its access. */
    private inline fun dndGuard(action: () -> Unit) {
        try {
            action()
        } catch (e: SecurityException) {
            throw BlockFailure("Do Not Disturb access missing, see Settings → Privileges (${e.message})", "SecurityException")
        }
    }

    override fun volumeChanges(): Flow<Unit> =
        broadcasts(VOLUME_CHANGED, STREAM_MUTE_CHANGED, AudioManager.RINGER_MODE_CHANGED_ACTION)

    override fun isMuted(stream: AudioStream): Boolean = audio.isStreamMute(stream.code())

    override fun setMuted(stream: AudioStream, muted: Boolean, popup: Boolean, testSound: Boolean) {
        val direction = if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        dndGuard { audio.adjustStreamVolume(stream.code(), direction, flags(popup, testSound)) }
    }

    // ---------------------------------------------------------------- microphone, speakerphone

    override fun microphoneMuted(): Boolean = audio.isMicrophoneMute

    override fun setMicrophoneMuted(muted: Boolean) {
        audio.isMicrophoneMute = muted
    }

    override fun microphoneChanges(): Flow<Unit> =
        if (Build.VERSION.SDK_INT >= 28) broadcasts(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED) else unsupported("Android 9")

    @Suppress("DEPRECATION")
    override fun speakerphoneOn(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else {
            audio.isSpeakerphoneOn
        }

    @Suppress("DEPRECATION")
    override fun setSpeakerphone(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (on) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?: throw BlockFailure("No built-in speaker for communication")
                if (!audio.setCommunicationDevice(speaker)) throw BlockFailure("The device refused the speakerphone")
            } else {
                audio.clearCommunicationDevice()
            }
        } else {
            audio.isSpeakerphoneOn = on
        }
    }

    override fun speakerphoneChanges(): Flow<Unit> = when {
        Build.VERSION.SDK_INT >= 31 -> callbackFlow {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { trySend(Unit) }
            audio.addOnCommunicationDeviceChangedListener(ContextCompat.getMainExecutor(context), listener)
            @Suppress("DEPRECATION")
            val receiver = receiver { trySend(Unit) }
            register(receiver, AudioManager.ACTION_SPEAKERPHONE_STATE_CHANGED)
            awaitClose {
                audio.removeOnCommunicationDeviceChangedListener(listener)
                context.unregisterReceiver(receiver)
            }
        }
        Build.VERSION.SDK_INT >= 29 -> @Suppress("DEPRECATION") broadcasts(AudioManager.ACTION_SPEAKERPHONE_STATE_CHANGED)
        else -> unsupported("Android 10")
    }

    // ---------------------------------------------------------------- devices

    override fun devices(): List<AudioDevice> = audio.getDevices(AudioManager.GET_DEVICES_ALL).map { d ->
        AudioDevice(
            id = d.id,
            type = audioDeviceType(d.type),
            input = d.isSource,
            output = d.isSink,
            productName = d.productName?.toString()?.takeIf { it.isNotBlank() },
            address = if (Build.VERSION.SDK_INT >= 28) d.address.takeIf { it.isNotBlank() } else null,
        )
    }

    override fun deviceChanges(): Flow<Unit> = callbackFlow {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                trySend(Unit)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                trySend(Unit)
            }
        }
        audio.registerAudioDeviceCallback(callback, main)
        awaitClose { audio.unregisterAudioDeviceCallback(callback) }
    }

    // ---------------------------------------------------------------- media sessions

    override fun mediaAccess(): Boolean = MediaListenerService.enabled(context)

    private fun sessions(): List<MediaController> {
        if (!mediaAccess()) throw BlockFailure("Notification access missing, see Settings → Privileges", "SecurityException")
        val manager = context.getSystemService(MediaSessionManager::class.java)
        return try {
            manager.getActiveSessions(MediaListenerService.component(context))
        } catch (e: SecurityException) {
            throw BlockFailure("Notification access missing, see Settings → Privileges (${e.message})", "SecurityException")
        }
    }

    /** The session of [packageName] (or any), a playing one first. */
    private fun session(packageName: String?): MediaController? {
        val candidates = sessions().filter { packageName == null || it.packageName == packageName }
        return candidates.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: candidates.firstOrNull()
    }

    override fun media(packageName: String?): MediaInfo? {
        val controller = session(packageName) ?: return null
        val state = controller.playbackState
        val meta = controller.metadata
        val playing = state?.state == PlaybackState.STATE_PLAYING
        val position = state?.position?.takeIf { it >= 0 }?.let { pos ->
            if (playing && state.lastPositionUpdateTime > 0) {
                pos + ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
            } else {
                pos
            }
        }
        return MediaInfo(
            playing = playing,
            title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            artworkUri = meta?.getString(MediaMetadata.METADATA_KEY_ART_URI) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI),
            durationSeconds = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }?.let { it / 1000.0 },
            positionSeconds = position?.let { it / 1000.0 },
            packageName = controller.packageName,
        )
    }

    override fun mediaChanges(): Flow<Unit> = callbackFlow {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val watched = HashMap<MediaSession.TokenKey, Pair<MediaController, MediaController.Callback>>()
        fun watch(controllers: List<MediaController>) {
            val keys = controllers.map { MediaSession.TokenKey(it.sessionToken) }.toSet()
            watched.keys.filter { it !in keys }.forEach { key -> watched.remove(key)?.let { (c, cb) -> c.unregisterCallback(cb) } }
            for (controller in controllers) {
                val key = MediaSession.TokenKey(controller.sessionToken)
                if (key in watched) continue
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        trySend(Unit)
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        trySend(Unit)
                    }

                    override fun onSessionDestroyed() {
                        trySend(Unit)
                    }
                }
                controller.registerCallback(callback, main)
                watched[key] = controller to callback
            }
        }
        val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            watch(controllers.orEmpty())
            trySend(Unit)
        }
        val component = MediaListenerService.component(context)
        try {
            manager.addOnActiveSessionsChangedListener(listener, component, main)
            watch(manager.getActiveSessions(component))
        } catch (e: SecurityException) {
            throw BlockFailure("Notification access missing, see Settings → Privileges (${e.message})", "SecurityException")
        }
        awaitClose {
            manager.removeOnActiveSessionsChangedListener(listener)
            watched.values.forEach { (c, cb) -> c.unregisterCallback(cb) }
        }
    }

    /** Session tokens compare by equals; this wrapper keeps the map key readable. */
    private object MediaSession {
        data class TokenKey(val token: android.media.session.MediaSession.Token)
    }

    override fun control(command: PlayerCommand, method: PlayerMethod, packageName: String?, receiverClass: String?, seekMillis: Long?) {
        when (method) {
            PlayerMethod.BROADCAST -> {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val intent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, keyEvent(action, command))
                    if (packageName != null) {
                        intent.setPackage(packageName)
                        if (receiverClass != null) intent.component = ComponentName(packageName, receiverClass)
                    }
                    context.sendBroadcast(intent)
                }
            }
            PlayerMethod.MEDIA_KEY -> {
                val controller = if (packageName != null) {
                    session(packageName) ?: throw BlockFailure("No media session of $packageName")
                } else {
                    null
                }
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val event = keyEvent(action, command)
                    if (controller != null) controller.dispatchMediaButtonEvent(event) else audio.dispatchMediaKeyEvent(event)
                }
            }
            PlayerMethod.TRANSPORT_CONTROLS -> {
                val controller = session(packageName)
                    ?: throw BlockFailure(if (packageName != null) "No media session of $packageName" else "No active media session")
                val controls = controller.transportControls
                when (command) {
                    PlayerCommand.PLAY_PAUSE ->
                        if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) controls.pause() else controls.play()
                    PlayerCommand.PLAY -> controls.play()
                    PlayerCommand.PAUSE -> controls.pause()
                    PlayerCommand.STOP -> controls.stop()
                    PlayerCommand.NEXT -> controls.skipToNext()
                    PlayerCommand.PREVIOUS -> controls.skipToPrevious()
                    PlayerCommand.REWIND -> controls.rewind()
                    PlayerCommand.FAST_FORWARD -> controls.fastForward()
                    PlayerCommand.SEEK_TO -> controls.seekTo(seekMillis ?: 0L)
                }
            }
        }
    }

    private fun keyEvent(action: Int, command: PlayerCommand): KeyEvent {
        val now = SystemClock.uptimeMillis()
        return KeyEvent(now, now, action, command.keyCode, 0)
    }

    // ---------------------------------------------------------------- sound playback

    private class Playback(val player: MediaPlayer, val focus: AudioFocusRequest?) {
        @Volatile
        var released = false
    }

    private fun attributes(stream: AudioStream): AudioAttributes =
        AudioAttributes.Builder().setLegacyStreamType(stream.code()).build()

    private fun requestFocus(focus: AudioFocus, stream: AudioStream): AudioFocusRequest? {
        val gain = when (focus) {
            AudioFocus.NONE -> return null
            AudioFocus.NORMAL -> AudioManager.AUDIOFOCUS_GAIN
            AudioFocus.TRANSIENT -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            AudioFocus.TRANSIENT_MAY_DUCK -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            AudioFocus.TRANSIENT_EXCLUSIVE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        }
        val request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(attributes(stream))
            .setOnAudioFocusChangeListener({ }, main)
            .build()
        audio.requestAudioFocus(request)
        return request
    }

    private fun release(key: String, playback: Playback) {
        if (playback.released) return
        playback.released = true
        runCatching { playback.player.release() }
        playback.focus?.let { audio.abandonAudioFocusRequest(it) }
        sounds[key]?.let { list -> synchronized(list) { list.remove(playback) } }
    }

    override suspend fun playSound(key: String, spec: SoundSpec, wait: Boolean) {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attributes(spec.stream))
            withContext(Dispatchers.IO) {
                val uri = Uri.parse(spec.uri)
                if (uri.scheme.isNullOrEmpty()) player.setDataSource(spec.uri) else player.setDataSource(context, uri)
                player.prepare()
            }
        } catch (e: Exception) {
            player.release()
            throw BlockFailure("setDataSource failed: ${e.message ?: e.javaClass.simpleName}", e.javaClass.simpleName)
        }
        player.setVolume(spec.volume.toFloat(), spec.volume.toFloat())
        player.isLooping = spec.repeat
        if (spec.startMillis > 0) player.seekTo(spec.startMillis.toInt())
        val playback = Playback(player, requestFocus(spec.focus, spec.stream))
        sounds.getOrPut(key) { mutableListOf() }.let { list -> synchronized(list) { list.add(playback) } }
        val waiter = AtomicReference<CancellableContinuation<Unit>?>()
        player.setOnCompletionListener {
            release(key, playback)
            waiter.getAndSet(null)?.takeIf { it.isActive }?.resume(Unit)
        }
        player.setOnErrorListener { _, what, extra ->
            release(key, playback)
            waiter.getAndSet(null)?.takeIf { it.isActive }?.resumeWithException(BlockFailure("Sound playback failed ($what, $extra)"))
            true
        }
        try {
            if (spec.speed != 1.0 || spec.pitch != 1.0) {
                player.playbackParams = player.playbackParams.setSpeed(spec.speed.toFloat()).setPitch(spec.pitch.toFloat())
            }
            player.start()
        } catch (e: Exception) {
            release(key, playback)
            throw BlockFailure("Sound playback failed: ${e.message ?: e.javaClass.simpleName}")
        }
        if (!wait) return
        suspendCancellableCoroutine { cont ->
            waiter.set(cont)
            if (playback.released && waiter.compareAndSet(cont, null)) cont.resume(Unit)
            cont.invokeOnCancellation { main.post { release(key, playback) } }
        }
    }

    override fun stopSound(key: String): Double? {
        val list = sounds.remove(key) ?: return null
        var position: Double? = null
        for (playback in synchronized(list) { list.toList() }) {
            if (!playback.released) position = runCatching { playback.player.currentPosition / 1000.0 }.getOrNull() ?: position
            runCatching { playback.player.stop() }
            release(key, playback)
        }
        return position
    }

    // ---------------------------------------------------------------- tones

    private fun toneCode(id: String): Int = when (id) {
        "dtmf_star" -> ToneGenerator.TONE_DTMF_S
        "dtmf_pound" -> ToneGenerator.TONE_DTMF_P
        "dtmf_a" -> ToneGenerator.TONE_DTMF_A
        "dtmf_b" -> ToneGenerator.TONE_DTMF_B
        "dtmf_c" -> ToneGenerator.TONE_DTMF_C
        "dtmf_d" -> ToneGenerator.TONE_DTMF_D
        "sup_dial" -> ToneGenerator.TONE_SUP_DIAL
        "sup_busy" -> ToneGenerator.TONE_SUP_BUSY
        "sup_congestion" -> ToneGenerator.TONE_SUP_CONGESTION
        "sup_radio_ack" -> ToneGenerator.TONE_SUP_RADIO_ACK
        "sup_radio_notavail" -> ToneGenerator.TONE_SUP_RADIO_NOTAVAIL
        "sup_error" -> ToneGenerator.TONE_SUP_ERROR
        "sup_call_waiting" -> ToneGenerator.TONE_SUP_CALL_WAITING
        "sup_ringtone" -> ToneGenerator.TONE_SUP_RINGTONE
        "sup_intercept" -> ToneGenerator.TONE_SUP_INTERCEPT
        "sup_pip" -> ToneGenerator.TONE_SUP_PIP
        "prop_beep" -> ToneGenerator.TONE_PROP_BEEP
        "prop_beep2" -> ToneGenerator.TONE_PROP_BEEP2
        "prop_ack" -> ToneGenerator.TONE_PROP_ACK
        "prop_nack" -> ToneGenerator.TONE_PROP_NACK
        "prop_prompt" -> ToneGenerator.TONE_PROP_PROMPT
        "cdma_alert_call_guard" -> ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD
        "cdma_emergency_ringback" -> ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK
        "cdma_confirm" -> ToneGenerator.TONE_CDMA_CONFIRM
        "cdma_pip" -> ToneGenerator.TONE_CDMA_PIP
        "cdma_one_min_beep" -> ToneGenerator.TONE_CDMA_ONE_MIN_BEEP
        else -> id.removePrefix("dtmf_").toIntOrNull()?.takeIf { id.startsWith("dtmf_") && it in 0..9 }
            ?: throw BlockFailure("Unknown tone $id")
    }

    override suspend fun playTone(key: String, toneId: String, stream: AudioStream, volume: Double, durationMillis: Int?, wait: Boolean) {
        val code = toneCode(toneId)
        stopTone(key)
        val generator = try {
            ToneGenerator(stream.code(), (volume * ToneGenerator.MAX_VOLUME).roundToInt().coerceIn(0, ToneGenerator.MAX_VOLUME))
        } catch (e: RuntimeException) {
            throw BlockFailure("Tone generator unavailable: ${e.message}")
        }
        tones[key] = generator
        if (!generator.startTone(code, durationMillis ?: -1)) {
            stopTone(key)
            throw BlockFailure("The tone didn't start")
        }
        if (durationMillis != null) main.postDelayed({ if (tones.remove(key, generator)) generator.release() }, durationMillis + 100L)
        if (!wait) return
        try {
            if (durationMillis != null) delay(durationMillis.toLong()) else awaitCancellation()
        } catch (e: CancellationException) {
            stopTone(key)
            throw e
        }
    }

    override fun stopTone(key: String) {
        tones.remove(key)?.let { runCatching { it.stopTone() }; it.release() }
    }

    // ---------------------------------------------------------------- speech

    private val ttsInstances = HashMap<String, TextToSpeech>()
    private val utterances = ConcurrentHashMap<String, CancellableContinuation<Unit>>()
    private val speaking = ConcurrentHashMap<String, MutableSet<String>>()
    private val utteranceIds = AtomicInteger()
    private val speechFocus = ConcurrentHashMap<String, AudioFocusRequest>()

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) = Unit

        override fun onDone(utteranceId: String) = finish(utteranceId, null)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String) = finish(utteranceId, "error")

        override fun onError(utteranceId: String, errorCode: Int) = finish(utteranceId, "error $errorCode")

        override fun onStop(utteranceId: String, interrupted: Boolean) = finish(utteranceId, null)
    }

    private fun finish(utteranceId: String, error: String?) {
        speaking.values.forEach { synchronized(it) { it.remove(utteranceId) } }
        speechFocus.remove(utteranceId)?.let { audio.abandonAudioFocusRequest(it) }
        val cont = utterances.remove(utteranceId) ?: return
        if (!cont.isActive) return
        if (error == null) cont.resume(Unit) else cont.resumeWithException(BlockFailure("Text-to-speech failed ($error)"))
    }

    /** A ready engine; one instance per engine package, kept for later speech. */
    private suspend fun tts(engine: String?): TextToSpeech {
        val name = engine ?: ""
        synchronized(ttsInstances) { ttsInstances[name] }?.let { return it }
        val created = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                var instance: TextToSpeech? = null
                instance = TextToSpeech(context, { status ->
                    if (!cont.isActive) return@TextToSpeech
                    if (status == TextToSpeech.SUCCESS) {
                        cont.resume(instance!!)
                    } else {
                        instance?.shutdown()
                        cont.resumeWithException(BlockFailure("Text-to-speech engine ${engine ?: "(default)"} failed to start"))
                    }
                }, engine)
                cont.invokeOnCancellation { instance.shutdown() }
            }
        }
        created.setOnUtteranceProgressListener(progress)
        synchronized(ttsInstances) { ttsInstances[name] = created }
        return created
    }

    private suspend fun prepare(spec: SpeechSpec): TextToSpeech {
        val tts = tts(spec.engine)
        if (spec.text.length > TextToSpeech.getMaxSpeechInputLength()) {
            throw BlockFailure("Message too long for text-to-speech (max ${TextToSpeech.getMaxSpeechInputLength()} characters)")
        }
        val locale = spec.language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        when (tts.setLanguage(locale)) {
            TextToSpeech.LANG_MISSING_DATA -> throw BlockFailure("Text-to-speech data for ${locale.toLanguageTag()} isn't installed")
            TextToSpeech.LANG_NOT_SUPPORTED -> throw BlockFailure("Text-to-speech doesn't support ${locale.toLanguageTag()}")
        }
        if (spec.offline && tts.voice?.isNetworkConnectionRequired == true) {
            val offline = tts.voices.orEmpty().firstOrNull { it.locale.language == locale.language && !it.isNetworkConnectionRequired }
                ?: throw BlockFailure("No offline voice for ${locale.toLanguageTag()}")
            tts.voice = offline
        }
        tts.setSpeechRate(spec.rate.toFloat())
        return tts
    }

    // FlowPilot's own voices: one speaks at a time, the others wait in line like with Android's engines

    private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val voiceLine = Mutex()
    private val voiceJobs = ConcurrentHashMap<String, MutableSet<Job>>()

    private fun voice(spec: SpeechSpec): VoiceModels? =
        if (spec.engine?.startsWith(VoiceModels.PREFIX) == true) voices ?: throw BlockFailure("Voice models aren't available") else null

    private suspend fun speakVoice(voices: VoiceModels, key: String, spec: SpeechSpec, wait: Boolean) {
        voices.check(spec.engine!!, spec.language)
        val job = voiceScope.async(start = CoroutineStart.LAZY) { voiceLine.withLock { playVoice(voices, spec) } }
        val jobs = voiceJobs.getOrPut(key) { ConcurrentHashMap.newKeySet() }
        jobs += job
        job.invokeOnCompletion { jobs -= job }
        job.start()
        if (!wait) return
        try {
            job.await()
        } catch (e: CancellationException) {
            // either Speak stop ended the speech, or this fiber itself was stopped
            job.cancel()
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun playVoice(voices: VoiceModels, spec: SpeechSpec) {
        val focus = requestFocus(spec.focus, spec.stream)
        var track: AudioTrack? = null
        var frames = 0
        try {
            voices.speak(spec.engine!!, spec.text, spec.language, spec.rate) { samples, rate ->
                val player = track ?: AudioTrack.Builder()
                    .setAudioAttributes(attributes(spec.stream))
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(maxOf(rate * Float.SIZE_BYTES / 2, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build().also {
                        track = it
                        it.setVolume(spec.volume.toFloat().coerceIn(0f, 1f))
                        it.play()
                    }
                var done = 0
                while (done < samples.size) {
                    currentCoroutineContext().ensureActive()
                    val n = player.write(samples, done, minOf(rate / 10, samples.size - done), AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) throw BlockFailure("The speech can't be played (error $n)", "AudioTrack")
                    done += n
                    frames += n
                }
            }
            // everything is computed, but the last words are still being played
            track?.let { player ->
                player.stop()
                val until = SystemClock.elapsedRealtime() + 3_000
                while (player.playbackHeadPosition < frames && SystemClock.elapsedRealtime() < until) delay(30)
            }
        } finally {
            track?.let { runCatching { it.pause(); it.flush() }; it.release() }
            focus?.let { audio.abandonAudioFocusRequest(it) }
        }
    }

    private suspend fun voiceToFile(voices: VoiceModels, spec: SpeechSpec, file: File) = withContext(Dispatchers.IO) {
        voices.check(spec.engine!!, spec.language)
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw BlockFailure("Can't create directory ${it.path}") }
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            out.write(ByteArray(WavFormat.HEADER))
            var sampleRate = 24_000
            var bytes = 0
            voices.speak(spec.engine, spec.text, spec.language, spec.rate) { samples, rate ->
                sampleRate = rate
                val pcm = WavFormat.pcm16(samples)
                out.write(pcm)
                bytes += pcm.size
            }
            out.seek(0)
            out.write(WavFormat.header(bytes, sampleRate))
        }
    }

    override suspend fun speak(key: String, spec: SpeechSpec, wait: Boolean) {
        voice(spec)?.let { return speakVoice(it, key, spec, wait) }
        val tts = prepare(spec)
        val id = "fp-${utteranceIds.incrementAndGet()}"
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, spec.stream.code())
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, spec.volume.toFloat())
        }
        // the focus is given back when the utterance ends (finish), also if the fiber went on
        requestFocus(spec.focus, spec.stream)?.let { speechFocus[id] = it }
        speaking.getOrPut(key) { mutableSetOf() }.let { synchronized(it) { it.add(id) } }
        if (!wait) {
            if (tts.speak(spec.text, TextToSpeech.QUEUE_ADD, params, id) != TextToSpeech.SUCCESS) {
                finish(id, null)
                throw BlockFailure("Text-to-speech refused the message")
            }
            return
        }
        suspendCancellableCoroutine { cont ->
            utterances[id] = cont
            if (tts.speak(spec.text, TextToSpeech.QUEUE_ADD, params, id) != TextToSpeech.SUCCESS) {
                finish(id, "refused")
            }
            cont.invokeOnCancellation { tts.stop() }
        }
    }

    override fun stopSpeech(key: String) {
        voiceJobs.remove(key)?.forEach { it.cancel() }
        val ids = speaking.remove(key) ?: return
        if (synchronized(ids) { ids.isEmpty() }) return
        // TextToSpeech can only stop everything of an engine; the fiber's speech is among it
        synchronized(ttsInstances) { ttsInstances.values.toList() }.forEach { it.stop() }
    }

    override suspend fun speakToFile(spec: SpeechSpec, file: File): File {
        voice(spec)?.let {
            voiceToFile(it, spec, file)
            return file
        }
        val tts = prepare(spec)
        withContext(Dispatchers.IO) {
            file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw BlockFailure("Can't create directory ${it.path}") }
        }
        val id = "fp-file-${utteranceIds.incrementAndGet()}"
        suspendCancellableCoroutine { cont ->
            utterances[id] = cont
            if (tts.synthesizeToFile(spec.text, Bundle(), file, id) != TextToSpeech.SUCCESS) {
                utterances.remove(id)
                cont.resumeWithException(BlockFailure("Text-to-speech refused the message"))
            }
            cont.invokeOnCancellation { utterances.remove(id) }
        }
        return file
    }

    override fun ttsEngines(): List<TtsEngine> {
        val pm = context.packageManager
        return pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), PackageManager.GET_META_DATA)
            .mapNotNull { it.serviceInfo }
            .map { TtsEngine(it.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.packageName }
    }

    // ---------------------------------------------------------------- vibration

    private val vibrator: Vibrator
        get() = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    @SuppressLint("MissingPermission")
    override fun vibrate(timings: LongArray, repeat: Boolean) {
        val v = vibrator
        if (!v.hasVibrator()) throw BlockFailure("The device has no vibrator")
        v.vibrate(VibrationEffect.createWaveform(timings, if (repeat) 0 else -1))
    }

    @SuppressLint("MissingPermission")
    override fun stopVibration() {
        vibrator.cancel()
    }

    // ---------------------------------------------------------------- flashlight, camera

    override fun cameras(): List<CameraEntry> = try {
        cameraManager.cameraIdList.map { id ->
            val c = cameraManager.getCameraCharacteristics(id)
            val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_FRONT -> "front"
                CameraCharacteristics.LENS_FACING_BACK -> "back"
                else -> "external"
            }
            CameraEntry(id, facing, c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)
        }
    } catch (e: CameraAccessException) {
        throw BlockFailure("Camera service unavailable: ${e.message}")
    }

    /** Torch state per camera, kept by a callback registered on first use. */
    private val torch = ConcurrentHashMap<String, Boolean>()
    private var torchWatched = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torch[cameraId] = enabled
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            torch[cameraId] = false
        }
    }

    @Synchronized
    private fun watchTorch() {
        if (torchWatched) return
        torchWatched = true
        cameraManager.registerTorchCallback(torchCallback, main)
    }

    override fun torchOn(cameraId: String): Boolean? {
        watchTorch()
        return torch[cameraId]
    }

    override fun torchChanges(): Flow<Unit> = callbackFlow {
        watchTorch()
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                torch[cameraId] = enabled
                trySend(Unit)
            }

            override fun onTorchModeUnavailable(cameraId: String) {
                trySend(Unit)
            }
        }
        cameraManager.registerTorchCallback(callback, main)
        awaitClose { cameraManager.unregisterTorchCallback(callback) }
    }

    override fun setTorch(cameraId: String, on: Boolean, strength: Double?) {
        watchTorch()
        try {
            if (on && strength != null && Build.VERSION.SDK_INT >= 33) {
                val max = cameraManager.getCameraCharacteristics(cameraId).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                if (max > 1) {
                    cameraManager.turnOnTorchWithStrengthLevel(cameraId, ceil(strength / 100 * max).toInt().coerceIn(1, max))
                    torch[cameraId] = true
                    return
                }
            }
            cameraManager.setTorchMode(cameraId, on)
            torch[cameraId] = on
        } catch (e: CameraAccessException) {
            throw BlockFailure("Flashlight unavailable: ${e.message}", "CameraAccessException")
        } catch (e: IllegalArgumentException) {
            throw BlockFailure("Flashlight unavailable on camera $cameraId: ${e.message}")
        }
    }

    override fun cameraAvailability(): Flow<Map<String, Boolean>> = callbackFlow {
        val state = LinkedHashMap<String, Boolean>()
        cameraManager.cameraIdList.forEach { state[it] = true }
        var ready = false
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) = update(cameraId, true)

            override fun onCameraUnavailable(cameraId: String) = update(cameraId, false)

            private fun update(cameraId: String, available: Boolean) {
                if (state[cameraId] == available && state.containsKey(cameraId)) return
                state[cameraId] = available
                if (ready) trySend(LinkedHashMap(state))
            }
        }
        cameraManager.registerAvailabilityCallback(callback, main)
        // the first callbacks report the current state; collect them before the first map
        launch(Dispatchers.Main) {
            delay(INITIAL_CALLBACK_MILLIS)
            ready = true
            trySend(LinkedHashMap(state))
        }
        awaitClose { cameraManager.unregisterAvailabilityCallback(callback) }
    }

    // ---------------------------------------------------------------- helpers

    private fun receiver(onReceive: (Intent) -> Unit) = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = onReceive(intent)
    }

    private fun register(receiver: BroadcastReceiver, vararg actions: String) {
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun broadcasts(vararg actions: String): Flow<Unit> = callbackFlow {
        val receiver = receiver { trySend(Unit) }
        register(receiver, *actions)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun unsupported(version: String): Flow<Unit> = flow {
        throw BlockFailure("When changed needs $version or later")
    }

    private companion object {
        /** Hidden AudioManager broadcasts, sent for every volume and mute change. */
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"

        const val INITIAL_CALLBACK_MILLIS = 300L
    }
}

/** Android's AudioDeviceInfo.TYPE_* as the block's device type. */
internal fun audioDeviceType(type: Int): AudioDeviceType = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDeviceType.BUILTIN_EARPIECE
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioDeviceType.BUILTIN_SPEAKER
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioDeviceType.BUILTIN_MIC
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> AudioDeviceType.WIRED_HEADSET
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioDeviceType.WIRED_HEADPHONES
    AudioDeviceInfo.TYPE_LINE_ANALOG -> AudioDeviceType.LINE_ANALOG
    AudioDeviceInfo.TYPE_LINE_DIGITAL -> AudioDeviceType.LINE_DIGITAL
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioDeviceType.BLUETOOTH_SCO
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> AudioDeviceType.BLUETOOTH_A2DP
    AudioDeviceInfo.TYPE_HDMI -> AudioDeviceType.HDMI
    AudioDeviceInfo.TYPE_HDMI_ARC -> AudioDeviceType.HDMI_ARC
    AudioDeviceInfo.TYPE_USB_DEVICE -> AudioDeviceType.USB_DEVICE
    AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioDeviceType.USB_ACCESSORY
    AudioDeviceInfo.TYPE_USB_HEADSET -> AudioDeviceType.USB_HEADSET
    AudioDeviceInfo.TYPE_DOCK -> AudioDeviceType.DOCK
    AudioDeviceInfo.TYPE_TELEPHONY -> AudioDeviceType.TELEPHONY
    AudioDeviceInfo.TYPE_FM_TUNER -> AudioDeviceType.FM_TUNER
    AudioDeviceInfo.TYPE_TV_TUNER -> AudioDeviceType.TV_TUNER
    AudioDeviceInfo.TYPE_HEARING_AID -> AudioDeviceType.HEARING_AID
    AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioDeviceType.BLE_HEADSET
    AudioDeviceInfo.TYPE_BLE_SPEAKER -> AudioDeviceType.BLE_SPEAKER
    else -> AudioDeviceType.UNKNOWN
}
