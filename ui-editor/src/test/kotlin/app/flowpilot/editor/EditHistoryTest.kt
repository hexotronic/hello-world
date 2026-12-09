package app.flowpilot.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditHistoryTest {
    @Test
    fun `undo and redo walk the history`() {
        val h = EditHistory(1).push(2).push(3)
        assertEquals(2, h.undo().present)
        assertEquals(1, h.undo().undo().present)
        assertEquals(3, h.undo().undo().redo().redo().present)
        assertFalse(h.canRedo)
        assertTrue(h.undo().canRedo)
    }

    @Test
    fun `a new edit clears redo`() {
        val h = EditHistory(1).push(2).undo().push(5)
        assertEquals(5, h.present)
        assertFalse(h.canRedo)
        assertEquals(listOf(1), h.past)
    }

    @Test
    fun `identical state and empty undo are ignored`() {
        val h = EditHistory(1)
        assertSame(h, h.push(1))
        assertSame(h, h.undo())
        assertSame(h, h.redo())
    }

    @Test
    fun `history is limited`() {
        var h = EditHistory(0, limit = 3)
        for (i in 1..10) h = h.push(i)
        assertEquals(listOf(7, 8, 9), h.past)
    }

    @Test
    fun `replace keeps the history`() {
        val h = EditHistory(1).push(2).replace(20)
        assertEquals(20, h.present)
        assertEquals(1, h.undo().present)
    }
}
