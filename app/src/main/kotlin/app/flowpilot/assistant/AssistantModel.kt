package app.flowpilot.assistant

import android.app.ActivityManager
import android.content.Context
import app.flowpilot.engine.LlmChat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The language model on the phone (LiteRT-LM). It's in memory only while it answers and a while
 * after (RESEARCH §64), so conversations are kept as text and continue with a freshly loaded model.
 */
@Singleton
class AssistantModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: AssistantSettings,
    private val downloads: ModelDownloads,
    private val voice: VoiceModel,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Conversations of the loaded engine; they have to be closed before it. Only touched while [memory] is locked. */
    private val conversations = mutableSetOf<LocalChat>()

    /** One answer at a time: flows and the assistant share the model. */
    val memory = LazyModel<ChatEngine>(scope, { settings.state.value.keepMillis }) { engine ->
        conversations.toList().forEach { it.drop() }
        engine.close()
    }

    /** Replaced in tests, where the native library doesn't run. */
    internal var loader: (File, Boolean, File) -> ChatEngine = { model, gpu, cache -> LiteRtLm.load(model, gpu, cache) }

    init {
        voice.makeRoom = { bytes -> if (!fits(bytes)) memory.releaseIdle() }
    }

    /**
     * A new conversation with [systemPrompt] and the worked [examples] (user, model pairs) with
     * the phone's model or the configured server. [modelId] (see [ModelIds]) uses another model
     * than the chosen one. The model is loaded by the first message.
     */
    suspend fun newChat(systemPrompt: String, examples: List<Pair<String, String>>, modelId: String? = null): LlmChat = withContext(Dispatchers.IO) {
        // a download may have finished while nobody was looking
        if (modelId != null || !settings.state.value.ready) downloads.refresh()
        val state = settings.state.value
        val server = if (modelId == null) state.serverUrl?.let { it to state.serverModel } else {
            ModelIds.serverModel(modelId)?.let { name ->
                val url = state.savedServerUrl.ifBlank { throw IllegalStateException("No model server set up, see Assistant → Models") }
                url to name
            }
        }
        if (server != null) return@withContext ServerChat(server.first, server.second, systemPrompt, examples)
        val model = if (modelId == null) {
            settings.modelFile() ?: throw IllegalStateException("No AI model chosen, see Assistant → Models")
        } else {
            settings.file(modelId) ?: throw IllegalStateException("The AI model \"$modelId\" isn't on this phone, see Assistant → Models")
        }
        LocalChat(model, state.gpu, systemPrompt, examples)
    }

    private inner class LocalChat(private val model: File, private val gpu: Boolean, private val systemPrompt: String, examples: List<Pair<String, String>>) : LlmChat {
        private val history = examples.toMutableList()
        private var conversation: ChatConversation? = null
        private var closed = false

        override suspend fun send(message: String): String = memory.use("${model.name}|$gpu", create = ::load) { engine ->
            check(!closed) { "The conversation is closed" }
            val current = conversation ?: engine.conversation(systemPrompt, history.toList()).also {
                conversation = it
                conversations += this
            }
            var done = false
            try {
                val reply = cancellable(current) { current.send(message) }
                history += message to reply
                done = true
                reply
            } finally {
                // an interrupted answer isn't in the history: go on from there
                if (!done) drop()
            }
        }

        private fun load(): ChatEngine {
            if (!model.isFile) throw IllegalStateException("The AI model \"${model.name}\" isn't on this phone any more")
            if (!fits(model.length())) voice.memory.releaseIdle()
            return loader(model, gpu, settings.cacheFor(model.name))
        }

        fun drop() {
            conversations -= this
            conversation?.let { runCatching { it.close() } }
            conversation = null
        }

        /** Returns at once; the native conversation is closed when no answer is being computed. */
        override fun close() {
            scope.launch {
                memory.exclusive {
                    closed = true
                    drop()
                }
            }
        }
    }

    /** Whether [bytes] more fit into the memory that is free now. */
    private fun fits(bytes: Long): Boolean {
        val info = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return !info.lowMemory && info.availMem - info.threshold > bytes
    }

    /** Runs the blocking [work]; a cancelled caller (stopped flow) also stops the model's computing. */
    private suspend fun <T> cancellable(conversation: ChatConversation, work: () -> T): T = coroutineScope {
        var done = false
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                if (!done) runCatching { conversation.cancel() }
            }
        }
        try {
            withContext(Dispatchers.IO) { work() }
        } catch (e: Exception) {
            // the runtime reports a cancelled answer as an error of its own
            ensureActive()
            throw e
        } finally {
            done = isActive
            watcher.cancel()
        }
    }

    /** Frees the memory of all models, after waiting for an answer being computed. */
    suspend fun unload() {
        memory.release()
        voice.memory.release()
    }

    /** Frees the memory of the models that aren't working right now (Android needs memory, or the app was left). */
    fun releaseIdle() {
        scope.launch {
            memory.releaseIdle()
            voice.memory.releaseIdle()
        }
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
