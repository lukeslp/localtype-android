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
    /**
     * What the search reads: [typed], with a capital the keyboard types on its own made lowercase ([searchForm]). The
     * names list is not known here (it loads with the search), so a first name that starts the sentence is lowercase
     * too; [shortWith] is the form the search is given.
     */
    val short: String,
    /** [run] as the person typed it: each word autocorrect changed since ([Typed]) put back. */
    val typed: String,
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
     * A word autocorrect changed as it was typed: [shown] stands at field offset [start] in place of what was [typed].
     * Typing a short form with spaces ("tysm W") lets a space correct "tysm" to "them"; the search reads the letters
     * as typed, and a tap still replaces the run as it stands in the field. [ExpandCorrections] keeps these for as long
     * as the corrected word stands untouched before the caret.
     */
    class Typed(val start: Int, val shown: String, val typed: String)

    /**
     * [short] once the names list is known ([listed] answers for a lowercase word): a listed first name that starts
     * the sentence, with more chunks after it, keeps its capital and is read as that name ([searchForm]).
     */
    fun shortWith(listed: (String) -> Boolean): String = searchForm(typed, sentenceStart, listed)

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

    /**
     * [choose], for a run whose first chunk was kept as a listed name ([shortWith]): [found] is the name reading's
     * sentences and [alternative] the initials reading's ([short], searched as well). The keyboard typed that capital
     * itself, so it cannot know which was meant: the first two places stay the name reading's, and the third goes to
     * the initials reading's best sentence that is not already there. With no [alternative] this is [choose].
     */
    fun choose(found: List<InitialsSearch.Result>, alternative: List<InitialsSearch.Result>, excluded: (String) -> Boolean): List<InitialsSearch.Result> {
        val named = choose(found, excluded)
        val lead = named.take(ALTERNATIVE_PLACE)
        val other = choose(alternative, excluded).firstOrNull { o -> lead.none { it.inserted == o.inserted } } ?: return named
        return lead + other + named.drop(ALTERNATIVE_PLACE).filter { it.inserted != other.inserted }
    }

    /**
     * After two keeps the best match leads. Until then keep a fresh choice first. Give other fresh results priority, then
     * fill empty places with the other matches. A repeated suggestion keeps its stored spelling and template.
     */
    fun shown(
        found: List<InitialsSearch.Result>, alternative: List<InitialsSearch.Result>, templates: Map<String, String>,
        remembered: List<ExpandPhrases.Remembered>, excluded: (String) -> Boolean,
    ): List<Choice> {
        val fresh = choose(found, alternative, excluded).map { Choice(it, templates[it.text]) }
        val eligible = remembered.filter { allows(it.inserted, excluded) }.take(ExpandPhrases.SHOWN)
        if (eligible.isEmpty()) return fresh
        val saved = eligible.map { Choice(sentence(it), it.phrase) }
        fun key(choice: Choice) = ExpandPhrases.normalized(choice.result.inserted)
        val byWords = saved.associateBy(::key)
        val choices = fresh.map { byWords[key(it)] ?: it }.toMutableList()
        val lead = if (eligible.first().uses >= 2 || fresh.isEmpty()) 0 else 1
        choices.add(lead, saved.first())
        choices.addAll(saved.drop(1))
        return choices.distinctBy(::key)
    }

    /** A separate, explicit retry. Only the sentence is inserted, and it never earns a phrase-memory entry. */
    fun retryChoices(found: List<InitialsSearch.Result>, excluded: (String) -> Boolean): List<Choice> {
        if (run != typed || short.length !in 3..10 || short.any { it !in 'a'..'z' }) return emptyList()
        return choose(found, excluded).mapNotNull { result ->
            val key = ExpandPhrases.key(result.inserted) ?: return@mapNotNull null
            if (!InitialsSearch.oneChange(short, key)) return@mapNotNull null
            val i = short.indices.first { short[it] != key[it] }
            Choice(result, null, Change(i + 1, short[i], key[i]))
        }
    }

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

    /** Only the tap's text (also held for Undo) and caret are needed, never the surrounding message. */
    class Pending(
        val phrase: String, private val generation: Long, private val revision: Long,
        private val caret: Int, private val committed: String,
    ) {
        fun kept(field: Long, store: Long?, read: () -> VerifiedWordTransaction.Snapshot?): Boolean {
            if (field != generation || store != revision) return false
            val live = read() ?: return false
            return live.selection.collapsed && live.selection.start == caret && live.before.endsWith(committed)
        }
    }

    fun pending(phrase: String, revision: Long, committed: String): Pending =
        Pending(phrase, generation, revision, snapshot.selection.start - replaced.length + committed.length, committed)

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
            generation: Long, snapshot: VerifiedWordTransaction.Snapshot?, corrected: List<Typed> = emptyList(),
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
            // Each chunk as the person typed it: a word autocorrect changed is put back before anything is counted, so
            // the limits are on what the search will read, not on what the field shows.
            val asTyped = chunks.map { asTyped(before, it, receipt.selection.end - before.length, corrected) }
            var first = 0
            while (first < chunks.size - 1 &&
                (chunks.size - first > MAX_CHUNKS || (first until chunks.size).sumOf { steps(asTyped[it]) } > MAX_STEPS)) first++
            // A marker needs another chunk. Never strip a leading '=' from a standalone expression.
            if (first == chunks.lastIndex && asTyped[first].startsWith('=')) return Capture.Nothing
            val start = chunks[first].first
            val run = before.substring(start, end)
            val typed = buildString {
                for (i in first until chunks.size) {
                    if (i > first) append(before, chunks[i - 1].last + 1, chunks[i].first)
                    append(asTyped[i])
                }
            }
            if (steps(typed) > MAX_STEPS) return Capture.TooLong
            if (steps(typed) == 0) return Capture.Nothing
            val preceding = before.substring(0, start)
            val sentenceStart = sentenceStart(preceding)
            val paragraph = preceding.substringAfterLast('\n').trim()
            return Capture.Found(ExpandRequest(generation, receipt, run, trailing, searchForm(typed, sentenceStart), typed,
                paragraph.takeLast(CONTEXT_CHARS), sentenceStart))
        }

        /**
         * The chunk at [range] of [before] as it was typed: the typed word of a correction whose text is exactly that
         * chunk, at exactly that place, or the chunk as it stands. [base] is the field offset of [before]'s first
         * character. A correction replaced one typed word, so one that is not a whole chunk is never used.
         */
        private fun asTyped(before: String, range: IntRange, base: Int, corrected: List<Typed>): String {
            val chunk = before.substring(range.first, range.last + 1)
            val fix = corrected.firstOrNull {
                it.start - base == range.first && it.shown == chunk && it.typed.isNotBlank() && it.typed.none { c -> c.isWhitespace() }
            }
            return fix?.typed ?: chunk
        }

        /**
         * The run as the search should read it. A capital is a name to fill in, but the keyboard types two capitals on
         * its own: the first letter of a sentence, and a lone "i" ("I", "I'm"). Those are made lowercase, so they are
         * read as initials. A first chunk in capitals ("OK") is left as typed.
         *
         * One first chunk keeps its capital: a listed first name ([listed], asked with the chunk in lowercase) with
         * more chunks after it. "Sam ty" at the start of a sentence is Sam and two initials, not s, a, m; "Sam" alone,
         * or a first chunk that is no listed name ("Tysm W"), is read as before. So is a first chunk of two letters
         * ("Ty W": the list has Ty, and "ty" is far more often "thank you") and one starting with "I" ("Ian ty": the
         * search keeps both readings of an I chunk, and the open I would win), which stay initials as they were. So
         * does a chunk with an apostrophe or a hyphen ("Sam's ty": the list has "sam's", but the search reads only a
         * chunk of plain letters as one name).
         */
        fun searchForm(run: String, sentenceStart: Boolean, listed: (String) -> Boolean = { false }): String {
            val parts = run.split(' ')
            val chunks = parts.count { it.isNotEmpty() }
            return parts.mapIndexed { index, part ->
                when {
                    part == "I" || LONE_I.matches(part) -> "i" + part.substring(1)
                    index == 0 && sentenceStart && part.isNotEmpty() && part[0].isUpperCase() &&
                        part.drop(1).none { it.isUpperCase() } ->
                        if (chunks > 1 && part.length >= NAME_MIN && part[0] != 'I' && part.all { it.isLetter() } &&
                            listed(part.lowercase())) part
                        else part[0].lowercaseChar() + part.substring(1)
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
                // Include the marker in the edit receipt, never an equals sign inside an equation.
                if (pos > 0 && text[pos - 1] == '=' && (pos == 1 || text[pos - 2] == ' ') &&
                    InitialsSearch.markedWord(text.substring(pos - 1, chunkEnd))) pos--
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

        /** Letters a first chunk needs to be kept as a listed name at the start of a sentence ([searchForm]). */
        const val NAME_MIN = 3

        /** Where the initials reading's sentence goes when a first chunk was kept as a name: third, after two of the name's. */
        const val ALTERNATIVE_PLACE = 2

        /**
         * What [search] found: [found] is null when the time ran out or the search was cancelled. [form] is the form
         * that was searched, made with the names list, which the phrase store is looked up with; [templates] gives,
         * for a sentence's [InitialsSearch.Result.text], what the phrase store would remember for it
         * ([ExpandPhrases.template]), made here because the names list and Chime's words are only known on the worker.
         */
        class Searched(val found: List<InitialsSearch.Result>?, val alternative: List<InitialsSearch.Result>,
            val form: String = "", val templates: Map<String, String> = emptyMap())

        /** One sentence in the row: [remember] is the template the phrase store keeps if it is tapped and kept, if any. */
        class Change(val position: Int, val from: Char, val to: Char)
        class Choice(val result: InitialsSearch.Result, val remember: String?, val change: Change? = null)

        /** A remembered phrase as a sentence for the row. */
        private fun sentence(remembered: ExpandPhrases.Remembered) = InitialsSearch.Result(remembered.display, 0.0, remembered.display,
            remembered.inserted, remembered.slots, plain = remembered.phrase)

        /**
         * The worker's search for the run [typed] ([ExpandRequest.typed]): the form is made here, with [index]'s names
         * list ([searchForm]), and searched for [n] sentences. When the list keeps a first chunk as a name, the initials
         * reading is searched too, before the same [deadlineNanos]; if that second search runs out of time, the first
         * one's sentences stand alone. [choose] puts the two together.
         */
        fun search(
            index: InitialsSearch, typed: String, sentenceStart: Boolean, context: String, n: Int, options: InitialsSearch.Options,
            deadlineNanos: Long = Long.MAX_VALUE, cancelled: () -> Boolean = { false },
        ): Searched {
            val plain = searchForm(typed, sentenceStart)
            val named = searchForm(typed, sentenceStart, index::isListedName)
            val found = index.expand(named, context, n, options, deadlineNanos, cancelled) ?: return Searched(null, emptyList(), named)
            // The keyboard typed the first capital itself, so the initials reading is searched as well, in what time is left.
            val alternative = if (named != plain) index.expand(plain, context, n, options, deadlineNanos, cancelled) else null
            val templates = HashMap<String, String>()
            // An echo expands nothing, so there is nothing to remember it for.
            fun remember(results: List<InitialsSearch.Result>, form: String) = results.filter { it.expanded }.forEach { result ->
                ExpandPhrases.template(result.plain, form, index::isListedName, index::isWord)?.let { templates.putIfAbsent(result.text, it) }
            }
            remember(found, named)
            remember(alternative.orEmpty(), plain)
            return Searched(found, alternative.orEmpty(), named, templates)
        }
    }
}
