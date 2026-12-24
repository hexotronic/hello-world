package app.flowpilot.assistant

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File

/** A loaded language model. */
interface ChatEngine : AutoCloseable {
    /** A conversation that goes on after [history] (user, model pairs); to be closed before the engine. */
    fun conversation(systemPrompt: String, history: List<Pair<String, String>>): ChatConversation
}

interface ChatConversation : AutoCloseable {
    /** Blocks until the answer is complete. */
    fun send(message: String): String

    /** Stops the answer being computed; may be called from another thread. */
    fun cancel()
}

/** Google's LiteRT-LM runtime (RESEARCH §56). The library is only touched here, when a model is really loaded. */
internal object LiteRtLm {
    fun load(model: File, gpu: Boolean, cache: File): ChatEngine {
        val engine = Engine(EngineConfig(modelPath = model.path, backend = if (gpu) Backend.GPU() else Backend.CPU(), cacheDir = cache.path))
        try {
            engine.initialize()
        } catch (e: Throwable) {
            runCatching { engine.close() }
            throw e
        }
        return object : ChatEngine {
            override fun conversation(systemPrompt: String, history: List<Pair<String, String>>): ChatConversation = LiteRtConversation(
                engine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(systemPrompt),
                        initialMessages = history.flatMap { (user, model) -> listOf(Message.user(user), Message.model(model)) },
                        samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3),
                    ),
                ),
            )

            override fun close() = engine.close()
        }
    }

    private class LiteRtConversation(private val conversation: Conversation) : ChatConversation {
        override fun send(message: String) =
            conversation.sendMessage(message).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

        override fun cancel() = conversation.cancelProcess()

        override fun close() = conversation.close()
    }
}
