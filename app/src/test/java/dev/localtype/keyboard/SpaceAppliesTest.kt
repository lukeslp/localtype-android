package dev.localtype.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strip marks a fix only when [WordEdits.separator] would make that same replacement for a space. */
class SpaceAppliesTest {
    private val fixes = mapOf("tge" to "the", "Tge" to "The")

    private fun applies(
        before: String, shown: String, after: String? = "", selected: Boolean = false, revisited: Boolean = false,
        suggestions: Boolean = true, automatic: Boolean = true, typed: Boolean = true, correct: (String) -> String? = fixes::get,
    ) = WordEdits.spaceApplies(before, after, selected, revisited, suggestions, automatic, 64, typed, shown, correct = correct)

    @Test
    fun `a fix the space key would make is marked`() {
        assertTrue(applies("see tge", "the"))
        assertTrue(applies("Tge", "The"))
        // Before a line break or punctuation the word still ends at the caret.
        assertTrue(applies("see tge", "the", after = "\nnext"))
        assertTrue(applies("see tge", "the", after = ", then"))
    }

    @Test
    fun `an offer the space key would leave alone is not`() {
        // The corrector has no automatic answer: the shown word came from the offer path.
        assertFalse(applies("it worka", "work", correct = { null }))
        // The automatic answer is a different word from the one shown.
        assertFalse(applies("see tge", "they"))
        assertFalse(applies("see tge", ""))
    }

    @Test
    fun `the tests the space key makes all count`() {
        assertFalse("a word the person came back to", applies("see tge", "the", revisited = true))
        assertFalse("letters not typed here", applies("see tge", "the", typed = false))
        assertFalse("a selection", applies("see tge", "the", selected = true))
        assertFalse("a letter right after the caret", applies("see tge", "the", after = "re"))
        assertFalse("the text after the caret could not be read", applies("see tge", "the", after = null))
        assertFalse("autocorrect off, or a field or language that never replaces", applies("see tge", "the", automatic = false))
        assertFalse("no suggestions in this field", applies("see tge", "the", suggestions = false))
        assertFalse("an address", applies("see a@tge", "the"))
    }
}
