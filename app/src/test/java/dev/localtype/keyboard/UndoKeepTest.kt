package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoKeepTest {
    @Test
    fun `a key that changes the restored word takes its protection away`() {
        val keep = UndoKeep()
        keep.undone("pist", added = true)
        assertEquals("pist", keep.next(UndoKeep.changesWord(backspace = true, text = null)))
        keep.undone("pist", added = true)
        assertEquals("pist", keep.next(UndoKeep.changesWord(backspace = false, text = "s")))
    }

    @Test
    fun `a word left as typed stays protected`() {
        val keep = UndoKeep()
        for (key in listOf(" ", ".", ",", "?", "\n", "1")) {
            keep.undone("dunno", added = true)
            assertNull(key, keep.next(UndoKeep.changesWord(backspace = false, text = key)))
        }
        // Space, Enter and Shift are not text keys.
        keep.undone("dunno", added = true)
        assertNull(keep.next(UndoKeep.changesWord(backspace = false, text = null)))
    }

    @Test
    fun `only the very next key decides and only for a protection the undo added`() {
        val keep = UndoKeep()
        keep.undone("pist", added = true)
        assertNull(keep.next(changesWord = false))
        assertNull(keep.next(changesWord = true))
        // Already protected before the undo (a word kept on purpose earlier): never taken away.
        keep.undone("localtype", added = false)
        assertNull(keep.next(changesWord = true))
        // The caret or the field moved on first.
        keep.undone("pist", added = true)
        keep.reset()
        assertNull(keep.next(changesWord = true))
    }

    @Test
    fun `letters apostrophes and hyphens continue a word and other keys end it`() {
        for (text in listOf("a", "é", "'", "’", "-")) assertTrue(text, UndoKeep.changesWord(false, text))
        for (text in listOf(" ", ".", "!", "3", "", "@")) assertFalse(text, UndoKeep.changesWord(false, text))
        assertTrue(UndoKeep.changesWord(true, null))
        assertFalse(UndoKeep.changesWord(false, null))
        // Persian's non-joiner continues a word there and nowhere else.
        assertTrue(UndoKeep.changesWord(false, "\u200C", LanguageProfile.PERSIAN.marks))
        assertFalse(UndoKeep.changesWord(false, "\u200C"))
    }
}
