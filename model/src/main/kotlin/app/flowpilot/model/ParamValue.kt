package app.flowpilot.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Value of a block input argument.
 *
 * In the editor every field has an "fx" toggle (as in Automate): with fx on the field holds an
 * expression ([Expr]); with fx off it holds a fixed value ([Fixed]). Fixed text values are still
 * templates in which `{expression}` is substituted (decision E5 in ARCHITECTURE.md).
 *
 * JSON forms: `{"expr": "valActivity = 1"}` or `{"value": <string|number|boolean|array|null>}`.
 */
@Serializable(with = ParamValueSerializer::class)
sealed interface ParamValue {
    data class Expr(val source: String) : ParamValue

    data class Fixed(val value: JsonElement) : ParamValue {
        companion object {
            fun text(text: String) = Fixed(JsonPrimitive(text))
            fun number(number: Number) = Fixed(JsonPrimitive(number))
            fun bool(value: Boolean?) = Fixed(if (value == null) JsonNull else JsonPrimitive(value))
            val NULL = Fixed(JsonNull)
        }
    }
}

object ParamValueSerializer : KSerializer<ParamValue> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("app.flowpilot.model.ParamValue")

    override fun serialize(encoder: Encoder, value: ParamValue) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("ParamValue can only be written as JSON")
        val element = when (value) {
            is ParamValue.Expr -> buildJsonObject { put("expr", JsonPrimitive(value.source)) }
            is ParamValue.Fixed -> buildJsonObject { put("value", value.value) }
        }
        json.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): ParamValue {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("ParamValue can only be read from JSON")
        val element = json.decodeJsonElement()
        if (element !is JsonObject) throw SerializationException("Parameter value must be an object, got: $element")
        val keys = element.keys
        return when {
            keys == setOf("expr") -> {
                val primitive = element.getValue("expr").jsonPrimitive
                if (!primitive.isString) throw SerializationException("'expr' must be a string")
                ParamValue.Expr(primitive.content)
            }
            keys == setOf("value") -> ParamValue.Fixed(element.getValue("value"))
            else -> throw SerializationException("Parameter value needs exactly one of 'expr' or 'value', got keys $keys")
        }
    }
}
