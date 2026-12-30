package dev.localtype.keyboard

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ExpandRetryTest {
    private val search by lazy {
        InitialsSearch(CifgModel.load(File("src/main/assets/cifg_int8.bin").readBytes()),
            File("src/main/assets/${InitialsSearch.NAMES_ASSET}").useLines { InitialsSearch.namesOf(it) })
    }

    @Test fun onlyAnExplicitNeighborCanChangeAndTheOriginalSearchIsUnchanged() {
        assertTrue(InitialsSearch.oneChange("wdywrg", "wdywtg"))
        for (other in listOf("wdywrg", "wdywgr", "wdywg", "wdywrrg", "wdywpg", "Wdywtg"))
            assertFalse(other, InitialsSearch.oneChange("wdywrg", other))
        for (short in listOf("ty", "ty Sam", "hiJ", "my", "not", "tea", "sam", "ma5", "a".repeat(11)))
            assertEquals(short, emptyList<InitialsSearch.Result>(), search.retry(short, "", 3, true))
        val before = search.expand("wdywrg", "", 3, InitialsSearch.Options.KEYBOARD)
        val offers = search.retry("wdywrg", "", 10, true)!!
        assertTrue(offers.isNotEmpty())
        assertTrue(offers.all { InitialsSearch.oneChange("wdywrg", ExpandPhrases.key(it.inserted)!!) })
        assertNull(search.retry("wdywrg", "", 3, true) { true })
        assertNull(search.retry("wdywrg", "", 3, true, 0))
        assertEquals(before, search.expand("wdywrg", "", 3, InitialsSearch.Options.KEYBOARD))
    }

    @Test fun previewLabelsTheChangeAndNeverLearnsOrOffersBlockedText() {
        val short = "wdywrg"
        val request = (ExpandRequest.capture(1, VerifiedWordTransaction.Snapshot(short, "", EditorEditState.Selection(6, 6)))
            as ExpandRequest.Capture.Found).request
        val good = InitialsSearch.Result("Where do you want to go?", 0.0)
        val invalid = InitialsSearch.Result("What do you want right away?", 0.0)
        val denied = InitialsSearch.Result("When do you want to go?", 0.0)
        val choice = request.retryChoices(listOf(good, invalid, denied)) { it == "when" }.single()
        assertSame(good, choice.result)
        assertNull(choice.remember)
        val change = requireNotNull(choice.change)
        assertEquals(5, change.position)
        assertEquals('r', change.from)
        assertEquals('t', change.to)
        val state = GestureRules.State(enabled = false)
        assertFalse(StripTools.allowed(StripTool.RETRY_INITIAL, state.copy(sensitive = true)))
        assertFalse(StripTools.allowed(StripTool.RETRY_INITIAL, state.copy(learning = false)))
        assertFalse(StripTool.RETRY_INITIAL in StripTools.ROW_ORDER)
    }

    /** Optional replay. Only aggregate counts are emitted. See docs/expand-recovery.md. */
    @Test fun developmentReplay() {
        val path = System.getenv("LOCALTYPE_EXPAND_RETRY_DEV") ?: return
        var count = 0
        var eligible = 0
        var offered = 0
        var exact = 0
        var recovered = 0
        var first = 0
        var lost = 0
        var keyFound = 0
        val times = ArrayList<Long>()
        File(path).forEachLine { row ->
            val (short, prior, phrase) = row.split('\t').map { String(java.util.Base64.getDecoder().decode(it), Charsets.UTF_8) }
            val key = ExpandPhrases.key(phrase)!!
            val target = ExpandPhrases.normalized(phrase)
            val context = prior.takeLast(ExpandRequest.CONTEXT_CHARS)
            val req = ExpandRequest.capture(1, VerifiedWordTransaction.Snapshot(short, "", EditorEditState.Selection(short.length, short.length)))
                as ExpandRequest.Capture.Found
            val request = req.request
            fun allowed(word: String) = SuggestionWordRules.isExcluded(word)
            val literal = ExpandRequest.search(search, request.typed, true, context, 10, InitialsSearch.Options.KEYBOARD.copy(dropEchoes = false))
            val a = request.choose(literal.found!!, literal.alternative, ::allowed).take(3)
            val start = System.nanoTime()
            val b = request.retryChoices(search.retry(request.short, context, 10, true)!!, ::allowed).take(3).map { it.result }
            times.add((System.nanoTime() - start) / 1_000_000)
            if (InitialsSearch.oneChange(short, key) && short.length in 3..10 && !search.isWord(short) && !search.isListedName(short)) eligible++
            if (b.isNotEmpty()) offered++
            if (b.any { ExpandPhrases.key(it.inserted) == key }) keyFound++
            fun hits(r: InitialsSearch.Result) = ExpandPhrases.normalized(r.inserted) == target
            if (a.any(::hits)) exact++
            if (!a.any(::hits) && b.any(::hits)) recovered++
            if (b.firstOrNull()?.let(::hits) == true) first++
            if (a.any(::hits) && b.none(::hits)) lost++
            count++
        }
        times.sort()
        println("retry n=$count eligible=$eligible offered=$offered literal=$exact repairedKey=$keyFound recovered=$recovered first=$first displacedIfSubstituted=$lost medianMs=${times[count/2]} p95Ms=${times[count*95/100]}")
        assertEquals(128, count)
    }
}
