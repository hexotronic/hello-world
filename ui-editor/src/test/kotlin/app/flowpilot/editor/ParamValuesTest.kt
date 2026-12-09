package app.flowpilot.editor

import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.model.ParamValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParamValuesTest {
    private val text = ParamSpec("t", "Text", ParamType.TEXT)
    private val number = ParamSpec("n", "Number", ParamType.NUMBER)
    private val bool = ParamSpec("b", "Bool", ParamType.BOOLEAN)

    @Test
    fun `variable names`() {
        assertTrue(ParamValues.isValidVariable("a_1"))
        assertTrue(ParamValues.isValidVariable("_x"))
        assertFalse(ParamValues.isValidVariable("1a"))
        assertFalse(ParamValues.isValidVariable("a b"))
    }

    @Test
    fun `quote escapes for expression syntax`() {
        assertEquals("\"a\\\"b\\{c\\}\\n\"", ParamValues.quote("a\"b{c}\n"))
    }

    @Test
    fun `toggle text round trip`() {
        val fixed = ParamValue.Fixed.text("Hello {name}")
        val expr = ParamValues.toggle(text, fixed)
        assertEquals(ParamValue.Expr("\"Hello \\{name\\}\""), expr)
        assertEquals(ParamValue.Fixed.text("Hello {name}"), ParamValues.toggle(text, expr))
    }

    @Test
    fun `toggle number and boolean`() {
        assertEquals(ParamValue.Expr("5"), ParamValues.toggle(number, ParamValue.Fixed.number(5)))
        assertEquals(5.0, ParamValues.numberOf(ParamValues.toggle(number, ParamValue.Expr("2 + 3"))))
        assertNull(ParamValues.toggle(number, ParamValue.Expr("x + 1")))
        assertEquals(ParamValue.Expr("1"), ParamValues.toggle(bool, ParamValue.Fixed.bool(true)))
        assertEquals(ParamValue.Fixed.bool(false), ParamValues.toggle(bool, ParamValue.Expr("0")))
        assertEquals(ParamValue.Expr(""), ParamValues.toggle(text, null))
    }

    @Test
    fun `non constant expression becomes template text`() {
        assertEquals(ParamValue.Fixed.text("x + 1"), ParamValues.toggle(text, ParamValue.Expr("x + 1")))
    }

    @Test
    fun `syntax errors`() {
        assertNull(ParamValues.expressionError("1 + 2"))
        assertNotNull(ParamValues.expressionError("1 +"))
        assertNull(ParamValues.templateError("a {b} c"))
        assertNotNull(ParamValues.templateError("a {b"))
    }

    @Test
    fun `durations`() {
        assertEquals(Triple(1L, 2L, 3.5), ParamValues.durationParts(3723.5))
        assertEquals(3723.5, ParamValues.durationSeconds("1", "2", "3.5"))
        assertEquals(60.0, ParamValues.durationSeconds("", "1", ""))
        assertNull(ParamValues.durationSeconds("x", "0", "0"))
        assertNull(ParamValues.durationSeconds("0", "-1", "0"))
    }

    @Test
    fun `number formatting`() {
        assertEquals("3", ParamValues.formatNumber(3.0))
        assertEquals("2.5", ParamValues.formatNumber(2.5))
    }

    @Test
    fun `suggestions and completion`() {
        val vars = listOf("count", "counter", "name")
        assertEquals(listOf("count", "counter"), ParamValues.suggestions("x + co", vars))
        assertEquals(listOf("counter"), ParamValues.suggestions("count", vars))
        assertEquals(emptyList<String>(), ParamValues.suggestions("x + ", vars))
        assertEquals("x + counter", ParamValues.complete("x + co", "counter"))
    }
}
