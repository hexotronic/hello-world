package app.flowpilot.expression

import java.math.BigDecimal
import java.math.BigInteger
import kotlin.math.floor
import kotlin.math.sign
import kotlin.math.truncate

/** Semantics of the operators. Kept separate from the evaluator so that blocks can reuse them. */
object Operators {
    private const val MIX_ERROR = "Cannot mix bigint and number; convert with + or bigint()"

    private fun bothBig(a: Value, b: Value, position: Int?): Pair<BigInteger, BigInteger>? {
        if (a !is Value.Big && b !is Value.Big) return null
        if (a is Value.Big && b is Value.Big) return a.value to b.value
        throw EvaluationException(MIX_ERROR, position)
    }

    fun add(a: Value, b: Value, position: Int? = null): Value =
        bothBig(a, b, position)?.let { (x, y) -> Value.Big(x + y) } ?: Value.Num(a.toNumber() + b.toNumber())

    fun subtract(a: Value, b: Value, position: Int? = null): Value =
        bothBig(a, b, position)?.let { (x, y) -> Value.Big(x - y) } ?: Value.Num(a.toNumber() - b.toNumber())

    fun multiply(a: Value, b: Value, position: Int? = null): Value =
        bothBig(a, b, position)?.let { (x, y) -> Value.Big(x * y) } ?: Value.Num(a.toNumber() * b.toNumber())

    /** `/`: number division (10/0 = Infinity); bigint division truncates and fails on zero. */
    fun divide(a: Value, b: Value, position: Int? = null): Value {
        val big = bothBig(a, b, position)
        if (big != null) {
            if (big.second.signum() == 0) throw EvaluationException("Division by zero", position)
            return Value.Big(big.first / big.second)
        }
        return Value.Num(a.toNumber() / b.toNumber())
    }

    /** `//`: integer division, rounded towards negative infinity; 10 // 0 = Infinity. */
    fun integerDivide(a: Value, b: Value, position: Int? = null): Value {
        val big = bothBig(a, b, position)
        if (big != null) {
            val (x, y) = big
            if (y.signum() == 0) throw EvaluationException("Division by zero", position)
            val (q, r) = x.divideAndRemainder(y)
            return Value.Big(if (r.signum() != 0 && (r.signum() != y.signum())) q - BigInteger.ONE else q)
        }
        return Value.Num(floor(a.toNumber() / b.toNumber()))
    }

    /** `%`: remainder with the sign of the dividend; number % 0 = NaN, bigint % 0 fails. */
    fun remainder(a: Value, b: Value, position: Int? = null): Value {
        val big = bothBig(a, b, position)
        if (big != null) {
            if (big.second.signum() == 0) throw EvaluationException("Division by zero", position)
            return Value.Big(big.first.rem(big.second))
        }
        return Value.Num(a.toNumber().rem(b.toNumber()))
    }

    fun negate(a: Value): Value = if (a is Value.Big) Value.Big(a.value.negate()) else Value.Num(-a.toNumber())

    /** Unary `+`: to number (bigint becomes number too). */
    fun toNumberValue(a: Value): Value = Value.Num(a.toNumber())

    /** Binary `++`: concatenation into text. */
    fun concat(a: Value, b: Value): Value = Value.Text(a.toText() + b.toText())

    /** `#`: characters of text, elements of array, entries of dictionary, otherwise 0. */
    fun length(a: Value): Value = when (a) {
        is Value.Text -> Value.of(a.value.length)
        is Value.Arr -> Value.of(a.items.size)
        is Value.Dict -> Value.of(a.entries.size)
        else -> Value.ZERO
    }

    /** `[ ]`: text → character code, array → element (negative counts from end), dictionary → value. */
    fun subscript(target: Value, index: Value): Value = when (target) {
        is Value.Text -> normalizeIndex(index, target.value.length)
            ?.let { Value.of(target.value[it].code) } ?: Value.Null
        is Value.Arr -> normalizeIndex(index, target.items.size)?.let { target.items[it] } ?: Value.Null
        is Value.Dict -> target.entries[index.toText()] ?: Value.Null
        else -> Value.Null
    }

    /** Converts an index value to a position in 0 until [size]; negative indexes count from the end. */
    fun normalizeIndex(index: Value, size: Int): Int? {
        val d = index.toNumber()
        if (d.isNaN() || d.isInfinite()) return null
        var i = truncate(d).toLong()
        if (i < 0) i += size
        return if (i in 0 until size) i.toInt() else null
    }

    // ---- bitwise (numbers as signed 32-bit integers) ----

    fun toInt32(d: Double): Int {
        if (d.isNaN() || d.isInfinite()) return 0
        val m = truncate(d).rem(4294967296.0)
        return m.toLong().toInt()
    }

    private inline fun bitwise(
        a: Value, b: Value, position: Int?,
        big: (BigInteger, BigInteger) -> BigInteger,
        num: (Int, Int) -> Int,
    ): Value = bothBig(a, b, position)?.let { (x, y) -> Value.Big(big(x, y)) }
        ?: Value.of(num(toInt32(a.toNumber()), toInt32(b.toNumber())))

    fun bitAnd(a: Value, b: Value, position: Int? = null) = bitwise(a, b, position, BigInteger::and, Int::and)
    fun bitOr(a: Value, b: Value, position: Int? = null) = bitwise(a, b, position, BigInteger::or, Int::or)
    fun bitXor(a: Value, b: Value, position: Int? = null) = bitwise(a, b, position, BigInteger::xor, Int::xor)

    /** `~`: Automate documents `~0b1` = `0xFFFFFFFE`, i.e. the 32 bits read as unsigned. */
    fun bitNot(a: Value): Value =
        if (a is Value.Big) Value.Big(a.value.not()) else Value.of(toInt32(a.toNumber()).inv().toLong() and 0xFFFFFFFFL)

    fun shiftLeft(a: Value, b: Value, position: Int? = null): Value =
        bothBig(a, b, position)?.let { (x, y) -> Value.Big(x.shiftLeft(shiftCount(y, position))) }
            ?: Value.of(toInt32(a.toNumber()) shl (toInt32(b.toNumber()) and 31))

    fun shiftRight(a: Value, b: Value, position: Int? = null): Value =
        bothBig(a, b, position)?.let { (x, y) -> Value.Big(x.shiftRight(shiftCount(y, position))) }
            ?: Value.of(toInt32(a.toNumber()) shr (toInt32(b.toNumber()) and 31))

    fun unsignedShiftRight(a: Value, b: Value, position: Int? = null): Value {
        if (a is Value.Big || b is Value.Big) throw EvaluationException("'>>>' is not defined for bigint", position)
        val shifted = toInt32(a.toNumber()) ushr (toInt32(b.toNumber()) and 31)
        return Value.of(shifted.toLong() and 0xFFFFFFFFL)
    }

    private fun shiftCount(y: BigInteger, position: Int?): Int {
        if (y.bitLength() > 31) throw EvaluationException("Shift count too large", position)
        return y.toInt()
    }

    // ---- comparison ----

    /**
     * Orders two values; null if they are unordered (NaN involved).
     * null < everything else; texts compare case-sensitively; arrays element by element;
     * everything else numerically (bigint exactly).
     */
    fun compare(a: Value, b: Value): Int? {
        if (a === Value.Null && b === Value.Null) return 0
        if (a === Value.Null) return -1
        if (b === Value.Null) return 1
        if (a is Value.Text && b is Value.Text) return a.value.compareTo(b.value).sign
        if (a is Value.Arr && b is Value.Arr) {
            for (i in 0 until minOf(a.items.size, b.items.size)) {
                val c = compare(a.items[i], b.items[i]) ?: return null
                if (c != 0) return c
            }
            return a.items.size.compareTo(b.items.size).sign
        }
        if (a is Value.Dict && b is Value.Dict) {
            if (a.entries.size != b.entries.size) return a.entries.size.compareTo(b.entries.size).sign
            val ai = a.entries.entries.iterator()
            val bi = b.entries.entries.iterator()
            while (ai.hasNext()) {
                val x = ai.next()
                val y = bi.next()
                val k = x.key.compareTo(y.key).sign
                if (k != 0) return k
                val v = compare(x.value, y.value) ?: return null
                if (v != 0) return v
            }
            return 0
        }
        if (a is Value.Big || b is Value.Big) return compareBig(a, b)
        val x = a.toNumber()
        val y = b.toNumber()
        if (x.isNaN() || y.isNaN()) return null
        return x.compareTo(y).sign.let { if (x == y) 0 else it }
    }

    private fun compareBig(a: Value, b: Value): Int? {
        fun decimal(v: Value): BigDecimal? = when (v) {
            is Value.Big -> BigDecimal(v.value)
            else -> {
                val d = v.toNumber()
                if (d.isNaN()) null else if (d.isInfinite()) null else BigDecimal(d)
            }
        }
        val x = a.toNumber()
        val y = b.toNumber()
        if (x.isNaN() || y.isNaN()) return null
        if (x.isInfinite() || y.isInfinite()) return x.compareTo(y).sign
        val dx = decimal(a) ?: return null
        val dy = decimal(b) ?: return null
        return dx.compareTo(dy).sign
    }

    fun equalTo(a: Value, b: Value): Boolean = compare(a, b) == 0

    /**
     * True if neither is null and they are of different kinds (number/bigint, text, array,
     * dictionary). Automate's comparison operators then always return 0.
     */
    fun differentKinds(a: Value, b: Value): Boolean {
        fun kind(v: Value) = when (v) {
            Value.Null -> 0
            is Value.Num, is Value.Big -> 1
            is Value.Text -> 2
            is Value.Arr -> 3
            is Value.Dict -> 4
        }
        val ka = kind(a)
        val kb = kind(b)
        return ka != 0 && kb != 0 && ka != kb
    }

    /** Equality as the `=` operator decides it: values of different kinds are never equal. */
    fun valuesEqual(a: Value, b: Value): Boolean = !differentKinds(a, b) && compare(a, b) == 0

    /** Strict equality (same type and equal), used by indexOf/contains. */
    fun same(a: Value, b: Value): Boolean = when {
        a is Value.Num && b is Value.Num -> a.value == b.value
        a::class != b::class -> false
        else -> compare(a, b) == 0
    }
}
