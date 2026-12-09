package app.flowpilot.expression

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class VariableRenamerTest {
    @Test
    fun `renames only the variable`() {
        assertEquals("val2 = 1 || value", VariableRenamer.inExpression("val = 1 || value", "val", "val2"))
        assertEquals("split(u, \"/\")[-1]", VariableRenamer.inExpression("split(uri, \"/\")[-1]", "uri", "u"))
        assertEquals("abs(x) + \"abs\"", VariableRenamer.inExpression("abs(x) + \"abs\"", "abs", "y"))
        assertEquals("{\"k\" as Uri: Uri2}", VariableRenamer.inExpression("{\"k\" as Uri: Uri}", "Uri", "Uri2"))
    }

    @Test
    fun `renames inside interpolations`() {
        assertEquals(
            "\"Name: {split(u, \"/\")[-1]} {n;numberFormat;#,##0}\"",
            VariableRenamer.inExpression("\"Name: {split(uri, \"/\")[-1]} {n;numberFormat;#,##0}\"", "uri", "u"),
        )
        assertEquals("content://settings/{cat} cat", VariableRenamer.inTemplate("content://settings/{categoryName} cat", "categoryName", "cat"))
        assertEquals("\\{categoryName}", VariableRenamer.inTemplate("\\{categoryName}", "categoryName", "cat"))
    }

    @Test
    fun `unlexable sources stay unchanged`() {
        // Only tokens are needed, so incomplete expressions are still renamed.
        assertEquals("b +", VariableRenamer.inExpression("a +", "a", "b"))
        assertEquals("\"open {a", VariableRenamer.inExpression("\"open {a", "a", "b"))
        assertThrows<IllegalArgumentException> { VariableRenamer.inExpression("a", "a", "1b") }
    }
}
