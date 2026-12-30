package dev.localtype.keyboard

import java.text.Normalizer

/**
 * The reading half of Expand's grammar, ported from `model/expand/grammar.py`: how a short form splits into chunks,
 * how a sentence splits into units, and whether a sentence is a legal reading of a short form in initials mode
 * ([matches]). [InitialsSearch] uses it to show only sentences the typed form can stand for. Making short forms,
 * keyword mode and the typo arm stay in Python.
 *
 * Python's `[^\W\d_]` (a letter, or a number that is not a decimal digit) is [LETTER] here, and Python's `\d` is
 * `\p{Nd}`. Strings are walked by code point, as Python walks them.
 */
internal object ExpandGrammar {
    const val LETTER = "[\\p{L}\\p{Nl}\\p{No}]"

    /** Python's `str.split()` separators. */
    val SPACE = Regex("[\\p{Z}\\u0009-\\u000d\\u001c-\\u001f\\u0085]+")

    /** grammar.CHUNK_RE, after [fold] has made every apostrophe straight. */
    val PIECE = Regex("\\p{Nd}+(?:[.,:/]\\p{Nd}+)*|$LETTER+(?:['-]$LETTER+)*")

    /** grammar.UNIT_RE: a word (letters, with single apostrophes and hyphens between letters) or a number. */
    private val UNIT = Regex("($LETTER(?:$LETTER|['’\\-](?=$LETTER))*)|(\\p{Nd}+(?:[.,:/]\\p{Nd}+)*)")

    class Unit(val word: Boolean, val text: String)

    /** One piece of a chunk: a number as typed, or a run of letters (folded). */
    class Piece(val number: Boolean, val text: String)

    /** grammar.QUOTES: curly quotes and the backtick read as straight ones. */
    fun straightQuotes(text: String): String =
        text.replace('’', '\'').replace('‘', '\'').replace('`', '\'').replace('“', '"').replace('”', '"')

    /** grammar.SAME_AS: non-breaking and Unicode hyphens, full-width digits. */
    private fun sameAs(text: String): String = buildString(text.length) {
        for (c in text) append(when (c) {
            '\u2010', '\u2011' -> '-'
            in '\uff10'..'\uff19' -> '0' + (c - '\uff10')
            else -> c
        })
    }

    /** grammar.fold: lowercase, straight apostrophes, base letters for accented ones. */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(straightQuotes(text), Normalizer.Form.NFKD)
        return buildString {
            var i = 0
            while (i < decomposed.length) {
                val cp = decomposed.codePointAt(i)
                val size = Character.charCount(cp)
                // Python drops nonzero combining classes. A class-zero mark blocks canonical
                // reordering between the highest (240) and lowest (1) nonzero classes.
                val mark = Character.getType(cp) in Character.NON_SPACING_MARK.toInt()..Character.COMBINING_SPACING_MARK.toInt()
                if (!mark || Normalizer.isNormalized("\u0345" + decomposed.substring(i, i + size) + "\u0334", Normalizer.Form.NFD)) {
                    append(decomposed, i, i + size)
                }
                i += size
            }
        }.lowercase()
    }

    /** grammar.initial: the first letter of the folded word, as a code point (-1 for a word that folds to nothing). */
    fun initial(word: String): Int = fold(word).let { if (it.isEmpty()) -1 else it.codePointAt(0) }

    /** grammar.spelled_key: a whole word as someone might type it, folded, apostrophes optional. */
    fun spelledKey(word: String): String = fold(word).replace("'", "")

    /** grammar.units: the phrase's words and numbers in order. */
    fun units(phrase: String): List<Unit> =
        UNIT.findAll(unitText(phrase)).map { Unit(word = it.groups[1] != null, text = it.value) }.toList()

    /** The text grammar.units reads its units from: composed, with straight quotes, plain hyphens and ASCII digits. */
    fun unitText(phrase: String): String = sameAs(straightQuotes(Normalizer.normalize(phrase, Normalizer.Form.NFC)))

    /** Where each unit of [text] (already [unitText]) stands, in order, with whether it is a word. */
    fun unitSpans(text: String): List<Pair<IntRange, Boolean>> =
        UNIT.findAll(text).map { it.range to (it.groups[1] != null) }.toList()

    /** grammar.unit_key: how a unit compares. */
    fun unitKey(unit: Unit): String = if (unit.word) straightQuotes(unit.text).lowercase() else unit.text

    /** grammar.normalized_form: the units' keys with single spaces, so capitals and punctuation do not count. */
    fun normalizedForm(text: String): String = units(text).joinToString(" ", transform = ::unitKey)

    /** grammar.chunks: the short form's space-separated chunks, each a list of pieces. */
    fun chunks(short: String): List<List<Piece>> = SPACE.split(fold(short)).mapNotNull { part ->
        PIECE.findAll(part).map { Piece(digitFirst(it.value), it.value) }.toList().takeIf { it.isNotEmpty() }
    }

    /**
     * Python's `str.isdigit()` on the first code point of a folded piece, which grammar.chunks uses to call a piece a
     * number: a decimal digit, or one of the 69 other digits Python 3.12 (Unicode 15.0) counts that folding leaves in
     * place, such as ፩ (Ethiopic one). Other numbers, such as 𐄇 (Aegean one), are not digits there.
     */
    fun digitFirst(text: String): Boolean {
        val cp = text.codePointAt(0)
        if (Character.isDigit(cp)) return true
        for (i in PYTHON_DIGITS.indices step 2) if (cp in PYTHON_DIGITS[i]..PYTHON_DIGITS[i + 1]) return true
        return false
    }

    /** First and last code points of each range: `isdigit()` and not `isdecimal()` in Python, unchanged by [fold]. */
    private val PYTHON_DIGITS = intArrayOf(
        0x1369, 0x1371, 0x19da, 0x19da, 0x24f5, 0x24fd, 0x24ff, 0x24ff, 0x2776, 0x277e, 0x2780, 0x2788,
        0x278a, 0x2792, 0x10a40, 0x10a43, 0x10e60, 0x10e68, 0x11052, 0x1105a,
    )

    /**
     * grammar.matches in initials mode: every unit of [phrase] is accounted for, in order. A letters piece alone in
     * its chunk may be one whole word; any letters piece may be initials, one letter per word; a number is itself.
     */
    fun matches(short: String, phrase: String): Boolean {
        val units = units(phrase)
        var reach = setOf(0)
        for (chunk in chunks(short)) {
            val next = HashSet<Int>()
            val whole = chunk.size == 1 && !chunk[0].number
            for (start in reach) {
                if (whole && start < units.size && units[start].word &&
                    spelledKey(units[start].text) == chunk[0].text.replace("'", "")) next.add(start + 1)
                var pos: Int? = start
                for (piece in chunk) {
                    val at = pos ?: break
                    if (piece.number) {
                        pos = if (at < units.size && !units[at].word && units[at].text == piece.text) at + 1 else null
                        continue
                    }
                    val letters = piece.text.replace("'", "").replace("-", "")
                    var i = 0
                    while (i < letters.length) {
                        val cp = letters.codePointAt(i)
                        val p = pos
                        pos = if (p != null && p < units.size && units[p].word && initial(units[p].text) == cp) p + 1 else null
                        if (pos == null) break
                        i += Character.charCount(cp)
                    }
                }
                pos?.let(next::add)
            }
            reach = next
            if (reach.isEmpty()) return false
        }
        return units.isNotEmpty() && units.size in reach
    }
}
