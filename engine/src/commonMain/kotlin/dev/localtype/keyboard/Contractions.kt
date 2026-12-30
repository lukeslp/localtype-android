package dev.localtype.keyboard

/** Missing apostrophes in forms the word lists also recognize as words. */
object Contractions {
    private val ALWAYS = mapOf(
        "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't",
        "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't",
        "havent" to "haven't", "hasnt" to "hasn't", "hadnt" to "hadn't",
        "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't",
        "im" to "i'm", "ive" to "i've", "youre" to "you're", "theyre" to "they're",
        "youve" to "you've", "weve" to "we've", "theyve" to "they've",
        "youll" to "you'll", "theyll" to "they'll",
        "thats" to "that's", "theres" to "there's", "heres" to "here's",
        "theyd" to "they'd", "youd" to "you'd", "itll" to "it'll", "itd" to "it'd",
        "thatll" to "that'll", "thatd" to "that'd", "therell" to "there'll", "thered" to "there'd",
        "whos" to "who's", "wheres" to "where's", "hows" to "how's", "whens" to "when's",
        "wholl" to "who'll", "couldve" to "could've", "wouldve" to "would've",
        "shouldve" to "should've", "mightve" to "might've", "mustve" to "must've",
        "cant" to "can't",
        "wont" to "won't",
        "whats" to "what's",
        "hes" to "he's",
        "shes" to "she's",
    )
    private val AMBIGUOUS = mapOf("ill" to "i'll", "id" to "i'd", "lets" to "let's")
    // Explicit offers also keep the ordinary typo ranker from shortening these to "he", "shouldn't", etc.
    private val OFFERED = mapOf(
        "its" to "it's", "hed" to "he'd", "whys" to "why's", "aint" to "ain't", "yall" to "y'all",
        "maam" to "ma'am", "oclock" to "o'clock", "shouldntve" to "shouldn't've",
        "wouldntve" to "wouldn't've", "couldntve" to "couldn't've",
    )
    private val CONJUNCTIONS = setOf("but", "so", "then")
    private val DETERMINERS = setOf("his", "her", "their", "our", "my", "your", "the", "its")

    /**
     * [word] and [previous] are normalized like dictionary words. Ambiguous forms are offered
     * everywhere, but only applied at a sentence start, after a comma or after but, so or then. "And" often joins literal nouns or adjectives.
     * "its" is only ever offered ([OFFERED]). Other real words, including "were", "well", "shell"
     * and "hell", have no entry.
     */
    fun propose(
        word: String,
        previous: String?,
        sentenceStart: Boolean,
        afterComma: Boolean = false,
    ): Corrector.Correction? {
        ALWAYS[word]?.let {
            val literal = (word == "cant" || word == "wont") && previous in DETERMINERS
            return Corrector.Correction(it, automatic = !literal)
        }
        OFFERED[word]?.let { return Corrector.Correction(it, automatic = false) }
        val fix = AMBIGUOUS[word] ?: return null
        return Corrector.Correction(fix, automatic = sentenceStart || afterComma || previous in CONJUNCTIONS)
    }
}
