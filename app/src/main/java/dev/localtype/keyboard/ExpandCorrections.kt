package dev.localtype.keyboard

/**
 * The words autocorrect changed inside the run being typed, for Expand: typing a short form with spaces lets a space
 * correct "tysm" to "them", and Expand has to read the letters as typed for as long as that word stands in the run,
 * not only while the correction can be undone. Pure and in memory only; it edits nothing and changes nothing about
 * Undo, Delete or the correction row, which keep their own records.
 *
 * A correction is kept from the moment its edit is verified until something else touches its word: an edit that
 * starts at or before the word's end ([edited]), an edit the keyboard cannot place, a caret move, another field or
 * Forget learned words ([clear]). The service records one only where Expand is offered, so never in a password,
 * incognito or Private for now field, and [ExpandRequest.capture] still uses one only when its text stands in the
 * field exactly where it was put, as a whole chunk.
 */
class ExpandCorrections {
    private class Entry(val identity: RecentWordCorrection.Identity, val start: Int, val shown: String, val typed: String) {
        val end: Int get() = start + shown.length
    }

    private val entries = ArrayList<Entry>()

    val size: Int get() = entries.size

    /**
     * A verified correction: [shown] now stands at field offset [start] where [typed] was. Anything recorded at or
     * after it is gone (its text was replaced, or it belonged to another field or word list).
     */
    fun corrected(identity: RecentWordCorrection.Identity, start: Int, typed: String, shown: String) {
        entries.removeAll { it.identity != identity || it.end >= start }
        if (start < 0 || shown.isEmpty() || typed.isBlank() || typed == shown || typed.length > MAX_WORD || shown.length > MAX_WORD ||
            typed.any { it.isWhitespace() } || shown.any { it.isWhitespace() }) return
        entries.add(Entry(identity, start, shown, typed))
        while (entries.size > MAX) entries.removeAt(0)
    }

    /**
     * An edit other than a plain append, starting at field offset [from]: a correction whose word ends before it is
     * untouched, and the rest are dropped (Backspace into the word or its space, an undo, a replacement). A null
     * [from] is an edit the keyboard cannot place, which drops them all.
     */
    fun edited(from: Int?) {
        if (entries.isEmpty()) return
        if (from == null) entries.clear() else entries.removeAll { it.end >= from }
    }

    /** The caret left the run, the field changed, or learned words were forgotten. */
    fun clear() = entries.clear()

    /** The corrections made in this field with this word list, for [ExpandRequest.capture]. */
    fun typed(identity: RecentWordCorrection.Identity): List<ExpandRequest.Typed> =
        entries.filter { it.identity == identity }.map { ExpandRequest.Typed(it.start, it.shown, it.typed) }

    companion object {
        /** As many as a run has chunks. */
        const val MAX = ExpandRequest.MAX_CHUNKS

        /** Longer than any word autocorrect changes. */
        const val MAX_WORD = 64
    }
}
