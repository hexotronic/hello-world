package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowDocument
import app.flowpilot.model.FlowFormatException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Building flows with an AI chat (copy & paste): the prompt with the flow format and the catalog
 * of all blocks, and a lenient reader for the answer (code fences, a bare flow object, shorthand
 * parameter values, missing positions).
 */
object ClaudeFlows {
    /** The prompt to paste into the chat, followed by the user's own description of the flow. */
    fun prompt(registry: BlockRegistry): String = buildString {
        append(INSTRUCTIONS)
        append("\n\n## Block catalog\n")
        append("Format: `type id` — Name [kind] ports: … | proceed: … | params: id:TYPE=default (choice ids) | outputs: id\n")
        for ((category, blocks) in registry.byCategory().toSortedMap(compareBy { it.ordinal })) {
            append("\n### ").append(category.name.lowercase().replace('_', ' ')).append('\n')
            for (def in blocks) append(catalogLine(def)).append('\n')
        }
        append("\n## Functions\n")
        append(app.flowpilot.expression.FunctionRegistry.DEFAULT.names.sorted().joinToString(", "))
        append("\n\n## The flow I want\n")
    }

    /** One catalog line of a block. */
    fun catalogLine(def: BlockDefinition): String = buildString {
        append("- `").append(def.typeId).append("` — ").append(def.displayName)
        append(" [").append(def.kind.name.lowercase()).append(']')
        val ports = runCatching { def.ports }.getOrDefault(emptyList())
        append(" ports: ").append(if (ports.isEmpty()) "none" else ports.joinToString(",") { it.id })
        if (!def.hasInput) append(" (no IN)")
        if (def.proceedModes.isNotEmpty()) append(" | proceed: ").append(def.proceedModes.joinToString(",") { it.id })
        if (def.params.isNotEmpty()) {
            append(" | params: ")
            append(def.params.joinToString("; ") { p ->
                buildString {
                    append(p.id).append(':').append(p.type.name)
                    if (p.default != Value.Null) {
                        val text = if (p.type == ParamType.BOOLEAN) (if (p.default.toText() == "0" || p.default.toText().isEmpty()) "false" else "true") else p.default.toText().take(30)
                        append('=').append(text)
                    }
                    if (p.choices.isNotEmpty()) append(" (").append(p.choices.joinToString("|") { it.id }).append(')')
                    if (p.type == ParamType.BLOCK && p.blockType != null) append(" -> ").append(p.blockType)
                }
            })
        }
        if (def.outputs.isNotEmpty()) append(" | outputs: ").append(def.outputs.joinToString(",") { it.id })
        val summary = def.description.substringBefore(". ").take(110)
        if (summary.isNotBlank()) append(" — ").append(summary.trimEnd('.'))
    }

    /** The JSON object in a chat answer: inside a ```json fence if there is one, else from the first { to the last }. */
    fun extractJson(text: String): String {
        val fence = Regex("```(?:json|JSON)?\\s*\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(text)
            .map { it.groupValues[1].trim() }.firstOrNull { it.startsWith("{") }
        if (fence != null) return fence
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw FlowFormatException("No flow found: the text contains no JSON object")
        return text.substring(start, end + 1)
    }

    /**
     * The pasted text as flow document text: a bare flow becomes a document, parameter values
     * without {"value"}/{"expr"} become fixed values (texts starting with "=" expressions), missing
     * ids and titles are filled in, and blocks without positions are laid out.
     */
    fun normalize(text: String): String {
        val root = try {
            Json.parseToJsonElement(extractJson(text))
        } catch (e: Exception) {
            throw FlowFormatException("Invalid JSON: ${e.message?.lineSequence()?.firstOrNull()}", e)
        } as? JsonObject ?: throw FlowFormatException("The flow must be a JSON object")
        val flow = (root["flow"] as? JsonObject) ?: root.takeIf { "blocks" in it }
            ?: throw FlowFormatException("No \"flow\" with \"blocks\" found")
        val blocks = (flow["blocks"] as? JsonArray)?.map { it as? JsonObject ?: throw FlowFormatException("Every block must be an object") }
            ?: throw FlowFormatException("\"blocks\" must be an array")
        val fixedBlocks = blocks.map(::normalizeBlock)
        val laidOut = if (fixedBlocks.all { (it["x"] == null || num(it["x"]) == 0.0) && (it["y"] == null || num(it["y"]) == 0.0) }) layout(fixedBlocks) else fixedBlocks
        val maxId = laidOut.maxOfOrNull { (it["id"] as JsonPrimitive).content.toDouble().toInt() } ?: 0
        val newFlow = JsonObject(flow.toMutableMap().apply {
            if (this["id"] !is JsonPrimitive) put("id", JsonPrimitive("pasted"))
            if (this["title"] !is JsonPrimitive) put("title", JsonPrimitive("Pasted flow"))
            put("blocks", JsonArray(laidOut))
            val next = (this["nextBlockNumber"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0
            if (next <= maxId) put("nextBlockNumber", JsonPrimitive(maxId + 1))
        })
        val document = buildJsonObject {
            put("format", FlowDocument.FORMAT)
            put("schemaVersion", (root["schemaVersion"] as? JsonPrimitive)?.content?.toIntOrNull() ?: app.flowpilot.model.FlowMigrator.CURRENT_SCHEMA_VERSION)
            put("exportedBy", "AI chat")
            put("flow", newFlow)
        }
        return document.toString()
    }

    private fun num(e: JsonElement?) = (e as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0

    private fun normalizeBlock(block: JsonObject): JsonObject {
        if (block["id"] !is JsonPrimitive) throw FlowFormatException("Every block needs a number \"id\"")
        if (block["type"] !is JsonPrimitive) throw FlowFormatException("Block ${block["id"]} needs a \"type\"")
        val map = block.toMutableMap()
        (block["params"] as? JsonObject)?.let { params ->
            map["params"] = JsonObject(params.mapValues { (_, v) -> paramValue(v) })
        }
        (block["exits"] as? JsonObject)?.let { exits ->
            // port names in any case; null targets dropped
            map["exits"] = JsonObject(exits.filterValues { it !is JsonNull }.mapKeys { it.key.lowercase() })
        }
        (block["outputs"] as? JsonObject)?.let { outputs ->
            map["outputs"] = JsonObject(outputs.filterValues { it is JsonPrimitive && it.content.isNotEmpty() })
        }
        return JsonObject(map)
    }

    internal fun paramValue(v: JsonElement): JsonElement = when {
        v is JsonObject && (v.keys == setOf("value") || v.keys == setOf("expr")) -> v
        v is JsonPrimitive && v.isString && v.content.startsWith("=") -> buildJsonObject { put("expr", v.content.drop(1).trim()) }
        else -> buildJsonObject { put("value", v) }
    }

    /** Places blocks in rows by their distance from the start, as a simple top-down chart. */
    private fun layout(blocks: List<JsonObject>): List<JsonObject> {
        val ids = blocks.map { (it["id"] as JsonPrimitive).content.toDouble().toInt() }
        val exits = blocks.associate { b ->
            (b["id"] as JsonPrimitive).content.toDouble().toInt() to
                ((b["exits"] as? JsonObject)?.values?.mapNotNull { (it as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() }.orEmpty())
        }
        val targets = exits.values.flatten().toSet()
        val depth = HashMap<Int, Int>()
        val queue = ArrayDeque(ids.filter { it !in targets }.ifEmpty { ids.take(1) })
        queue.forEach { depth[it] = 0 }
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            for (t in exits[id].orEmpty()) {
                if (t !in depth && t in ids) {
                    depth[t] = depth.getValue(id) + 1
                    queue += t
                }
            }
        }
        var extra = (depth.values.maxOrNull() ?: 0) + 1
        for (id in ids) if (id !in depth) depth[id] = extra++
        val column = HashMap<Int, Int>()
        return blocks.map { b ->
            val id = (b["id"] as JsonPrimitive).content.toDouble().toInt()
            val row = depth.getValue(id)
            val col = column.merge(row, 1, Int::plus)!! - 1
            JsonObject(b.toMutableMap().apply {
                put("x", JsonPrimitive(col * COLUMN_WIDTH))
                put("y", JsonPrimitive(row * ROW_HEIGHT))
            })
        }
    }

    /** Problems of a pasted flow against the blocks of this app (unknown types, ports, parameters …). */
    fun check(flow: Flow, registry: BlockRegistry): List<String> =
        CompiledFlow(flow, registry).issues.filter { it.severity == app.flowpilot.model.FlowIssue.Severity.ERROR }
            .map { issue -> (issue.blockId?.let { "Block $it: " } ?: "") + issue.message }

    private const val COLUMN_WIDTH = 160.0
    private const val ROW_HEIGHT = 120.0

    private val INSTRUCTIONS = """
        # FlowPilot flow builder
        You build automation flows for FlowPilot, an Android automation app in the style of Automate (LlamaLab):
        a flow is a flowchart of blocks; fibers (threads) run from block to block along the connections.
        Answer with ONE JSON object in a ```json code block, nothing else needed. I will paste it into FlowPilot.

        ## Format
        ```json
        {"flow": {"title": "Short title", "description": "What it does",
          "blocks": [
            {"id": 1, "type": "flow.flow_beginning", "exits": {"go": 2}},
            {"id": 2, "type": "date_time.delay", "params": {"duration": 5}, "exits": {"ok": 3}},
            {"id": 3, "type": "interface.toast_show", "params": {"message": "Hello {name}"}}
          ]}}
        ```
        Rules:
        - "id": block number, unique, from 1. "type": a type id from the catalog below, nothing else.
        - "exits": port → id of the next block. Use only the ports listed for the block (ok, yes, no, go, new, do, fail, na, up, set).
          A port without a connection ends the fiber there. Decision blocks (name ends with "?") have yes/no.
        - "params": parameter id → value. Plain values are fixed values (texts may contain {expression}
          interpolation). An expression is written as a text starting with "=", e.g. "=count + 1", or as {"expr": "count + 1"}.
          CHOICE takes a choice id, CHOICES an array of choice ids, BOOLEAN true/false, DURATION seconds,
          VARIABLES an array of variable names, BLOCK the id of a block of the given type.
        - "outputs": output id → variable name (letters, digits, _), e.g. {"value": "battery"}.
        - "proceed": a proceed mode id of the block, e.g. "when_changed" (default is the first listed).
        - Every flow needs a flow.flow_beginning block. Leave out x/y, FlowPilot lays the blocks out.
        - Expressions: Automate's language. Variables by name, operators + - * / % = != < > && || !, ?: ternary,
          arrays [1, 2], dictionaries {"a": 1}, indexing a[0] / d["key"], Now = current time (Unix seconds).
          Text interpolation "Level {battery}%". Functions: see the list at the end of the catalog.
        - Only use blocks, parameters and outputs that are in the catalog. If something is impossible, say so briefly
          before the JSON.
    """.trimIndent()
}
