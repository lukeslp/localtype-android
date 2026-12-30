package dev.localtype.keyboard

import java.io.File
import java.util.Base64
import org.junit.Test

/** Optional offline development replay. No editor, disk-backed memory or per-message output. */
class ExpandEdgeReplayTest {
    private class Empty : ExpandPhrases.Store {
        override fun load() = emptyList<ExpandPhrases.Entry>()
        override fun save(entries: List<ExpandPhrases.Entry>) = Unit
    }

    private val search by lazy {
        InitialsSearch(CifgModel.load(File("src/main/assets/cifg_int8.bin").readBytes()),
            File("src/main/assets/${InitialsSearch.NAMES_ASSET}").useLines { InitialsSearch.namesOf(it) })
    }

    private class Query(val request: ExpandRequest, val answers: ExpandRequest.Companion.Searched)

    private fun query(input: String, context: String): Query {
        val snapshot = VerifiedWordTransaction.Snapshot(input, "", EditorEditState.Selection(input.length, input.length))
        val request = (ExpandRequest.capture(1, snapshot) as ExpandRequest.Capture.Found).request
        check(request.typed == input)
        val result = ExpandRequest.search(search, request.typed, true, context, ExpandWorker.ASKED,
            InitialsSearch.Options.KEYBOARD.copy(dropEchoes = false), System.nanoTime() + ExpandWorker.BUDGET_MS * 1_000_000)
        check(result.found != null)
        return Query(request, result)
    }

    private fun visible(query: Query, store: ExpandPhrases? = null): List<ExpandRequest.Companion.Choice> {
        val req = query.request
        val a = query.answers
        fun excluded(word: String) = SuggestionWordRules.isExcluded(word)
        val remembered = store?.lookup(a.form, true, search.literalWords(a.form)) { req.allows(it, ::excluded) }.orEmpty()
        return req.shown(a.found!!, a.alternative, a.templates, remembered, ::excluded).take(ExpandWorker.SHOWN)
    }

    @Test fun compare() {
        val path = System.getenv("LOCALTYPE_EXPAND_EDGE_DEV") ?: return
        val rows = File(path).readLines()
        check(rows.size == 664)
        for ((label, range) in listOf("recovery" to 0..127, "extension" to 128..639, "synthetic" to 640..663)) {
            val counts = sortedMapOf<String, Int>()
            fun add(key: String, n: Int = 1) { counts[key] = (counts[key] ?: 0) + n }
            for (i in range) {
                val fields = rows[i].split('\t').map { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
                val (initials, mixed, marked, target, context) = fields
                val word = fields[5]
                val queries = mutableMapOf<String, Query>()
                fun get(input: String) = queries.getOrPut(input) { query(input, context) }
                fun hit(c: ExpandRequest.Companion.Choice) =
                    ExpandPhrases.normalized(c.result.inserted) == ExpandPhrases.normalized(target)
                val plain = visible(get(initials))
                val eligible = plain.filter { it.remember != null }
                val previous = eligible.firstOrNull(::hit) ?: eligible.firstOrNull()
                val history = when {
                    previous == null -> "none"
                    hit(previous) -> "matching"
                    else -> "competing"
                }
                add(history)
                for ((arm, text) in listOf("initials" to initials, "ordinary" to mixed, "marked" to marked)) {
                    val q = get(text)
                    val fresh = visible(q)
                    val store = ExpandPhrases(Empty())
                    for (keeps in 0..2) {
                        if (keeps > 0 && previous != null) check(store.confirm(previous.remember!!))
                        val shown = if (keeps == 0) fresh else visible(q, store)
                        val key = "$arm.$keeps"
                        add("$key.rows")
                        add("$key.offers", shown.size)
                        if (shown.map { it.result.inserted } != fresh.map { it.result.inserted }) add("$key.$history.changed")
                        if (word.isNotEmpty()) {
                            val missing = shown.count { word !in ExpandRequest.words(it.result.inserted) }
                            add("$key.omissions", missing)
                            if (missing > 0) add("$key.anyMissing")
                            if (missing > 0 && missing == shown.size) add("$key.allMissing")
                        }
                        for (k in listOf(1, 3)) {
                            val before = fresh.take(k).any(::hit)
                            val after = shown.take(k).any(::hit)
                            if (after) add("$key.top$k")
                            if (before != after) add("$key.$history." + (if (after) "gain" else "loss") + k)
                        }
                    }
                }
            }
            println("edge $label $counts")
        }
    }
}
