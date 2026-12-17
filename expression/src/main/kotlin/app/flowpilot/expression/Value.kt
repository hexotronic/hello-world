package app.flowpilot.expression

import java.math.BigDecimal
import java.math.BigInteger
import kotlin.math.abs


/**
 * Runtime values of the expression language. Mirrors the Automate value types:
 * null, number (64-bit double), bigint, text, array and dictionary. There is no boolean type;
 * comparisons yield the numbers 1 and 0.
 */
sealed class Value {
    data object Null : Value()

    data class Num(val value: Double) : Value() {
        override fun toString() = "Num(${formatNumber(value)})"
    }

    data class Big(val value: BigInteger) : Value()

    data class Text(val value: String) : Value()

    /** Mutable, 0-based array of arbitrary values. */
    data class Arr(val items: MutableList<Value> = ArrayList()) : Value()

    /**
     * Insertion-ordered dictionary with text keys. [convTypes] holds the optional conversion type
     * of an entry (`{"link" as Uri: "…"}`), used when values are handed to other apps.
     */
    data class Dict(
        val entries: LinkedHashMap<String, Value> = LinkedHashMap(),
        val convTypes: MutableMap<String, String> = LinkedHashMap(),
    ) : Value()

    companion object {
        val TRUE: Value = Num(1.0)
        val FALSE: Value = Num(0.0)
        val ZERO: Value = Num(0.0)

        fun of(value: Boolean): Value = if (value) TRUE else FALSE
        fun of(value: Double): Value = Num(value)
        fun of(value: Int): Value = Num(value.toDouble())
        fun of(value: Long): Value = Num(value.toDouble())
        fun of(value: String?): Value = if (value == null) Null else Text(value)
        fun arrayOf(vararg values: Value): Value = Arr(values.toMutableList())
        fun dictOf(vararg entries: Pair<String, Value>): Value = Dict(linkedMapOf(*entries))
    }
}

/** Automate truthiness: null, 0, NaN, "", [] and {} are false; everything else is true. */
val Value.truthy: Boolean
    get() = when (this) {
        Value.Null -> false
        is Value.Num -> !(value == 0.0 || value.isNaN())
        is Value.Big -> value.signum() != 0
        is Value.Text -> value.isNotEmpty()
        is Value.Arr -> items.isNotEmpty()
        is Value.Dict -> entries.isNotEmpty()
    }

/** Name as returned by the `type` function. */
val Value.typeName: String
    get() = when (this) {
        Value.Null -> "null"
        is Value.Num -> "number"
        is Value.Big -> "bigint"
        is Value.Text -> "text"
        is Value.Arr -> "array"
        is Value.Dict -> "dictionary"
    }

/**
 * Conversion to number. null → 0 (so that `counter + 1` works on an unset variable),
 * text is parsed (decimal, 0x hex, 0b binary), anything unparsable → NaN.
 */
fun Value.toNumber(): Double = when (this) {
    Value.Null -> 0.0
    is Value.Num -> value
    is Value.Big -> value.toDouble()
    is Value.Text -> parseNumber(value)
    is Value.Arr, is Value.Dict -> Double.NaN
}

/** Conversion to text. null → "", numbers without needless fraction, containers as JSON-like text. */
fun Value.toText(): String = when (this) {
    Value.Null -> ""
    is Value.Num -> formatNumber(value)
    is Value.Big -> value.toString()
    is Value.Text -> value
    is Value.Arr, is Value.Dict -> JsonValues.encode(this, indent = null)
}

/** Deep copy; used where Automate semantics require independent copies (fork, subroutine). */
fun Value.deepCopy(): Value = when (this) {
    is Value.Arr -> Value.Arr(items.mapTo(ArrayList(items.size)) { it.deepCopy() })
    is Value.Dict -> Value.Dict(
        LinkedHashMap<String, Value>(entries.size).also { copy -> entries.forEach { (k, v) -> copy[k] = v.deepCopy() } },
        LinkedHashMap(convTypes),
    )
    else -> this
}

/** Shallow copy of containers (For each iterates a shallow copy). */
fun Value.shallowCopy(): Value = when (this) {
    is Value.Arr -> Value.Arr(ArrayList(items))
    is Value.Dict -> Value.Dict(LinkedHashMap(entries), LinkedHashMap(convTypes))
    else -> this
}

private val DECIMAL = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")
private val HEX = Regex("^[+-]?0[xX][0-9a-fA-F]+$")
private val BINARY = Regex("^[+-]?0[bB][01]+$")

/** Parses decimal, hexadecimal (0x) and binary (0b) text; returns NaN when not a number. */
fun parseNumber(text: String): Double {
    val s = text.trim()
    if (s.isEmpty()) return Double.NaN
    return when {
        DECIMAL.matches(s) -> s.toDouble()
        HEX.matches(s) -> signed(s) { BigInteger(it.substring(2), 16) }
        BINARY.matches(s) -> signed(s) { BigInteger(it.substring(2), 2) }
        s == "NaN" -> Double.NaN
        s == "Infinity" || s == "+Infinity" -> Double.POSITIVE_INFINITY
        s == "-Infinity" -> Double.NEGATIVE_INFINITY
        else -> Double.NaN
    }
}

/** Parses integer text (decimal, 0x, 0b) to a bigint, or null when not an integer. */
fun parseBigInteger(text: String): BigInteger? {
    val s = text.trim()
    return when {
        Regex("^[+-]?\\d+$").matches(s) -> BigInteger(s)
        HEX.matches(s) -> signedBig(s) { BigInteger(it.substring(2), 16) }
        BINARY.matches(s) -> signedBig(s) { BigInteger(it.substring(2), 2) }
        else -> null
    }
}

private inline fun signed(s: String, parse: (String) -> BigInteger): Double = signedBig(s, parse).toDouble()

private inline fun signedBig(s: String, parse: (String) -> BigInteger): BigInteger = when (s[0]) {
    '-' -> parse(s.substring(1)).negate()
    '+' -> parse(s.substring(1))
    else -> parse(s)
}

/** Number to text: integral values without fraction (`2`, not `2.0`), NaN, Infinity. */
fun formatNumber(d: Double): String = when {
    d.isNaN() -> "NaN"
    d == Double.POSITIVE_INFINITY -> "Infinity"
    d == Double.NEGATIVE_INFINITY -> "-Infinity"
    d == Math.rint(d) && abs(d) < 1e21 -> BigDecimal(d).toPlainString()
    // like JavaScript: no exponent between 1e-7 and 1e21, shortest digits (RESEARCH §55)
    abs(d) >= 1e-7 && abs(d) < 1e21 -> BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
    else -> d.toString()
}
