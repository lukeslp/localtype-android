package dev.localtype.keyboard

/** Replaces only the requested range, preserving later text. A command is never retried. */
object EditorRangeTransaction {
    data class SelectionRead(val start: Int, val end: Int, val selected: String?)
    fun apply(
        edit: RecentWordCorrection.RangeEdit, initial: VerifiedWordTransaction.Snapshot,
        direct: Boolean, read: () -> VerifiedWordTransaction.Snapshot?,
        range: (Int, Int, String, Int) -> Boolean,
        select: (Int, Int) -> Boolean, selected: () -> SelectionRead?, commit: (String, Int) -> Boolean,
    ): Boolean {
        if (!initial.selection.collapsed || edit.start < 0 || edit.end < edit.start || edit.end > initial.selection.end) return false
        val offset = initial.selection.end - initial.before.length
        if (edit.start < offset) return false
        val from = edit.start - offset
        val to = edit.end - offset
        val original = initial.before.substring(from, to)
        if (original.isEmpty() || original.first().isLowSurrogate() || original.last().isHighSurrogate()) return false
        val cursorPosition = initial.selection.end - edit.end + 1
        val sent = if (direct) range(edit.start, edit.end, edit.text, cursorPosition) else {
            // Explicit Apply/Undo may use the older selection API, only after verifying the exact
            // selected word. Automatic late edits never use this compatibility path.
            if (!select(edit.start, edit.end)) return false
            val selection = selected()
            if (selection == null || selection.start != edit.start || selection.end != edit.end || selection.selected != original) {
                if (selection == null || selection.start == edit.start && selection.end == edit.end ||
                    selection.start == initial.selection.start && selection.end == initial.selection.end) {
                    select(initial.selection.start, initial.selection.end)
                }
                return false
            }
            commit(edit.text, cursorPosition)
        }
        val result = read()
        if (!direct && result?.selection == EditorEditState.Selection(edit.start, edit.end) && result.selected == original) {
            // Moving the selection can expose more text on the left and clip the end on the right.
            val left = initial.before.substring(0, from)
            val right = initial.before.substring(to) + initial.after
            val sameLeft = if (initial.beforeComplete && result.beforeComplete) result.before == left else result.before.endsWith(left)
            val sameRight = if (initial.afterComplete && result.afterComplete) result.after == right
                else result.after.length >= initial.after.length && result.after.startsWith(right.take(result.after.length))
            if (sameLeft && sameRight) select(initial.selection.start, initial.selection.end)
        }
        if (!sent || result == null) return false
        val expected = initial.before.substring(0, from) + edit.text + initial.before.substring(to)
        return result.selection == EditorEditState.Selection(edit.caret, edit.caret) &&
            result.before.length >= minOf(expected.length, initial.before.length) &&
            (if (initial.beforeComplete && result.beforeComplete) result.before == expected else result.before.endsWith(expected.takeLast(result.before.length))) &&
            result.after == initial.after
    }
}
