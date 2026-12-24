package app.flowpilot.assistant

import android.content.Context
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** The loaded language model (LiteRT-LM); loading takes seconds, so it stays loaded once used. */
@Singleton
class AssistantModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settings: AssistantSettings,
    private val downloads: ModelDownloads,
) {
    private val mutex = Mutex()

    /** One answer at a time: flows and the assistant share the model. */
    private val generating = Mutex()
    private var engine: Engine? = null
    private var loaded: String? = null

    /**
     * A new conversation with [systemPrompt] and the worked [examples] (user, model pairs); loads
     * the phone's model first if needed, or talks to the configured server. [modelId] (see
     * [ModelIds]) uses another model than the chosen one.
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
        val conversation = mutex.withLock {
            val wanted = "${model.path}|${state.gpu}"
            var current = engine
            if (current == null || loaded != wanted) {
                // never close an engine that is computing an answer for a flow
                generating.withLock { free() }
                val config = EngineConfig(
                    modelPath = model.path,
                    backend = if (settings.state.value.gpu) Backend.GPU() else Backend.CPU(),
                    cacheDir = context.cacheDir.path,
                )
                current = Engine(config).also { it.initialize() }
                engine = current
                loaded = wanted
            }
            current.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    initialMessages = examples.flatMap { (user, model) -> listOf(Message.user(user), Message.model(model)) },
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
                ),
            )
        }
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

    /** Frees the model's memory; waits for an answer being computed. */
    suspend fun unload() = mutex.withLock { generating.withLock { free() } }

    private fun free() {
        engine?.close()
        engine = null
        loaded = null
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
