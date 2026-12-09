package app.flowpilot.expression

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.math.BigDecimal

/** Conversion between values and JSON for `jsonEncode`/`jsonDecode` and for fixed block values. */
object JsonValues {
    private val compact = Json { prettyPrint = false }
    private val pretty = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun toJson(value: Value): JsonElement = when (value) {
        Value.Null -> JsonNull
        is Value.Num -> if (value.value.isNaN() || value.value.isInfinite()) {
            JsonNull
        } else if (value.value == Math.rint(value.value) && kotlin.math.abs(value.value) < 1e21) {
            JsonPrimitive(BigDecimal(value.value).toBigInteger())
        } else {
            JsonPrimitive(value.value)
        }
        is Value.Big -> JsonPrimitive(value.value)
        is Value.Text -> JsonPrimitive(value.value)
        is Value.Arr -> JsonArray(value.items.map(::toJson))
        is Value.Dict -> JsonObject(value.entries.mapValues { toJson(it.value) })
    }

    /** JSON → value. Booleans become 1/0 because the language has no boolean type. */
    fun fromJson(element: JsonElement): Value = when (element) {
        JsonNull -> Value.Null
        is JsonPrimitive -> when {
            element.isString -> Value.Text(element.content)
            element.booleanOrNull != null -> Value.of(element.booleanOrNull!!)
            else -> Value.Num(element.doubleOrNull ?: Double.NaN)
        }
        is JsonArray -> Value.Arr(element.mapTo(ArrayList(element.size)) { fromJson(it) })
        is JsonObject -> Value.Dict(LinkedHashMap<String, Value>().also { map ->
            element.forEach { (k, v) -> map[k] = fromJson(v) }
        })
    }

    /** [indent] null = compact; otherwise pretty printed with two spaces. */
    fun encode(value: Value, indent: Int? = null): String {
        val json = toJson(value)
        return if (indent == null || indent <= 0) compact.encodeToString(JsonElement.serializer(), json)
        else pretty.encodeToString(JsonElement.serializer(), json)
    }

    fun decode(text: String): Value = try {
        fromJson(compact.parseToJsonElement(text))
    } catch (e: SerializationException) {
        throw EvaluationException("Invalid JSON: ${e.message?.lineSequence()?.firstOrNull()}")
    }
}

/**
 * Lossless, typed JSON form of values for persistence (fiber variables, atomics, snapshots).
 * Unlike [JsonValues] it keeps bigint, NaN/Infinity and conversion types.
 *
 * Plain JSON null/number/string/array encode null/number/text/array; objects are tagged:
 * `{"$big":"123"}`, `{"$num":"NaN"}`, `{"$dict":{…},"$conv":{…}}`.
 */
object ValueCodec {
    private val json = Json { prettyPrint = false }

    fun encode(value: Value): JsonElement = when (value) {
        Value.Null -> JsonNull
        is Value.Num -> if (value.value.isNaN() || value.value.isInfinite()) {
            JsonObject(mapOf("\$num" to JsonPrimitive(formatNumber(value.value))))
        } else {
            JsonPrimitive(value.value)
        }
        is Value.Big -> JsonObject(mapOf("\$big" to JsonPrimitive(value.value.toString())))
        is Value.Text -> JsonPrimitive(value.value)
        is Value.Arr -> JsonArray(value.items.map(::encode))
        is Value.Dict -> {
            val entries = JsonObject(value.entries.mapValues { encode(it.value) })
            if (value.convTypes.isEmpty()) JsonObject(mapOf("\$dict" to entries))
            else JsonObject(mapOf("\$dict" to entries, "\$conv" to JsonObject(value.convTypes.mapValues { JsonPrimitive(it.value) })))
        }
    }

    fun decode(element: JsonElement): Value = when (element) {
        JsonNull -> Value.Null
        is JsonPrimitive -> if (element.isString) Value.Text(element.content) else Value.Num(element.content.toDouble())
        is JsonArray -> Value.Arr(element.mapTo(ArrayList(element.size)) { decode(it) })
        is JsonObject -> when {
            "\$big" in element -> Value.Big((element.getValue("\$big") as JsonPrimitive).content.toBigInteger())
            "\$num" in element -> Value.Num(parseNumber((element.getValue("\$num") as JsonPrimitive).content))
            "\$dict" in element -> {
                val entries = LinkedHashMap<String, Value>()
                (element.getValue("\$dict") as JsonObject).forEach { (k, v) -> entries[k] = decode(v) }
                val conv = LinkedHashMap<String, String>()
                (element["\$conv"] as? JsonObject)?.forEach { (k, v) -> conv[k] = (v as JsonPrimitive).content }
                Value.Dict(entries, conv)
            }
            else -> throw IllegalArgumentException("Untagged object in value codec: $element")
        }
    }

    fun encodeToString(value: Value): String = json.encodeToString(JsonElement.serializer(), encode(value))

    fun decodeFromString(text: String): Value = decode(json.parseToJsonElement(text))
}
