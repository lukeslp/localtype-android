package dev.localtype.keyboard

/**
 * Delete right after a correction puts the typed word back and protects it from being corrected again. That is right
 * when the word was meant. When the correction was only the wrong one, the person goes on to change the word, and
 * protecting it would protect a typo (and let it be learned the next time it is typed). So the protection an undo
 * adds waits for the next key that edits text: one that changes the word takes it away again, any other leaves it.
 * Shift and the layer keys edit nothing and are not asked. The key is taken at its word: if the editor then refuses
 * the edit, the protection is gone all the same, and the word is open to correction again.
 */
class UndoKeep {
    private var pending: String? = null

    /** An undo restored [key] (lowercase). [added] is false when it was already protected, which this never takes away. */
    fun undone(key: String, added: Boolean) {
        pending = key.takeIf { added }
    }

    /** The next key after the undo. Returns the word to stop protecting when that key [changesWord], else null. */
    fun next(changesWord: Boolean): String? {
        val word = pending
        pending = null
        return word.takeIf { changesWord }
    }

    /** The caret or the field moved on: the restored word stays protected, as before. */
    fun reset() {
        pending = null
    }

    companion object {
        /** Delete, or a character that continues a word (a language's own [marks] included), changes the word the caret stands after. */
        fun changesWord(backspace: Boolean, text: String?, marks: String = ""): Boolean =
            backspace || text?.firstOrNull()?.let { it.isLetter() || it in "'’-" || it in marks } == true
    }
}
