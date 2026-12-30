package dev.localtype.keyboard

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * Chime initials search for the Android/JVM engine: `model/expand/chime_search.py` in initials mode. The default
 * [Options] are its plain mode; the switches are the free steps its README ships ([Options.KEYBOARD]): the decoder
 * corrections ([Options.fixes]), spelled words shown as typed ([Options.asTyped]), a capital initial as a name left
 * open ([Options.nameSlots]), listed first names never guessed from a bare initial ([Options.blockNames], with the
 * [names] this index was built with) and length normalization for initials ([Options.alpha]). A separate [retry] searches one adjacent-key substitution.
 * Keyword mode stays in Python; phrase memory is [ExpandPhrases]. Reuse the index and call [expand] on a worker.
 *
 * [names] is the list [Options.blockNames] reads: lowercase first names with the possessive and s forms Chime has of
 * them ([namesOf] on the bundled [NAMES_ASSET]). Empty, nothing is blocked and the search is otherwise the same.
 */
class InitialsSearch(private val model: CifgModel, private val names: Set<String> = emptySet()) {
    /**
     * One sentence. [text] is Python's: the first word capitalized and each name slot as its typed capital and "___".
     * [display] is what a keyboard shows ([text], with the first word left as the model spells it when
     * [Options.capitalizeFirst] is off), and [inserted] what it puts in the field: [display] with each slot reduced to
     * its typed capital, for the person to finish. [slots] counts the slots. [expanded] is false for an echo: a sentence
     * in which no word came from an initial, every chunk read whole, as a number or as a name slot ("Tysm W___." for
     * "tysm W"); [spelled] marks an echo of words the person spelled out themselves ([Options.dropEchoes]).
     */
    data class Result(
        val text: String, val score: Double, val display: String = text, val inserted: String = text, val slots: Int = 0,
        val expanded: Boolean = true, val spelled: Boolean = false, val plain: String = display,
    )

    data class Options(
        val beam: Int = 32,
        /** Divide a sentence's score by its length in words to this power. 0 is no normalization. */
        val alpha: Double = 0.0,
        /**
         * The November 30 audit's corrections: identical histories merge before a beam is cut, every arrival is scored
         * for its ending before the last cut, a spelled word keeps its hyphen, and a sentence the grammar rejects for
         * the typed form is never returned.
         */
        val fixes: Boolean = false,
        /** A spelled-out word with a capital or a letter outside ASCII, or outside Chime's words, is shown as typed. */
        val asTyped: Boolean = false,
        /** A capital initial is a name the person fills in: shown as "S___", fed to Chime as `<unk>`, never guessed. */
        val nameSlots: Boolean = false,
        /**
         * Not in the Python search, which always capitalizes the first word. Off, the first word keeps the model's
         * spelling (or the person's), for a short form typed after the start of a sentence. Ranking and [Result.text]
         * are the same either way.
         */
        val capitalizeFirst: Boolean = true,
        /**
         * Not in the Python search either. On, an echo (a sentence that only repeats the chunks as typed, nothing
         * expanded) is left out whenever any sentence expands something, unless every chunk is a word the person spelled
         * out: one of Chime's words, a number, or a capitalized name ("Zorvella"); a name slot or a run of initials read
         * as an unknown word ("tysm") is not. It removes results after the search and changes no score.
         */
        val dropEchoes: Boolean = false,
        /**
         * Python's `block_names`: a listed first name (the index's `names`) is never offered where only an initial was
         * typed, so "hi j" cannot come back as "Hi john!". A name spelled out is still read whole, as typed.
         */
        val blockNames: Boolean = false,
        /**
         * Not in the Python search. A chunk typed the way a name is, one capital followed by lowercase letters ("Sam",
         * "Zoë"), is that one word as typed and is not also read as a name slot plus initials, so "ty Sam" cannot
         * become "Then you S___ at me.". A lone capital stays a slot, a chunk starting with "I" keeps both readings
         * ("Idk"), and so does any other mix of capitals.
         */
        val spelledNames: Boolean = false,
        /**
         * Not in the Python search. A one-character token that is not an ASCII letter is not offered for an initial:
         * Chime has "ü", which folds to "u" and made "hru" offer "How r ü?". "a", "i", "u", "r" and the like stay.
         */
        val plainSingles: Boolean = false,
        /** Protect spelled words inside a sentence without taking away standalone initials. */
        val preserveWords: Boolean = false,
    ) {
        init {
            require(beam > 0 && alpha >= 0.0)
        }

        companion object {
            /**
             * What the keyboard's Expand tool runs: every step the README ships. Beam 32: on 1,500 plain-initials dev
             * rows it put the answer in the top three for 14.1%, against 12.6% at 16 and 9.8% at 8 (2026-12-03), and on
             * the Pixel 9a it took a median 108 ms and a p95 of 356 ms warm.
             */
            val KEYBOARD = Options(beam = 32, alpha = 0.5, fixes = true, asTyped = true, nameSlots = true, dropEchoes = true,
                blockNames = true, spelledNames = true, plainSingles = true, preserveWords = true)
        }
    }

    /**
     * Words by folded first letter, one map per pair of switches ([letterLists]): all of them (Python's `by_letter`),
     * without listed names (its `by_letter_plain`), without one-character tokens outside a to z, and without both.
     */
    private val byInitial: List<Map<Int, IntArray>>
    private val bySpelling = HashMap<String, Int>()
    private val num = model.idOf("<num>")
    private val marks = listOf(".", "?", "!").map { model.idOf(it) }
    private val endings = (marks + listOf("…", "</s>").map { model.idOf(it) }).filter { it != model.unkId }

    init {
        require(model.unkId !in marks) { "initials search requires period, question and exclamation tokens" }
        val initials = List(4) { HashMap<Int, MutableList<Int>>() }
        for (id in 0 until model.vocabSize) {
            val word = model.token(id)
            if (word.isEmpty() || !Character.isLetter(word.codePointAt(0)) ||
                word in CifgTokenizer.PUNCT || CifgTokenizer.isEmoji(word)) continue
            val spelling = ExpandGrammar.fold(word)
            val listed = word in names
            val oddSingle = word.codePointCount(0, word.length) == 1 && word[0] !in 'a'..'z'
            for ((list, map) in initials.withIndex()) {
                if ((listed && list and NO_NAMES != 0) || (oddSingle && list and NO_ODD_SINGLES != 0)) continue
                map.getOrPut(spelling.codePointAt(0)) { ArrayList() }.add(id)
            }
            bySpelling.putIfAbsent(spelling.replace("'", ""), id)
        }
        byInitial = initials.map { map -> map.mapValues { it.value.toIntArray() } }
    }

    /** [word], lowercase, is on the names list this index was built with. */
    fun isListedName(word: String): Boolean = word in names

    /** [word], lowercase, is one of Chime's words: the search could have written it itself. */
    fun isWord(word: String): Boolean = model.idOf(word) != model.unkId

    private fun letterLists(options: Options): Map<Int, IntArray> =
        byInitial[(if (options.blockNames) NO_NAMES else 0) or (if (options.plainSingles) NO_ODD_SINGLES else 0)]

    /** Plain initials mode, as the November 30 port: full-vocabulary log probabilities, optional length normalization. */
    fun expand(short: String, context: String = "", n: Int = 5, beam: Int = 32, alpha: Double = 0.0): List<Result> =
        requireNotNull(expand(short, context, n, Options(beam = beam, alpha = alpha)))

    /**
     * The [n] best sentences for [short] after [context], best first, or null once [System.nanoTime] passes
     * [deadlineNanos] or [cancelled] answers true: the search is abandoned between two model steps, and nothing it
     * found is returned.
     */
    fun expand(
        short: String, context: String, n: Int, options: Options,
        deadlineNanos: Long = Long.MAX_VALUE, cancelled: () -> Boolean = { false },
    ): List<Result>? {
        require(n > 0)
        fun stop() = System.nanoTime() > deadlineNanos || cancelled()
        // Far longer than any short form; the regular expressions that read one recurse on very long runs.
        if (short.length > MAX_SHORT_CHARS) return emptyList()
        val steps = parse(short, options)
        if (steps.isEmpty()) return emptyList()
        val width = options.beam
        val pool = ArrayDeque<Slot>()
        val positions = arrayOfNulls<Beam>(steps.size + 1)
        val root = Slot(model.newSession())
        fun at(pos: Int): Beam = positions[pos] ?: Beam(width, pool, root.session).also { positions[pos] = it }
        root.session.append(model.bosId)
        for (token in CifgTokenizer.tokenize(context).takeLast(62)) root.session.append(model.idOf(token))
        at(0).slots.add(root)

        val logits = FloatArray(model.vocabSize)
        val letters = letterLists(options)
        for ((pos, step) in steps.withIndex()) {
            val current = positions[pos] ?: continue
            positions[pos] = null
            current.settle(dedupe = options.fixes, cut = true)
            val next = at(pos + 1)
            val whole = step.whole
            val jump = if (whole == null) next else at(whole.end)
            val matching = letters[step.initial] ?: NO_IDS
            for (slot in current.slots) {
                // A token contributes log P <= 0. Parents are sorted by score, so once neither
                // destination can improve, all remaining parents at this position can be skipped.
                if (next.beats(slot.score) && jump.beats(slot.score)) break
                if (stop()) return null
                val base = slot.scoreNext(logits)
                if (whole != null) {
                    for (id in whole.ids) {
                        jump.offer(slot, id, whole.shown(id, model.unkId), base + logits[id],
                            reading = Reading.WHOLE, spelled = id != model.unkId || whole.nameLike)
                    }
                }
                when {
                    step.number != null -> next.offer(slot, num, step.number, base + logits[num], reading = Reading.WHOLE, spelled = true)
                    // A name to fill in: one placeholder, and no guess.
                    step.slot != null -> next.offer(slot, model.unkId, step.slot, base + logits[model.unkId], reading = Reading.SLOT)
                    // A per-parent top-k followed by a global top-k gives the same scores
                    // as offering every matching word directly into the bounded destination.
                    else -> for (id in matching) next.offer(slot, id, null, base + logits[id])
                }
            }
            next.saveParents()
            if (jump !== next) jump.saveParents()
            for (slot in current.slots) current.recycle(slot)
            current.slots.clear()
        }
        val final = positions.last() ?: return emptyList()
        return finish(final, logits, n, options, ::stop) { text ->
            !options.fixes || "___" in text || ExpandGrammar.matches(short, text)
        }
    }

    /**
     * Explicit retry only. Two beams track prefixes with zero or exactly one adjacent-key substitution.
     * A partial or cancelled retry cannot alter the original search. Never guess a name, number or whole word.
     */
    fun retry(
        short: String, context: String, n: Int, capitalize: Boolean,
        deadlineNanos: Long = Long.MAX_VALUE, cancelled: () -> Boolean = { false },
    ): List<Result>? {
        require(n > 0)
        if (short.length !in 3..10 || short.any { it !in 'a'..'z' } || isWord(short) || isListedName(short)) return emptyList()
        fun stop() = System.nanoTime() > deadlineNanos || cancelled()
        val options = Options.KEYBOARD.copy(beam = 16, capitalizeFirst = capitalize)
        val letters = letterLists(options)
        val pool = ArrayDeque<Slot>()
        val root = Slot(model.newSession())
        fun beam() = Beam(options.beam, pool, root.session)
        root.session.append(model.bosId)
        for (token in CifgTokenizer.tokenize(context).takeLast(62)) root.session.append(model.idOf(token))
        var exact = beam().also { it.slots.add(root) }
        var changed = beam()
        val logits = FloatArray(model.vocabSize)
        for (letter in short) {
            val same = beam()
            val other = beam()
            for (source in listOf(exact, changed)) {
                val dest = if (source === exact) same else other
                for (slot in source.slots) {
                    if (stop()) return null
                    val base = slot.scoreNext(logits)
                    for (id in letters[letter.code] ?: NO_IDS) dest.offer(slot, id, null, base + logits[id])
                    if (source === exact) for (near in NEIGHBORS.getValue(letter)) {
                        for (id in letters[near.code] ?: NO_IDS) other.offer(slot, id, null, base + logits[id])
                    }
                }
            }
            same.saveParents()
            other.saveParents()
            for (slot in exact.slots) exact.recycle(slot)
            for (slot in changed.slots) changed.recycle(slot)
            exact = same
            changed = other
        }
        return finish(changed, logits, n, options, ::stop) { text ->
            val key = ExpandPhrases.key(text)
            key != null && oneChange(short, key) && ExpandGrammar.matches(key, text)
        }
    }

    private fun finish(
        final: Beam, logits: FloatArray, n: Int, options: Options, stop: () -> Boolean, allowed: (String) -> Boolean,
    ): List<Result>? {
        // With the corrections every arrival is scored for its ending before anything is cut.
        final.settle(dedupe = options.fixes, cut = !options.fixes)
        val finished = ArrayList<Result>()
        var cutoff = Double.NEGATIVE_INFINITY
        for (slot in final.slots) {
            // The probability of any allowed ending is at most one. Without a length
            // penalty, the sorted path score bounds this and every remaining completion.
            if (slot.score < cutoff) break
            val path = slot.path ?: continue
            if (stop()) return null
            val base = slot.scoreNext(logits)
            val mark = model.token(marks.maxBy { logits[it] })
            val peak = endings.maxOf { logits[it] }.toDouble()
            val end = peak + ln(endings.sumOf { exp(logits[it] - peak) })
            val lengthPenalty = if (options.alpha == 0.0) 1.0 else path.length.toDouble().pow(options.alpha)
            val text = path.render(mark, capitalize = true, fill = false)
            // Never a sentence that is not a reading of what was typed. A slot stands for a name not yet typed.
            if (!allowed(text)) continue
            val plain = path.render(mark, capitalize = false, fill = false)
            val display = if (options.capitalizeFirst) text else plain
            finished.add(Result(text, (base + end) / lengthPenalty, display, path.render(mark, options.capitalizeFirst, fill = true),
                path.slots, path.expanded, path.spelled, plain))
            // Dropping echoes can remove results below the cut, so it keeps every ending.
            if (options.alpha == 0.0 && !options.dropEchoes && finished.size == n && finished.distinctBy { it.text }.size == n) {
                cutoff = finished.minOf { it.score }
            }
        }
        val ranked = finished.sortedByDescending { it.score }.distinctBy { it.text }
        return (if (options.dropEchoes) withoutEchoes(ranked) else ranked).take(n)
    }

    /** How a word was read: from one initial, as a whole chunk (a spelled word or a number), or as a name slot. */
    private enum class Reading { INITIAL, WHOLE, SLOT }

    private class Path(val parent: Path?, val word: String, reading: Reading, spelledWord: Boolean) {
        val nameSlot = reading == Reading.SLOT
        val length: Int = (parent?.length ?: 0) + 1
        val slots: Int = (parent?.slots ?: 0) + if (nameSlot) 1 else 0
        /** Some word came from an initial. */
        val expanded: Boolean = (parent?.expanded ?: false) || reading == Reading.INITIAL
        /** Every word not from an initial is one the person spelled out (no slot, no unknown run of initials). */
        val spelled: Boolean = (parent?.spelled ?: true) && (reading == Reading.INITIAL || (reading == Reading.WHOLE && spelledWord))
        private val hash: Int = (parent?.hash ?: 1) * 31 + word.hashCode()

        /** The same words in the same order: one history, whichever way the short form was read. */
        fun sameWords(other: Path): Boolean {
            if (length != other.length || hash != other.hash) return false
            var a: Path? = this
            var b: Path? = other
            while (a != null && b != null) {
                if (a === b) return true
                if (a.word != b.word) return false
                a = a.parent
                b = b.parent
            }
            return a == null && b == null
        }

        /**
         * The sentence, ending with [mark]: "i" forms capitalized, and the first word too when [capitalize]. With
         * [fill] each name slot is its typed capital alone, for the person to finish in the field.
         */
        fun render(mark: String, capitalize: Boolean, fill: Boolean): String {
            val words = ArrayDeque<String>()
            var path: Path? = this
            while (path != null) {
                val w = if (fill && path.nameSlot) path.word.removeSuffix(SLOT_MARK) else path.word
                words.addFirst(when {
                    w == "i" || w.startsWith("i'") -> "I" + w.substring(1)
                    capitalize && path.parent == null && Character.isLetter(w.codePointAt(0)) -> {
                        val first = Character.charCount(w.codePointAt(0))
                        w.substring(0, first).uppercase() + w.substring(first)
                    }
                    else -> w
                })
                path = path.parent
            }
            return words.joinToString(" ", postfix = mark)
        }
    }

    private class Slot(val session: CifgModel.Session) {
        var parent: Slot? = null
        var path: Path? = null
        var literal: String? = null
        var reading = Reading.INITIAL
        var spelled = false
        var token = -1
        var score = 0.0

        /** Consume the retained move. Add a token's logit to this base to score its extension. */
        fun scoreNext(logits: FloatArray): Double {
            if (token >= 0) session.append(token)
            token = -1
            session.logits(logits)
            return score - logPartition(logits)
        }
    }

    /**
     * The hypotheses waiting at one position. Each position that sends hypotheses here keeps only its own best
     * [width] (the Python search's per-step cut, duplicates included) in [batch]; [saveParents] files them in
     * [slots], and [settle] sorts, merges identical histories and cuts when the position's turn comes, as Python does
     * when it pops the position.
     */
    private inner class Beam(val width: Int, val pool: ArrayDeque<Slot>, val scratchOwner: CifgModel.Session) {
        val slots = ArrayList<Slot>()
        private val batch = ArrayList<Slot>()

        fun beats(upperBound: Double): Boolean = batch.size == width && batch.last().score > upperBound

        fun offer(parent: Slot, token: Int, literal: String?, score: Double, reading: Reading = Reading.INITIAL, spelled: Boolean = false) {
            val full = batch.size == width
            if (full && score <= batch.last().score) return
            val slot = if (full) batch.removeAt(width - 1) else pool.removeLastOrNull() ?: Slot(scratchOwner.newBeamSlot())
            slot.parent = parent
            slot.token = token
            slot.literal = literal
            slot.reading = reading
            slot.spelled = spelled
            slot.score = score
            var pos = batch.size
            while (pos > 0 && batch[pos - 1].score < score) pos--
            batch.add(pos, slot)
        }

        /** Copy each kept hypothesis's parent state, before the parents are reused. */
        fun saveParents() {
            for (slot in batch) {
                val parent = slot.parent ?: continue
                parent.session.copyStateTo(slot.session)
                slot.path = Path(parent.path, slot.literal ?: model.token(slot.token), slot.reading, slot.spelled)
                slot.parent = null
            }
            slots.addAll(batch)
            batch.clear()
        }

        /** Best first (ties keep their arrival order); with [dedupe] one per history; with [cut] at most [width]. */
        fun settle(dedupe: Boolean, cut: Boolean) {
            slots.sortWith(compareByDescending { it.score })
            if (dedupe) {
                var kept = 0
                for (i in slots.indices) {
                    val slot = slots[i]
                    val path = slot.path
                    val seen = path != null && (0 until kept).any { slots[it].path?.sameWords(path) == true }
                    if (seen) recycle(slot) else slots[kept++] = slot
                }
                while (slots.size > kept) slots.removeAt(slots.size - 1)
            }
            if (cut) while (slots.size > width) recycle(slots.removeAt(slots.size - 1))
        }

        fun recycle(slot: Slot) {
            slot.path = null
            slot.parent = null
            slot.token = -1
            pool.addLast(slot)
        }
    }

    private class Step(val initial: Int = -1, val number: String? = null, var whole: Whole? = null, val slot: String? = null)

    /** A chunk read as one whole word: these ids, shown as [literal] when [keepTyped] or for `<unk>`. */
    private class Whole(val ids: IntArray, val literal: String, val keepTyped: Boolean, val end: Int) {
        fun shown(id: Int, unk: Int): String? = literal.takeIf { keepTyped || id == unk }

        /** Typed like a name: a capital, then two or more letters none of them capitals ("Zorvella", not "tysm" or "OK"). */
        val nameLike: Boolean = literal.codePointCount(0, literal.length) >= 2 && Character.isUpperCase(literal.codePointAt(0)) &&
            literal.drop(Character.charCount(literal.codePointAt(0))).none { it.isUpperCase() } &&
            literal.codePoints().filter { Character.isLetter(it) }.count() >= 3
    }

    private class Chunk(val raw: String, val pieces: List<String>)

    /**
     * The short form as Python reads it: split on spaces as typed, each part folded, and the first chunk of letters
     * and numbers kept from each part, so a character that folds to a space (U+00A8, U+00B4) drops the rest of its part.
     */
    private fun chunks(short: String): List<Chunk> = ExpandGrammar.SPACE.split(short).filter { it.isNotEmpty() }.mapNotNull { part ->
        ExpandGrammar.SPACE.split(ExpandGrammar.fold(part)).asSequence()
            .map { sub -> ExpandGrammar.PIECE.findAll(sub).map { it.value }.toList() }
            .firstOrNull { it.isNotEmpty() }
            ?.let { Chunk(part, it) }
    }

    /** Shared by search and memory. The worker can check the vocabulary without loading it on the UI thread. */
    fun literalWords(form: String): Set<String> = literalWords(chunks(form))

    private fun literalWords(chunks: List<Chunk>): Set<String> {
        if (chunks.size < 2) return emptySet()
        val words = chunks.map { it.raw }
        fun known(w: String) = LOWER_WORD.matches(w) && isWord(w)
        fun contraction(w: String) = CONTRACTION.matches(ExpandGrammar.straightQuotes(w))
        // With one separator the spelled word is necessarily at an edge. With two or more,
        // the outer groups can themselves spell words ("can want tea"). An explicit mark
        // resolves ambiguity without closing the other group to initials. Leave the alternate
        // initials reading of a listed first name ("Sam ty") available.
        val body = if (words.last().length == 1) words.dropLast(1) else words
        val prose = body.size >= 3 && body.all { contraction(it) || (known(it) && (it.length >= 3 || it in SHORT_WORDS)) }
        val pair = words.size == 2 && words.none(::markedWord)
        val keep = HashSet<String>()
        words.forEachIndexed { i, w ->
            val inside = i > 0 && i < words.lastIndex
            // Chime knows some abbreviations and apostrophe-free spellings as tokens too.
            val edge = pair && (i != 0 || !isListedName(w)) && w !in SHORTCUTS &&
                bySpelling[w]?.let { "'" in model.token(it) } != true
            if (markedWord(w) || contraction(w) ||
                (known(w) && (prose || ((inside || edge) && w.length >= 3) || w in PROTECTED))) keep.add(w)
        }
        return keep
    }

    private fun parse(short: String, options: Options): List<Step> {
        val chunks = chunks(short)
        val literals = if (options.preserveWords) literalWords(chunks) else emptySet()
        val steps = ArrayList<Step>()
        for (chunk in chunks) {
            val single = chunk.pieces.size == 1
            // A final single letter is still a completion request ("please come i").
            val literal = chunk.raw in literals && (chunk.raw.length > 1 || steps.isEmpty())
            if (single && !isNumber(chunk.pieces[0]) && (literal || (options.spelledNames && typedAsName(chunk.raw)))) {
                // The name or word as typed, and no other reading: one step that only the whole word passes.
                val piece = chunk.pieces[0]
                val spelling = if (options.fixes) ExpandGrammar.spelledKey(piece) else letters(piece)
                val ids = listOfNotNull(model.idOf(piece).takeUnless { it == model.unkId }, bySpelling[spelling]).distinct()
                val shown = if (literal) chunk.raw.removePrefix("=") else chunk.raw
                steps.add(Step(whole = Whole((ids.ifEmpty { listOf(model.unkId) }).toIntArray(), shown, keepTyped = true, end = steps.size + 1)))
                continue
            }
            val typed = if (options.asTyped && single) chunk.raw else null
            val keepTyped = typed != null && (typed != typed.lowercase() || typed.any { it.code >= 128 })
            // A capital typed as an initial is a name slot, when the typed letters line up with the folded ones.
            val typedLetters = if (options.nameSlots) chunk.raw.codePoints().filter { Character.isLetter(it) }.toArray() else null
            val folded = chunk.pieces.filterNot(::isNumber).sumOf { letters(it).let { l -> l.codePointCount(0, l.length) } }
            val capitals = typedLetters?.takeIf { it.size == folded }
            var before = 0
            for (piece in chunk.pieces) {
                if (isNumber(piece)) {
                    steps.add(Step(number = piece))
                    continue
                }
                val start = steps.size
                val letters = letters(piece)
                var offset = 0
                while (offset < letters.length) {
                    val cp = letters.codePointAt(offset)
                    val capital = capitals?.get(before + steps.size - start)?.takeIf { Character.isUpperCase(it) }
                    steps.add(Step(initial = cp, slot = capital?.let { String(Character.toChars(it)) + SLOT_MARK }))
                    offset += Character.charCount(cp)
                }
                val length = steps.size - start
                before += length
                if (!single || (length == 1 && chunks.size > 1)) continue
                val spelling = if (options.fixes) ExpandGrammar.spelledKey(piece) else letters
                val exact = model.idOf(piece).takeUnless { it == model.unkId }
                val ids = listOfNotNull(exact, bySpelling[spelling]).distinct().toIntArray()
                val literal = typed ?: piece
                if (ids.isNotEmpty()) steps[start].whole = Whole(ids, literal, keepTyped, steps.size)
                else if (length > 2 && chunks.size > 1) steps[start].whole = Whole(intArrayOf(model.unkId), literal, keepTyped, steps.size)
            }
        }
        return steps
    }

    companion object {
        // Same QWERTY adjacency as model/expand/grammar.py. No deletions, swaps or insertions.
        private val NEIGHBORS = buildMap<Char, String> {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            for ((r, row) in rows.withIndex()) for ((i, c) in row.withIndex()) put(c, buildString {
                for (y in r - 1..r + 1) for (x in i - 1..i + 1) {
                    rows.getOrNull(y)?.getOrNull(x)?.takeIf { it != c }?.let { append(it) }
                }
            })
        }

        fun oneChange(input: String, candidate: String): Boolean {
            if (input.length != candidate.length || input.any { it !in 'a'..'z' }) return false
            val i = input.indices.singleOrNull { input[it] != candidate[it] } ?: return false
            return candidate[i] in NEIGHBORS.getValue(input[i])
        }

        /** Explicit literal inside a mixed form. A number, equation or lone initial is not a marker. */
        fun markedWord(chunk: String): Boolean = chunk.startsWith('=') && MARKED_WORD.matches(chunk)
        private val MARKED_WORD = Regex("=\\p{L}{2,}")
        private val LOWER_WORD = Regex("[a-z]+")
        private val CONTRACTION = Regex("[a-z]+('[a-z]+)+")
        private val SHORTCUTS = setOf("omw", "ttyl", "tmrw", "tysm", "idk", "brb", "btw", "lol", "imo", "ily", "ilu", "hru", "wyd", "thx")
        private val SHORT_WORDS = setOf("a", "i", "am", "an", "as", "at", "be", "do", "go", "he", "if", "in", "is", "it", "me", "my",
            "no", "of", "on", "or", "so", "to", "up", "us", "we")
        private val PROTECTED = setOf("no", "not", "never", "my", "mine", "your", "yours", "our", "ours", "their", "theirs")

        /**
         * [results] without echoes while any of them expands something ([Options.dropEchoes]): a caller that filters
         * results further (the keyboard drops words it would not suggest) runs this after its own filter, so an echo
         * stands in only when nothing that expands is left.
         */
        fun withoutEchoes(results: List<Result>): List<Result> =
            if (results.any { it.expanded }) results.filter { it.expanded || it.spelled } else results

        /** The bundled names list ([namesOf] reads it): `scripts/build-expand-names.py` writes it. */
        const val NAMES_ASSET = "expand_names_en.txt"

        /**
         * The words in [lines] of [NAMES_ASSET]: one lowercase name, or a name's possessive or s form, a line. Spaces
         * around a word and a byte-order mark (U+FEFF, which an editor can put before the first line) are not part of it.
         */
        fun namesOf(lines: Sequence<String>): Set<String> =
            lines.map { line -> line.trim { it.isWhitespace() || it == '\uFEFF' } }.filterTo(HashSet()) { it.isNotEmpty() && !it.startsWith("#") }

        /**
         * Typed the way a name is ([Options.spelledNames]): one capital, then one or more lowercase letters and nothing
         * else. Not a chunk starting with "I", which is as likely the pronoun and initials ("Idk").
         */
        internal fun typedAsName(chunk: String): Boolean {
            val first = chunk.codePointAt(0)
            if (!Character.isUpperCase(first) || first == 'I'.code) return false
            var i = Character.charCount(first)
            if (i == chunk.length) return false
            while (i < chunk.length) {
                val cp = chunk.codePointAt(i)
                if (!Character.isLowerCase(cp)) return false
                i += Character.charCount(cp)
            }
            return true
        }

        private const val NO_NAMES = 1
        private const val NO_ODD_SINGLES = 2
        private val NO_IDS = IntArray(0)
        private const val SLOT_MARK = "___"

        /** The longest short form read at all. The keyboard sends at most about 60 characters. */
        private const val MAX_SHORT_CHARS = 1_000

        private fun isNumber(piece: String) = ExpandGrammar.digitFirst(piece)

        private fun letters(piece: String) = piece.replace("'", "").replace("-", "")

        private fun logPartition(logits: FloatArray): Double {
            val peak = logits.max().toDouble()
            var sum = 0.0
            for (logit in logits) sum += exp(logit - peak)
            return peak + ln(sum)
        }
    }
}
