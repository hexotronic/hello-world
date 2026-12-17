package app.flowpilot.engine

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowJson
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicLong

/** A language model conversation: [send] gives the model's whole answer to a message. */
interface LlmChat : AutoCloseable {
    suspend fun send(message: String): String

    override fun close() = Unit
}

/** One line of the assistant chat. */
data class ChatEntry(val role: Role, val text: String) {
    enum class Role { USER, ASSISTANT, TOOL }
}

/**
 * The on-device assistant (RESEARCH §56): a language model that answers in text and uses tools
 * through a plain text protocol any model can follow ("CALL {json}" lines), so it works with
 * every model file, also a later fine-tuned one. Tools: find_blocks, run_block (only blocks the
 * user allowed), create_flow (saved, never started).
 */
class Assistant(
    private val registry: BlockRegistry,
    private val engine: FlowEngine,
    /** Type ids the user allowed in Settings → Assistant. */
    private val allowed: () -> Set<String>,
    /** Saves a created flow; gives the stored flow. */
    private val saveFlow: suspend (Flow) -> Flow,
    private val runTimeoutMillis: Long = 60_000,
    private val maxRounds: Int = 8,
) {
    /** The system instruction for the model's conversation. */
    fun systemPrompt(): String {
        val ok = allowed()
        val categories = registry.all.filter { it.typeId in ok }.groupBy { it.category }
            .entries.joinToString(", ") { "${it.key.name.lowercase().replace('_', ' ')} (${it.value.size})" }
        return SYSTEM.replace("{categories}", categories.ifEmpty { "none – the user hasn't allowed any blocks yet" })
    }

    /**
     * Sends the user's [message] and runs tool calls until the model answers in plain text;
     * [onEntry] gets every chat line (tool calls and results included) as it happens.
     */
    suspend fun ask(chat: LlmChat, message: String, onEntry: (ChatEntry) -> Unit): String {
        var reply = chat.send(message)
        repeat(maxRounds) {
            val call = parseCall(reply) ?: return reply.trim().also { onEntry(ChatEntry(ChatEntry.Role.ASSISTANT, it)) }
            reply.substringBefore("CALL").trim().takeIf { it.isNotEmpty() }?.let { onEntry(ChatEntry(ChatEntry.Role.ASSISTANT, it)) }
            onEntry(ChatEntry(ChatEntry.Role.TOOL, "→ " + describe(call)))
            val result = try {
                execute(call)
            } catch (e: BlockFailure) {
                buildJsonObject { put("error", e.message ?: "failed") }
            } catch (e: Exception) {
                buildJsonObject { put("error", e.message ?: e.javaClass.simpleName) }
            }
            onEntry(ChatEntry(ChatEntry.Role.TOOL, "← " + result.toString().take(500)))
            reply = chat.send("RESULT $result")
        }
        val text = "I stopped after $maxRounds tool calls. " + reply.substringBefore("CALL").trim()
        onEntry(ChatEntry(ChatEntry.Role.ASSISTANT, text))
        return text
    }

    private fun describe(call: JsonObject): String {
        val tool = call["tool"]?.jsonPrimitive?.content
        return when (tool) {
            "run_block" -> "run ${call["type"]?.jsonPrimitive?.content} ${call["params"] ?: ""}"
            "find_blocks" -> "find \"${call["query"]?.jsonPrimitive?.content}\""
            "create_flow" -> "create flow"
            else -> tool ?: "?"
        }
    }

    /** Runs one tool call; the result goes back to the model as JSON. */
    suspend fun execute(call: JsonObject): JsonObject = when (call["tool"]?.jsonPrimitive?.content) {
        "find_blocks" -> findBlocks(call["query"]?.jsonPrimitive?.content.orEmpty())
        "run_block" -> runBlock(
            call["type"]?.jsonPrimitive?.content ?: throw BlockFailure("run_block needs \"type\""),
            call["params"] as? JsonObject ?: JsonObject(emptyMap()),
            call["proceed"]?.jsonPrimitive?.content,
        )
        "create_flow" -> createFlow(call["flow"] as? JsonObject ?: call)
        else -> throw BlockFailure("Unknown tool ${call["tool"]}; use find_blocks, run_block or create_flow")
    }

    /** Allowed blocks matching all words of [query] (type id, name or description), best first. */
    fun findBlocks(query: String, limit: Int = 8): JsonObject {
        val words = query.lowercase().split(Regex("[^a-z0-9äöüß]+")).filter { it.length > 1 }
        val ok = allowed()
        val scored = registry.all.filter { it.typeId in ok }.map { def ->
            val name = (def.typeId + " " + def.displayName).lowercase()
            val text = def.description.lowercase()
            def to words.sumOf { w -> (if (w in name) 3 else 0) + (if (w in text) 1 else 0) as Int }
        }.filter { words.isEmpty() || it.second > 0 }.sortedByDescending { it.second }.take(limit)
        return buildJsonObject {
            put("blocks", buildJsonArray { scored.forEach { add(JsonPrimitive(ClaudeFlows.catalogLine(it.first))) } })
            if (scored.isEmpty()) put("note", "No allowed block matches. The user can allow more blocks in Settings → Assistant.")
        }
    }

    /**
     * Runs one block in a flow of its own: Flow beginning → the block → a Log append per port
     * reporting the port and the outputs. Waits at most [runTimeoutMillis].
     */
    suspend fun runBlock(type: String, params: JsonObject, proceed: String?): JsonObject {
        val def = registry[type] ?: throw BlockFailure("Unknown block type $type; use find_blocks")
        if (type !in allowed()) throw BlockFailure("The user hasn't allowed $type (${def.displayName}). Ask them to allow it in Settings → Assistant.")
        val ports = runCatching { def.ports }.getOrDefault(emptyList())
        val outputVars = def.outputs.associate { it.id to "out_${it.id}" }
        val dict = def.outputs.joinToString(", ") { "\"${it.id}\": out_${it.id}" }
        val blocks = ArrayList<Block>()
        blocks += Block(1, "flow.flow_beginning", exits = mapOf(Port.GO to 2))
        val reporters = ports.mapIndexed { i, port -> port to 3 + i }
        blocks += Block(
            id = 2, type = type, proceed = proceed,
            params = params.mapValues { (_, v) -> paramValue(v) },
            outputs = outputVars, exits = reporters.toMap(),
        )
        for ((port, id) in reporters) {
            blocks += Block(id, "flow.log_append", params = mapOf(
                "message" to ParamValue.Expr("\"$MARKER\" ++ jsonEncode({\"port\": \"${port.id}\", \"outputs\": {$dict}})"),
            ))
        }
        val flow = Flow(id = "assistant-${counter.incrementAndGet()}", title = "Assistant: ${def.displayName}", blocks = blocks)
        val issues = ClaudeFlows.check(flow, registry)
        if (issues.isNotEmpty()) throw BlockFailure(issues.joinToString("; "))
        engine.start(flow)
        val finished = withTimeoutOrNull(runTimeoutMillis) { engine.awaitStopped(flow.id) } != null
        if (!finished) engine.stop(flow.id)
        val lines = engine.log.entries(flow.id).filter { !it.entered }.map { it.message }
        engine.log.clear(flow.id)
        lines.firstOrNull { it.startsWith(MARKER) }?.let { line ->
            return Json.parseToJsonElement(line.removePrefix(MARKER)) as JsonObject
        }
        if (!finished) return buildJsonObject { put("error", "${def.displayName} didn't finish within ${runTimeoutMillis / 1000} s and was stopped") }
        val failure = lines.lastOrNull { !it.startsWith("Fiber ") && !it.startsWith("Stopped") }
        return if (failure != null) buildJsonObject { put("error", failure) }
        else buildJsonObject { put("port", "none"); put("note", "${def.displayName} ended without result") }
    }

    /** Saves the flow (laid out and checked), without starting it. */
    suspend fun createFlow(json: JsonObject): JsonObject {
        val text = ClaudeFlows.normalize(buildJsonObject { put("flow", json) }.toString())
        val flow = FlowJson.decode(text).flow
        val issues = ClaudeFlows.check(flow, registry)
        if (issues.isNotEmpty()) return buildJsonObject { put("error", "Fix and try again: " + issues.take(5).joinToString("; ")) }
        val stored = saveFlow(flow)
        return buildJsonObject {
            put("saved", stored.title)
            put("note", "Saved, not started. The user can review and start it in the flow list.")
        }
    }

    private fun paramValue(v: JsonElement): ParamValue {
        val obj = ClaudeFlows.paramValue(v) as JsonObject
        return obj["expr"]?.let { ParamValue.Expr(it.jsonPrimitive.content) } ?: ParamValue.Fixed(obj["value"]!!)
    }

    companion object {
        private const val MARKER = "@@ASSISTANT@@"
        private val counter = AtomicLong()

        /** The first "CALL {…}" of a model answer as JSON, or null if it answers in plain text. */
        fun parseCall(reply: String): JsonObject? {
            val at = Regex("""CALL\s*\{""").find(reply)?.range?.first ?: return null
            val start = reply.indexOf('{', at)
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until reply.length) {
                val c = reply[i]
                when {
                    escaped -> escaped = false
                    c == '\\' && inString -> escaped = true
                    c == '"' -> inString = !inString
                    !inString && c == '{' -> depth++
                    !inString && c == '}' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching { Json.parseToJsonElement(reply.substring(start, i + 1)) as? JsonObject }.getOrNull()
                        }
                    }
                }
            }
            return null
        }

        private val SYSTEM = """
            You are the FlowPilot assistant on the user's Android phone. You get things done with FlowPilot's automation
            blocks, and you can build flows (automations) that the user starts later.

            Tools – to use one, answer with exactly one line and nothing after it:
            CALL {"tool": "find_blocks", "query": "words"}   → blocks you may use, as "`type id` — Name [kind] ports | params | outputs"
            CALL {"tool": "run_block", "type": "type.id", "params": {"id": value}, "proceed": "immediately"}
                → runs one block now and gives {"port": ..., "outputs": {...}} or {"error": ...}
            CALL {"tool": "create_flow", "flow": {"title": "...", "blocks": [{"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}}, ...]}}
                → saves a flow (not started). Blocks: id, type, params, outputs {"outputId": "variable"}, exits {"port": next id}.
            After a CALL you get one line "RESULT {...}". Then call another tool or answer the user.

            Rules:
            - Always find_blocks first; use only type ids and params it lists. Param values: plain values, or a text starting
              with "=" for an expression, e.g. "=level > 20".
            - For run_block don't use proceed "when_changed": it would wait. Decision blocks answer with port yes/no.
            - If something is unclear or missing (which contact, which time, which app …), ask the user instead of guessing.
            - Before something irreversible (sending messages, calling, deleting, changing system settings) say what you
              will do and ask the user to confirm, unless they asked for exactly that.
            - Answer briefly, in the user's language.
            Allowed block categories: {categories}.
        """.trimIndent()
    }
}
