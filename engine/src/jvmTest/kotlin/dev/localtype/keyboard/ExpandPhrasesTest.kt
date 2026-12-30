package dev.localtype.keyboard

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Expand's phrase store: held to Python's `PhraseMemory` where both apply (the fixture
 * `model/expand/phrase_fixture.py` writes), and to the keyboard's own rules: names as open slots, lookup that reads
 * the typed form as the search does, and a file that takes nothing but templates.
 */
class ExpandPhrasesTest {
    private class Memory(var saved: List<ExpandPhrases.Entry> = emptyList()) : ExpandPhrases.Store {
        var saves = 0
        override fun load() = saved
        override fun save(entries: List<ExpandPhrases.Entry>) { saved = entries; saves++ }
    }

    private fun store(vararg phrases: String, perKey: Int = ExpandPhrases.PER_KEY, total: Int = ExpandPhrases.TOTAL) =
        ExpandPhrases(Memory(), perKey, total).also { s -> phrases.forEach { assertTrue(it, s.confirm(it)) } }

    private fun ExpandPhrases.shown(form: String, sentenceStart: Boolean = true) = lookup(form, sentenceStart).map { it.display }

    private val fixture: JsonObject by lazy {
        JsonParser.parseString(javaClass.getResource("/phrase-memory.json")!!.readText()).asJsonObject
    }

    // ---- Parity with Python

    @Test fun keysAndNormalizedFormsMatchPython() {
        for (row in fixture.getAsJsonArray("keys").map { it.asJsonObject }) {
            val phrase = row["phrase"].asString
            assertEquals(phrase, row["key"].asString, ExpandPhrases.key(phrase))
            assertEquals(phrase, row["normalized"].asString, ExpandPhrases.normalized(phrase))
            assertTrue(phrase, ExpandPhrases.valid(phrase))
        }
    }

    @Test fun confirmationsLeaveWhatPythonHolds() {
        for (scenario in fixture.getAsJsonArray("scenarios").map { it.asJsonObject }) {
            val name = scenario["name"].asString
            val phrases = ExpandPhrases(Memory(), scenario["per_key"].asInt, scenario["total"].asInt)
            scenario.getAsJsonArray("confirm").forEach {
                val kept = phrases.confirm(it.asString)
                assertEquals(name, phrases.entries.any { entry ->
                    ExpandPhrases.normalized(entry.phrase) == ExpandPhrases.normalized(it.asString)
                }, kept)
            }
            val expected = scenario.getAsJsonArray("entries").map { it.asJsonObject["phrase"].asString to it.asJsonObject["uses"].asInt }
            assertEquals(name, expected, phrases.entries.map { it.phrase to it.uses })
            assertEquals(name, expected.size, phrases.size)
            for (lookup in scenario.getAsJsonArray("lookups").map { it.asJsonObject }) {
                val form = lookup["form"].asString
                val python = lookup.getAsJsonArray("phrases").map { it.asString }.take(ExpandPhrases.SHOWN)
                assertEquals("$name: $form", python, phrases.shown(form, sentenceStart = false))
            }
        }
    }

    @Test fun usesStopAt255() {
        val phrases = store()
        repeat(300) { phrases.confirm("on my way.") }
        assertEquals(listOf(ExpandPhrases.Entry("on my way.", 255, 300)), phrases.entries)
    }

    @Test fun showingEarnsNothing() {
        val phrases = store("on my way.")
        repeat(5) { phrases.lookup("omw", true) }
        assertEquals(1, phrases.entries.single().uses)
    }

    @Test fun aFullKeyDropsItsLowestRankedWhichCanBeTheNewOne() {
        val phrases = store("thank you.", "thank you.", "told you.", "told you.", "text you.", "text you.", "try yoga.", "try yoga.")
        // Every phrase under "ty" has two uses: a fifth, with one, is the lowest ranked and goes at once.
        val revision = phrases.revision
        assertFalse(phrases.confirm("trust yourself."))
        assertEquals(revision, phrases.revision)
        assertEquals(setOf("thank you.", "told you.", "text you.", "try yoga."), phrases.entries.map { it.phrase }.toSet())
        // With a one-use phrase in the list, the older one-use phrase makes room.
        val other = store("thank you.", "told you.", "text you.", "try yoga.")
        other.confirm("trust yourself.")
        assertEquals(setOf("told you.", "text you.", "try yoga.", "trust yourself."), other.entries.map { it.phrase }.toSet())
    }

    @Test fun theFirstWritingOfAPhraseIsKept() {
        val phrases = store("meet at 5?", "Meet at 5.")
        assertEquals(listOf(ExpandPhrases.Entry("meet at 5?", 2, 2)), phrases.entries)
    }

    @Test fun shortDigitGroupsDoNotBypassTheLimit() {
        for (phrase in listOf("call 555 1234.", "code 12-345.", "call １２ ３４５.", "code 𝟙𝟚 𝟛𝟜𝟝.")) {
            assertFalse(phrase, ExpandPhrases.valid(phrase))
        }
        assertTrue(ExpandPhrases.valid("meet at 7:30."))
    }

    @Test fun blockedSentencesDoNotConsumePlaces() {
        val phrases = store("thank you.", "told you.", "text you.", "try yoga.")
        assertEquals(listOf("Text you.", "Told you.", "Thank you."),
            phrases.lookup("ty", true) { !it.startsWith("Try") }.map { it.display })
        assertEquals("Tea.", store("tea.").lookup("tea", true).single().display)
    }

    // ---- Lookup

    @Test fun rankIsUsesThenRecencyAndAtMostThreeAreShown() {
        val phrases = store("thank you.", "told you.", "text you.", "try yoga.", "told you.")
        assertEquals(listOf("Told you.", "Try yoga.", "Text you."), phrases.shown("ty"))
        assertEquals(listOf("told you.", "try yoga.", "text you."), phrases.shown("ty", sentenceStart = false))
    }

    @Test fun aSpelledWordFindsWhatInitialsStored() {
        val phrases = store("where do you want to go?", "when do you want to go?")
        assertEquals(listOf("When do you want to go?", "Where do you want to go?"), phrases.shown("wdywtg"))
        assertEquals(listOf("When do you want to go?", "Where do you want to go?"), phrases.shown("wdy want tg"))
        assertEquals(listOf("Where do you want to go?"), phrases.shown("where dywtg"))
        assertEquals(emptyList<String>(), phrases.shown("wdy need tg"))
        assertEquals(emptyList<String>(), phrases.shown("wdywt"))
        assertEquals(emptyList<String>(), phrases.shown("wdywtgn"))
    }

    @Test fun aWordTypedWithoutItsApostropheIsThatWord() {
        val phrases = store("don't worry about it.")
        assertEquals(listOf("Don't worry about it."), phrases.shown("dont wai"))
        assertEquals(listOf("Don't worry about it."), phrases.shown("dwai"))
    }

    @Test fun numbersAreThemselves() {
        val phrases = store("meet at 5?", "see you at 7:30.")
        assertEquals(listOf("Meet at 5?"), phrases.shown("ma5"))
        assertEquals(emptyList<String>(), phrases.shown("ma6"))
        assertEquals(listOf("See you at 7:30."), phrases.shown("sya7:30"))
        assertEquals(listOf("See you at 7:30."), phrases.shown("sya 7:30"))
    }

    @Test fun iFormsKeepTheirCapitalAndOtherFirstWordsFollowTheSentence() {
        val phrases = store("I'm on my way.", "on my way.")
        assertEquals(listOf("I'm on my way."), phrases.shown("iomw", sentenceStart = false))
        assertEquals(listOf("on my way."), phrases.shown("omw", sentenceStart = false))
        assertEquals(listOf("On my way."), phrases.shown("omw", sentenceStart = true))
    }

    // ---- Names

    @Test fun aSlotStaysOpenForAnInitialAndTakesASpelledName() {
        val phrases = store("thank you S___.")
        val open = phrases.lookup("ty S", true).single()
        assertEquals("Thank you S___.", open.display)
        assertEquals("Thank you S.", open.inserted)
        assertEquals(1, open.slots)
        // A lowercase initial never brings a name back either: the slot stays open.
        assertEquals(listOf("Thank you S___."), phrases.shown("tys"))
        val named = phrases.lookup("ty Sam", true).single()
        assertEquals("Thank you Sam.", named.display)
        assertEquals("Thank you Sam.", named.inserted)
        assertEquals(0, named.slots)
        assertEquals("thank you S___.", named.phrase)
        // Another first letter is another name.
        assertEquals(emptyList<String>(), phrases.shown("ty Will"))
        assertEquals(emptyList<String>(), phrases.shown("ty W"))
    }

    @Test fun aCapitalInitialIsOnlyEverASlot() {
        val phrases = store("thank you so much.", "thank you S___ mine.")
        // A lowercase initial may be a word or a slot left open, so both fit; the newer one leads.
        assertEquals(listOf("Thank you S___ mine.", "Thank you so much."), phrases.shown("tysm"))
        assertEquals(listOf("Thank you S___ mine."), phrases.shown("tySm"))
        assertEquals(listOf("Thank you S___ mine."), phrases.shown("ty S m"))
    }

    @Test fun aSpelledNameNeverFillsAnOrdinaryWord() {
        val phrases = store("thank you so much.")
        assertEquals(emptyList<String>(), phrases.shown("ty Sam m"))
        assertEquals(emptyList<String>(), phrases.shown("ty So much"))
    }

    @Test fun eachSpelledNameGoesToItsOwnSlot() {
        val phrases = store("tell S___ and S___ i said hi.")
        assertEquals(listOf("Tell Sam and Sue I said hi.".replace(" I ", " i ")), phrases.shown("t Sam a Sue ish"))
        assertEquals(listOf("Tell Sam and S___ i said hi."), phrases.shown("t Sam aSish"))
        assertEquals(listOf("Tell S___ and Sue i said hi."), phrases.shown("tSa Sue ish"))
        // A name at the start of a sentence fills the first slot, and keeps the capital it has.
        val first = store("S___ told you.")
        assertEquals(listOf("Sam told you."), first.shown("Sam ty"))
        assertEquals(listOf("S___ told you."), first.shown("sty", sentenceStart = false))
    }

    @Test fun everythingOfferedIsALegalReading() {
        val phrases = store("where do you want to go?", "thank you S___.", "meet at 5?", "don't worry about it.", "I'm on my way.")
        for (form in listOf("wdywtg", "wdy want tg", "ty S", "tys", "ty Sam", "ma5", "dwai", "dont wai", "iomw", "i'm omw")) {
            val found = phrases.lookup(form, true)
            assertTrue(form, found.isNotEmpty())
            found.forEach { assertTrue("$form: ${it.inserted}", ExpandGrammar.matches(form, it.inserted)) }
        }
    }

    // ---- Templates

    private val names = setOf("sam", "sam's", "paris")
    private val words = setOf("thank", "you", "i", "i'm", "in", "see", "at", "the", "ok", "told", "meet", "call", "me", "will", "so", "much")
    private fun template(plain: String, form: String) = ExpandPhrases.template(plain, form, names::contains, words::contains)

    @Test fun aSlotTheSearchLeftOpenStaysOpen() {
        assertEquals("thank you W___.", template("thank you W___.", "ty W"))
    }

    @Test fun aWordTypedAsANameIsStoredAsASlot() {
        assertEquals("thank you S___.", template("thank you Sam.", "ty Sam"))
        // Even one that is also an ordinary word Chime has.
        assertEquals("thank you W___.", template("thank you Will.", "ty Will"))
        assertEquals("S___ told you.", template("Sam told you.", "Sam ty"))
    }

    @Test fun aListedNameIsStoredAsASlotHoweverItWasTyped() {
        assertEquals("thank you S___.", template("thank you sam.", "ty sam"))
        assertEquals("I'm in P___.", template("I'm in paris.", "i'm in paris"))
        assertEquals("see you at S___.", template("see you at sam's.", "sya sam's"))
    }

    @Test fun aWordChimeDoesNotHaveIsStoredAsASlot() {
        assertEquals("thank you Z___.", template("thank you zorvella.", "ty zorvella"))
        assertEquals("see you at the D___.", template("see you at the dojo.", "syat dojo"))
        assertEquals("OK thank you.", template("OK thank you.", "OK ty"))
    }

    @Test fun aNameIsNeverInWhatIsStored() {
        for ((plain, form) in listOf("thank you Sam." to "ty Sam", "thank you sam." to "ty sam", "call Zorvella." to "c Zorvella",
            "see you at sam's." to "sya sam's")) {
            val stored = template(plain, form)!!
            assertFalse(stored, Regex("(?i)sam|zorvella").containsMatchIn(stored))
        }
    }

    @Test fun longNumbersAndSentencesOfOnlySlotsAreNotRemembered() {
        assertEquals("meet at 5?", template("meet at 5?", "ma5"))
        assertEquals("meet at 7:30.", template("meet at 7:30.", "ma7:30"))
        assertEquals("see you in 2026.", template("see you in 2026.", "syi2026"))
        assertNull(template("call me at 5551234.", "cma5551234"))
        assertNull(template("call me at 555-1234.".replace("-", ""), "cma 5551234"))
        assertNull(template("S___ Z___.", "S Zorvella"))
    }

    @Test fun theSearchsSentencesBecomeTemplatesOnTheRealModel() {
        val search = InitialsSearch(chime2, expandNames)
        fun remembered(form: String): List<String> = search.expand(form, "", 5, InitialsSearch.Options.KEYBOARD)!!
            .mapNotNull { ExpandPhrases.template(it.plain, form, search::isListedName, search::isWord) }
        assertTrue(remembered("wdywtg").contains("where do you want to go?"))
        assertTrue(remembered("ty Sam").contains("thank you S___."))
        assertTrue(remembered("ty Sam").all { it.endsWith("S___.") })
        assertTrue(remembered("ty W").all { "W___" in it })
        assertTrue(remembered("ty Zorvella").contains("thank you Z___."))
        assertTrue(remembered("ty Zorvella").none { "orvella" in it })
        // What comes back for the same letters, and for another name spelled out.
        val phrases = store(remembered("ty Sam").first { it == "thank you S___." })
        assertTrue(phrases.shown("ty S").contains("Thank you S___."))
        assertTrue(phrases.shown("ty Sue").contains("Thank you Sue."))
        assertTrue(phrases.entries.none { "sam" in it.phrase.lowercase() })
    }

    // ---- What the store takes, and its file

    @Test fun onlyTemplatesAreHeld() {
        val phrases = store()
        for (bad in listOf("", " thank you.", "thank  you.", "thank you.\n", "thank\tyou", "call 5551234.", "S___ Z___.", "thank you ___.",
            "thank you S____.", "thank you S_.", "thank you <b>", "thank you ’s", "x".repeat(201), "5 10 15")) {
            assertFalse(bad, ExpandPhrases.valid(bad))
            assertFalse(bad, phrases.confirm(bad))
        }
        assertEquals(0, phrases.size)
    }

    @Test fun everyChangeIsSavedAndForgettingWorks() {
        val memory = Memory()
        val phrases = ExpandPhrases(memory)
        var changes = 0
        phrases.onChange = { changes++ }
        phrases.confirm("on my way.")
        phrases.confirm("thank you S___.")
        assertEquals(2, memory.saves)
        assertEquals(setOf("on my way.", "thank you S___."), memory.saved.map { it.phrase }.toSet())
        phrases.remove("on my way.")
        assertEquals(listOf("thank you S___."), memory.saved.map { it.phrase })
        assertEquals(emptyList<String>(), phrases.shown("omw"))
        phrases.remove("not there.")
        assertEquals(3, memory.saves)
        phrases.clear()
        assertEquals(emptyList<ExpandPhrases.Entry>(), memory.saved)
        assertEquals(0, phrases.size)
        assertEquals(4, changes)
        phrases.clear()
        assertEquals(4, memory.saves)
    }

    @Test fun aStoreReadBackRanksAndCountsAsBefore() {
        val memory = Memory()
        val first = ExpandPhrases(memory)
        listOf("thank you.", "told you.", "told you.", "on my way.", "text you.").forEach { first.confirm(it) }
        val file = ExpandPhraseCodec.encode(memory.saved)
        val again = ExpandPhrases(Memory(ExpandPhraseCodec.decode(file)))
        assertEquals(first.entries, again.entries)
        assertEquals(first.shown("ty"), again.shown("ty"))
        // The counter goes on from the newest entry, so a new confirmation is the most recent.
        again.confirm("try yoga.")
        assertEquals(listOf("Told you.", "Try yoga.", "Text you."), again.shown("ty"))
    }

    @Test fun aDamagedOrEditedFileLosesOnlyItsBadLines() {
        val file = ExpandPhraseCodec.HEADER + "\n" +
            "2\t5\ton my way.\n" +
            "x\t6\tthank you.\n" +
            "1\t7\tcall 5551234 now.\n" +
            "1\t-1\ttold you.\n" +
            "0\t8\ttext you.\n" +
            "1\t9\tthank you S___.\r\n" +
            "1\t10\n" +
            "3\t11\ton my way!\n" +
            "9999\t12\tlet me know.\n"
        val phrases = ExpandPhrases(Memory(ExpandPhraseCodec.decode(file)))
        assertEquals(listOf("let me know." to 255, "on my way." to 5, "thank you S___." to 1), phrases.entries.map { it.phrase to it.uses })
        assertEquals(emptyList<ExpandPhrases.Entry>(), ExpandPhraseCodec.decode("something else\n1\t1\ton my way.\n"))
        assertEquals(emptyList<ExpandPhrases.Entry>(), ExpandPhraseCodec.decode(""))
    }

    @Test fun aFileWithTooManyPhrasesKeepsTheLimits() {
        val sameKey = listOf("thank", "told", "text", "try", "trust", "teach").mapIndexed { i, word -> ExpandPhrases.Entry("$word you.", 6 - i, i.toLong()) }
        val others = (0 until 10).map { ExpandPhrases.Entry("${'a' + it}b c.", 1, 100L + it) }
        val phrases = ExpandPhrases(Memory(sameKey + others), perKey = 4, total = 8)
        assertEquals(8, phrases.size)
        // The four most used under "ty", and the four newest of the rest.
        assertEquals(listOf("thank you.", "told you.", "text you.", "try you."), phrases.entries.take(4).map { it.phrase })
        assertEquals(listOf("jb c.", "ib c.", "hb c.", "gb c."), phrases.entries.drop(4).map { it.phrase })
    }
}
