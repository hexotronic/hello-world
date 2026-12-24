package app.flowpilot.assistant

import android.content.Context
import app.flowpilot.blocks.VoiceModels
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** A voice model FlowPilot can run; only these formats are understood by MediaPipe (RESEARCH §64). */
data class VoiceOffer(val repository: String, val path: String, val title: String, val languages: String, val bytes: Long, val license: String, val note: String = "") {
    val fileName: String get() = ModelIds.fileName(repository, path)
    val hub: HubModel get() = HubModel(repository, license = license)

    companion object {
        private fun pocket(code: String, language: String, bytes: Long) =
            VoiceOffer("litert-community/pocket-tts", "pocket_tts_${code}_int8.litertlm", "Pocket TTS $language", language, bytes, "cc-by-4.0, Kyutai")

        val ALL = listOf(
            pocket("de", "German", 126_353_416),
            pocket("en", "English", 163_000_000),
            VoiceOffer("litert-community/phonon-31m-en", "phonon_int8.litertlm", "Phonon", "English", 87_205_888, "apache-2.0", "the smallest"),
            pocket("fr", "French", 127_000_000),
            pocket("es", "Spanish", 126_000_000),
            pocket("it", "Italian", 125_000_000),
            pocket("pt", "Portuguese", 126_000_000),
            pocket("nl", "Dutch", 125_000_000),
            VoiceOffer(
                "litert-community/Kokoro-82M", "kokoro_int8_fp16.litertlm", "Kokoro", "English, Spanish, French, Italian, Portuguese, Hindi, Chinese, Japanese",
                295_000_000, "apache-2.0", "54 voices, needs up to 1 GB memory while speaking",
            ),
        )

        /** Those for the phone's language first. */
        fun sorted(locale: Locale = Locale.getDefault()): List<VoiceOffer> {
            val language = locale.getDisplayLanguage(Locale.ENGLISH)
            return ALL.sortedByDescending { language in it.languages }
        }
    }
}

/** A voice in a voice model. */
data class VoiceEntry(val id: String, val language: String) {
    val title: String get() = "${id.replaceFirstChar { it.uppercase() }} (${Locale.forLanguageTag(language).getDisplayName(Locale.ENGLISH)})"
}

data class VoiceSettingsState(
    val models: List<LocalModel> = emptyList(),
    /** File name of the chosen model. */
    val model: String? = null,
    /** The chosen voice in it; null = the one that fits the language. */
    val voice: String? = null,
    /** Voices by file name, known once a model was loaded. */
    val voices: Map<String, List<VoiceEntry>> = emptyMap(),
    /** The assistant reads its answers aloud. */
    val speakAnswers: Boolean = false,
)

/** The downloaded voice models and the chosen voice (RESEARCH §64). */
@Singleton
class VoiceSettings @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("voices", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<VoiceSettingsState> = _state.asStateFlow()

    private fun dir(): File? = context.getExternalFilesDir(DIR)

    private fun load(): VoiceSettingsState {
        val models = dir()?.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(AssistantSettings.PARTIAL) }.map { LocalModel(it.name, it.length()) }.sortedBy { it.title }
        val model = prefs.getString(KEY_MODEL, null)?.takeIf { name -> models.any { it.fileName == name } } ?: models.firstOrNull()?.fileName
        return VoiceSettingsState(
            models = models,
            model = model,
            voice = prefs.getString(KEY_VOICE, null)?.takeIf { model == prefs.getString(KEY_MODEL, null) },
            voices = models.associate { m -> m.fileName to prefs.getString(KEY_VOICES + m.fileName, "").orEmpty().split('\n').filter { '|' in it }.map { VoiceEntry(it.substringBefore('|'), it.substringAfter('|')) } },
            speakAnswers = prefs.getBoolean(KEY_SPEAK, false),
        )
    }

    fun reload() {
        _state.value = load()
    }

    fun file(name: String): File? = if ('/' in name) null else dir()?.let { File(it, name) }?.takeIf { it.isFile }

    /** Speaks with [voice] of the model [fileName] from now on; null = the voice that fits the language. */
    fun use(fileName: String, voice: String?) {
        prefs.edit().putString(KEY_MODEL, fileName).putString(KEY_VOICE, voice).apply()
        reload()
    }

    fun setVoices(fileName: String, voices: List<VoiceEntry>) {
        if (_state.value.voices[fileName] == voices) return
        prefs.edit().putString(KEY_VOICES + fileName, voices.joinToString("\n") { "${it.id}|${it.language}" }).apply()
        reload()
    }

    fun setSpeakAnswers(on: Boolean) {
        prefs.edit().putBoolean(KEY_SPEAK, on).apply()
        reload()
    }

    fun remove(fileName: String) {
        file(fileName)?.delete()
        prefs.edit().remove(KEY_VOICES + fileName).apply()
        reload()
    }

    /** What the engine name [engine] (see [VoiceModels]) means: a model's file name and a voice or null. */
    internal fun resolve(engine: String): Pair<String, String?>? {
        val name = engine.removePrefix(VoiceModels.PREFIX)
        val state = _state.value
        if (name.isEmpty()) return state.model?.let { it to state.voice }
        return name.substringBefore('#') to name.substringAfter('#', "").ifEmpty { null }
    }

    internal companion object {
        const val DIR = "voices"
        private const val KEY_MODEL = "model"
        private const val KEY_VOICE = "voice"
        private const val KEY_VOICES = "voices:"
        private const val KEY_SPEAK = "speak_answers"

        /**
         * The voice for [language]: the [wanted] one, else one that speaks it, else, without a
         * language, the phone's or the first. null = none of [voices] speaks it.
         */
        fun choose(voices: List<VoiceEntry>, wanted: String?, language: String?, device: Locale = Locale.getDefault()): VoiceEntry? {
            if (wanted != null) return voices.firstOrNull { it.id == wanted }
            fun speaking(tag: String) = voices.firstOrNull { it.language.equals(tag, ignoreCase = true) }
                ?: voices.firstOrNull { Locale.forLanguageTag(it.language).language == Locale.forLanguageTag(tag).language }
            return if (language != null) speaking(language) else speaking(device.toLanguageTag()) ?: voices.firstOrNull()
        }
    }
}
