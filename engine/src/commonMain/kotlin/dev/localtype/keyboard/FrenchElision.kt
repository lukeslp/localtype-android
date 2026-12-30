package dev.localtype.keyboard

/** Keep the entire token for editor spans. Only dictionary lookup and typo scoring see the stem. */
internal object FrenchElision {
    private val prefixes = setOf("l", "d", "j", "c", "n", "m", "s", "t", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu")
    private const val INITIALS = "aàâäæeéèêëhiîïoôöœuùûüyÿ"

    // Raw stem frequency makes "j'à" and "c'es" win. Restrict only these short prefixes,
    // then hand longer input back to the whole dictionary. The caller still checks membership.
    private val short = mapOf(
        "j'a" to listOf("j'ai", "j'aime", "j'avais", "j'arrive", "j'aimerais"),
        "j'ai" to listOf("j'ai", "j'aime", "j'aimerais"),
        "j'aim" to listOf("j'aime", "j'aimerais", "j'aimais"),
        "j'e" to listOf("j'en", "j'espère", "j'étais"),
        "c'e" to listOf("c'est", "c'était"),
        "c'es" to listOf("c'est"),
        "c'est" to listOf("c'est"),
        "s'i" to listOf("s'il", "s'ils"),
        "qu'i" to listOf("qu'il", "qu'ils"),
        "t'aim" to listOf("t'aime", "t'aimais", "t'aimer"),
    )

    fun shortCompletions(prefix: String): List<String>? = short[prefix]

    /** Normalized words only. Lexical apostrophes such as aujourd'hui are not productive prefixes. */
    fun head(word: String): String? {
        val at = word.indexOf('\'')
        if (at < 1 || at == word.lastIndex || word[at + 1] !in INITIALS ||
            word.substring(0, at) !in prefixes || word.indexOf('\'', at + 1) >= 0 || '-' in word) return null
        return word.substring(0, at + 1)
    }

    // Expand ligatures only in the lookup index and prefix comparisons. Preserve spelling in the editor.
    fun expand(word: String): String = if ('œ' in word || 'æ' in word) word.replace("œ", "oe").replace("æ", "ae") else word

    /** Bare letters match accents, but an explicit accent or ligature must be retained. */
    fun matches(language: LanguageProfile, word: String, prefix: String): Boolean {
        val candidate = if ('œ' in prefix || 'æ' in prefix) word else expand(word)
        return candidate.length >= prefix.length && prefix.indices.all { i ->
            candidate[i] == prefix[i] || language.fold(candidate[i]) == prefix[i]
        }
    }

    fun stem(word: String): String? = head(word)?.let { word.drop(it.length) }
}
