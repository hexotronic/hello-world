package app.flowpilot.assistant

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.flowpilot.engine.LlmChat
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** What Settings → Assistant shows: the model file and the blocks the assistant may run. */
data class AssistantSettingsState(
    val modelName: String?,
    val allowed: Set<String>,
    val gpu: Boolean,
    /** null = the model on this phone; otherwise an OpenAI-compatible server (Ollama, LM Studio …). */
    val serverUrl: String? = null,
    val serverModel: String = "",
) {
    val ready: Boolean get() = serverUrl != null || modelName != null
}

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
        serverUrl = prefs.getString(KEY_SERVER, null)?.takeIf { it.isNotBlank() },
        serverModel = prefs.getString(KEY_SERVER_MODEL, "").orEmpty(),
    )

    /** Uses a server on the local network instead of the phone's model; blank [url] = back to the phone. */
    fun setServer(url: String, model: String) {
        prefs.edit().putString(KEY_SERVER, url.trim().trimEnd('/')).putString(KEY_SERVER_MODEL, model.trim()).apply()
        _state.value = load()
    }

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
        const val KEY_SERVER = "server"
        const val KEY_SERVER_MODEL = "server_model"
    }
}

/** The loaded language model (LiteRT-LM); loading takes seconds, so it stays loaded once used. */
@Singleton
class AssistantModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: AssistantSettings,
) {
    private val mutex = Mutex()

    /** One answer at a time: flows and the assistant share the model. */
    private val generating = Mutex()
    private var engine: Engine? = null
    private var loadedPath: String? = null

    /**
     * A new conversation with [systemPrompt] and the worked [examples] (user, model pairs); loads
     * the phone's model first if needed, or talks to the configured server.
     */
    suspend fun newChat(systemPrompt: String, examples: List<Pair<String, String>>): LlmChat = withContext(Dispatchers.IO) {
        settings.state.value.serverUrl?.let { url ->
            return@withContext ServerChat(url, settings.state.value.serverModel, systemPrompt, examples)
        }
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
                initialMessages = examples.flatMap { (user, model) -> listOf(Message.user(user), Message.model(model)) },
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
            ),
        )
        object : LlmChat {
            override suspend fun send(message: String): String = generating.withLock {
                val reply = cancellable(conversation) { conversation.sendMessage(message) }
                reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            }

            override fun close() = conversation.close()
        }
    }

    /** Runs the blocking [work]; a cancelled caller (stopped flow) also stops the model's computing. */
    private suspend fun <T> cancellable(conversation: Conversation, work: () -> T): T = coroutineScope {
        var done = false
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                if (!done) runCatching { conversation.cancelProcess() }
            }
        }
        withContext(Dispatchers.IO) { work() }.also {
            done = true
            watcher.cancel()
        }
    }

    /** Frees the model's memory. */
    suspend fun unload() = mutex.withLock {
        engine?.close()
        engine = null
        loadedPath = null
    }
}

/**
 * A chat with an OpenAI-compatible server on the local network (Ollama: http://<pc>:11434/v1,
 * LM Studio: http://<pc>:1234/v1), RESEARCH §57. Only that server sees the conversation.
 */
class ServerChat(
    private val baseUrl: String,
    private val model: String,
    systemPrompt: String,
    examples: List<Pair<String, String>>,
) : LlmChat {
    private val messages = kotlinx.serialization.json.buildJsonArray {
        add(message("system", systemPrompt))
        examples.forEach { (u, m) -> add(message("user", u)); add(message("assistant", m)) }
    }.toMutableList()

    private fun message(role: String, content: String) = kotlinx.serialization.json.buildJsonObject {
        put("role", kotlinx.serialization.json.JsonPrimitive(role))
        put("content", kotlinx.serialization.json.JsonPrimitive(content))
    }

    override suspend fun send(message: String): String = withContext(Dispatchers.IO) {
        messages += message("user", message)
        val body = kotlinx.serialization.json.buildJsonObject {
            put("model", kotlinx.serialization.json.JsonPrimitive(model.ifBlank { "default" }))
            put("messages", kotlinx.serialization.json.JsonArray(messages))
            put("temperature", kotlinx.serialization.json.JsonPrimitive(0.3))
            put("stream", kotlinx.serialization.json.JsonPrimitive(false))
        }.toString()
        val url = java.net.URL(if (baseUrl.endsWith("/v1")) "$baseUrl/chat/completions" else "$baseUrl/v1/chat/completions")
        val connection = url.openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 300_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val text = (if (code >= 400) connection.errorStream else connection.inputStream)?.use { String(it.readBytes()) }.orEmpty()
            if (code !in 200..299) throw java.io.IOException("Server answered HTTP $code: ${text.take(200)}")
            val reply = kotlinx.serialization.json.Json.parseToJsonElement(text).let { root ->
                (root as kotlinx.serialization.json.JsonObject)["choices"]!!.let { it as kotlinx.serialization.json.JsonArray }[0]
                    .let { it as kotlinx.serialization.json.JsonObject }["message"]!!.let { it as kotlinx.serialization.json.JsonObject }["content"]!!
                    .let { (it as kotlinx.serialization.json.JsonPrimitive).content }
            }
            messages += message("assistant", reply)
            reply
        } finally {
            connection.disconnect()
        }
    }
}
