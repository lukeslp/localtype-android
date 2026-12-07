package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words autocorrect changed in the run being typed, which Expand reads as typed while they stand untouched. */
class ExpandCorrectionsTest {
    private val field = RecentWordCorrection.Identity(field = 4, dictionary = 1, policy = "p")

    private fun ExpandCorrections.shown(identity: RecentWordCorrection.Identity = field) =
        typed(identity).map { Triple(it.start, it.shown, it.typed) }

    /** The request Expand would make from [before] (the whole field, caret at its end) with what the record holds. */
    private fun ExpandCorrections.short(before: String): String = (ExpandRequest.capture(7,
        VerifiedWordTransaction.Snapshot(before, "", EditorEditState.Selection(before.length, before.length)), typed(field))
        as ExpandRequest.Capture.Found).request.short

    @Test fun aCorrectionIsKeptWhileTypingGoesOnAfterIt() {
        val record = ExpandCorrections()
        // "tysm " became "them ": the edit started at 0, where "tysm" stood, and is recorded once it is verified.
        record.edited(0)
        record.corrected(field, 0, "tysm", "them")
        assertEquals(listOf(Triple(0, "them", "tysm")), record.shown())
        // Plain appends never reach the record. Much later than any Undo window it is still there.
        assertEquals("tysm W", record.short("them W"))
        assertEquals("tysm thx W", record.short("them thx W"))
    }

    @Test fun severalWordsOfOneRunAreKept() {
        val record = ExpandCorrections()
        record.edited(0)
        record.corrected(field, 0, "tysm", "them")
        // The next word's own correction starts after the first word's space, so the first stays.
        record.edited(5)
        record.corrected(field, 5, "thx", "the")
        assertEquals(listOf(Triple(0, "them", "tysm"), Triple(5, "the", "thx")), record.shown())
        assertEquals("tysm thx W", record.short("them the W"))
        // A lone "i" capitalized on its space is an edit after both words.
        record.edited(9)
        assertEquals(2, record.size)
        assertEquals("tysm thx i lu", record.short("them the I lu"))
    }

    @Test fun anEditThatReachesTheWordDropsIt() {
        val record = ExpandCorrections()
        record.corrected(field, 0, "tysm", "them")
        record.corrected(field, 5, "thx", "the")
        // Backspace over the letters typed after "the " leaves both.
        record.edited(9)
        assertEquals(2, record.size)
        // Backspace over the space after "the" touches that word: it may be retyped as anything.
        record.edited(8)
        assertEquals(listOf(Triple(0, "them", "tysm")), record.shown())
        assertEquals("tysm the W", record.short("them the W"))
        // Delete right after a correction puts the typed letters back: the edit starts at the word.
        record.edited(0)
        assertEquals(0, record.size)
        assertEquals("them W", record.short("them W"))
    }

    @Test fun anEditTheKeyboardCannotPlaceDropsEverything() {
        val record = ExpandCorrections()
        record.corrected(field, 0, "tysm", "them")
        record.corrected(field, 5, "thx", "the")
        record.edited(null)
        assertEquals(0, record.size)
        record.corrected(field, 0, "tysm", "them")
        record.clear()
        assertEquals(0, record.size)
        // With nothing recorded both are no-ops.
        record.edited(3)
        record.edited(null)
        record.clear()
        assertEquals(0, record.size)
    }

    @Test fun aCorrectionBelongsToItsFieldAndWordList() {
        val record = ExpandCorrections()
        record.corrected(field, 0, "tysm", "them")
        // Another field session, or the same field after its word lists reloaded, reads nothing.
        assertTrue(record.typed(field.copy(field = 5)).isEmpty())
        assertTrue(record.typed(field.copy(dictionary = 2)).isEmpty())
        // A correction made there replaces what the old one left.
        val next = field.copy(field = 5)
        record.corrected(next, 40, "thx", "the")
        assertEquals(listOf(Triple(40, "the", "thx")), record.shown(next))
        assertEquals(1, record.size)
    }

    @Test fun aLaterCorrectionOfTheSamePlaceReplacesTheRecord() {
        val record = ExpandCorrections()
        record.corrected(field, 0, "tysm", "them")
        record.corrected(field, 5, "thx", "the")
        // A repair of the first word again (an accepted offer): what was recorded at or after it is gone.
        record.corrected(field, 0, "tysm", "then")
        assertEquals(listOf(Triple(0, "then", "tysm")), record.shown())
    }

    @Test fun onlyOneWordForOneWordIsRecordedAndTheRecordIsSmall() {
        val record = ExpandCorrections()
        record.corrected(field, 0, "its", "it is")
        record.corrected(field, 0, "", "the")
        record.corrected(field, 0, "the", "the")
        record.corrected(field, -1, "teh", "the")
        record.corrected(field, 0, "x".repeat(ExpandCorrections.MAX_WORD + 1), "the")
        assertEquals(0, record.size)
        repeat(ExpandCorrections.MAX + 5) { record.corrected(field, it * 10, "teh", "the") }
        assertEquals(ExpandCorrections.MAX, record.size)
        assertEquals(50, record.shown().first().first)
    }
}
