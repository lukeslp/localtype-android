package dev.localtype.keyboard

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FrenchKeyboardTest {
    private val azerty = LanguageProfile.FRENCH
    private val qwerty = LanguageProfile.FRENCH_QWERTY
    private fun asset(name: String) = File("src/main/assets/$name").readText()
    private fun open(language: LanguageProfile, blocked: List<String> = emptyList()) =
        TypingEngine(language, asset(language.wordsAsset), asset(language.profanityAsset), asset(language.lexiconAsset),
            null, null, null, false, options = TypingEngine.Options(blocked = blocked))

    @Test fun layoutsAndSpeech() {
        assertEquals(listOf("azertyuiop", "qsdfghjklm", "wxcvbn"), azerty.keyRows)
        assertEquals(LanguageProfile.ENGLISH.keyRows, qwerty.keyRows)
        assertEquals(listOf(azerty, qwerty), LanguageChoice.offered(false, false, false, false, extra = listOf(qwerty, azerty)))
        for (fr in listOf(azerty, qwerty)) {
            assertSame(fr, LanguageProfile.of(fr.code))
            assertEquals("fr-CA", fr.speechTag(listOf("en-US", "fr-CA")))
            assertEquals("fr-FR", fr.speechTag(emptyList()))
            assertEquals("ç", LetterAccents.holds(fr, 'c').first())
            assertTrue("œ" in LetterAccents.holds(fr, 'o'))
            assertEquals("É", TextRules.shifted("é"))
            assertEquals("Œ", TextRules.shifted("œ"))
            assertFalse(fr.autocorrect)
        }
    }

    @Test fun wholeWordsAndElisions() {
        val e = open(azerty)
        for ((input, expected) in listOf("bonjo" to "bonjour", "ecol" to "école", "L’ecol" to "L’école",
                "l'ecole" to "l'école", "j'aim" to "j'aime", "c’es" to "c’est", "qu'i" to "qu'il",
                "quelqu’" to "quelqu’un", "presqu’î" to "presqu’île", "l'homm" to "l'homme", "d'accor" to "d'accord", "aujourd’h" to "aujourd’hui",
                "francai" to "français", "garco" to "garçon", "coeu" to "coeur", "coeu" to "cœur", "oeuv" to "œuvre", "cœu" to "cœur")) {
            val shown = e.suggestions(input)
            assertTrue("$input -> $shown", expected in shown)
            assertNull(input, e.correction(input))
        }
        for (word in listOf("j'aime", "L’école", "aujourd'hui", "est-ce", "sur", "sûr", "a", "à", "ou", "où")) {
            assertNull(word, e.offer(word, false))
        }
        assertEquals("très", e.suggestions("tres").first())
        assertEquals("où", e.suggestions("où").first())
        assertEquals("t'aime", e.suggestions("t'aime").first())
        assertFalse("j'à" in e.suggestions("j'a"))
        assertEquals(listOf("c’est"), e.suggestions("c’es"))
        assertEquals("l’école", e.offer("l’ecole", false))
        assertTrue(e.suggestions("x'ecol").isEmpty())
        assertTrue(e.suggestions("l'").isEmpty())
        assertEquals("l’école", e.activePrefix("vers l’école"))
        assertTrue(e.learn("vers l’école", false, false))
    }

    @Test fun accentRankingAndEditorSpans() {
        assertEquals(listOf("l'école"), NeuralRanking.eligibleWords(listOf("l'école"), "l’ecol", emptySet(), azerty))
        assertTrue(NeuralRanking.eligibleWords(listOf("l'école"), "l’ecol", setOf("école"), azerty).isEmpty())
        assertTrue(NeuralRanking.eligibleWords(listOf("ou"), "où", emptySet(), azerty).isEmpty())
        val tap = WordEdits.suggestion("vers l’eco", "le", false, "l’école", true, 280, rule = azerty.wordRule)!!
        assertEquals(WordEdits.Replacement(5, 2, "l’école ", true), tap.replacement)
        assertFalse(tap.learningEligible)
        for (mark in listOf("!", "?", ":", ";")) {
            assertEquals(WordEdits.Replacement(0, 0, "$mark ", true), WordEdits.attachPunctuation("Bonjour ", mark, true, false, true))
            assertNull(WordEdits.attachPunctuation("Bonjour ", mark, false, false, true))
        }
    }

    @Test fun blockedStemsStayBlockedBehindAnArticle() {
        val e = open(qwerty, listOf("école", "j'aime"))
        assertFalse("l’école" in e.suggestions("l’ecol"))
        assertFalse("j'aime" in e.suggestions("j'aim"))
        assertNull(e.correction("l'ecole"))
        assertFalse(e.learn("vers l’école", false, false))
    }
}
