package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigInteger

/** Examples marked "doc" are taken from the Automate documentation (RESEARCH.md §2, §10). */
class OperatorTest {
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        delimiterString = " => ",
        value = [
            "1 + 2 * 3 => 7",
            "(1 + 2) * 3 => 9",
            "10 - 4 - 3 => 3",
            "12 % 5 => 2", // doc
            "10 // 3 => 3", // doc
            "-7 // 2 => -4",
            "-7 % 2 => -1",
            "2 * -3 => -6",
            "+\"2\" => 2", // doc
            "+\"0xFF\" => 255", // doc
            "+2n => 2", // doc
            "0x10 + 0b11 => 19",
            "1.5e2 => 150",
            "\"3\" + 4 => 7",
            "null + 1 => 1",
            "#\"Hi\" => 2", // doc
            "#[1,2] => 2", // doc
            "#{\"a\": 1} => 1",
            "#5 => 0",
            "5 & 3 => 1",
            "5 | 3 => 7",
            "5 ^ 3 => 6",
            "~0 => 4294967295",
            "1 << 8 => 256",
            "-16 >> 2 => -4",
            "-1 >>> 28 => 15",
            "0x100 = 1 << 8 => 1",
        ],
    )
    fun `arithmetic and bitwise`(source: String, expected: Double) {
        assertValue(num(expected), source)
    }

    @Test
    fun `division by zero`() {
        assertEquals(num(Double.POSITIVE_INFINITY), ev("10/0")) // doc
        assertEquals(num(Double.POSITIVE_INFINITY), ev("10//0")) // doc
        assertTrue((ev("12 % 0") as Value.Num).value.isNaN()) // doc
        assertThrows<EvaluationException> { ev("10n/0n") } // doc
        assertThrows<EvaluationException> { ev("10n % 0n") }
    }

    @Test
    fun bigint() {
        assertValue(Value.Big(BigInteger("18446744073709551616")), "pow(2n, 64)")
        assertValue(Value.Big(BigInteger("9007199254740993")), "9007199254740992n + 1n")
        assertValue(Value.Big(BigInteger.valueOf(3)), "10n / 3n")
        assertValue(Value.Big(BigInteger.valueOf(-4)), "-7n // 2n")
        assertValue(Value.Big(BigInteger.valueOf(256)), "1n << 8n")
        val e = assertThrows<EvaluationException> { ev("1n + 1") } // doc: mixing fails
        assertTrue(e.message!!.contains("bigint"))
        assertThrows<EvaluationException> { ev("1n & 1") }
        assertValue(num(2), "+1n + 1")
        assertValue(Value.TRUE, "2n = 2")
        assertValue(Value.TRUE, "3n > 2.5")
    }

    @Test
    fun `text operators`() {
        assertValue(text("Goodbye"), "\"Good\" ++ \"bye\"") // doc
        assertValue(text("22"), "2++2") // doc
        assertValue(text("2"), "++2") // doc
        assertValue(text("Sum: 3"), "\"Sum: \" ++ 1 + 2")
        assertValue(num(72), "\"Hi\"[0]")
        assertValue(num(105), "\"Hi\"[-1]")
        assertValue(Value.Null, "\"Hi\"[5]")
    }

    @Test
    fun `comparison yields 1 or 0`() {
        assertValue(Value.TRUE, "2 = 2")
        assertValue(Value.FALSE, "2 != 2")
        assertValue(Value.TRUE, "\"abc\" < \"abd\"")
        assertValue(Value.FALSE, "\"abc\" = \"ABC\"") // case-sensitive
        assertValue(Value.TRUE, "null < 0") // null is less than any non-null
        assertValue(Value.TRUE, "null = null")
        assertValue(Value.FALSE, "null = 0")
        assertValue(Value.FALSE, "\"5\" = 5") // doc: number vs text always 0
        assertValue(Value.FALSE, "\"5\" != 5")
        assertValue(Value.FALSE, "NaN = NaN")
        assertValue(Value.TRUE, "NaN != NaN")
        assertValue(Value.TRUE, "[1,2] < [1,3]")
        assertValue(Value.TRUE, "[1,2] = [1,2]")
        assertValue(Value.TRUE, "{\"a\":1} = {\"a\":1}")
        assertValue(Value.TRUE, "1 < 2 = 1")
    }

    @Test
    fun logical() {
        assertValue(text("Hi"), "null || 0 || \"Hi\"") // doc
        assertValue(num(0), "1 && 0 && x")
        assertValue(num(3), "1 && 3")
        assertValue(Value.TRUE, "!\"\"")
        assertValue(Value.FALSE, "![0]")
        assertValue(Value.TRUE, "!a = !b", "a" to num(0), "b" to Value.Null) // doc example
        // short-circuit: the failing right side is never evaluated
        assertValue(num(0), "0 && 1n + 1")
        assertValue(num(1), "1 || 1n + 1")
    }

    @Test
    fun conditional() {
        assertValue(text("two"), "2=2 ? \"two\" : \"other\"") // doc
        assertValue(text("c"), "0 ? \"a\" : 0 ? \"b\" : \"c\"")
        assertValue(num(5), "1 ? 2 + 3 : 4")
    }

    @Test
    fun truthiness() {
        for (falsy in listOf("null", "0", "NaN", "\"\"", "[]", "{}", "0n")) {
            assertEquals(false, ev(falsy).truthy, falsy)
        }
        for (truthy in listOf("1", "-1", "\"0\"", "[0]", "{\"a\": null}", "1n")) {
            assertEquals(true, ev(truthy).truthy, truthy)
        }
    }

    @Test
    fun `driving notifier conditions`() {
        val riding = "valActivity" to num(1)
        val running = "valActivity" to num(0x100)
        assertValue(Value.TRUE, "valActivity = 1", riding)
        assertValue(Value.FALSE, "valActivity = 1", running)
        assertValue(Value.TRUE, "valActivity = 0x100", running)
    }
}
