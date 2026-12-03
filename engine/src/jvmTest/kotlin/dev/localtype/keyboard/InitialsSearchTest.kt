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
private val chime2Search by lazy { InitialsSearch(chime2) }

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
     * (decoder corrections, spelled words as typed, name slots, length normalization) alone and together.
     */
    @Test fun reproducesPythonSearchWithTheSameInt8Weights() {
        assertEquals(fixture.getAsJsonObject("sha256")["cifg_int8.bin"].asString, hex(sha256(chime2Bytes)))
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
            )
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
        println("${cases.size()} Python cases ($withOptions with options), $results ranked results, maximum absolute score error $largestError")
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
