package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.expression.ValueCodec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Persistable state of a fiber. Stored by the data layer while fibers wait, and handed back to
 * [FlowEngine.resume] after a process restart; the fiber then re-enters [blockId].
 */
data class FiberSnapshot(
    val fiberId: Long,
    val parentId: Long?,
    val stopWithParent: Boolean,
    val blockId: Int,
    val variables: Map<String, Value>,
    val blockState: Map<Int, Value>,
    val catchBlockId: Int?,
    val catchRetryLimit: Int,
    val catchRetryCount: Int,
    val startPayload: Value,
    val originBlockId: Int = blockId,
) {
    fun toJson(): JsonObject = JsonObject(
        mapOf(
            "fiberId" to JsonPrimitive(fiberId),
            "parentId" to (parentId?.let { JsonPrimitive(it) } ?: JsonNull),
            "stopWithParent" to JsonPrimitive(stopWithParent),
            "blockId" to JsonPrimitive(blockId),
            "variables" to JsonObject(variables.mapValues { ValueCodec.encode(it.value) }),
            "blockState" to JsonObject(blockState.entries.associate { (k, v) -> k.toString() to ValueCodec.encode(v) }),
            "catchBlockId" to (catchBlockId?.let { JsonPrimitive(it) } ?: JsonNull),
            "catchRetryLimit" to JsonPrimitive(catchRetryLimit),
            "catchRetryCount" to JsonPrimitive(catchRetryCount),
            "startPayload" to ValueCodec.encode(startPayload),
            "originBlockId" to JsonPrimitive(originBlockId),
        ),
    )

    companion object {
        fun fromJson(json: JsonObject): FiberSnapshot {
            fun opt(key: String): JsonElement? = json[key]?.takeIf { it !is JsonNull }
            return FiberSnapshot(
                fiberId = json.getValue("fiberId").jsonPrimitive.long,
                parentId = opt("parentId")?.jsonPrimitive?.long,
                stopWithParent = json.getValue("stopWithParent").jsonPrimitive.boolean,
                blockId = json.getValue("blockId").jsonPrimitive.int,
                variables = json.getValue("variables").jsonObject.mapValues { ValueCodec.decode(it.value) },
                blockState = json.getValue("blockState").jsonObject.entries
                    .associate { (k, v) -> k.toInt() to ValueCodec.decode(v) },
                catchBlockId = opt("catchBlockId")?.jsonPrimitive?.int,
                catchRetryLimit = json.getValue("catchRetryLimit").jsonPrimitive.int,
                catchRetryCount = json.getValue("catchRetryCount").jsonPrimitive.int,
                startPayload = ValueCodec.decode(json["startPayload"] ?: JsonNull),
                originBlockId = opt("originBlockId")?.jsonPrimitive?.int ?: json.getValue("blockId").jsonPrimitive.int,
            )
        }
    }
}
