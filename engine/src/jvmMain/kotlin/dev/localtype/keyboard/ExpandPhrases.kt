package dev.localtype.keyboard

/**
 * Expand's phrase store: sentences the person picked from Expand and kept, looked up by their initials and offered
 * alongside fresh results, first after two keeps. It is `model/expand/chime_search.py`'s `PhraseMemory` with the
 * keyboard's rules around it. Pure and main thread only; the [Store] does the writing.
 *
 * As in Python: a map from canonical initials ([key]) to a short ranked list, at most [perKey] phrases under one key
 * and [total] overall. An entry holds the phrase, how many times it was confirmed (stopping at [MAX_USES]) and when it
 * was last confirmed, as a counter that only orders entries and is no time or date. Rank is uses, then recency. When
 * a list or the store is full the lowest-ranked entry goes, which can be the new one. Showing a phrase earns nothing;
 * only [confirm] does. Two phrases are the same when their words and numbers are ([normalized]), whatever their
 * capitals and punctuation, and the first one's writing is kept.
 *
 * The keyboard's own rules:
 *
 * - **What is stored is a template, never a name** ([template]). Every word that could be a name is an open slot,
 *   written as its capital and "___": a slot the search left open, a word typed the way a name is, a word on the
 *   names list, and any word Chime does not have (the search could not have written it, so it was typed in full and
 *   may be a name). What is left is Chime's own words and short numbers. A phrase with more than
 *   [MAX_DIGITS] digits (a phone number, a code) is not remembered at all.
 * - **Lookup reads the typed form the way the search does** ([lookup]): a lowercase initial is a word or a slot left
 *   open, a capital initial is only a slot, a name spelled out fills a slot with the same first letter, a spelled
 *   word is that word, a number is itself. Python looks up one key, so only plain initials find a phrase there; here
 *   every phrase is tried, so "wdy want tg" finds what "wdywtg" stored. Every phrase offered is also a legal reading
 *   by [ExpandGrammar.matches], as the search's sentences are.
 */
class ExpandPhrases(private val store: Store, private val perKey: Int = PER_KEY, private val total: Int = TOTAL) {
    /** Where the list persists. [load] runs once, off the main thread; [save] gets the whole list after every change. */
    interface Store {
        fun load(): List<Entry>
        fun save(entries: List<Entry>)
    }

    /** [phrase] is a template ([template]); [uses] how many times it was confirmed; [last] orders entries, newest largest. */
    data class Entry(val phrase: String, val uses: Int, val last: Long)

    /**
     * A remembered phrase that fits what was typed: [display] is what the strip shows (an open slot as "S___"),
     * [inserted] what a tap puts in the field (the slot as its capital), and [phrase] the stored template.
     */
    class Remembered(val display: String, val inserted: String, val phrase: String, val uses: Int, val slots: Int)

    private class Item(val phrase: String, var uses: Int, var last: Long) {
        val units: List<Part> = unitsOf(phrase)
        val normalized: String = ExpandGrammar.normalizedForm(phrase)
    }

    private val byKey = LinkedHashMap<String, MutableList<Item>>()
    // A pending tap or a visible row must not revive a sentence forgotten in settings.
    var revision = 0L
        private set
    private var count = 0
    private var tick = 0L

    init {
        require(perKey > 0 && total > 0)
        // A damaged or hand-edited file loses its bad lines, its duplicates and its overflow here.
        for (entry in store.load().sortedBy { it.last }) {
            if (entry.uses < 1 || entry.last < 0) continue
            add(entry.phrase, entry.uses.coerceAtMost(MAX_USES), entry.last)
            tick = maxOf(tick, entry.last)
        }
    }

    /** Called after every change, including a forget in settings while the keyboard is open. */
    var onChange: (() -> Unit)? = null

    val size: Int get() = count

    /** Every phrase held, most used first, then most recent: what settings lists. */
    val entries: List<Entry> get() = byKey.values.flatten().sortedWith(RANK).map { Entry(it.phrase, it.uses, it.last) }

    /**
     * The person picked [phrase] (a template) and kept it. Python's `confirm`: one more use for a phrase already held,
     * or a new entry, after which the lowest-ranked entry of a full list, and of a full store, goes. False when the
     * phrase is invalid or was evicted immediately.
     */
    fun confirm(phrase: String): Boolean {
        if (!valid(phrase)) return false
        tick++
        if (!add(phrase, 1, tick)) return false
        changed()
        return true
    }

    private fun add(phrase: String, uses: Int, last: Long): Boolean {
        val key = key(phrase) ?: return false
        if (!valid(phrase)) return false
        val list = byKey.getOrPut(key) { ArrayList() }
        val item = Item(phrase, uses, last)
        val known = list.firstOrNull { it.normalized == item.normalized }
        if (known != null) {
            known.uses = (known.uses + uses).coerceAtMost(MAX_USES)
            known.last = last
            return true
        }
        list.add(item)
        count++
        if (list.size > perKey) {
            list.remove(list.minWith(EVICTION))
            count--
        }
        while (count > total) {
            val worst = byKey.values.flatten().minWith(EVICTION)
            byKey.values.first { worst in it }.remove(worst)
            count--
        }
        if (list.isEmpty()) byKey.remove(key)
        // A new one-use entry can be evicted immediately by higher-ranked entries.
        return item in list
    }

    /**
     * The remembered phrases [form] can stand for, best first, at most [SHOWN]. [form] is the search form
     * ([ExpandRequest.searchForm]: capitals the keyboard typed itself already lowercase). With [sentenceStart] the
     * first word gets its capital, as the search's sentences do.
     */
    fun lookup(
        form: String, sentenceStart: Boolean, literals: Set<String> = emptySet(),
        allowed: (String) -> Boolean = { true },
    ): List<Remembered> {
        if (count == 0 || form.length > MAX_FORM_CHARS) return emptyList()
        val chunks = chunksOf(form, literals)
        if (chunks.isEmpty()) return emptyList()
        val found = ArrayList<Remembered>()
        // One lowercase run is either initials or one spelled word. Mixed forms can have several alignments.
        val candidates = if (form.length > 1 && form.all { it in 'a'..'z' }) {
            byKey[form].orEmpty() + byKey[form.take(1)].orEmpty().filter { it.units.size == 1 }
        } else byKey.values.flatten()
        for (item in candidates.sortedWith(RANK)) {
            val fills = arrayOfNulls<String>(item.units.size)
            if (!align(chunks, 0, item.units, 0, fills)) continue
            val remembered = render(item, fills, sentenceStart)
            // Never a sentence that is not a reading of what was typed, by the same rule the search's sentences pass.
            if (!ExpandGrammar.matches(form, remembered.inserted) || !allowed(remembered.inserted)) continue
            if (found.any { normalized(it.inserted) == normalized(remembered.inserted) }) continue
            found.add(remembered)
            if (found.size == SHOWN) break
        }
        return found
    }

    /** Forgets one phrase, by its template as [entries] gives it. */
    fun remove(phrase: String) {
        for ((key, list) in byKey) {
            if (!list.removeAll { it.phrase == phrase }) continue
            count = byKey.values.sumOf { it.size }
            if (list.isEmpty()) byKey.remove(key)
            return changed()
        }
    }

    /** Forgets them all. */
    fun clear() {
        if (count == 0) return
        byKey.clear()
        count = 0
        changed()
    }

    private fun changed() {
        revision++
        store.save(byKey.values.flatten().map { Entry(it.phrase, it.uses, it.last) })
        onChange?.invoke()
    }

    private enum class Kind { WORD, NUMBER, SLOT }

    /** One unit of a template: [start] until [end] in the phrase, a slot's "___" included. */
    private class Part(val kind: Kind, val start: Int, val end: Int, val text: String) {
        val initial: Int = if (kind == Kind.NUMBER) -1 else ExpandGrammar.initial(text)
        val spelled: String = if (kind == Kind.WORD) ExpandGrammar.spelledKey(text) else ""
    }

    /** One chunk of the typed form, read as [InitialsSearch] reads it. */
    private class Chunk(
        /** A chunk typed the way a name is ("Sam"): that name, and nothing else. */
        val name: String?,
        /** A chunk of letters alone may be one whole word: its spelling, folded, without apostrophes. */
        val whole: String?,
        val steps: List<Step>,
        val literal: String? = null,
    )

    /** One typed letter (a capital is a name slot) or one number. */
    private class Step(val initial: Int, val capital: Boolean, val number: String?)

    private fun align(chunks: List<Chunk>, ci: Int, units: List<Part>, ui: Int, fills: Array<String?>): Boolean {
        if (ci == chunks.size) return ui == units.size
        val chunk = chunks[ci]
        val unit = units.getOrNull(ui) ?: return false
        if (chunk.name != null) {
            if (unit.kind != Kind.SLOT || unit.initial != ExpandGrammar.initial(chunk.name)) return false
            fills[ui] = chunk.name
            if (align(chunks, ci + 1, units, ui + 1, fills)) return true
            fills[ui] = null
            return false
        }
        if (chunk.whole != null && unit.kind == Kind.WORD && unit.spelled == chunk.whole &&
            (chunk.literal == null || unit.text.lowercase() == chunk.literal.lowercase())) {
            // A remembered spelling must not override an explicitly typed one.
            fills[ui] = chunk.literal
            if (align(chunks, ci + 1, units, ui + 1, fills)) return true
            fills[ui] = null
        }
        if (chunk.literal != null) return false
        var at = ui
        for (step in chunk.steps) {
            val next = units.getOrNull(at) ?: return false
            val fits = when {
                step.number != null -> next.kind == Kind.NUMBER && next.text == step.number
                step.capital -> next.kind == Kind.SLOT && next.initial == step.initial
                else -> next.kind != Kind.NUMBER && next.initial == step.initial
            }
            if (!fits) return false
            at++
        }
        return align(chunks, ci + 1, units, at, fills)
    }

    private fun render(item: Item, fills: Array<String?>, sentenceStart: Boolean): Remembered {
        val display = StringBuilder()
        val inserted = StringBuilder()
        var from = 0
        var open = 0
        for ((index, unit) in item.units.withIndex()) {
            val gap = item.phrase.substring(from, unit.start)
            display.append(gap)
            inserted.append(gap)
            from = unit.end
            val fill = fills[index]
            var shown = fill ?: item.phrase.substring(unit.start, unit.end)
            var put = fill ?: unit.text
            if (unit.kind == Kind.SLOT && fill == null) open++
            if (index == 0 && sentenceStart && unit.kind != Kind.NUMBER) {
                shown = capitalized(shown)
                put = capitalized(put)
            }
            display.append(shown)
            inserted.append(put)
        }
        val tail = item.phrase.substring(from)
        return Remembered(display.append(tail).toString(), inserted.append(tail).toString(), item.phrase, item.uses, open)
    }

    companion object {
        /** Phrases under one key, at most. */
        const val PER_KEY = 4

        /** Phrases in all, at most. */
        const val TOTAL = 512

        /** Uses stop counting here, as in Python. */
        const val MAX_USES = 255

        /** Remembered phrases that lead Expand's sentences, at most: Python's `show`. */
        const val SHOWN = 3

        /** Maximum digits across a remembered phrase, including split numbers. */
        const val MAX_DIGITS = 4

        /** A phrase's length at most, in characters and in units: a short form has at most 24 letters and numbers. */
        const val MAX_CHARS = 200
        const val MAX_UNITS = 32

        private const val MAX_FORM_CHARS = 1_000
        private const val SLOT_MARK = "___"

        /** Most confirmed first, then most recent, then by text so the order never depends on the file's. */
        private val RANK = compareByDescending<Item> { it.uses }.thenByDescending { it.last }.thenBy { it.phrase }

        /** The one that goes: least confirmed, then confirmed longest ago. */
        private val EVICTION = compareBy<Item> { it.uses }.thenBy { it.last }.thenByDescending { it.phrase }

        /**
         * Python's `PhraseMemory.key`: the phrase's initials, folded, without spaces. A word gives its first letter, a
         * number itself, a slot its capital's letter. Null for text with no units.
         */
        fun key(phrase: String): String? {
            val key = StringBuilder()
            for (unit in ExpandGrammar.units(phrase)) {
                if (!unit.word) { key.append(unit.text); continue }
                val initial = ExpandGrammar.initial(unit.text)
                if (initial < 0) return null
                key.appendCodePoint(initial)
            }
            return key.toString().ifEmpty { null }
        }

        /** How two phrases compare: their words in lowercase and their numbers, so capitals and punctuation do not count. */
        fun normalized(phrase: String): String = ExpandGrammar.normalizedForm(phrase)

        /**
         * Whether [phrase] is a template this store holds: what [template] writes, and nothing a hand-edited file
         * could use to put other text in the strip. Letters, digits, single spaces, apostrophes, hyphens, a number's
         * separators, a sentence's end mark and the slot mark; at least one word that is not a slot; at most four digits across the sentence.
         */
        fun valid(phrase: String): Boolean {
            if (phrase.isEmpty() || phrase.length > MAX_CHARS || phrase != phrase.trim() || "  " in phrase) return false
            if (ExpandGrammar.unitText(phrase) != phrase) return false
            var i = 0
            while (i < phrase.length) {
                val cp = phrase.codePointAt(i)
                val type = Character.getType(cp)
                val ok = Character.isLetterOrDigit(cp) || type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() || (cp < 128 && cp.toChar() in " '-.,:/?!_") || cp == '…'.code
                if (!ok) return false
                i += Character.charCount(cp)
            }
            val units = unitsOf(phrase)
            if (units.isEmpty() || units.size > MAX_UNITS || units.none { it.kind == Kind.WORD }) return false
            // A code or phone number may be split by spaces or hyphens. Count Unicode digits across the template.
            if (phrase.codePoints().filter { Character.isDigit(it) }.count() > MAX_DIGITS) return false
            if (units.any { it.kind != Kind.NUMBER && it.initial < 0 }) return false
            // The slot mark only ever stands right after a slot's letter.
            return phrase.replace(SLOT_MARK, "").none { it == '_' } && SLOT_MARK.toRegex().findAll(phrase).count() == units.count { it.kind == Kind.SLOT }
        }

        /**
         * The template to remember for one of the search's sentences, or null when it is not remembered. [plain] is
         * [InitialsSearch.Result.plain] and [form] the form that was searched. A word becomes an open slot (its
         * capital and "___") when it could be a name: it is already a slot; it was typed the way a name is in [form]
         * ("Sam"); it is on the names list ([listed], asked in lowercase); or Chime does not have it ([known], asked in
         * lowercase), so the person typed it in full and nobody can say it is not a name. Not remembered: a sentence
         * with more than [MAX_DIGITS] digits, and one with no word left that is not a slot.
         */
        fun template(plain: String, form: String, listed: (String) -> Boolean, known: (String) -> Boolean): String? {
            val text = ExpandGrammar.unitText(plain)
            val names = ExpandGrammar.SPACE.split(form).map { it.removePrefix("=") }
                .filter { it.isNotEmpty() && InitialsSearch.typedAsName(it) }.toSet()
            val out = StringBuilder()
            var from = 0
            for ((range, word) in ExpandGrammar.unitSpans(text)) {
                out.append(text, from, range.first)
                from = range.last + 1
                val unit = text.substring(range.first, from)
                if (!word || text.startsWith(SLOT_MARK, from)) { out.append(unit); continue }
                val lower = unit.lowercase()
                if (unit in names || listed(lower) || !known(lower)) {
                    val first = unit.codePointAt(0)
                    if (!Character.isLetter(first)) return null
                    out.append(String(Character.toChars(first)).uppercase()).append(SLOT_MARK)
                } else out.append(unit)
            }
            out.append(text, from, text.length)
            return out.toString().takeIf(::valid)
        }

        private fun unitsOf(phrase: String): List<Part> = ExpandGrammar.unitSpans(phrase).map { (range, word) ->
            val end = range.last + 1
            val text = phrase.substring(range.first, end)
            when {
                !word -> Part(Kind.NUMBER, range.first, end, text)
                phrase.startsWith(SLOT_MARK, end) -> Part(Kind.SLOT, range.first, end + SLOT_MARK.length, text)
                else -> Part(Kind.WORD, range.first, end, text)
            }
        }

        /** The typed form's chunks, split and folded as [InitialsSearch] does. */
        private fun chunksOf(form: String, literals: Set<String>): List<Chunk> =
            ExpandGrammar.SPACE.split(form).filter { it.isNotEmpty() }.mapIndexedNotNull { index, part ->
                val pieces = ExpandGrammar.SPACE.split(ExpandGrammar.fold(part)).asSequence()
                    .map { sub -> ExpandGrammar.PIECE.findAll(sub).map { it.value }.toList() }
                    .firstOrNull { it.isNotEmpty() } ?: return@mapIndexedNotNull null
                val single = pieces.size == 1 && !ExpandGrammar.digitFirst(pieces[0])
                if (single && InitialsSearch.typedAsName(part)) return@mapIndexedNotNull Chunk(part, null, emptyList())
                // A capital typed as an initial is a name slot, when the typed letters line up with the folded ones.
                val typed = part.codePoints().filter { Character.isLetter(it) }.toArray()
                val steps = ArrayList<Step>()
                for (piece in pieces) {
                    if (ExpandGrammar.digitFirst(piece)) { steps.add(Step(-1, false, piece)); continue }
                    val letters = piece.replace("'", "").replace("-", "")
                    var i = 0
                    while (i < letters.length) {
                        val cp = letters.codePointAt(i)
                        steps.add(Step(cp, false, null))
                        i += Character.charCount(cp)
                    }
                }
                val letters = steps.count { it.number == null }
                val marked = if (typed.size != letters) steps else {
                    var at = 0
                    steps.map { if (it.number != null) it else Step(it.initial, Character.isUpperCase(typed[at++]), null) }
                }
                Chunk(null, if (single) pieces[0].replace("'", "") else null, marked,
                    literal = when {
                        InitialsSearch.markedWord(part) -> part.drop(1)
                        part in literals && (part.length > 1 || index == 0) -> ExpandGrammar.straightQuotes(part)
                        else -> null
                    })
            }

        private fun capitalized(word: String): String {
            if (word.isEmpty()) return word
            val first = word.codePointAt(0)
            if (!Character.isLetter(first)) return word
            val size = Character.charCount(first)
            return word.substring(0, size).uppercase() + word.substring(size)
        }
    }
}

/**
 * The phrase store's file: a version line, then `uses`, `last` and the phrase on each line, separated by tabs. Pure,
 * so the file is tested without Android. A line that does not parse, or whose phrase is not a template
 * ([ExpandPhrases.valid]), is dropped; a file that is not this format reads as empty.
 */
object ExpandPhraseCodec {
    const val HEADER = "localtype-expand-phrases 1"

    fun encode(entries: List<ExpandPhrases.Entry>): String = buildString {
        append(HEADER).append('\n')
        for (entry in entries) append(entry.uses).append('\t').append(entry.last).append('\t').append(entry.phrase).append('\n')
    }

    fun decode(file: String): List<ExpandPhrases.Entry> {
        val lines = file.split('\n').map { it.removeSuffix("\r") }
        if (lines.first() != HEADER) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            val fields = line.split('\t')
            if (fields.size != 3) return@mapNotNull null
            val uses = fields[0].toIntOrNull() ?: return@mapNotNull null
            val last = fields[1].toLongOrNull() ?: return@mapNotNull null
            if (uses < 1 || last < 0 || !ExpandPhrases.valid(fields[2])) return@mapNotNull null
            ExpandPhrases.Entry(fields[2], uses, last)
        }
    }
}
