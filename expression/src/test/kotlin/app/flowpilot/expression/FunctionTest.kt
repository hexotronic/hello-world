package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FunctionTest {
    @Test
    fun math() {
        assertValue(num(3), "abs(-3)")
        assertValue(num(2), "ceil(1.2)")
        assertValue(num(1), "floor(1.8)")
        assertValue(num(3), "round(2.5)")
        assertValue(num(-2), "round(-2.5)")
        assertValue(num(1), "min(3, 1, 2)")
        assertValue(num(3), "max([3, 1, 2])")
        assertValue(num(1024), "pow(2, 10)")
        assertValue(num(3), "sqrt(9)")
        assertValue(num(0), "log(1)")
        assertValue(num(1), "exp(0)")
        assertValue(num(0), "sin(0)")
        assertValue(num(1), "cos(0)")
        assertValue(num(6), "sum([1, 2, 3])")
        assertValue(num(3), "sum({\"a\": 1, \"b\": 2})")
        val r = (ev("random()") as Value.Num).value
        assertTrue(r >= 0 && r < 1)
        val r2 = (ev("random(5, 6)") as Value.Num).value
        assertTrue(r2 >= 5 && r2 < 6)
    }

    @Test
    fun text() {
        assertValue(text("abc"), "lowerCase(\"AbC\")")
        assertValue(text("ABC"), "upperCase(\"AbC\")")
        assertValue(text("a b"), "trim(\"  a b \\n\")")
        assertValue(text("ell"), "substr(\"hello\", 1, 3)")
        assertValue(text("llo"), "substr(\"hello\", 2)")
        assertValue(text("lo"), "substr(\"hello\", -2)")
        assertValue(arr(text("a"), text("b"), text("c")), "split(\"abc\")")
        assertValue(arr(text("a"), text("b"), text("")), "split(\"a,b,\", \",\")")
        assertValue(arr(text("a"), text(","), text("b")), "split(\"a,b\", \"(,)\")")
        assertValue(arr(text("2026-12"), text("2026"), text("12")), "matches(\"2026-12\", \"(\\\\d+)-(\\\\d+)\")")
        assertValue(Value.Null, "matches(\"x2026-12\", \"(\\\\d+)-(\\\\d+)\")")
        assertValue(arr(arr(text("1")), arr(text("22"))), "findAll(\"a1b22\", \"\\\\d+\")")
        assertValue(Value.Null, "findAll(\"abc\", \"\\\\d\")")
        assertValue(text("b-a"), "replaceAll(\"a-b\", \"(\\\\w)-(\\\\w)\", \"\$2-\$1\")")
        assertValue(text("1,234.5"), "numberFormat(1234.5)")
        assertValue(text("007"), "numberFormat(7, \"000\")")
        assertValue(text("1.234,50"), "numberFormat(1234.5, \"#,##0.00\", \"de\")")
        assertThrows<EvaluationException> { ev("split(\"a\", \"(\")") }
    }

    @Test
    fun containers() {
        assertValue(arr(num(1), num(2), num(3)), "concat([1], 2, [3])")
        assertValue(text("1-2-3"), "join([1, 2, 3], \"-\")")
        assertValue(arr(num(2), num(3)), "slice([1, 2, 3, 4], 1, 3)")
        assertValue(arr(num(4)), "slice([1, 2, 3, 4], -1)")
        assertValue(text("ell"), "slice(\"hello\", 1, -1)")
        assertValue(arr(num(1), num(2), num(3)), "sort([3, 1, 2])")
        assertValue(arr(text("a"), text("b")), "keys({\"a\": 1, \"b\": 2})")
        assertValue(arr(num(1), num(2)), "values({\"a\": 1, \"b\": 2})")
        assertValue(num(1), "indexOf([1, 2, 3], 2)")
        assertValue(num(-1), "indexOf([1, 2, 3], \"2\")")
        assertValue(num(2), "indexOf(\"hello\", \"l\")")
        assertValue(num(3), "indexOf(\"hello\", \"l\", 3)")
        assertValue(Value.TRUE, "contains([1, 2], 2)")
        assertValue(Value.TRUE, "contains({\"a\": 1}, \"a\")")
        assertValue(Value.TRUE, "contains(\"hello\", \"ell\")")
        assertValue(Value.FALSE, "contains([1, 2], 3)")
    }

    @Test
    fun `literals are fresh copies`() {
        val e = Expression.parse("[1, 2]")
        val first = e.evaluate(testEnv()) as Value.Arr
        first.items.add(num(3))
        assertEquals(arr(num(1), num(2)), e.evaluate(testEnv()))
    }

    @Test
    fun `types and json`() {
        assertValue(text("null"), "type(null)")
        assertValue(text("number"), "type(1)")
        assertValue(text("bigint"), "type(1n)")
        assertValue(text("text"), "type(\"\")")
        assertValue(text("array"), "type([])")
        assertValue(text("dictionary"), "type({})")
        assertValue(Value.Big(java.math.BigInteger.valueOf(255)), "bigint(\"0xFF\")")
        assertValue(Value.Big(java.math.BigInteger.valueOf(2)), "bigint(2.9)")
        assertThrows<EvaluationException> { ev("bigint(\"x\")") }
        assertValue(text("{\"a\":[1,2.5,\"x\",null]}"), "jsonEncode({\"a\": [1, 2.5, \"x\", null]})")
        assertValue(Value.dictOf("a" to arr(num(1), Value.TRUE)), "jsonDecode(\"\\{\\\"a\\\": [1, true]}\")")
        assertThrows<EvaluationException> { ev("jsonDecode(\"\\{\")") }
    }

    @Test
    fun `dates and times`() {
        // Now = 2026-12-09T20:00:00Z in the test environment
        assertValue(text("2026-12-09T20:00:00.000Z"), "dateFormat(Now, \"iso8601\")")
        assertValue(text("20:00"), "dateFormat(Now, \"HH:mm\")")
        assertValue(text("21:00"), "dateFormat(Now, \"HH:mm\", \"Europe/Berlin\")")
        assertValue(text("Mittwoch"), "dateFormat(Now, \"EEEE\", \"UTC\", \"de\")")
        assertValue(num(1_796_774_400), "date(2026, 11, 9)") // month is 0-based
        assertValue(num(1_796_774_400), "timeMerge(Now, 0)")
        assertValue(num(1_796_774_400 + 8 * 3600 + 30 * 60), "timeMerge(Now, time(8, 30))")
        assertValue(num(1_796_846_400), "Now")
        assertTrue((ev("clock()") as Value.Num).value > 1_700_000_000)
        assertThrows<EvaluationException> { ev("dateFormat(Now, \"x\", \"No/Such_Zone\")") }
    }

    @Test
    fun `all builtins are documented`() {
        for (name in FunctionRegistry.DEFAULT.names) {
            assertTrue(FunctionRegistry.DEFAULT[name]!!.description.isNotBlank(), name)
        }
        assertEquals(FunctionRegistry.DEFAULT.names.size, Builtins.all.size + MoreBuiltins.all.size)
    }
}
