package dev.localtype.keyboard

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal val chime2Bytes by lazy { File("../app/src/main/assets/cifg_int8.bin").readBytes() }
internal val chime2 by lazy { CifgModel.load(chime2Bytes) }

/** The bundled names list, as ExpandWorker reads it. */
internal val expandNames by lazy {
    File("../app/src/main/assets/${InitialsSearch.NAMES_ASSET}").useLines { InitialsSearch.namesOf(it) }
}
private val chime2Search by lazy { InitialsSearch(chime2, expandNames) }

class InitialsSearchTest {
    private val fixture: JsonObject by lazy {
        JsonParser.parseString(javaClass.getResource("/initials-search-chime2.json")!!.readText()).asJsonObject
    }

    @Test fun forkPreservesHistoryAndHasIndependentState() {
        val model = chime2
        // Cross the session's initial history capacity so the fork must grow its own history.
        val prefix = intArrayOf(model.bosId) + IntArray(70) { model.idOf(if (it % 2 == 0) "you" else "said") }
        val original = model.newSession().apply { advance(prefix) }
        val copy = original.fork()
        fun scores(session: CifgModel.Session) = FloatArray(model.vocabSize).also { session.logits(it) }
        val initial = scores(original)
        assertArrayEquals(initial, scores(copy), 0f)
        val left = prefix + model.idOf("yes")
        val right = prefix + model.idOf("no")
        copy.advance(right)
        assertEquals(1, copy.lastSteps)
        assertArrayEquals(initial, scores(original), 0f)
        val afterRight = scores(copy)
        original.advance(left)
        assertEquals(1, original.lastSteps)
        assertFalse(scores(original).contentEquals(afterRight))
        assertArrayEquals(afterRight, scores(copy), 0f)
        assertArrayEquals(scores(model.newSession().apply { advance(left) }), scores(original), 0f)
        assertArrayEquals(scores(model.newSession().apply { advance(right) }), afterRight, 0f)
    }

    @Test fun fullVocabularyMatchesIndividualTokenScores() {
        val tiny = CifgModel.load(File("../app/src/test/fixtures/cifg_tiny.bin").readBytes())
        for (model in listOf(tiny, chime2)) {
            val session = model.newSession()
            val grouped = FloatArray(model.vocabSize)
            for (token in listOf("<s>", "you", "said", "yes")) {
                session.append(model.idOf(token))
                val scalar = FloatArray(model.vocabSize) { session.score(it) }
                session.logits(grouped)
                assertArrayEquals(scalar, grouped, 0f)
            }
        }
    }

    /**
     * Every case of `model/expand/kotlin_fixture.py`'s file: plain initials mode, and the switches the keyboard ships
     * (decoder corrections, spelled words as typed, name slots, name blocking, length normalization) alone and
     * together. The Python search blocked the names in the bundled list, which the fixture names by SHA-256.
     */
    @Test fun reproducesPythonSearchWithTheSameInt8Weights() {
        assertEquals(fixture.getAsJsonObject("sha256")["cifg_int8.bin"].asString, hex(sha256(chime2Bytes)))
        assertEquals(fixture.getAsJsonObject("sha256")[InitialsSearch.NAMES_ASSET].asString,
            hex(sha256(File("../app/src/main/assets/${InitialsSearch.NAMES_ASSET}").readBytes())))
        var blocking = 0
        val cases = fixture.getAsJsonArray("cases")
        var largestError = 0.0
        var results = 0
        var withOptions = 0
        for ((i, element) in cases.withIndex()) {
            val case = element.asJsonObject
            val short = case["short"].asString
            val flags = case.getAsJsonObject("options")
            if (flags != null) withOptions++
            val options = InitialsSearch.Options(
                beam = (case["beam"] ?: fixture["beam"]).asInt,
                alpha = (case["alpha"] ?: fixture["alpha"]).asDouble,
                fixes = flags?.get("fixes")?.asBoolean ?: false,
                asTyped = flags?.get("as_typed")?.asBoolean ?: false,
                nameSlots = flags?.get("name_slots")?.asBoolean ?: false,
                blockNames = flags?.get("block_names")?.asBoolean ?: false,
            )
            if (options.blockNames) blocking++
            val actual = requireNotNull(chime2Search.expand(short, case["context"].asString, fixture["n"].asInt, options))
            val expected = case.getAsJsonArray("dequantized_int8")
            val where = "case $i ($short, $options)"
            assertEquals("$where: ${actual.map { it.text }}", expected.size(), actual.size)
            for ((j, candidate) in actual.withIndex()) {
                val row = expected[j].asJsonObject
                assertEquals("$where, rank ${j + 1}", row["text"].asString, candidate.text)
                val score = row["score"].asDouble
                assertEquals("$where, rank ${j + 1}", score, candidate.score, 1e-3)
                largestError = maxOf(largestError, abs(score - candidate.score))
                results++
            }
        }
        assertTrue(withOptions > 100)
        assertTrue(blocking >= 30)
        println("${cases.size()} Python cases ($withOptions with options, $blocking with name blocking), $results ranked results, maximum absolute score error $largestError")
    }

    @Test fun grammarAgreesWithPython() {
        val pairs = fixture.getAsJsonArray("grammar")
        assertTrue(pairs.size() > 40)
        for (element in pairs) {
            val pair = element.asJsonObject
            val short = pair["short"].asString
            val phrase = pair["phrase"].asString
            assertEquals("$short -> $phrase", pair["matches"].asBoolean, ExpandGrammar.matches(short, phrase))
        }
    }

    private fun keyboard(short: String, context: String = "", options: InitialsSearch.Options = InitialsSearch.Options.KEYBOARD) =
        requireNotNull(chime2Search.expand(short, context, 3, options))

    @Test fun everySentenceIsAReadingOfWhatWasTyped() {
        for (short in listOf("wdywtg", "wdy want tg", "ma5", "a7:30", "t well-known", "re-sign tc", "e-mail m", "dont tg", "b4", "w---d!")) {
            val found = keyboard(short)
            assertTrue(short, found.isNotEmpty())
            for (result in found) assertTrue("$short -> ${result.text}", ExpandGrammar.matches(short, result.text))
        }
    }

    @Test fun aSpelledWordIsCopiedAsTypedEvenOutsideChimesWords() {
        assertTrue(keyboard("ty Zoë").first().text.startsWith("Thank you Zoë"))
        assertTrue(keyboard("m Zorvella").all { "Zorvella" in it.inserted })
        assertTrue(keyboard("wdy WANT tg").all { "WANT" in it.inserted })
        // A typed hyphen stays.
        assertTrue(keyboard("re-sign tc").all { "re-sign" in it.inserted.lowercase() })
    }

    @Test fun numbersAreTypedWhole() {
        for ((short, number) in listOf("ma5" to "5", "a7:30" to "7:30", "p 1,000" to "1,000", "m 11/30" to "11/30", "a3.5" to "3.5")) {
            for (result in keyboard(short)) assertTrue("$short -> ${result.text}", Regex("(^|\\s)${Regex.escape(number)}[.?!]?$").containsMatchIn(result.inserted))
        }
    }

    @Test fun aCapitalIsANameSlotNeverGuessedAndLeftAsItsLetter() {
        for (short in listOf("tysm W", "tfthS", "tSish", "ty S")) {
            val found = keyboard(short)
            assertTrue(short, found.isNotEmpty())
            for (result in found) {
                val capital = short.first { it.isUpperCase() }
                assertEquals(short, 1, result.slots)
                // Shown open, and in the field only the typed capital: no word, no name, ever fills it.
                assertTrue("$short -> ${result.display}", Regex("(^|\\s)${capital}___([.?!]|\\s)").containsMatchIn(result.display))
                assertTrue("$short -> ${result.inserted}", Regex("(^|\\s)${capital}([.?!]|\\s)").containsMatchIn(result.inserted))
                assertFalse(result.inserted, "___" in result.inserted)
            }
        }
        assertEquals("Thank you so much W___!", keyboard("tysm W").first().text)
        assertEquals("Thank you so much W!", keyboard("tysm W").first().inserted)
        // Lowercase, the same letter is an ordinary initial.
        assertTrue(keyboard("tysm w").all { it.slots == 0 && "___" !in it.text })
    }

    /** Each word of [sentence], lowercase, without the marks around it. */
    private fun wordsOf(sentence: String) = sentence.lowercase().split(' ').map { it.trim('.', '?', '!', ',') }

    /**
     * The December 7 review: Chime knows some first names as lowercase words, so "hi j" came back as "Hi john!". With the
     * bundled list ([InitialsSearch.Options.blockNames], Python's `block_names`) no listed name stands where only a
     * lowercase initial was typed.
     */
    @Test fun aListedNameIsNeverGuessedFromALowercaseInitial() {
        assertEquals(1518, expandNames.size)
        // Names, and the possessive and s forms of names that Chime has as words; places stay, since Chime writes them lowercase.
        assertTrue(listOf("john", "sam", "sarah", "mia", "zoe", "john's", "johns", "paris", "german").all { it in expandNames })
        // Common words that are also names are not on it: web text does not capitalize them more often than not.
        assertTrue(listOf("will", "may", "mark", "rose", "bill", "grace", "hope", "joy", "drew", "art", "june", "rich").none { it in expandNames })
        // Nor are ordinary words that are speakers in SODA, or an s form the web does not capitalize.
        assertTrue(listOf("king", "river", "west", "captain", "ty", "rays", "pats", "jeans", "valentine's").none { it in expandNames })
        // Every listed name is one of Chime's words, so the list holds nothing the search could not have produced.
        assertTrue(expandNames.all { chime2.idOf(it) != chime2.unkId })
        val unblocked = InitialsSearch.Options.KEYBOARD.copy(blockNames = false)
        assertEquals("Hi john!", keyboard("hi j", options = unblocked).first().text)
        assertEquals("My name is john.", keyboard("mnij", options = unblocked).first().text)
        for (short in listOf("hi j", "mnij", "ty j", "ty s", "hi m", "ilu j", "cu s", "gn a", "wdywtg", "iwbt", "tpia", "htk", "hbu k")) {
            val found = requireNotNull(chime2Search.expand(short, "", 10, InitialsSearch.Options.KEYBOARD))
            assertTrue(short, found.isNotEmpty())
            for (result in found) assertTrue("$short -> ${result.text}", wordsOf(result.text).none { it in expandNames })
        }
        assertEquals(listOf("He's in jail.", "He is jealous.", "He's in japan."), keyboard("hi j").map { it.text })
        // A listed name's possessive and s form are blocked with it: these were "My name is johns." and "... john's.".
        assertEquals(listOf("My name is j.", "My name is jojo.", "My name is jr."), keyboard("mnij").map { it.text })
        assertEquals("That's your job.", keyboard("ty j").first().text)
        // An ordinary word that is also a speaker's name in SODA is not on the list, so it still comes from its initial.
        assertEquals(listOf("Here's the key.", "He's the king.", "Here's the keys."), keyboard("htk").map { it.text })
        // Words that are names only sometimes still come out of initials.
        assertEquals("I will be there.", keyboard("iwbt").first().text)
        assertEquals("Where do you want to go?", keyboard("wdywtg").first().text)
        assertEquals("Thank you so much W___!", keyboard("tysm W").first().text)
        // A name the person spells out is theirs, in lowercase too, and so is any word typed in full.
        assertTrue(keyboard("ty sam").any { it.text == "Thank you sam." })
        assertTrue(keyboard("hi john").any { wordsOf(it.text) == listOf("hi", "john") })
        // Alone, the switch is Python's and nothing else: only the per-letter lists differ.
        val alone = InitialsSearch.Options(beam = 16, blockNames = true)
        assertTrue(requireNotNull(chime2Search.expand("hi j", "", 5, alone)).none { r -> wordsOf(r.text).any { it in expandNames } })
        assertTrue(requireNotNull(chime2Search.expand("hi j", "", 5, InitialsSearch.Options(beam = 16))).any { "john" in wordsOf(it.text) })
    }

    @Test fun withoutTheListTheSearchStillRuns() {
        // A missing or unreadable list: an index built with no names answers as the search did before the list.
        val bare = InitialsSearch(chime2)
        assertFalse(bare.isListedName("john"))
        assertTrue(chime2Search.isListedName("john"))
        assertFalse(chime2Search.isListedName("John"))
        val unblocked = InitialsSearch.Options.KEYBOARD.copy(blockNames = false)
        for (short in listOf("hi j", "mnij", "wdywtg", "tysm W")) {
            assertEquals(short, requireNotNull(chime2Search.expand(short, "", 5, unblocked)),
                requireNotNull(bare.expand(short, "", 5, InitialsSearch.Options.KEYBOARD)))
        }
        // The file's own form: one name a line; blank lines and comments are not names.
        assertEquals(setOf("sam", "zoe"), InitialsSearch.namesOf(sequenceOf("sam", "", "# note", " zoe ")))
        // A byte-order mark before the first name, a carriage return or a tab after one: none of them hides a name.
        val marked = InitialsSearch.namesOf("\uFEFFjohn\r\n\tsam \r\n\uFEFF# note\r\n zoe\u00A0\n".lineSequence())
        assertEquals(setOf("john", "sam", "zoe"), marked)
        val withMark = InitialsSearch(chime2, marked)
        assertTrue(withMark.isListedName("john"))
        assertTrue(requireNotNull(withMark.expand("hi j", "", 5, InitialsSearch.Options.KEYBOARD)).none { "john" in wordsOf(it.text) })
    }

    /**
     * The December 7 review: "ty Sam" put "Thank you Sam." third, behind "Then you S___ at me.", because the
     * capitalized chunk was also read as a name slot and two initials. A chunk typed the way a name is
     * ([InitialsSearch.Options.spelledNames]) is that word and nothing else.
     */
    @Test fun aNameSpelledOutIsReadWholeAndNotAlsoAsInitials() {
        val split = InitialsSearch.Options.KEYBOARD.copy(spelledNames = false)
        assertEquals("Then you S___ at me.", keyboard("ty Sam", options = split).first().text)
        assertEquals(listOf("Thank you Sam.", "Thank your Sam.", "Thanks you Sam."), keyboard("ty Sam").map { it.text })
        for (short in listOf("ty Sam", "ty Zoë", "ty Al", "cu Mia tmrw", "ty Zorvella", "Sam ty", "Mia ty", "ty John", "hi Sam hru")) {
            val name = short.split(' ').first { it[0].isUpperCase() }
            val found = requireNotNull(chime2Search.expand(short, "", 10, InitialsSearch.Options.KEYBOARD))
            assertTrue(short, found.isNotEmpty())
            for (result in found) {
                assertTrue("$short -> ${result.text}", name in result.inserted.split(' ').map { it.trim('.', '?', '!') })
                assertEquals("$short -> ${result.text}", 0, result.slots)
                assertTrue("$short -> ${result.text}", ExpandGrammar.matches(short, result.text))
            }
        }
        // At the start of a sentence the keyboard hands over "Sam ty" with its capital (ExpandRequest.searchForm).
        assertTrue(keyboard("Sam ty").all { it.text.startsWith("Sam ") })
        assertEquals("Sam told you.", keyboard("Sam ty").first().text)
        // A name outside Chime's words, even a short one, is kept as typed and fed to Chime as an unknown word.
        assertEquals("Thank you Al.", keyboard("ty Al").first().text)
        // A lone capital is still a name left open, and a chunk starting with I keeps both readings.
        assertEquals("Thank you so much W___!", keyboard("tysm W").first().text)
        assertEquals(keyboard("Idk", options = split), keyboard("Idk"))
        assertEquals(keyboard("ty Idk", options = split), keyboard("ty Idk"))
        assertEquals(keyboard("ty Ian", options = split), keyboard("ty Ian"))
        // Capitals anywhere else keep their readings too: all capitals, a capital inside, a hyphen or an apostrophe.
        for (short in listOf("wdy WANT tg", "iPhone ia", "ty McCoy", "ty Mary-Jane", "ty Sam's", "tSish", "tfthS", "ÉCOLE")) {
            assertEquals(short, keyboard(short, options = split), keyboard(short))
        }
        for ((chunk, name) in listOf("Sam" to true, "Zoë" to true, "Al" to true, "Ὀδυσσεύς" to true, "W" to false, "Idk" to false, "I" to false,
            "sam" to false, "SAM" to false, "McCoy" to false, "Sam's" to false, "Mary-Jane" to false, "S4m" to false, "Élodie" to true)) {
            assertEquals(chunk, name, InitialsSearch.typedAsName(chunk))
        }
    }

    /** The December 7 review: Chime has a one-letter token "ü", which folds to "u", so "hru" offered "How r ü?" second. */
    @Test fun aOneLetterTokenOutsideAToZIsNotOfferedForAnInitial() {
        val odd = (0 until chime2.vocabSize).map { chime2.token(it) }
            .filter { it.codePointCount(0, it.length) == 1 && Character.isLetter(it.codePointAt(0)) && it[0] !in 'a'..'z' }
        assertEquals(listOf("ü", "鈥", "ñ", "é", "ù"), odd)
        val before = InitialsSearch.Options.KEYBOARD.copy(plainSingles = false)
        assertEquals(listOf("How r u?", "How r ü?", "He's really upset."), keyboard("hru", options = before).map { it.text })
        assertEquals(listOf("How r u?", "He's really upset.", "He's really ugly."), keyboard("hru").map { it.text })
        for (short in listOf("hru", "how r u", "cu", "wru", "tune", "hbu", "e", "n", "u", "ty u")) {
            val found = requireNotNull(chime2Search.expand(short, "", 10, InitialsSearch.Options.KEYBOARD))
            assertTrue(short, found.isNotEmpty())
            for (result in found) assertTrue("$short -> ${result.text}", wordsOf(result.text).none { it in odd })
        }
        // The ASCII letters stay words: "u", "r", "a" and "i" are how people write.
        assertEquals("How r u?", keyboard("hru").first().text)
        assertEquals("Call u soon.", keyboard("cu s").first().text)
        // Only the per-letter lists change: a word spelled with such a letter is still read whole, as typed.
        assertEquals("Thank you Zoë.", keyboard("ty Zoë").first().text)
        assertTrue(keyboard("ty é").isNotEmpty())
    }

    @Test fun theFirstWordCanKeepItsCase() {
        val options = InitialsSearch.Options.KEYBOARD.copy(capitalizeFirst = false)
        val lower = keyboard("wdywtg", options = options)
        val upper = keyboard("wdywtg")
        assertEquals(upper.map { it.text }, lower.map { it.text })
        assertEquals(upper.map { it.score }, lower.map { it.score })
        assertEquals("where do you want to go?", lower.first().display)
        assertEquals("where do you want to go?", lower.first().inserted)
        // "I" stays a capital wherever it is, and so does a spelled word typed with one.
        assertTrue(keyboard("ilu", options = options).first().inserted.startsWith("I "))
        assertTrue(keyboard("Zoë ty", options = options).all { it.inserted.startsWith("Zoë") || it.inserted.startsWith("Z") })
    }

    /**
     * An echo repeats the chunks as typed and expands nothing ("Tysm W___." for "tysm W", the run of initials read as an
     * unknown word). The Python search has no such rule; the keyboard drops echoes after the search while anything
     * expands, so they never take one of the few places, unless the person spelled out every word.
     */
    @Test fun anEchoOfWhatWasTypedNeverTakesAPlaceWhileSomethingExpands() {
        val withEchoes = InitialsSearch.Options.KEYBOARD.copy(dropEchoes = false)
        val tysm = requireNotNull(chime2Search.expand("tysm W", "", 5, withEchoes))
        assertTrue(tysm.map { it.text }.toString(), tysm.any { it.text == "Tysm W___." && !it.expanded && !it.spelled })
        for (short in listOf("tysm W", "wdywt go", "wdyw go", "cu Zorvella tmrw", "ty Zoë", "omw S")) {
            val found = keyboard(short)
            assertTrue(short, found.isNotEmpty())
            assertTrue("$short -> ${found.map { it.text }}", found.all { it.expanded })
        }
        // The same search, without the echoes: the scores and order of what stays are unchanged.
        val kept = requireNotNull(chime2Search.expand("tysm W", "", 5, InitialsSearch.Options.KEYBOARD))
        val expandedOnly = tysm.filter { it.expanded }
        assertEquals(expandedOnly, kept.take(expandedOnly.size))
        assertEquals(5, kept.size)
        // Words the person spelled out are a sentence too, and stay.
        val spelled = keyboard("see you soon")
        assertTrue(spelled.map { it.text }.toString(), spelled.any { it.text.startsWith("See you soon") && !it.expanded && it.spelled })
        assertTrue(keyboard("hi").any { !it.expanded && it.spelled })
        // With nothing that expands, an echo is all there is.
        assertEquals(listOf("42."), keyboard("42").map { it.text })
    }

    @Test fun oddInputNeverThrows() {
        // The review's reproduction overflowed the stack in the regular expression; it is refused before reading now.
        assertEquals(emptyList<InitialsSearch.Result>(),
            chime2Search.expand("a-".repeat(20000) + "a", "", 5, InitialsSearch.Options.KEYBOARD, deadlineNanos = 0L))
        for (short in listOf("", " ", "😊", "\u0301", "𐐀", "a\u0301b", "1,", ",1", "--", "'", "a".repeat(40)))
            requireNotNull(chime2Search.expand(short, "", 3, InitialsSearch.Options.KEYBOARD))
        // An Ethiopic digit is a number, as Python's isdigit says (the fixture's "tS ፩" case holds the ranking), and the
        // Aegean number one is not (the fixture's "tS 𐄇" case).
        assertTrue(keyboard("tS ፩").all { it.text.endsWith("፩.") || it.text.endsWith("፩?") || it.text.endsWith("፩!") })
        assertTrue(ExpandGrammar.digitFirst("፩"))
        assertFalse(ExpandGrammar.digitFirst("\uD800\uDD07"))
        assertFalse(ExpandGrammar.digitFirst("\u0C78"))
        assertTrue(ExpandGrammar.digitFirst("7"))
    }

    @Test fun aSearchPastItsDeadlineReturnsNothing() {
        assertNull(chime2Search.expand("wdywtg", "", 3, InitialsSearch.Options.KEYBOARD, deadlineNanos = System.nanoTime() - 1))
        assertEquals(emptyList<InitialsSearch.Result>(), chime2Search.expand("…", "", 3, InitialsSearch.Options.KEYBOARD))
    }
}
