package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ParserTest {
    private fun syntaxError(source: String): ExpressionSyntaxException =
        assertThrows<ExpressionSyntaxException>(source) { Expression.parse(source) }

    @Test
    fun literals() {
        assertValue(Value.Null, "")
        assertValue(Value.Null, "null")
        assertValue(num(0.5), ".5")
        assertValue(arr(num(1), text("a"), arr()), "[1, \"a\", []]")
        assertValue(arr(num(1), num(2)), "[1, 2,]")
        assertValue(Value.dictOf("a" to num(1), "2" to num(3)), "{\"a\": 1, 2: 3}")
    }

    @Test
    fun `dictionary conversion types`() {
        val d = ev("{\"link\" as Uri: \"http://x\", \"n\": 1}") as Value.Dict
        assertEquals(mapOf("link" to "Uri"), d.convTypes)
        assertValue(text("Uri"), "convType({\"link\" as Uri: 1}, \"link\")")
        assertValue(Value.Null, "convType({\"n\": 1}, \"n\")")
    }

    @Test
    fun `subscripts and negative indexes`() {
        val uri = "uri" to text("content://settings/system/screen_brightness")
        assertValue(text("screen_brightness"), "split(uri, \"/\")[-1]", uri) // video V1
        assertValue(num(2), "[[1, 2]][0][1]")
        assertValue(num(1), "{\"a\": {\"b\": 1}}[\"a\"][\"b\"]")
        assertValue(Value.Null, "[1][1]")
        assertValue(num(-3), "-[3][0]")
    }

    @Test
    fun `text escapes`() {
        assertValue(text("a\nb\t\"c\"\\"), "\"a\\nb\\t\\\"c\\\"\\\\\"")
        assertValue(text("{x}"), "\"\\{x}\"")
        assertValue(text("A"), "\"\\u0041\"")
    }

    @Test
    fun interpolation() {
        assertValue(text("1 times 3 is 3"), "\"1 times 3 is {1*3}\"") // doc
        assertValue(text("1 times 3 is 3"), "\"1 times 3 is {1*3;numberFormat}\"")
        assertValue(text("Today is Dec 09."), "\"Today is {Now;dateFormat;MMM dd}.\"") // doc
        assertValue(text("Category: system"), "\"Category: {name}\"", "name" to text("system"))
        assertValue(text("x=[1,{\"a\":\"}\"}]"), "\"x={[1, {\"a\": \"}\"}]}\"")
        assertValue(text("in: b"), "\"in: {\"{\"b\"}\"}\"")
        assertValue(text("1,234.50"), "\"{1234.5;numberFormat;#,##0.00}\"")
    }

    @Test
    fun templates() {
        val env = testEnv("categoryName" to text("secure"))
        assertEquals(text("content://settings/secure"), Expression.parseTemplate("content://settings/{categoryName}").evaluate(env))
        assertEquals(text("C:\\dir {x}"), Expression.parseTemplate("C:\\dir \\{x}").evaluate(env))
        assertEquals(text("Riding. \"Call\" back\n"), Expression.parseTemplate("Riding. \"Call\" back\n").evaluate(env))
        assertTrue(Expression.parseTemplate("plain text").isConstant)
        assertFalse(Expression.parseTemplate("{a}").isConstant)
    }

    @Test
    fun `variables are collected`() {
        val e = Expression.parse("a + b[c] ? \"{d}\" : f(Now)".replace("f(Now)", "abs(e)"))
        assertEquals(setOf("a", "b", "c", "d", "e"), e.variables)
        assertTrue(Expression.parse("[1, -2, \"x\" ++ 3]").isConstant)
        assertFalse(Expression.parse("Now").isConstant)
    }

    @Test
    fun `syntax errors carry positions`() {
        assertEquals(2, syntaxError("1 +").position?.let { it - 1 })
        assertTrue(syntaxError("a == b").message!!.contains("use '='"))
        assertTrue(syntaxError("unknownFn(1)").message!!.contains("Unknown function 'unknownFn'"))
        assertTrue(syntaxError("abs(1, 2)").message!!.contains("abs expects 1 argument"))
        assertTrue(syntaxError("\"abc").message!!.contains("Unterminated"))
        assertTrue(syntaxError("'abc'").message!!.contains("double quotes"))
        assertTrue(syntaxError("\"{}\"").message!!.contains("Empty interpolation"))
        assertTrue(syntaxError("\"{1;nope}\"").message!!.contains("Unknown format function"))
        assertTrue(syntaxError("1.5n").message!!.contains("bigint"))
        assertTrue(syntaxError("12abc").message!!.contains("after number"))
        assertTrue(syntaxError("(1").message!!.contains("')'"))
        assertTrue(syntaxError("1 2").message!!.contains("Unexpected '2'"))
        val nested = syntaxError("\"a {1 +} b\"")
        assertEquals(7, nested.position) // end of the interpolation source "1 +"
    }
}
