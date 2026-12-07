package dev.localtype.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expand's tool: which run before the caret it reads, the one edit a tap makes, and where it is offered. */
class ExpandTest {
    private class Editor(var text: String, var start: Int = text.length, var end: Int = start) {
        var commits = 0
        fun read() = VerifiedWordTransaction.Snapshot(text.substring(0, start), text.substring(end),
            EditorEditState.Selection(start, end), selected = text.substring(start, end).takeIf { start != end })
        fun select(a: Int, b: Int): Boolean { start = a; end = b; return true }
        fun commit(value: String): Boolean {
            commits++; text = text.substring(0, start) + value + text.substring(end)
            start += value.length; end = start; return true
        }
        fun range(a: Int, b: Int, value: String): Boolean { start = a; end = b; return commit(value) }
    }

    private fun snapshot(before: String, after: String = "", complete: Boolean = true) = VerifiedWordTransaction.Snapshot(
        before, after, EditorEditState.Selection(before.length, before.length), beforeComplete = complete)

    private fun found(before: String, after: String = "", complete: Boolean = true): ExpandRequest {
        val capture = ExpandRequest.capture(7, snapshot(before, after, complete))
        assertTrue("$before|$after -> $capture", capture is ExpandRequest.Capture.Found)
        return (capture as ExpandRequest.Capture.Found).request
    }

    private fun capture(before: String, after: String = "") = ExpandRequest.capture(7, snapshot(before, after))

    @Test fun theRunIsTheShortFormBeforeTheCaret() {
        found("wdywtg").run { assertEquals("wdywtg", run); assertEquals("wdywtg", short); assertTrue(sentenceStart); assertEquals("", context) }
        found("wdy want tg").run { assertEquals("wdy want tg", run); assertEquals("wdy want tg", short) }
        found("Thanks. Tysm W").run {
            assertEquals("Tysm W", run)
            // The keyboard capitalized the sentence's first letter on its own; the person typed the W.
            assertEquals("tysm W", short)
            assertEquals("Thanks.", context)
            assertTrue(sentenceStart)
        }
        found("Hey, wdywtg").run { assertEquals("wdywtg", run); assertFalse(sentenceStart); assertEquals("Hey,", context) }
        found("Dear Sam,\nWdywtg").run { assertEquals("wdywtg", short); assertTrue(sentenceStart); assertEquals("", context) }
        found("Meet at 7:30 S").run { assertEquals("Meet at 7:30 S", run); assertEquals("meet at 7:30 S", short) }
        found("a 1,000 b").run { assertEquals("a 1,000 b", run) }
        found("t well-known").run { assertEquals("t well-known", run) }
        found("ty Zoë").run { assertEquals("ty Zoë", short) }
        // A dash set off by spaces is punctuation, and so is an emoji.
        found("ok - wdywtg").run { assertEquals("wdywtg", run) }
        found("ty 😊 omw").run { assertEquals("omw", run) }
    }

    @Test fun aLoneICapitalizedByTheKeyboardIsNotAName() {
        assertEquals("ty i lu", found("Ty I lu").short)
        assertEquals("i'm ok", found("I'm ok").short)
        assertEquals("ok i’ll c", found("ok I’ll c").short)
        // Capitals the person typed stay names, and a first chunk in capitals stays as typed.
        assertEquals("tysm W", found("tysm W").short)
        assertEquals("OK wdywtg", found("OK wdywtg").short)
        assertEquals("so Sam wdywtg", found("So Sam wdywtg").short)
    }

    @Test fun aWordAutocorrectedAsItWasTypedIsReadAsTyped() {
        fun at(before: String, fix: ExpandRequest.Typed?, offset: Int = 100) = (ExpandRequest.capture(7,
            VerifiedWordTransaction.Snapshot(before, "", EditorEditState.Selection(offset + before.length, offset + before.length)),
            listOfNotNull(fix)) as ExpandRequest.Capture.Found).request
        // "tysm " became "them " at field offset 100; the run still shows "them W", and that is what a tap replaces.
        val request = at("them W", ExpandRequest.Typed(100, "them", "tysm"))
        assertEquals("them W", request.run)
        assertEquals("tysm W", request.short)
        assertEquals(WordEdits.Replacement(6, 0, "Thank you so much W!"), request.replacement("Thank you so much W!"))
        assertEquals("ok tysm W", at("Ok. ok them W", ExpandRequest.Typed(107, "them", "tysm")).short)
        // Anything that doesn't line up exactly is read as it stands.
        assertEquals("them W", at("them W", ExpandRequest.Typed(101, "them", "tysm")).short)
        assertEquals("them W", at("them W", ExpandRequest.Typed(100, "then", "tysm")).short)
        assertEquals("them W", at("them W", ExpandRequest.Typed(100, "the", "tysm")).short)
        assertEquals("them W", at("Hi. them W", ExpandRequest.Typed(100, "Hi.", "hi")).short)
        assertEquals("them W", at("them W", null).short)
    }

    @Test fun everyWordAutocorrectedInTheRunIsReadAsTyped() {
        fun at(before: String, vararg fixes: ExpandRequest.Typed, offset: Int = 100) = (ExpandRequest.capture(7,
            VerifiedWordTransaction.Snapshot(before, "", EditorEditState.Selection(offset + before.length, offset + before.length)),
            fixes.toList()) as ExpandRequest.Capture.Found).request
        // "tysm " became "them " and "thx " became "the ": both are read as typed, in whatever order they are given.
        val tysm = ExpandRequest.Typed(100, "them", "tysm")
        val thx = ExpandRequest.Typed(105, "the", "thx")
        val request = at("them the W", tysm, thx)
        assertEquals("them the W", request.run)
        assertEquals("tysm thx W", request.typed)
        assertEquals("tysm thx W", request.short)
        assertEquals("tysm thx W", at("them the W", thx, tysm).short)
        // What a tap replaces is still the field's text.
        assertEquals(WordEdits.Replacement(10, 0, "Thank you so much thanks W!"), request.replacement("Thank you so much thanks W!"))
        // One that no longer lines up is left as it stands; the other is still read as typed.
        assertEquals("tysm the W", at("them the W", tysm, ExpandRequest.Typed(106, "the", "thx")).short)
        assertEquals("theme thx W", at("theme the W", tysm, ExpandRequest.Typed(106, "the", "thx")).short)
        // Two records for the same place: the first that fits is used once.
        assertEquals("tysm the W", at("them the W", tysm, ExpandRequest.Typed(100, "them", "tyvm")).short)
        // A record of something that was not one word is never used.
        assertEquals("them the W", at("them the W", ExpandRequest.Typed(100, "them", "ty sm")).short)
        // The lone I the keyboard capitalized after a corrected word is still the keyboard's.
        assertEquals("tysm i lu", at("them I lu", tysm).short)
    }

    /**
     * The review of December 7: eight "thhe" corrected to "the" show 24 letters and were typed as 32. The limits are
     * on the letters the search reads, so they are counted after the typed words are put back.
     */
    @Test fun theLetterLimitCountsTheWordsAsTyped() {
        val shown = List(8) { "the" }.joinToString(" ")
        assertEquals(24, ExpandRequest.steps(shown))
        val fixes = List(8) { ExpandRequest.Typed(100 + 4 * it, "the", "thhe") }
        fun at(before: String, corrected: List<ExpandRequest.Typed>) = ExpandRequest.capture(7,
            VerifiedWordTransaction.Snapshot(before, "", EditorEditState.Selection(100 + before.length, 100 + before.length)), corrected)
        // Uncorrected, the whole run is read.
        assertEquals(shown, (at(shown, emptyList()) as ExpandRequest.Capture.Found).request.short)
        // As typed it is 32 letters: the first two chunks stay in the field as context, as for any long run.
        val request = (at(shown, fixes) as ExpandRequest.Capture.Found).request
        assertEquals(List(6) { "thhe" }.joinToString(" "), request.typed)
        assertEquals(ExpandRequest.MAX_STEPS, ExpandRequest.steps(request.typed))
        assertEquals(List(6) { "the" }.joinToString(" "), request.run)
        assertEquals("the the", request.context)
        assertFalse(request.sentenceStart)
        assertEquals(WordEdits.Replacement(23, 0, "x"), request.replacement("x"))
        // The chunk limit is unchanged by a correction, and a single chunk typed too long is refused, not cut.
        val long = "x".repeat(ExpandRequest.MAX_STEPS)
        assertTrue(at(long, emptyList()) is ExpandRequest.Capture.Found)
        assertSame(ExpandRequest.Capture.TooLong, at(long, listOf(ExpandRequest.Typed(100, long, long + "y"))))
        assertSame(ExpandRequest.Capture.TooLong, at("ok $long", listOf(ExpandRequest.Typed(103, long, long + "y"))))
        assertEquals("ok", (at("ok $long", emptyList()) as ExpandRequest.Capture.Found).request.context)
    }

    private fun result(text: String, expanded: Boolean = true, spelled: Boolean = false) =
        InitialsSearch.Result(text, -1.0, expanded = expanded, spelled = spelled)

    /**
     * "Sam ty" at a sentence's start: the keyboard typed the capital, so the person may have meant a name or initials.
     * The name reading keeps the first two places and the initials reading's best sentence takes the third.
     */
    @Test fun aNameKeptAtASentenceStartLeavesAPlaceForTheInitialsReading() {
        val request = found("Sam ty")
        val named = listOf(result("Sam told you."), result("Sam to you."), result("Sam trusted you."), result("Sam thanked you."))
        val initials = listOf(result("She asked me to yell."), result("She asked me to you."), result("Send a message to you."))
        assertEquals(listOf("Sam told you.", "Sam to you.", "She asked me to yell.", "Sam trusted you.", "Sam thanked you."),
            request.choose(named, initials) { false }.map { it.text })
        // With no second reading it is the plain choice.
        assertEquals(request.choose(named) { false }, request.choose(named, emptyList()) { false })
        // A sentence both readings found is not shown twice: the next one of the initials reading takes the place.
        assertEquals(listOf("Sam told you.", "Sam to you.", "Send a message to you.", "Sam trusted you."),
            request.choose(named.take(3), listOf(result("Sam to you."), result("Send a message to you."))) { false }.map { it.text })
        // One that is the name reading's third moves up and is not repeated after it.
        assertEquals(listOf("Sam told you.", "Sam to you.", "Sam trusted you.", "Sam thanked you."),
            request.choose(named, listOf(result("Sam told you."), result("Sam trusted you."))) { false }.map { it.text })
        // The word filter and the echo rule apply to the second reading too.
        assertEquals(listOf("Sam told you.", "Sam to you.", "Send a message to you.", "Sam trusted you.", "Sam thanked you."),
            request.choose(named, listOf(result("She asked me to yell."), result("Sam ty.", expanded = false), result("Send a message to you."))) { it == "yell" }.map { it.text })
        // Fewer than two name sentences: the other reading follows what there is.
        assertEquals(listOf("Sam told you.", "She asked me to yell."), request.choose(named.take(1), initials) { false }.map { it.text })
        assertEquals(listOf("She asked me to yell."), request.choose(emptyList(), initials) { false }.map { it.text })
    }

    /** The same on the real search, as the worker runs it ([ExpandRequest.search]) and the page's copy does. */
    @Test fun samTyOffersTwoSentencesWithSamAndOneFromTheInitials() {
        val model = CifgModel.load(File("src/main/assets/cifg_int8.bin").readBytes())
        val names = File("src/main/assets/${InitialsSearch.NAMES_ASSET}").useLines { InitialsSearch.namesOf(it) }
        val index = InitialsSearch(model, names)
        fun shown(before: String): List<String> {
            val request = found(before)
            val options = InitialsSearch.Options.KEYBOARD.copy(capitalizeFirst = request.sentenceStart, dropEchoes = false)
            val searched = ExpandRequest.search(index, request.typed, request.sentenceStart, request.context, ExpandWorker.ASKED, options)
            return request.choose(searched.found!!, searched.alternative) { false }.take(ExpandWorker.SHOWN).map { it.display }
        }
        assertEquals(listOf("Sam told you.", "Sam to you.", "She asked me to yell."), shown("Sam ty"))
        // Only that rule searches twice: after the start of a sentence the capital is the person's own.
        assertEquals(listOf("thank you Sam.", "thank your Sam.", "thanks your Sam."), shown("ok, ty Sam"))
        assertEquals(listOf("Thank you Sam.", "Thank your Sam.", "Thanks you Sam."), shown("Ty Sam"))
        assertEquals(listOf("He's in jail.", "He is jealous.", "He's in japan."), shown("hi j"))
        val twice = ExpandRequest.search(index, "Sam ty", true, "", 3, InitialsSearch.Options.KEYBOARD)
        assertTrue(twice.alternative.isNotEmpty() && twice.alternative.none { it.text.startsWith("Sam ") })
        assertTrue(ExpandRequest.search(index, "Sam ty", false, "", 3, InitialsSearch.Options.KEYBOARD).alternative.isEmpty())
        assertTrue(ExpandRequest.search(index, "tysm W", true, "", 3, InitialsSearch.Options.KEYBOARD).alternative.isEmpty())
        // Out of time before the first search ends: nothing; the one budget covers both.
        assertNull(ExpandRequest.search(index, "Sam ty", true, "", 3, InitialsSearch.Options.KEYBOARD, deadlineNanos = System.nanoTime() - 1).found)
    }

    @Test fun aListedFirstNameThatStartsTheSentenceKeepsItsCapital() {
        val listed = { word: String -> word in setOf("sam", "sam's", "ian", "zoe", "ty", "s") }
        // The keyboard typed the capital, but "Sam" and more chunks is a name and initials, not s, a, m.
        assertEquals("Sam ty", ExpandRequest.searchForm("Sam ty", true, listed))
        assertEquals("Sam  ty", ExpandRequest.searchForm("Sam  ty", true, listed))
        // Alone, or not on the list, the first chunk is read as before.
        assertEquals("sam", ExpandRequest.searchForm("Sam", true, listed))
        assertEquals("tysm W", ExpandRequest.searchForm("Tysm W", true, listed))
        assertEquals("wdywtg", ExpandRequest.searchForm("Wdywtg", true, listed))
        assertEquals("s ty", ExpandRequest.searchForm("S ty", true, listed))
        // "Ty" is on the list, and "ty" is "thank you" far more often: two letters stay initials, as before.
        assertEquals("ty W", ExpandRequest.searchForm("Ty W", true, listed))
        assertEquals("ty Sam", ExpandRequest.searchForm("Ty Sam", true, listed))
        // The search reads a chunk starting with I both ways and the open I wins, so an I name stays initials too.
        assertEquals("ian ty", ExpandRequest.searchForm("Ian ty", true, listed))
        // The list has possessives so they are never guessed; typed, one is not a chunk of plain letters and is read as before.
        assertEquals("sam's ty", ExpandRequest.searchForm("Sam's ty", true, listed))
        // Without the list nothing changes, and after the start of a sentence a capital was always the person's.
        assertEquals("sam ty", ExpandRequest.searchForm("Sam ty", true))
        assertEquals("Sam ty", ExpandRequest.searchForm("Sam ty", false, listed))
        assertEquals("ty Sam", ExpandRequest.searchForm("ty Sam", false, listed))
        // The list holds plain lowercase names: an accent or other capitals do not match it.
        assertEquals("zoë ty", ExpandRequest.searchForm("Zoë ty", true, listed))
        assertEquals("SAM ty", ExpandRequest.searchForm("SAM ty", true, listed))
        // The request keeps both: the form without the list, and the one the worker asks for once it has the list.
        val request = found("Thanks. Sam ty")
        assertEquals("Sam ty", request.run)
        assertEquals("sam ty", request.short)
        assertEquals("Sam ty", request.shortWith(listed))
        assertEquals("sam ty", request.shortWith { false })
        assertEquals("ty Sam", found("Hey, ty Sam").shortWith(listed))
        // A lone I is still the keyboard's with the list.
        assertEquals("Sam i lu", found("Sam I lu").shortWith(listed))
        // The word filter reads the same words either way.
        assertTrue(request.allows("Sam thank you.") { it == "sam" })
    }

    @Test fun nothingToExpandSaysSo() {
        for (before in listOf("", "   ", "Hello.", "Hello. ", "😊", "ok -", "?!")) {
            assertSame(before, ExpandRequest.Capture.Nothing, capture(before))
        }
        assertSame(ExpandRequest.Capture.Nothing, ExpandRequest.capture(7, null))
    }

    @Test fun theCaretInsideAWordOrASelectionIsRefused() {
        assertSame(ExpandRequest.Capture.NotAtEnd, capture("wdy", "wtg"))
        assertSame(ExpandRequest.Capture.NotAtEnd, capture("wdy", "-tg"))
        assertSame(ExpandRequest.Capture.NotAtEnd, ExpandRequest.capture(7,
            VerifiedWordTransaction.Snapshot("ty ", "", EditorEditState.Selection(0, 3), selected = "ty ")))
        // Text after the caret that starts with a space is left alone.
        assertEquals("wdywtg", found("wdywtg", " later").run)
    }

    @Test fun spacesAfterTheRunStayAfterTheSentence() {
        val request = found("wdywtg  ")
        assertEquals("wdywtg", request.run)
        assertEquals("  ", request.trailing)
        assertEquals("wdywtg  ", request.replaced)
        assertEquals(WordEdits.Replacement(8, 0, "Where do you want to go?  "), request.replacement("Where do you want to go?"))
    }

    @Test fun aLongRunLeavesItsFirstWordsAsContextAndATooLongOneIsRefused() {
        val request = found("so I was thinking we could go out tonight wdywtg")
        assertEquals("could go out tonight wdywtg", request.run)
        assertEquals("so I was thinking we", request.context)
        assertFalse(request.sentenceStart)
        assertTrue(ExpandRequest.steps(request.run) <= ExpandRequest.MAX_STEPS)
        val chunks = found("a b c d e f g h i j k l")
        assertEquals(ExpandRequest.MAX_CHUNKS, chunks.run.split(' ').size)
        assertSame(ExpandRequest.Capture.TooLong, capture("x".repeat(ExpandRequest.MAX_STEPS + 1)))
        assertEquals(ExpandRequest.MAX_STEPS, found("x".repeat(ExpandRequest.MAX_STEPS)).run.length)
        // A run that reaches the start of a clipped read may go on before it, so it is not read at all.
        assertSame(ExpandRequest.Capture.Nothing, ExpandRequest.capture(7, snapshot("wdywtg", complete = false)))
        assertEquals("wdywtg", found("Earlier text. wdywtg", complete = false).run)
    }

    @Test fun theRowShowsAsManySentencesAsCanBeRead() {
        // 411 dp with the emoji face and the tools handle: 301 dp for the row.
        val pixel = StripTools.rowWidth(411, emojiButton = true) - StripTools.STRIP_FIXED_DP
        assertEquals(301, pixel)
        assertEquals(3, ExpandRequest.shownChoices(pixel, 1f, 3))
        assertEquals(2, ExpandRequest.shownChoices(pixel, 1.3f, 3))
        assertEquals(2, ExpandRequest.shownChoices(StripTools.rowWidth(360, emojiButton = true) - StripTools.STRIP_FIXED_DP, 1f, 3))
        assertEquals(1, ExpandRequest.shownChoices(150, 2f, 3))
        assertEquals(1, ExpandRequest.shownChoices(301, 1f, 1))
        assertEquals(3, ExpandRequest.shownChoices(700, 0.85f, 5))
    }

    @Test fun stepsCountLettersAndWholeNumbers() {
        assertEquals(6, ExpandRequest.steps("wdywtg"))
        assertEquals(3, ExpandRequest.steps("ma5"))
        assertEquals(2, ExpandRequest.steps("a7:30"))
        assertEquals(3, ExpandRequest.steps("p 1,000 x"))
        assertEquals(2, ExpandRequest.steps("I'm"))
        assertEquals(0, ExpandRequest.steps("- '"))
    }

    @Test fun sentenceStarts() {
        for (text in listOf("", "  ", "Done. ", "Really?", "Wow!", "Well…", "He said \"go.\" ", "(Yes.) ", "Hi,\n", "Hi,\n  "))
            assertTrue(text, ExpandRequest.sentenceStart(text))
        for (text in listOf("Hey, ", "I think ", "and", "5 "))
            assertFalse(text, ExpandRequest.sentenceStart(text))
    }

    @Test fun aTapEditsOnlyTheFieldItWasPlannedFor() {
        val request = found("Hi. wdywtg")
        assertTrue(request.matches(7, snapshot("Hi. wdywtg")))
        assertFalse(request.matches(8, snapshot("Hi. wdywtg")))
        assertFalse(request.matches(7, snapshot("Hi. wdywtgx")))
        assertFalse(request.matches(7, snapshot("Hi. wdywtg", " more")))
        assertFalse(request.matches(7, null))
    }

    @Test fun theReplacementIsOneVerifiedEditThatKeepsTheRestOfTheField() {
        for (direct in listOf(true, false)) {
            val editor = Editor("Hi. wdy want tg", start = 15).apply { text += " and more"; }
            val request = (ExpandRequest.capture(1, editor.read()) as ExpandRequest.Capture.Found).request
            val edit = request.replacement("Where do you want to go?")
            assertEquals(edit, VerifiedWordTransaction.apply(edit, request.snapshot, direct, editor::read, editor::range, editor::select, editor::commit))
            assertEquals("Hi. Where do you want to go? and more", editor.text)
            assertEquals("Hi. Where do you want to go?".length, editor.start)
            assertEquals(1, editor.commits)
        }
    }

    @Test fun aStaleReadIsRefusedRatherThanEditingTheWrongPlace() {
        val editor = Editor("ok wdywtg")
        val request = (ExpandRequest.capture(1, editor.read()) as ExpandRequest.Capture.Found).request
        // The app changed the text after Expand read it: the plan no longer matches, and the compatibility path
        // (select, then verify the selection) finds a different range and leaves the text alone.
        editor.text = "ok, wdywtg"
        editor.start = editor.text.length
        editor.end = editor.start
        assertFalse(request.matches(1, editor.read()))
        val edit = request.replacement("Where do you want to go?")
        assertNull(VerifiedWordTransaction.apply(edit, request.snapshot, false, editor::read, editor::range, editor::select, editor::commit))
        assertEquals("ok, wdywtg", editor.text)
        assertEquals(0, editor.commits)
    }

    /**
     * The review's reproductions (December 3): a read that trails the field, a clipped read, and a second Expand after
     * an edit that could not be verified. Each refuses now, rather than editing the wrong place.
     */
    @Test fun aReadThatTrailsTheKeyboardsOwnCaretIsRefused() {
        // The field holds "wdyx": the x has landed, so the keyboard expects the caret at 4, but the read still says "wdy|".
        val trailing = VerifiedWordTransaction.Snapshot("wdy", "", EditorEditState.Selection(3, 3))
        assertSame(ExpandRequest.Capture.Stale, ExpandRequest.capture(7, trailing, expected = EditorEditState.Selection(4, 4)))
        // A read that agrees with the keyboard is fine, and so is one where the keyboard does not know the caret.
        assertTrue(ExpandRequest.capture(7, trailing, expected = EditorEditState.Selection(3, 3)) is ExpandRequest.Capture.Found)
        assertTrue(ExpandRequest.capture(7, trailing, expected = null) is ExpandRequest.Capture.Found)
    }

    @Test fun afterAnUnverifiedExpandNothingIsTrustedUntilTheCaretIsKnownAgain() {
        // The editor kept answering "wdywtg|" after the sentence went in; the keyboard no longer knows the caret.
        val stale = VerifiedWordTransaction.Snapshot("wdywtg", "", EditorEditState.Selection(6, 6))
        assertSame(ExpandRequest.Capture.Stale, ExpandRequest.capture(7, stale, expected = null, resynced = false))
        // Once a fresh read and a caret report agree, the keyboard knows the caret, and a read must match it.
        assertSame(ExpandRequest.Capture.Stale, ExpandRequest.capture(7, stale, expected = EditorEditState.Selection(24, 24), resynced = false))
        assertTrue(ExpandRequest.capture(7, stale, expected = EditorEditState.Selection(6, 6), resynced = false) is ExpandRequest.Capture.Found)
    }

    @Test fun aClippedReadMustShowWhereTheRunStarts() {
        fun clipped(before: String) = ExpandRequest.capture(7,
            VerifiedWordTransaction.Snapshot(before, "", EditorEditState.Selection(100, 100), beforeComplete = false))
        // " want tg" may be the end of "wdy want tg", and ":30" of "7:30".
        assertSame(ExpandRequest.Capture.Nothing, clipped(" want tg"))
        assertSame(ExpandRequest.Capture.Nothing, clipped("want tg"))
        assertSame(ExpandRequest.Capture.Nothing, clipped(":30"))
        assertSame(ExpandRequest.Capture.Nothing, clipped("  ma 5"))
        // A sentence's end, a line break or a comma inside the read is a boundary.
        assertEquals("wdywtg", (clipped("…ok. wdywtg") as ExpandRequest.Capture.Found).request.run)
        assertEquals("wdy want tg", (clipped("x\nwdy want tg") as ExpandRequest.Capture.Found).request.run)
        assertEquals("a 7:30", (clipped("ok, a 7:30") as ExpandRequest.Capture.Found).request.run)
    }

    @Test fun aSentenceWithAWordTheStripWouldNotOfferIsLeftOut() {
        val swear = { word: String -> word == "fuck" }
        assertFalse(ExpandRequest.allowed("What the fuck?", "wtf", swear))
        // A word the person typed in full is theirs.
        assertTrue(ExpandRequest.allowed("What the fuck?", "what the fuck", swear))
        assertTrue(ExpandRequest.allowed("What the fuck?", "wt fuck", swear))
        assertTrue(ExpandRequest.allowed("Where do you want to go?", "wdywtg", swear))
        assertEquals(listOf("don't", "go", "well-known", "zoë"), ExpandRequest.words("Don’t go, well-known Zoë!"))
        // The service filters with the strip's own exclusions: slurs, blocked words, and swear words while they're off.
        val service = File("src/main/java/dev/localtype/keyboard/LocalTypeInputMethodService.kt").readText()
        val rule = service.substringAfter("private fun expandSentenceAllowed").substringBefore("\n    }")
        for (part in listOf("SuggestionWordRules.isExcluded", "personallyBlocked", "profanityAllowed", "profanityWords"))
            assertTrue(part, part in rule)
    }

    /** The re-review's reproductions (December 3, second round). */
    @Test fun aSelectionReadThatShowsALetterAfterTheRunStopsTheEdit() {
        // The field holds "wdyx"; the plain read and the keyboard's own count both still say "wdy|", but the read taken
        // after selecting the run shows the x after it.
        var text = "wdyx"; var selStart = 3; var selEnd = 3; var selected = false; var commits = 0
        val stale = VerifiedWordTransaction.window("wdy", 0, 3, 3, ExpandRequest.LIMIT)!!
        val request = (ExpandRequest.capture(1, stale, expected = EditorEditState.Selection(3, 3)) as ExpandRequest.Capture.Found).request
        val edit = request.replacement("Where do you?")
        val read = { if (!selected) stale else VerifiedWordTransaction.window(text, 0, selStart, selEnd, ExpandRequest.LIMIT) }
        val select = { a: Int, b: Int -> selStart = a; selEnd = b; selected = true; true }
        val commit = { v: String -> commits++; text = text.substring(0, selStart) + v + text.substring(selEnd); selStart += v.length; selEnd = selStart; true }
        // Unguarded, the compatibility path commits "Where do you?x" and reports success (reproduced first).
        assertEquals(edit, VerifiedWordTransaction.apply(edit, request.snapshot, false, read, { _, _, _ -> false }, select, commit))
        assertEquals("Where do you?x", text)
        // Guarded as Expand's edit is, it refuses before sending anything.
        text = "wdyx"; selStart = 3; selEnd = 3; selected = false; commits = 0
        assertNull(VerifiedWordTransaction.apply(edit, request.snapshot, false, request.sameAfter(read), { _, _, _ -> false }, select, commit))
        assertEquals("wdyx", text)
        assertEquals(0, commits)
        // A read that agrees passes the guard.
        val clean = VerifiedWordTransaction.window("ok wdy", 0, 6, 6, ExpandRequest.LIMIT)!!
        val fine = (ExpandRequest.capture(1, clean) as ExpandRequest.Capture.Found).request
        assertEquals(clean, fine.sameAfter { clean }())
    }

    @Test fun theTypedWordExceptionUsesTheLettersAsTyped() {
        val request = (ExpandRequest.capture(7, VerifiedWordTransaction.Snapshot("them W", "", EditorEditState.Selection(106, 106)),
            listOf(ExpandRequest.Typed(100, "them", "tysm"))) as ExpandRequest.Capture.Found).request
        // "tysm" became "them" as it was typed: "them" was not typed, so an excluded "them" stays excluded.
        assertFalse(request.allows("Them W.") { it == "them" })
        assertTrue(request.allows("Thank you so much W!") { it == "them" })
        assertTrue(found("what the fuck").allows("What the fuck?") { it == "fuck" })
    }

    @Test fun anEchoStandsInOnlyWhenTheFilterLeavesNothingThatExpands() {
        val request = found("tysm W")
        val found = listOf(result("Thank you so much W___!", true), result("Tysm W___.", false), result("Thank you so many W___!", true),
            result("Tell your sister more W___.", true))
        // Nothing excluded: the echo goes.
        assertEquals(listOf("Thank you so much W___!", "Thank you so many W___!", "Tell your sister more W___."),
            request.choose(found) { false }.map { it.text })
        // "thank" excluded: an expanding sentence further down is still shown, not the echo.
        assertEquals(listOf("Tell your sister more W___."), request.choose(found) { it == "thank" }.map { it.text })
        // Everything that expands excluded: the echo is all there is.
        assertEquals(listOf("Tysm W___."), request.choose(found) { it == "thank" || it == "tell" }.map { it.text })
        // The worker asks for enough to cover both filters.
        assertTrue(ExpandWorker.ASKED >= 3 * ExpandWorker.SHOWN)
    }

    @Test fun theServiceKeepsExpandIdleAndWaitsForItsFilter() {
        val service = File("src/main/java/dev/localtype/keyboard/LocalTypeInputMethodService.kt").readText()
        // Typing with Expand never tapped does nothing extra: the first thing dismissExpand does is return when idle.
        val dismiss = service.substringAfter("private fun dismissExpand() {").substringBefore("\n    }")
        val firstStatement = dismiss.lines().map { it.trim() }.first { it.isNotEmpty() && !it.startsWith("//") }
        assertEquals("if (expandRequest == null && pendingExpandAnswer == null && expandRow?.visibility != View.VISIBLE) return", firstStatement)
        // TalkBack on ✕ or the message goes to the handle too.
        assertTrue("expandDismiss?.isAccessibilityFocused" in dismiss)
        // With swear words off, no sentence is shown or taken before their list has loaded.
        val answer = service.substringAfter("private fun onExpandAnswer").substringBefore("\n    }\n")
        assertTrue("!expandFilterReady()" in answer && "pendingExpandAnswer = id to answer" in answer)
        assertTrue(Regex("""fun expandFilterReady\(\): Boolean = profanityAllowed \|\| dictionaryReady""").containsMatchIn(service))
        assertTrue(Regex("""expandSentenceAllowed\([^)]*\): Boolean =\s+expandFilterReady\(\) &&""").containsMatchIn(service))
        // The edit's reads are guarded, and the engine leaves the echo rule to ExpandRequest.choose.
        assertTrue("readGuard = request::sameAfter" in service)
        assertTrue("dropEchoes = false" in service && "request.choose(answer.results" in service)
    }

    /**
     * A word autocorrect changed in the run is read as typed for as long as it stands there, not only while the
     * correction can be undone. The record is dropped by what ends ownership of typed text, and never made where
     * Expand is not offered (a password, incognito or Private for now field).
     */
    @Test fun theServiceKeepsCorrectionsOnlyWhileTheRunIsItsOwn() {
        val service = File("src/main/java/dev/localtype/keyboard/LocalTypeInputMethodService.kt").readText()
        fun body(signature: String) = service.substringAfter(signature).substringBefore("\n    }\n")
        // Expand reads the record, not the five-second Undo.
        val run = body("private fun expandRun() {")
        assertTrue("expandCorrections.typed(correctionIdentity())" in run)
        assertFalse("recentCorrection" in run)
        // Recorded only with a verified correction, and only where Expand is offered.
        assertEquals(2, Regex("""expandOffered\(\)\) expandCorrections\.corrected\(""").findAll(service).count())
        assertEquals(2, Regex("""expandCorrections\.corrected\(""").findAll(service).count())
        // Every edit that is not a plain append reaches it, with where the edit starts or nothing when that is unknown.
        val markEdit = body("private fun markEdit(")
        assertTrue("if (!plainAppend && expandCorrections.size > 0) expandCorrections.edited(" in markEdit)
        assertTrue("expandCorrections.edited(edit.start)" in body("private fun applyRange("))
        // A caret move, another field, Private for now, Forget learned words and the tap itself end it.
        for (signature in listOf("private fun caretLeftOwnPosition() {", "override fun onStartInputView(", "override fun onFinishInputView(",
            "private fun privateForNow() {", "private fun reloadLearnedIfChanged(): Boolean {", "private fun acceptExpand(")) {
            assertTrue(signature, "expandCorrections.clear()" in body(signature))
        }
        // Forget learned words and Private for now also put away sentences made from what was typed: the row, the
        // request and any answer waiting go before the record does.
        for (signature in listOf("private fun privateForNow() {", "private fun reloadLearnedIfChanged(): Boolean {")) {
            val text = body(signature)
            assertTrue(signature, "dismissExpand()" in text && text.indexOf("dismissExpand()") < text.indexOf("expandCorrections.clear()"))
        }
        // The worker is handed the typed run, never the request, and lets go of it on cancel: its queued task holds
        // only the request's number, so a request dismissed while the model loads leaves nothing typed behind.
        assertTrue("worker.expand(id, request.typed, request.sentenceStart, request.context, options)" in run)
        val worker = File("src/main/java/dev/localtype/keyboard/ExpandWorker.kt").readText()
        assertTrue("h.postAtTime({ run(id) }, TOKEN" in worker)
        val cancel = worker.substringAfter("fun cancel() {").substringBefore("\n    }")
        assertTrue("job = null" in cancel && "latest++" in cancel)
        assertTrue("val job = this.job?.takeIf { it.id == id } ?: return" in worker)
        assertFalse("ExpandRequest.Capture" in worker || "snapshot" in worker)
        // A caret the editor re-anchored: where the earlier corrections stand is no longer known.
        assertTrue("expandCorrections.clear()" in service.substringAfter("Revisit.SELECTION_REANCHORED)").substringBefore("} else {"))
        // It changes nothing about Undo, Delete or the correction row: those never read it.
        for (signature in listOf("private fun undoAutocorrect(", "private fun undoRecentCorrection() {", "private fun showCorrectionFeedback("))
            assertFalse(signature, "expandCorrections" in body(signature))
    }

    @Test fun expandIsATool() {
        assertEquals("expand", StripTool.EXPAND.id)
        assertEquals(StripTools.Group.WRITE, StripTool.EXPAND.group)
        val field = StripTools.Field(voice = true, proofread = true, passwords = true, expand = true)
        assertTrue(StripTool.EXPAND in StripTools.panel(field).toMap().getValue(StripTools.Group.WRITE))
        // In the built-in row on a 411 dp phone with the emoji face beside it.
        assertEquals(listOf(StripTool.CLIPBOARD, StripTool.PASSWORDS, StripTool.VOICE, StripTool.EXPAND, StripTool.SETTINGS),
            StripTools.row(StripTools.rowWidth(411, emojiButton = true), field, inStrip = setOf(StripTool.EMOJI)))
    }

    @Test fun expandIsNeitherOfferedNorRunWhereTheFieldIsPrivate() {
        val noExpand = StripTools.Field(voice = true, proofread = true, passwords = true, expand = false)
        assertFalse(StripTools.offered(StripTool.EXPAND, noExpand))
        assertFalse(StripTool.EXPAND in StripTools.panel(noExpand).flatMap { it.second })
        assertFalse(StripTool.EXPAND in StripTools.row(900, noExpand))
        val plain = GestureRules.State(enabled = false)
        assertTrue(StripTools.allowed(StripTool.EXPAND, plain))
        assertFalse(StripTools.allowed(StripTool.EXPAND, plain.copy(sensitive = true)))
        assertFalse(StripTools.allowed(StripTool.EXPAND, plain.copy(learning = false)))
        assertFalse(StripTools.allowed(StripTool.EXPAND, plain.copy(terminal = true)))
        // The service offers it only with suggestions, learning, no password and English (expandOffered).
        val service = File("src/main/java/dev/localtype/keyboard/LocalTypeInputMethodService.kt").readText()
        val rule = Regex("""private fun expandOffered\(\): Boolean = ([^\n]+\n[^\n]+)""").find(service)!!.groupValues[1]
        for (part in listOf("suggestionsEnabled", "fieldWantsSuggestions", "learningAllowed", "!inputIsSensitive", "language.english"))
            assertTrue(part, part in rule)
    }

    /** Expand teaches nothing and keeps nothing: its classes name no store, log, setting or learning state. */
    @Test fun expandKeepsNothing() {
        val forbidden = listOf("KeyboardSettings", "PredictionLog", "SharedPreferences", "learn", "Learn", "Store", "noBackupFilesDir",
            "openFileOutput", "AtomicFile", "Log.")
        for (name in listOf("ExpandRequest.kt", "ExpandWorker.kt", "ExpandCorrections.kt")) {
            val source = File("src/main/java/dev/localtype/keyboard/$name").readText()
                .lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") || it.trimStart().startsWith("/**") }
                .joinToString("\n")
            for (word in forbidden) assertFalse("$name names $word", word in source)
        }
        val service = File("src/main/java/dev/localtype/keyboard/LocalTypeInputMethodService.kt").readText()
        val block = service.substringAfter("// region Expand").substringBefore("// endregion")
        for (word in listOf("learnWord", "recordAppend", "logOffer", "PredictionLog", "KeyboardSettings.set", "syncLearnedState"))
            assertFalse("Expand's region calls $word", word in block)
    }
}
