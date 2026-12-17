package app.flowpilot.assistant

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.flowpilot.engine.LlmChat
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** What Settings → Assistant shows: the model file and the blocks the assistant may run. */
data class AssistantSettingsState(val modelName: String?, val allowed: Set<String>, val gpu: Boolean)

/**
 * The assistant's settings (RESEARCH §56): the model file (copied into the app's storage, as the
 * engine needs a file path) and the type ids of the blocks the user allowed.
 */
@Singleton
class AssistantSettings @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AssistantSettingsState> = _state.asStateFlow()

    private fun load() = AssistantSettingsState(
        modelName = prefs.getString(KEY_MODEL, null)?.takeIf { File(modelDir(), it).isFile },
        allowed = prefs.getStringSet(KEY_ALLOWED, emptySet()).orEmpty().toSet(),
        gpu = prefs.getBoolean(KEY_GPU, false),
    )

    fun modelDir() = File(context.filesDir, "models").apply { mkdirs() }

    fun modelFile(): File? = _state.value.modelName?.let { File(modelDir(), it) }

    fun setAllowed(types: Set<String>) {
        prefs.edit().putStringSet(KEY_ALLOWED, types).apply()
        _state.value = load()
    }

    fun setGpu(on: Boolean) {
        prefs.edit().putBoolean(KEY_GPU, on).apply()
        _state.value = load()
    }

    /** Copies a picked model file (.litertlm / .task) into the app; [progress] gets 0..1. */
    suspend fun importModel(uri: Uri, progress: (Float) -> Unit): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.litertlm"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it.replace('/', '_') }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        modelDir().listFiles()?.forEach { it.delete() }
        val target = File(modelDir(), name)
        resolver.openInputStream(uri)!!.use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(1 shl 20)
                var copied = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    copied += n
                    if (size > 0) progress(copied.toFloat() / size)
                }
            }
        }
        prefs.edit().putString(KEY_MODEL, name).apply()
        _state.value = load()
        name
    }

    fun removeModel() {
        modelDir().listFiles()?.forEach { it.delete() }
        prefs.edit().remove(KEY_MODEL).apply()
        _state.value = load()
    }

    private companion object {
        const val KEY_MODEL = "model"
        const val KEY_ALLOWED = "allowed"
        const val KEY_GPU = "gpu"
    }
}

/** The loaded language model (LiteRT-LM); loading takes seconds, so it stays loaded once used. */
@Singleton
class AssistantModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: AssistantSettings,
) {
    private val mutex = Mutex()
    private var engine: Engine? = null
    private var loadedPath: String? = null

    /** A new conversation with [systemPrompt]; loads the model first if needed. */
    suspend fun newChat(systemPrompt: String): LlmChat = withContext(Dispatchers.IO) {
        val model = settings.modelFile() ?: throw IllegalStateException("No model chosen. Pick a model file in the assistant's menu.")
        val loaded = mutex.withLock {
            val current = engine
            if (current != null && loadedPath == model.path) {
                current
            } else {
                current?.close()
                val config = EngineConfig(
                    modelPath = model.path,
                    backend = if (settings.state.value.gpu) Backend.GPU() else Backend.CPU(),
                    cacheDir = context.cacheDir.path,
                )
                Engine(config).also {
                    it.initialize()
                    engine = it
                    loadedPath = model.path
                }
            }
        }
        val conversation = loaded.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(systemPrompt),
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
            ),
        )
        object : LlmChat {
            override suspend fun send(message: String): String = withContext(Dispatchers.IO) {
                val reply = conversation.sendMessage(message)
                reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }

            override fun close() = conversation.close()
        }
    }

    /** Frees the model's memory. */
    suspend fun unload() = mutex.withLock {
        engine?.close()
        engine = null
        loadedPath = null
    }
}
