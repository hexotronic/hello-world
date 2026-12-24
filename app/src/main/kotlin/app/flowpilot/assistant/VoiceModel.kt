package app.flowpilot.assistant

import android.os.Build
import app.flowpilot.blocks.DocumentText
import app.flowpilot.blocks.SpeechLanguages
import app.flowpilot.blocks.VoiceModels
import app.flowpilot.engine.BlockFailure
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Speaks with a downloaded voice model (MediaPipe Text-to-Speech, RESEARCH §64). */
@Singleton
class VoiceModel @Inject constructor(private val settings: VoiceSettings, private val assistant: AssistantSettings) : VoiceModels {
    /** Loading takes a fraction of a second, so a voice is freed much sooner than a language model. */
    val memory = LazyModel<TextToSpeech>(CoroutineScope(SupervisorJob() + Dispatchers.Default), { minOf(assistant.state.value.keepMillis, KEEP_MILLIS) }) { it.close() }

    /** Frees the language model if both don't fit; set by [AssistantModel]. */
    internal var makeRoom: (Long) -> Unit = {}

    override suspend fun check(engine: String, language: String?) {
        val (file, wanted) = model(engine)
        val voices = settings.state.value.voices[file].orEmpty()
        // not known before a model was loaded for the first time
        if (voices.isNotEmpty()) voice(voices, file, wanted, language)
    }

    override suspend fun speak(engine: String, text: String, language: String?, rate: Double, output: suspend (FloatArray, Int) -> Unit) {
        val (file, wanted) = model(engine)
        with(file, rate) { tts, voices ->
            val voice = voice(voices, file, wanted, language)
            // short parts: speech starts sooner, and little sound is in memory at once
            for (part in DocumentText.chunks(text, PART_CHARS)) {
                tts.synthesizeStream(part, SynthesisOptions(voice.id, voice.language)).collect { output(it.samples, it.sampleRateHz) }
            }
        }
    }

    /** Loads the model [file] once to learn its voices. */
    suspend fun learnVoices(file: String) {
        if (settings.state.value.voices[file].isNullOrEmpty()) with(file, 1.0) { _, _ -> }
    }

    private suspend fun with(file: String, rate: Double, work: suspend (TextToSpeech, List<VoiceEntry>) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) throw BlockFailure("Voice models need Android 9")
        val path = settings.file(file) ?: throw missing(file)
        // the model takes 0.1 to 4 times the normal speed
        val speed = rate.coerceIn(0.2, 4.0).toFloat()
        withContext(Dispatchers.IO) {
            memory.use(
                "$file|$speed",
                create = {
                    makeRoom(path.length() * 4)
                    try {
                        TextToSpeech.create(
                            TextToSpeechOptions(
                                baseOptions = BaseOptions.builder().setModelAssetPath(path.path).setDelegate(Delegate.CPU).build(),
                                speakingRate = speed,
                                cacheDirectory = assistant.cacheFor(file).path,
                            ),
                        )
                    } catch (e: LinkageError) {
                        throw BlockFailure("Voice models can't run on this phone (${e.message})", e.javaClass.simpleName, e)
                    }
                },
            ) { tts ->
                val voices = tts.listVoices().map { VoiceEntry(it.voiceId, it.locale) }
                settings.setVoices(file, voices)
                work(tts, voices)
            }
        }
    }

    private fun model(engine: String): Pair<String, String?> {
        val found = settings.resolve(engine) ?: throw BlockFailure("No voice model on this phone, see Assistant → Models → Voices")
        if (settings.file(found.first) == null) throw missing(found.first)
        return found
    }

    private fun missing(file: String) = BlockFailure("The voice model \"${file.substringAfterLast('~')}\" isn't on this phone, see Assistant → Models → Voices")

    private fun voice(voices: List<VoiceEntry>, file: String, wanted: String?, language: String?): VoiceEntry =
        VoiceSettings.choose(voices, wanted, language?.let { SpeechLanguages.tag(it) })
            ?: throw BlockFailure("The voice model ${file.substringAfterLast('~')} has no voice ${if (wanted != null) "\"$wanted\"" else "for $language"}")

    private companion object {
        const val KEEP_MILLIS = 10_000L
        const val PART_CHARS = 600
    }
}
