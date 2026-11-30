package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Words a tester left uncorrected while typing straight through, without tapping the strip (2026-11-26):
 * "Whennitnworks, it worka fantasticly fast", "this pist (err posr, err post)". Each test pins what the
 * corrector decides for them with the app's own lists, so the report can be reproduced without a phone.
 * They describe the behavior, not a target: change them together with the rule. When the report came in,
 * "posr" was an offer too; a common word that leads with no easier rival is applied since then.
 * `docs/autocorrect-report-2026-11-26.md` has the measurements and the options.
 */
class ReportedMissesTest {
    private val corrector = Corrector({ TypoCorpus.dictionary }, lexicon = { TypoCorpus.lexicon })
    private val splits = MultiwordCorrection(TypoCorpus.dictionary)
    private val prior by lazy { File("src/main/assets/corpus_prior.bin").inputStream().use(CorpusPrior::read) }

    /** The touches a careful finger leaves: each key's center. The service always has one touch per letter. */
    private fun centers(word: String) = word.map { KeyGeometry.touchOn(it, 0f, 0f) }

    private fun offer(typed: String) = corrector.propose(typed, centers(typed))

    @Test
    fun `a common word that leads is applied on a close call`() {
        // "post" leads "or" by 5.0, under the margin of 6; it is a common word and "or" is the harder slip.
        assertEquals(Corrector.Correction("post", automatic = true), offer("posr"))
        assertEquals(Corrector.Correction("it", automatic = true), offer("ir"))
        assertEquals(Corrector.Correction("how", automatic = true), offer("hwo"))
        // The most likely word is not always the one meant ("typing"). Delete puts the typed word back.
        assertEquals(Corrector.Correction("going", automatic = true), offer("tyoing"))
    }

    @Test
    fun `a close call stays an offer when the runner-up is the easier slip`() {
        // "work" is commoner, but it needs a whole extra key and "works" only the key beside the one hit.
        assertEquals(Corrector.Correction("work", automatic = false), offer("worka"))
        assertNull(corrector.correct("worka", centers("worka")))
        // The easier slip need not be the runner-up: "list" leads, "it" is second, and "post", third, is the nearer key.
        assertEquals(Corrector.Correction("list", automatic = false), offer("pist"))
        // A lead of less than a point is a tie, and a tie is not applied ("her" and "here").
        assertEquals(Corrector.Correction("her", automatic = false), offer("heer"))
    }

    @Test
    fun `an uncommon leader and a possessive keep the full margin`() {
        // "lukes" reads as "luke's", which is offered; the commoner "like" is not applied over it.
        assertNull(corrector.correct("lukes", centers("lukes")))
        assertEquals("luke's", corrector.suggest("lukes", centers("lukes")))
        // "urban" leads for "unban" and is not among the common words.
        assertEquals(Corrector.Correction("urban", automatic = false), offer("unban"))
    }

    @Test
    fun `a rare word two letters away loses to a commoner shorter word`() {
        // "fantastically" is recognized but is not in the frequency list, and such words are reached by one slip only.
        assertTrue("fantastically" in TypoCorpus.lexicon)
        assertFalse("fantastically" in TypoCorpus.dictionary)
        assertEquals("fantastic", corrector.correct("fantasticly", centers("fantasticly")))
        assertFalse(corrector.candidates("fantasticly", centers("fantasticly")).candidates.any { it.word == "fantastically" })
    }

    @Test
    fun `a space bar miss is only ever offered and two of them lose a word`() {
        val context = { a: String, b: String -> prior.followers(a).firstOrNull { it.word == b }?.logProbability }
        val repair = { part: String -> corrector.candidates(part).candidates.take(3).map { it.word } }
        // One miss between two words typed as spelled: an offer, which the corrector's own answer never applies.
        val one = splits.suggest("ofbthe", false, context = context, repair = repair)
        assertEquals("of the", one?.text)
        assertTrue(one!!.oneSlip)
        assertNull(corrector.correct("ofbthe", centers("ofbthe")))
        // "when it works" with n for both spaces: no single word, and a split makes two words at most, so "it" is lost.
        assertNull(offer("whennitnworks"))
        val two = splits.suggest("whennitnworks", false, context = context, repair = repair)
        assertEquals("when works", two?.text)
        assertFalse(two!!.oneSlip)
        // The service hands the word over as typed, and a capital keeps it out of the search: no offer at a sentence start.
        assertNull(splits.suggest("Whennitnworks", false, context = context, repair = repair))
        assertNull(splits.suggest("Ofbthe", false, context = context, repair = repair))
    }

    @Test
    fun `the bundled prior cannot break the reported ties`() {
        // It keeps sixteen followers per word; none of the candidates for "it worka" or "this pist" is among them.
        for ((previous, candidates) in listOf("it" to listOf("work", "works"), "this" to listOf("list", "post"))) {
            val followers = prior.followers(previous).map { it.word }
            for (candidate in candidates) assertFalse("$previous $candidate", candidate in followers)
        }
    }

    @Test
    fun `ordinary single slips from the same reports are fixed on space`() {
        for ((typed, meant) in listOf("tge" to "the", "tiref" to "tired", "slighlty" to "slightly", "impessive" to "impressive", "htem" to "them")) {
            assertEquals(typed, meant, corrector.correct(typed, centers(typed)))
        }
    }
}
