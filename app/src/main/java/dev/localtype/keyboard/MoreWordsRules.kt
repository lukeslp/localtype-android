package dev.localtype.keyboard

/**
 * The strip's More suggestions button. Where the sparkle doesn't show (no Gemini Nano or Gemma set up, or the
 * sparkle turned off), the lead button pages through words the keyboard has already ranked for this spot beyond the
 * ones on the strip: Chime's, the person's learned pairs and added words, the word lists. Nothing is asked of any
 * model, so it costs a ranking call and works in every build, the F-Droid one included.
 *
 * Page 0 is the strip as the keyboard drew it; pages 1 and 2 hold the next words, three at a time, in rank order.
 * After the last page the strip goes back to page 0.
 */
object MoreWordsRules {
    /** Words ranked for a spot in all: the strip's three and two more pages. */
    const val RANKED = 9
    const val PAGE = 3

    /** The ranked words not already on the strip, in rank order, once each (ignoring case), at most two pages. */
    fun extras(onStrip: List<String>, ranked: List<String>): List<String> {
        val shown = onStrip.filter { it.isNotBlank() }.mapTo(HashSet()) { it.lowercase() }
        return ranked.filter { it.isNotBlank() && it.lowercase() !in shown }.distinctBy { it.lowercase() }.take(RANKED - PAGE)
    }

    /** The button shows when the person hasn't turned it off, the sparkle doesn't have the place, and there is more. */
    fun shows(wanted: Boolean, sparkleShown: Boolean, extras: List<String>): Boolean =
        wanted && !sparkleShown && extras.isNotEmpty()

    /** The page after [page] for [extras] words beyond the strip: 1, 2, then 0 (the first strip) again. */
    fun next(page: Int, extras: Int): Int {
        val pages = (extras + PAGE - 1) / PAGE
        return if (page >= pages) 0 else page + 1
    }

    /** The words on [page]: none for page 0, which is the strip the keyboard drew. */
    fun words(extras: List<String>, page: Int): List<String> =
        if (page < 1) emptyList() else extras.drop((page - 1) * PAGE).take(PAGE)
}
