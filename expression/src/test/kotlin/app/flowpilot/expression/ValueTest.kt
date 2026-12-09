package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test
import java.math.BigInteger

class ValueTest {
    @Test
    fun `number formatting`() {
        assertEquals("2", Value.Num(2.0).toText())
        assertEquals("-0.5", Value.Num(-0.5).toText())
        assertEquals("0", Value.Num(-0.0).toText())
        assertEquals("0.30000000000000004", Value.Num(0.1 + 0.2).toText())
        assertEquals("NaN", Value.Num(Double.NaN).toText())
        assertEquals("Infinity", Value.Num(Double.POSITIVE_INFINITY).toText())
        assertEquals("9007199254740993", Value.Big(BigInteger("9007199254740993")).toText())
        assertEquals("", Value.Null.toText())
        assertEquals("[1,\"a\"]", arr(num(1), text("a")).toText())
    }

    @Test
    fun `number parsing`() {
        assertEquals(255.0, parseNumber(" 0xff "))
        assertEquals(-5.0, parseNumber("-0b101"))
        assertEquals(1500.0, parseNumber("1.5e3"))
        assertEquals(true, parseNumber("12px").isNaN())
        assertEquals(true, parseNumber("").isNaN())
    }

    @Test
    fun `deep copy is independent`() {
        val original = Value.dictOf("a" to arr(num(1)))
        val copy = original.deepCopy() as Value.Dict
        (copy.entries["a"] as Value.Arr).items.add(num(2))
        assertEquals(Value.dictOf("a" to arr(num(1))), original)
        assertNotSame(original, copy)
    }

    @Test
    fun `codec is lossless`() {
        val dict = Value.Dict(
            linkedMapOf(
                "n" to Value.Null,
                "x" to num(1.5),
                "nan" to num(Double.NaN),
                "inf" to num(Double.NEGATIVE_INFINITY),
                "big" to Value.Big(BigInteger("123456789012345678901234567890")),
                "t" to text("{\"\$dict\":1}"),
                "a" to arr(num(1), Value.dictOf("k" to text("v"))),
            ),
            linkedMapOf("t" to "Uri"),
        )
        val decoded = ValueCodec.decodeFromString(ValueCodec.encodeToString(dict))
        assertEquals(ValueCodec.encodeToString(dict), ValueCodec.encodeToString(decoded))
        val d = decoded as Value.Dict
        assertEquals(true, (d.entries["nan"] as Value.Num).value.isNaN())
        assertEquals(dict.entries["big"], d.entries["big"])
        assertEquals(mapOf("t" to "Uri"), d.convTypes)
        assertEquals(dict.entries["a"], d.entries["a"])
    }
}
