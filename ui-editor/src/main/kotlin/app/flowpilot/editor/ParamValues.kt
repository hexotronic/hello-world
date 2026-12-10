package app.flowpilot.editor

import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.expression.Expression
import app.flowpilot.expression.ExpressionException
import app.flowpilot.expression.JsonValues
import app.flowpilot.expression.MapEnvironment
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.ParamValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.floor

/** Conversions between block arguments and what the block editor fields show. */
object ParamValues {
    private val VARIABLE = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val TRAILING_IDENT = Regex("[A-Za-z_][A-Za-z0-9_]*$")

    fun isValidVariable(name: String): Boolean = VARIABLE.matches(name)

    /** Names of a VARIABLES argument as shown in the editor (empty = skipped position). */
    fun variableList(value: ParamValue?): List<String> =
        ((value as? ParamValue.Fixed)?.value as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyList()

    /** Stored form of a VARIABLES argument; null (unset) for an empty list. */
    fun variableListValue(names: List<String>): ParamValue? =
        if (names.isEmpty()) null else ParamValue.Fixed(JsonArray(names.map { JsonPrimitive(it) }))

    /** Choice ids of a CHOICES argument (fixed JSON array). */
    fun choiceList(value: ParamValue?): List<String> = variableList(value)

    /** Stored form of a CHOICES argument; null (unset) when nothing is chosen. */
    fun choiceListValue(ids: List<String>): ParamValue? = variableListValue(ids)

    /** Up to [max] [candidates] containing [typed] (ignoring case); none once [typed] is one of them. */
    fun matching(typed: String, candidates: List<String>, max: Int = 6): List<String> {
        if (typed.isBlank() || candidates.any { it == typed }) return emptyList()
        return candidates.filter { it.contains(typed, ignoreCase = true) }.take(max)
    }

    /** Text literal in expression syntax: `abc"{` → `"abc\"\{"`. */
    fun quote(text: String): String = buildString {
        append('"')
        for (c in text) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '{' -> append("\\{")
                '}' -> append("\\}")
                '\n' -> append("\\n")
                '\t' -> append("\\t")
                '\r' -> append("\\r")
                else -> append(c)
            }
        }
        append('"')
    }

    /** Syntax error of an expression field, or null. */
    fun expressionError(source: String): String? = try {
        Expression.parse(source)
        null
    } catch (e: ExpressionException) {
        e.message
    }

    /** Syntax error of a fixed text template (`{…}` parts), or null. */
    fun templateError(text: String): String? = try {
        Expression.parseTemplate(text)
        null
    } catch (e: ExpressionException) {
        e.message
    }

    /** Fixed value shown in a text field. */
    fun fixedText(value: ParamValue.Fixed): String {
        val json = value.value
        return when {
            json is JsonPrimitive && json.isString -> json.content
            json == JsonNull -> ""
            else -> JsonValues.fromJson(json).toText()
        }
    }

    /** Converts the field when the fx switch is toggled; keeps the meaning where possible. */
    fun toggle(spec: ParamSpec, value: ParamValue?): ParamValue? = when (value) {
        null -> ParamValue.Expr("")
        is ParamValue.Fixed -> {
            val json = value.value
            when {
                // weekday and month ids are numbers: [1, 5] rather than ["1", "5"]
                spec.type == ParamType.CHOICES && json is JsonArray -> ParamValue.Expr(
                    json.joinToString(", ", "[", "]") { item ->
                        val id = (item as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (id.toIntOrNull() != null) id else quote(id)
                    },
                )
                json is JsonPrimitive && json.isString -> ParamValue.Expr(quote(json.content))
                json is JsonPrimitive && json.booleanOrNull != null -> ParamValue.Expr(if (json.booleanOrNull == true) "1" else "0")
                json == JsonNull -> ParamValue.Expr("null")
                else -> ParamValue.Expr(JsonValues.encode(JsonValues.fromJson(json)))
            }
        }
        is ParamValue.Expr -> fixedFromExpression(spec, value.source)
    }

    private fun fixedFromExpression(spec: ParamSpec, source: String): ParamValue? {
        if (source.isBlank()) return null
        val expr = try {
            Expression.parse(source)
        } catch (e: ExpressionException) {
            null
        }
        if (expr != null && expr.isConstant) {
            val v = try {
                expr.evaluate(MapEnvironment())
            } catch (e: ExpressionException) {
                null
            }
            if (v != null) {
                return when (spec.type) {
                    ParamType.TEXT, ParamType.ANY, ParamType.CHOICE -> ParamValue.Fixed.text(v.toText())
                    ParamType.NUMBER, ParamType.DURATION -> v.toText().toDoubleOrNull()?.let { ParamValue.Fixed.number(it) }
                    ParamType.BOOLEAN -> ParamValue.Fixed.bool(v.truthy)
                    ParamType.CHOICES -> when (v) {
                        is Value.Arr -> choiceListValue(v.items.map { it.toText() })
                        Value.Null -> null
                        else -> choiceListValue(listOf(v.toText()))
                    }
                    ParamType.VARIABLES, ParamType.BLOCK, ParamType.GESTURE -> null
                }
            }
        }
        return if (spec.type == ParamType.TEXT || spec.type == ParamType.ANY) ParamValue.Fixed.text(source) else null
    }

    /** Number shown in number and duration fields (integers without fraction). */
    fun numberOf(value: ParamValue?): Double? =
        ((value as? ParamValue.Fixed)?.value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    fun formatNumber(d: Double): String = if (d == floor(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    /** Splits seconds into hours, minutes and (fractional) seconds for the duration field. */
    fun durationParts(seconds: Double): Triple<Long, Long, Double> {
        val total = seconds.coerceAtLeast(0.0)
        val h = (total / 3600).toLong()
        val m = ((total - h * 3600) / 60).toLong()
        val s = total - h * 3600 - m * 60
        return Triple(h, m, s)
    }

    fun durationSeconds(h: String, m: String, s: String): Double? {
        val hv = h.ifBlank { "0" }.toLongOrNull() ?: return null
        val mv = m.ifBlank { "0" }.toLongOrNull() ?: return null
        val sv = s.ifBlank { "0" }.toDoubleOrNull() ?: return null
        if (hv < 0 || mv < 0 || sv < 0) return null
        return hv * 3600.0 + mv * 60.0 + sv
    }

    /** Variable suggestions for the identifier being typed at the end of [text]. */
    fun suggestions(text: String, variables: List<String>, max: Int = 6): List<String> {
        val prefix = TRAILING_IDENT.find(text)?.value ?: return emptyList()
        return variables.filter { it.startsWith(prefix, ignoreCase = true) && it != prefix }.take(max)
    }

    /** Replaces the identifier being typed at the end of [text] with [variable]. */
    fun complete(text: String, variable: String): String {
        val match = TRAILING_IDENT.find(text) ?: return text + variable
        return text.substring(0, match.range.first) + variable
    }
}
