package dev.localtype.keyboard

import org.junit.Assert.*
import org.junit.Test

class ExpandRestoreTest {
    private val prefix = "Thank you. 🫖 "
    private val short = "Ty  "
    private val inserted = "Thank you.  "
    private val suffix = " later"
    private val text = prefix + inserted + suffix
    private val end = prefix.length + inserted.length

    private fun snapshot(s: String, at: Int) = VerifiedWordTransaction.window(s, 0, at, at, ExpandRequest.LIMIT)!!
    private val request = (ExpandRequest.capture(9, snapshot(prefix + short + suffix, prefix.length + short.length))
        as ExpandRequest.Capture.Found).request
    private val record = ExpandRestore.capture(request, inserted, snapshot(text, end))!!

    @Test fun onlyTheAcceptedOccurrenceIsRestoredWithItsSpacesAndCase() {
        for (start in listOf(0, 10, end - 3, end, text.length)) {
            var pos = start
            var result = text
            var writes = 0
            assertTrue(record.restore({ record.generation == 9L }, { snapshot(result, pos) },
                { pos = it; true }, { edit, live ->
                    assertEquals(end, live.selection.start)
                    assertEquals(0, edit.after)
                    writes++
                    result = live.before.dropLast(edit.before) + edit.text + live.after
                    true
                }))
            assertEquals(1, writes)
            assertEquals(prefix + short + suffix, result)
        }
    }

    @Test fun changedSurroundingsUnreadableSelectionAndOtherFieldsNeverWrite() {
        val live = snapshot(text, 0)
        val invalid = listOf(null, snapshot(text.replaceFirst("Thank", "Think"), 0),
            snapshot(text.replace("later", "latex"), end), snapshot(text.replace("you.", "you!"), end),
            live.copy(beforeComplete = false), live.copy(selection = EditorEditState.Selection(1, 1)),
            VerifiedWordTransaction.window(text, 0, 0, 3, ExpandRequest.LIMIT))
        for (read in invalid) {
            assertFalse(record.restore({ true }, { read }, { error("no selection change") }, { _, _ -> error("no write") }))
        }
        assertFalse(record.restore({ false }, { error("private") }, { false }, { _, _ -> error("no write") }))
        assertNull(ExpandRestore.capture(request, inserted, null))
        assertNull(ExpandRestore.capture(request, inserted, snapshot(text + "!", end)))
        val long = "x".repeat(ExpandRequest.LIMIT) + ". ty"
        val clipped = (ExpandRequest.capture(9, snapshot(long, long.length)) as ExpandRequest.Capture.Found).request
        assertNull(ExpandRestore.capture(clipped, inserted, snapshot(text, end)))
    }

    @Test fun editorCanRefuseMoveOrChangeBetweenMoveAndWrite() {
        for (after in listOf(null, snapshot(text, 1), snapshot(text + "!", end))) {
            var moved = false
            assertFalse(record.restore({ true }, { if (moved) after else snapshot(text, 0) },
                { moved = true; true }, { _, _ -> error("no write") }))
        }
        assertFalse(record.restore({ true }, { snapshot(text, 0) }, { false }, { _, _ -> error("no write") }))
        var active = true
        assertFalse(record.restore({ active }, { check(active); snapshot(text, 0) },
            { active = false; true }, { _, _ -> error("no write") }))
        var attempts = 0
        assertFalse(record.restore({ true }, { snapshot(text, end) }, { false }, { _, _ -> attempts++; false }))
        assertEquals(1, attempts)
    }
}
