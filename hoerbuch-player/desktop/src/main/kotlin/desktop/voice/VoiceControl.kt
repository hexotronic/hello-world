package io.github.hexotronic.lauscher.voice

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import io.github.hexotronic.lauscher.LauscherApp
import io.github.hexotronic.lauscher.analysis.AudioSegmentDecoder
import io.github.hexotronic.lauscher.analysis.ModelCatalog
import io.github.hexotronic.lauscher.analysis.ModelKind
import io.github.hexotronic.lauscher.playback.PlaybackHub
import io.github.hexotronic.lauscher.voice.core.CommandMatcher
import io.github.hexotronic.lauscher.voice.core.Recognized
import io.github.hexotronic.lauscher.voice.core.SpeechDetector
import io.github.hexotronic.lauscher.voice.core.VoiceAction
import io.github.hexotronic.lauscher.whisper.WhisperNative
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import io.github.hexotronic.lauscher.desktop.Speech
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import java.util.concurrent.Executors

/** What the voice control is doing, for the settings screen. */
sealed interface VoiceStatus {
    data object Off : VoiceStatus
    data class Waiting(val reason: String) : VoiceStatus
    data class Listening(val microphone: String) : VoiceStatus
}

/**
 * Hands-free control: listens on the PC's microphone, cuts out short utterances
 * ([SpeechDetector]), lets the offline speech recogniser (whisper, the model of the scene
 * analysis) write them down with the commands as a hint, finds the command ([CommandMatcher])
 * and carries it out on the player. Nothing leaves the computer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceControl(private val app: LauscherApp) {
    val store = VoiceSettingsStore(app)
    private val _status = MutableStateFlow<VoiceStatus>(VoiceStatus.Off)
    val status: StateFlow<VoiceStatus> = _status.asStateFlow()
    private val _lastHeard = MutableStateFlow<String?>(null)

    /** The last thing heard and what came of it ("„Lauscher, Pause“ → Pause"). */
    val lastHeard: StateFlow<String?> = _lastHeard.asStateFlow()

    private var job: Job? = null

    /** Set by the window (kept from Android, where the microphone may only start while the app is on screen). */
    @Volatile
    var appVisible = false

    @Volatile
    private var idleSince = SystemClock.elapsedRealtime()

    /** True while [run] is listening in the service (it picks up changed settings by itself). */
    @Volatile
    private var running = false

    init {
        // Pressing play inside the app also starts listening.
        app.appScope.launch {
            PlaybackHub.core.flatMapLatest { it?.state ?: flowOf(null) }
                .map { it?.isPlaying == true }
                .distinctUntilChanged()
                .collect { playing -> if (playing && appVisible) ensureRunning() }
        }
    }

    /** Windows asks for the microphone itself the first time it is opened. */
    fun hasPermission(): Boolean = true

    /** A speech recognition model is installed (the one of the scene analysis, or any other). */
    fun hasModel(): Boolean = modelFile() != null

    /** Starts listening if voice control is on and a book is loaded; call while the app is visible. */
    fun ensureRunning() {
        if (!store.current.enabled || running) return
        if (!hasPermission()) {
            _status.value = VoiceStatus.Waiting("Die Erlaubnis für das Mikrofon fehlt")
            return
        }
        if (!hasModel()) {
            _status.value = VoiceStatus.Waiting("Kein Spracherkennungsmodell – unter „KI-Modelle“ eins laden (Whisper Base)")
            return
        }
        if (PlaybackHub.core.value?.state?.value?.book == null) {
            _status.value = VoiceStatus.Waiting("Startet, sobald ein Hörbuch läuft")
            return
        }
        idleSince = SystemClock.elapsedRealtime()
        if (job?.isActive == true) return
        job = app.appScope.launch { run() }
    }

    fun setEnabled(on: Boolean) {
        store.update { it.copy(enabled = on) }
        if (on) {
            ensureRunning()
        } else {
            job?.cancel()
            job = null
            _status.value = VoiceStatus.Off
        }
    }

    // ------------------------------------------------------------------ listening

    /** Listens until voice control is switched off or nothing played for a long time. */
    suspend fun run() = withContext(Dispatchers.IO) {
        if (running) return@withContext
        running = true
        try {
            listenWhileWanted()
        } finally {
            running = false
        }
    }

    private suspend fun listenWhileWanted() = withContext(Dispatchers.IO) {
        val whisper = loadWhisper()
        if (whisper == null) {
            _status.value = VoiceStatus.Waiting("Kein Spracherkennungsmodell – unter „KI-Modelle“ eins laden (Whisper Base)")
            return@withContext
        }
        val recognizer = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            while (isActive) {
                val s = store.current
                if (!s.enabled || !hasPermission()) break
                if (idleTooLong(s)) {
                    Log.i(TAG, "Sprachsteuerung pausiert: seit ${s.idleMinutes} Minuten nichts gehört")
                    break
                }
                when {
                    PlaybackHub.core.value?.state?.value?.book == null -> waiting("Wartet, bis ein Hörbuch geladen ist")
                    s.onlyWithHeadphones && !headphonesConnected() -> waiting("Wartet auf Kopfhörer")
                    else -> {
                        listen(whisper, recognizer, s)
                        continue
                    }
                }
                delay(2_000)
            }
        } finally {
            recognizer.close()
            whisper.close()
            _status.value = VoiceStatus.Off
            app.appScope.launch(Dispatchers.Main) { PlaybackHub.core.value?.duckForVoice(false) }
        }
    }

    private fun waiting(reason: String) {
        if ((_status.value as? VoiceStatus.Waiting)?.reason != reason) Log.i(TAG, "Sprachsteuerung: $reason")
        _status.value = VoiceStatus.Waiting(reason)
    }

    private fun idleTooLong(s: VoiceSettings): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (PlaybackHub.core.value?.state?.value?.isPlaying == true) idleSince = now
        return now - idleSince > s.idleMinutes * 60_000L
    }

    /** One stretch of listening with settings [s]; returns when something changes (settings, headphones, book). */
    private suspend fun listen(whisper: WhisperNative, recognizer: CoroutineDispatcher, s: VoiceSettings) = coroutineScope {
        val mic = openMicrophone(s)
        if (mic == null) {
            waiting("Das Mikrofon ist gerade nicht verfügbar")
            delay(5_000)
            return@coroutineScope
        }
        // One utterance is recognised at a time; while busy, newer ones are dropped.
        val utterances = Channel<FloatArray>(1, BufferOverflow.DROP_LATEST)
        val worker = launch(recognizer) { for (u in utterances) handle(whisper, u, s) }
        val detector = SpeechDetector(
            RATE,
            s.sensitivity,
            onStart = { if (s.duckWhileSpeaking) duck(true) },
            onEnd = { accepted -> if (!accepted) duck(false) },
        )
        try {
            mic.line.start()
            _status.value = VoiceStatus.Listening(mic.description)
            Log.i(TAG, "Sprachsteuerung hört zu: ${mic.description}")
            val bytes = ByteArray(RATE / 10 * 2)
            val floats = FloatArray(RATE / 10)
            var checkedAt = SystemClock.elapsedRealtime()
            while (isActive) {
                val read = mic.line.read(bytes, 0, bytes.size)
                if (read <= 0) {
                    Log.w(TAG, "Mikrofon liefert nichts mehr ($read)")
                    break
                }
                val n = read / 2
                for (i in 0 until n) floats[i] = (((bytes[2 * i + 1].toInt()) shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort() / 32768f
                for (u in detector.feed(floats, n)) {
                    if (utterances.trySend(u).isFailure) duck(false)
                }
                val now = SystemClock.elapsedRealtime()
                if (now - checkedAt > 1_000) {
                    checkedAt = now
                    val book = PlaybackHub.core.value?.state?.value?.book
                    if (store.current != s || book == null || idleTooLong(s) || (s.onlyWithHeadphones && !headphonesConnected())) break
                }
            }
        } finally {
            utterances.close()
            worker.cancel()
            mic.close()
            duck(false)
        }
    }

    private suspend fun handle(whisper: WhisperNative, samples: FloatArray, s: VoiceSettings) {
        val started = SystemClock.elapsedRealtime()
        val hint = s.commands.recognizerHint()
        fun recognize(beam: Int) = runCatching {
            whisper.transcribe(samples, s.language, threads = 2, prompt = hint, maxTokens = MAX_TOKENS, beam = beam)
        }.getOrDefault(emptyList()).joinToString(" ") { it.text }.let { CommandMatcher.collapseRepeats(it) }
        val quick = recognize(beam = 0)
        var text = quick
        var recognized = CommandMatcher.match(quick, s.commands)
        // The wake word was there, the command was not understood: listen again, more carefully.
        if (recognized == null && CommandMatcher.worthASecondTry(quick, s.commands)) {
            val careful = recognize(beam = BEAM)
            CommandMatcher.match(careful, s.commands)?.let { recognized = it; text = careful }
        }
        val result = recognized
        Log.i(
            TAG,
            "Gehört (${samples.size * 1000L / RATE} ms Ton, erkannt in ${SystemClock.elapsedRealtime() - started} ms): " +
                "„$text“" + (if (text != quick) " (erst „$quick“)" else "") +
                " → ${result?.let { "${it.action}" + (it.seconds?.let { n -> " $n" } ?: "") } ?: "kein Befehl"}",
        )
        withContext(Dispatchers.Main) {
            PlaybackHub.core.value?.duckForVoice(false)
            if (result != null) perform(result, s)
        }
        _lastHeard.value = when {
            result != null -> "„$text“ → ${result.action.label}"
            text.isNotEmpty() -> "„$text“ – kein Befehl"
            else -> _lastHeard.value
        }
    }

    /** Carries out [r] on the player (main thread). */
    private fun perform(r: Recognized, s: VoiceSettings) {
        val core = PlaybackHub.core.value ?: return
        val state = core.state.value
        val said = when (r.action) {
            VoiceAction.PLAY -> core.play().let { "Weiter" }
            VoiceAction.PAUSE -> core.pause().let { "Pause" }
            VoiceAction.REWIND -> r.seconds?.let {
                core.seekBy(-it * 1000L)
                "$it Sekunden zurück"
            } ?: core.rewind().let { "Zurück" }
            VoiceAction.FORWARD -> r.seconds?.let {
                core.seekBy(it * 1000L)
                "$it Sekunden vor"
            } ?: core.forward().let { "Vor" }
            VoiceAction.NEXT_CHAPTER -> core.nextChapter().let { "Nächstes Kapitel" }
            VoiceAction.PREVIOUS_CHAPTER -> core.previousChapter().let { "Voriges Kapitel" }
            VoiceAction.LOUDER -> io.github.hexotronic.lauscher.playback.BookAudio.changeOutputVolume(+0.15f).let { "Lauter" }
            VoiceAction.QUIETER -> io.github.hexotronic.lauscher.playback.BookAudio.changeOutputVolume(-0.15f).let { "Leiser" }
            VoiceAction.FASTER -> core.setSpeed(state.speed + 0.1f).let { "Schneller" }
            VoiceAction.SLOWER -> core.setSpeed(state.speed - 0.1f).let { "Langsamer" }
            VoiceAction.SLEEP_TIMER -> {
                // "Schlaftimer 20 Minuten" or just "Schlaftimer 20": minutes; without a number the usual length.
                val minutes = r.seconds?.let { if (CommandMatcher.hasUnit(r.heard)) it / 60 else it }?.coerceIn(1, 240)
                    ?: app.settings.current.sleepDefaultMinutes
                core.startSleepTimer(minutes)
                "Schlaf-Timer $minutes Minuten"
            }
            VoiceAction.SLEEP_OFF -> core.cancelSleepTimer().let { "Schlaf-Timer aus" }
            VoiceAction.BOOKMARK -> {
                app.appScope.launch { core.addBookmark("Sprachbefehl") }
                "Lesezeichen gesetzt"
            }
            VoiceAction.WHERE -> core.describePosition() ?: "Kein Hörbuch"
            VoiceAction.UNDO -> core.undoJump().let { "Rückgängig" }
        }
        Log.i(TAG, "Ausgeführt: ${r.action} – $said (spielt: ${core.state.value.playWhenReady}, Position ${core.currentPosition() / 1000} s)")
        when {
            // "Wo bin ich?" is answered aloud whatever the feedback setting.
            r.action == VoiceAction.WHERE -> speak(said)
            s.feedback == VoiceFeedback.SPEECH -> speak(said)
            s.feedback == VoiceFeedback.TONE -> tone()
            else -> Unit
        }
    }

    private fun duck(on: Boolean) {
        app.appScope.launch(Dispatchers.Main) { PlaybackHub.core.value?.duckForVoice(on) }
    }

    private fun tone() = Speech.beep()

    private fun speak(text: String) = Speech.say(text)

    // ------------------------------------------------------------------ microphone

    private class Microphone(val line: TargetDataLine, val description: String) {
        fun close() {
            runCatching { line.stop() }
            line.close()
        }
    }

    /** The system's default recording device (chosen in the Windows sound settings), 16 kHz mono. */
    private fun openMicrophone(s: VoiceSettings): Microphone? {
        val format = AudioFormat(RATE.toFloat(), 16, 1, true, false)
        val line = runCatching {
            AudioSystem.getTargetDataLine(format).apply { open(format, RATE * 2) }
        }.onFailure { Log.w(TAG, "Kein Mikrofon", it) }.getOrNull() ?: return null
        val name = runCatching {
            AudioSystem.getMixerInfo().firstOrNull { info ->
                AudioSystem.getMixer(info).targetLineInfo.any { it.lineClass == TargetDataLine::class.java }
            }?.name
        }.getOrNull()
        return Microphone(line, name?.let { "Mikrofon ($it)" } ?: "Standard-Mikrofon")
    }

    /** A PC cannot tell whether headphones are plugged in: treated as yes. */
    fun headphonesConnected(): Boolean = true

    // ------------------------------------------------------------------ model

    private fun modelFile(): File? {
        val models = app.models
        return models.fileFor(app.musicSettings.current.whisperModel)
            ?: listOf("whisper-base", "whisper-tiny", "whisper-small").firstNotNullOfOrNull { models.fileFor(it) }
            ?: models.fileFor(ModelCatalog.customId(ModelKind.SPEECH))
    }

    private fun loadWhisper(): WhisperNative? = modelFile()?.let { WhisperNative.load(it.absolutePath) }

    /**
     * Test aid (adb extra "voice_test_file"): sends the sound in [path] through the same chain as
     * the microphone (speech detector, recogniser, commands, player) and logs every step.
     */
    fun testFile(path: String) {
        app.appScope.launch(Dispatchers.IO) {
            val whisper = loadWhisper()
            if (whisper == null) {
                Log.w(TAG, "Sprachbefehl-Test: kein Spracherkennungsmodell")
                return@launch
            }
            try {
                val samples = AudioSegmentDecoder.decode(app, Uri.fromFile(File(path)), 0, 10 * 60_000L)
                val detector = SpeechDetector(RATE, store.current.sensitivity)
                val found = ArrayList<FloatArray>()
                var at = 0
                while (at < samples.size) {
                    val n = minOf(RATE / 10, samples.size - at)
                    found += detector.feed(samples.copyOfRange(at, at + n), n)
                    at += n
                }
                found += detector.feed(FloatArray(RATE), RATE)
                Log.i(TAG, "Sprachbefehl-Test: ${found.size} Äußerungen in ${File(path).name}")
                for (u in found) {
                    handle(whisper, u, store.current)
                    delay(1_500)
                }
                Log.i(TAG, "Sprachbefehl-Test fertig")
            } finally {
                whisper.close()
            }
        }
    }

    companion object {
        const val TAG = "LauscherVoice"
        private const val RATE = WhisperNative.SAMPLE_RATE
        /** A command with wake word and amount is about 12 tokens; more is the recogniser repeating itself. */
        private const val MAX_TOKENS = 32
        /** Candidates of the careful second try. */
        private const val BEAM = 4
    }
}
