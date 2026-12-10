package app.flowpilot.expression

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Every example from Automate's "Expressions & operators" and "Values" documentation
 * (RESEARCH.md §12.7), checked against FlowPilot's interpreter.
 */
class AutomateDocExamplesTest {
    @Test
    fun arithmetic() {
        assertValue(num(3), "1 + 2")
        assertValue(num(1), "2 - 1")
        assertValue(num(4), "2 * 2")
        assertValue(num(10.0 / 3), "10 / 3")
        assertValue(num(Double.POSITIVE_INFINITY), "10 / 0")
        assertValue(Value.Big(3.toBigInteger()), "10n / 3n")
        assertThrows<ExpressionException> { ev("10n / 0n") }
        assertValue(num(3), "10 // 3")
        assertValue(num(Double.POSITIVE_INFINITY), "10 // 0")
        assertThrows<ExpressionException> { ev("10n // 0n") }
        assertValue(num(2), "12 % 5")
        assertValue(num(Double.NaN), "12 % 0")
        assertThrows<ExpressionException> { ev("12n % 0n") }
        assertValue(num(5), "-(-5)")
        assertThrows<ExpressionException> { ev("1n + 1") }
    }

    @Test
    fun bitwise() {
        assertValue(num(0b0001), "0b0101 & 0b0011")
        assertValue(num(0b0111), "0b0101 | 0b0011")
        assertValue(num(0b0110), "0b0101 ^ 0b0011")
        assertValue(num(0xFFFFFFFEL.toDouble()), "~0b1")
        // The doc says -1n here, which contradicts two's complement (~1 = -2); FlowPilot keeps -2n.
        assertValue(Value.Big((-2).toBigInteger()), "~0b1n")
        assertValue(num(0b100101110), "0b10010111 << 1")
        assertValue(num(0b01001011), "0b10010111 >> 1")
        assertValue(num(0b01001011), "0b10010111 >>> 1")
        assertThrows<ExpressionException> { ev("4n >>> 1n") }
    }

    @Test
    fun comparison() {
        assertValue(num(1), "3 = 3")
        assertValue(num(0), "3 != 3")
        assertValue(num(0), "2 > 2")
        assertValue(num(1), "2 >= 2")
        assertValue(num(0), "2 < 2")
        assertValue(num(1), "2 <= 2")
        assertValue(num(1), "2 = 2n")
        assertValue(num(0), "2 = \"2\"")
        assertValue(num(1), "null < 0")
        assertValue(num(1), "\"B\" < \"a\"")
    }

    @Test
    fun logical() {
        assertValue(num(3), "2 && 3")
        assertValue(num(2), "2 || 3")
        assertValue(text("Hi"), "null || 0 || \"Hi\"")
        assertValue(num(0), "!3")
        for (falsy in listOf("null", "0", "0n", "NaN", "\"\"", "[]", "{}")) assertValue(num(1), "!$falsy")
    }

    @Test
    fun special() {
        assertValue(num(2), "+2n")
        assertValue(num(2), "+\"2\"")
        assertValue(num(255), "+\"0xFF\"")
        assertValue(text("2"), "++2")
        assertValue(text("Goodbye"), "\"Good\"++\"bye\"")
        assertValue(text("22"), "2++2")
        assertValue(text("two"), "2=2 ? \"two\" : \"other\"")
        assertValue(num(2), "#\"Hi\"")
        assertValue(num(2), "#[1,2]")
        assertValue(num(2), "#{\"a\":1,\"b\":2}")
        assertValue(num(0), "#5")
        assertValue(num(105), "\"Hi\"[1]")
        assertValue(text("b"), "[\"a\",\"b\",\"c\"][1]")
        assertValue(text("c"), "[\"a\",\"b\",\"c\"][-1]")
        assertValue(num(2), "{\"a\":1,\"b\":2}[\"b\"]")
        assertValue(Value.Null, "5[0]")
    }

    @Test
    fun literals() {
        assertValue(num(0xCAFEBABEL.toDouble()), "0xCafeBabe")
        assertValue(num(0b00110011), "0b00110011")
        assertValue(Value.Big(123.toBigInteger()), "123n")
        assertValue(Value.Big("CafeBabe11223344".toBigInteger(16)), "0xCafeBabe11223344n")
        assertValue(text("\b\u000C\n\r\t'\"\\{\u00A9"), "\"\\b\\f\\n\\r\\t\\'\\\"\\\\\\{\\u00A9\"")
        assertValue(text("1 times 3 is 3"), "\"1 times 3 is {1*3}\"")
    }
}
