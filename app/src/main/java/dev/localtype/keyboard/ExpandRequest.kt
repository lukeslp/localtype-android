package dev.localtype.keyboard

/**
 * Expand's request: the short form just before the caret ("wdywtg", "wdy want tg", "tysm W"), bound to one field and
 * one coherent text receipt, and the single replacement that puts a chosen sentence in its place. Pure, so the rules
 * are tested ([capture], [matches], [replacement]).
 *
 * The run is the chunks before the caret back to the start of the field, a line break or any character that is not
 * part of a short form (punctuation, an emoji, a symbol), with single or repeated spaces between chunks. A chunk holds
 * letters, digits, apostrophes and hyphens, and `. , : /` between two digits. When the run reads more than
 * [MAX_STEPS] letters and numbers or more than [MAX_CHUNKS] chunks, its first chunks are left in the field as context.
 */
class ExpandRequest private constructor(
    val generation: Long,
    val snapshot: VerifiedWordTransaction.Snapshot,
    /** The run as it stands in the field, without the spaces typed after it. */
    val run: String,
    /** Spaces typed after the run, before the caret; they stay after the sentence. */
    val trailing: String,
    /** What the search reads: [run], with a capital the keyboard types on its own made lowercase ([searchForm]). */
    val short: String,
    /** The same paragraph's text before the run, for Chime to read first. */
    val context: String,
    /** The run starts a sentence, so the sentence's first word gets a capital. */
    val sentenceStart: Boolean,
) {
    sealed interface Capture {
        class Found(val request: ExpandRequest) : Capture
        /** No letters before the caret, or no coherent read of the field. */
        data object Nothing : Capture
        /** The caret is inside a word, or text is selected. */
        data object NotAtEnd : Capture
        /** Even the last chunk alone is more than the search takes. */
        data object TooLong : Capture
        /**
         * The read can't be trusted to show the field as it is: its caret is not where the keyboard's own edits left
         * it (a read that trails the last letter, or text the app changed), or an earlier Expand edit could not be
         * verified and nothing has confirmed the caret since.
         */
        data object Stale : Capture
    }

    /**
     * A word autocorrect changed as it was typed, still undoable: [shown] stands at field offset [start] in place of
     * what was [typed]. Typing a short form with spaces ("tysm W") lets a space correct "tysm" to "them"; the search
     * reads the letters as typed, and a tap still replaces the run as it stands in the field.
     */
    class Typed(val start: Int, val shown: String, val typed: String)

    /** Still the same field, text and caret: anything else and the sentence would go in the wrong place. */
    fun matches(generation: Long, current: VerifiedWordTransaction.Snapshot?): Boolean =
        this.generation == generation && current == snapshot

    /**
     * The sentences to show from [found], best first: those with no excluded word except words the person typed in full
     * ([allowed], against the letters as typed: a word autocorrect changed counts as what was typed, not what it became),
     * then without echoes while anything that expands is left ([InitialsSearch.withoutEchoes]).
     */
    fun choose(found: List<InitialsSearch.Result>, excluded: (String) -> Boolean): List<InitialsSearch.Result> =
        InitialsSearch.withoutEchoes(found.filter { allows(it.inserted, excluded) })

    /** [allowed] for one sentence, against the letters as typed ([short]). */
    fun allows(sentence: String, excluded: (String) -> Boolean): Boolean = allowed(sentence, short, excluded)

    /**
     * [read], refusing any receipt that shows other text after the caret than this request saw. A read can trail the
     * field (a browser's last letter not yet in it); a later receipt, such as the one taken after selecting the run,
     * that shows a letter after it means the run is not what was read, and nothing may be committed.
     */
    fun sameAfter(read: () -> VerifiedWordTransaction.Snapshot?): () -> VerifiedWordTransaction.Snapshot? =
        { read()?.takeIf { it.after == snapshot.after } }

    /** What a tap replaces: the run and the spaces after it. */
    val replaced: String get() = run + trailing

    /** One edit: the run (and its spaces) out, [sentence] (and the same spaces) in, the caret after them. */
    fun replacement(sentence: String): WordEdits.Replacement = WordEdits.Replacement(replaced.length, 0, sentence + trailing)

    companion object {
        /** Characters read on each side of the caret. A run never reaches this far; context is cut to [CONTEXT_CHARS]. */
        const val LIMIT = 400

        /** Letters and numbers the search reads at most: about the phone's half-second at beam 32. */
        const val MAX_STEPS = 24

        /** Chunks the search reads at most. */
        const val MAX_CHUNKS = 10

        /** Context characters given to the model; it reads the last 62 tokens of them. */
        const val CONTEXT_CHARS = 300

        /**
         * Whether [sentence] may be shown: none of its words is excluded ([excluded]: a slur, a word the person blocked,
         * a swear word with the setting off), unless the person typed that word in full in [typed].
         */
        fun allowed(sentence: String, typed: String, excluded: (String) -> Boolean): Boolean {
            val own = words(typed).toSet()
            return words(sentence).none { it !in own && excluded(it) }
        }

        /** The words of [text], lowercase with straight apostrophes. */
        fun words(text: String): List<String> =
            WORD.findAll(text).map { it.value.replace('’', '\'').lowercase() }.toList()

        private val WORD = Regex("[\\p{L}\\p{M}]+(?:['’-][\\p{L}\\p{M}]+)*")

        /** A sentence's button is at least this wide at text size 1.0, and wider in proportion at a larger size. */
        const val CHOICE_MIN_DP = 80

        /** The ✕ that keeps what was typed. */
        const val DISMISS_DP = 48

        /**
         * How many of [found] sentences the row shows in [rowDp]: as many as leave each at least [CHOICE_MIN_DP] times
         * [fontScale] wide, from three down to one. A 411 dp phone at text size 1.0 shows three; at 360 dp, or at 1.3,
         * two, so each can be read. TalkBack reads every shown sentence whole either way.
         */
        fun shownChoices(rowDp: Int, fontScale: Float, found: Int): Int {
            var count = found.coerceAtMost(3)
            val room = rowDp - DISMISS_DP
            while (count > 1 && room / count < CHOICE_MIN_DP * fontScale.coerceAtLeast(1f)) count--
            return count
        }

        /**
         * [expected] is where the keyboard's own edits left the caret ([EditorEditState.expected]), when it knows. A read
         * whose caret is elsewhere is [Capture.Stale]. [resynced] is false after an Expand edit that could not be
         * verified, until the keyboard knows the caret again: until then nothing read can be trusted either.
         */
        fun capture(
            generation: Long, snapshot: VerifiedWordTransaction.Snapshot?, corrected: Typed? = null,
            expected: EditorEditState.Selection? = null, resynced: Boolean = true,
        ): Capture {
            val receipt = snapshot ?: return Capture.Nothing
            if (!receipt.selection.collapsed) return Capture.NotAtEnd
            if (expected == null && !resynced) return Capture.Stale
            if (expected != null && expected != receipt.selection) return Capture.Stale
            val before = receipt.before
            // The caret inside a word: what follows would be left hanging on the sentence.
            if (receipt.after.isNotEmpty() && !receipt.after[0].isWhitespace()) {
                return if (before.isNotEmpty() && runChar(before, before.length)) Capture.NotAtEnd else Capture.Nothing
            }
            var end = before.length
            while (end > 0 && before[end - 1] == ' ') end--
            val trailing = before.substring(end)
            val chunks = chunksEndingAt(before, end)
            if (chunks.isEmpty()) return Capture.Nothing
            // A clipped read must show where the run starts: something other than spaces before it, and not a number's
            // separator (":30" may be the end of "7:30").
            if (!receipt.beforeComplete) {
                var boundary = chunks.first().first - 1
                while (boundary >= 0 && before[boundary] == ' ') boundary--
                if (boundary < 0 || (before[boundary] in ".,:/" && Character.isDigit(before.codePointAt(chunks.first().first)))) {
                    return Capture.Nothing
                }
            }
            var first = 0
            while (first < chunks.size - 1 &&
                (chunks.size - first > MAX_CHUNKS || chunks.drop(first).sumOf { steps(before.substring(it.first, it.last + 1)) } > MAX_STEPS)) first++
            val start = chunks[first].first
            val run = before.substring(start, end)
            if (steps(run) > MAX_STEPS) return Capture.TooLong
            if (steps(run) == 0) return Capture.Nothing
            val preceding = before.substring(0, start)
            val sentenceStart = sentenceStart(preceding)
            val paragraph = preceding.substringAfterLast('\n').trim()
            return Capture.Found(ExpandRequest(generation, receipt, run, trailing,
                searchForm(asTyped(before, start, end, receipt.selection.end - before.length, corrected), sentenceStart),
                paragraph.takeLast(CONTEXT_CHARS), sentenceStart))
        }

        /**
         * The run [start] until [end] of [before], with a corrected word inside it put back as it was typed, when the
         * correction's text is exactly there. [base] is the field offset of [before]'s first character.
         */
        private fun asTyped(before: String, start: Int, end: Int, base: Int, corrected: Typed?): String {
            val run = before.substring(start, end)
            val fix = corrected ?: return run
            val at = fix.start - base
            if (fix.shown.isEmpty() || fix.typed.isBlank() || at < start || at + fix.shown.length > end ||
                !before.startsWith(fix.shown, at)) return run
            // Only a whole chunk: the correction replaced one typed word.
            if (at > 0 && before[at - 1] != ' ' && at != start) return run
            if (at + fix.shown.length < end && before[at + fix.shown.length] != ' ') return run
            return before.substring(start, at) + fix.typed + before.substring(at + fix.shown.length, end)
        }

        /**
         * The run as the search should read it. A capital is a name to fill in, but the keyboard types two capitals on
         * its own: the first letter of a sentence, and a lone "i" ("I", "I'm"). Those are made lowercase, so they are
         * read as initials. A first chunk in capitals ("OK") is left as typed.
         */
        fun searchForm(run: String, sentenceStart: Boolean): String {
            val parts = run.split(' ')
            return parts.mapIndexed { index, part ->
                when {
                    part == "I" || LONE_I.matches(part) -> "i" + part.substring(1)
                    index == 0 && sentenceStart && part.isNotEmpty() && part[0].isUpperCase() &&
                        part.drop(1).none { it.isUpperCase() } -> part[0].lowercaseChar() + part.substring(1)
                    else -> part
                }
            }.joinToString(" ")
        }

        /** Nothing before the run but spaces, or a sentence's end: a full stop, ? ! …, a closing quote, a line break. */
        fun sentenceStart(preceding: String): Boolean {
            if (preceding.isBlank()) return true
            val trimmed = preceding.trimEnd()
            if (preceding.substring(trimmed.length).contains('\n')) return true
            val last = trimmed.trimEnd('"', '\'', '’', '”', ')', ']')
            return last.isEmpty() || last.last() in ".?!…"
        }

        /** Letters and numbers the search will read: each letter of a chunk, and each number once. */
        fun steps(run: String): Int {
            var count = 0
            var i = 0
            var inNumber = false
            while (i < run.length) {
                val cp = run.codePointAt(i)
                when {
                    Character.isDigit(cp) -> { if (!inNumber) count++; inNumber = true }
                    Character.isLetter(cp) -> { count++; inNumber = false }
                    cp == '.'.code || cp == ','.code || cp == ':'.code || cp == '/'.code -> Unit
                    else -> inNumber = false
                }
                i += Character.charCount(cp)
            }
            return count
        }

        /**
         * The chunks before [end], the last one ending there, as index ranges into [text], in order. A chunk without a
         * letter or a digit (a dash set off by spaces) is punctuation and ends the run.
         */
        private fun chunksEndingAt(text: String, end: Int): List<IntRange> {
            val chunks = ArrayList<IntRange>()
            var pos = end
            while (true) {
                val chunkEnd = pos
                while (pos > 0 && runChar(text, pos)) pos -= Character.charCount(text.codePointBefore(pos))
                if (pos == chunkEnd || steps(text.substring(pos, chunkEnd)) == 0) break
                chunks.add(0, pos until chunkEnd)
                var space = pos
                while (space > 0 && text[space - 1] == ' ') space--
                // A chunk must be set off by spaces from the one before it; anything else ends the run.
                if (space == pos || space == 0 || !runChar(text, space)) break
                pos = space
            }
            return chunks
        }

        /** The code point ending at [index] can be part of a chunk. */
        private fun runChar(text: String, index: Int): Boolean {
            val cp = text.codePointBefore(index)
            if (Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
                Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt()) return true
            if (cp.toChar() in "'’-‐‑") return true
            // . , : / only inside a number: "7:30", "1,000", "11/30", "3.5".
            if (cp.toChar() in ".,:/") {
                val next = if (index < text.length) text.codePointAt(index) else -1
                val previous = if (index >= 2) text.codePointBefore(index - 1) else -1
                return next >= 0 && Character.isDigit(next) && previous >= 0 && Character.isDigit(previous)
            }
            return false
        }

        private val LONE_I = Regex("I['’][a-z]+")
    }
}
