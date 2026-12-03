package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreWordsRulesTest {
    private val ranked = listOf("the", "a", "my", "this", "your", "our", "some", "that", "his", "her", "its")

    @Test
    fun `the extras are the ranked words the strip doesn't show, in rank order, two pages at most`() {
        val extras = MoreWordsRules.extras(listOf("a", "the", "my"), ranked)
        assertEquals(listOf("this", "your", "our", "some", "that", "his"), extras)
    }

    @Test
    fun `a word on the strip in other capitals, an emoji slot and blanks are handled`() {
        val extras = MoreWordsRules.extras(listOf("A", "The", "☕"), listOf("the", "a", "", "My", "my", "this"))
        assertEquals(listOf("My", "this"), extras)
    }

    @Test
    fun `pages go 1, 2 and back to the first strip`() {
        assertEquals(1, MoreWordsRules.next(0, 6))
        assertEquals(2, MoreWordsRules.next(1, 6))
        assertEquals(0, MoreWordsRules.next(2, 6))
        // Four extras still make two pages; one makes one.
        assertEquals(2, MoreWordsRules.next(1, 4))
        assertEquals(0, MoreWordsRules.next(1, 1))
        assertEquals(0, MoreWordsRules.next(0, 0))
    }

    @Test
    fun `each page holds the next three words, the last one what is left`() {
        val extras = listOf("this", "your", "our", "some")
        assertEquals(emptyList<String>(), MoreWordsRules.words(extras, 0))
        assertEquals(listOf("this", "your", "our"), MoreWordsRules.words(extras, 1))
        assertEquals(listOf("some"), MoreWordsRules.words(extras, 2))
    }

    @Test
    fun `the button needs its switch, no sparkle in its place, and something more to show`() {
        assertTrue(MoreWordsRules.shows(wanted = true, sparkleShown = false, extras = listOf("this")))
        assertFalse(MoreWordsRules.shows(wanted = false, sparkleShown = false, extras = listOf("this")))
        assertFalse(MoreWordsRules.shows(wanted = true, sparkleShown = true, extras = listOf("this")))
        assertFalse(MoreWordsRules.shows(wanted = true, sparkleShown = false, extras = emptyList()))
    }
}
