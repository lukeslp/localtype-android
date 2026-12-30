package dev.localtype.keyboard

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock

/**
 * Expand's own worker thread: it builds the initials index over the process's copy of Chime once, then runs one search
 * at a time, never on the typing thread. The bundled names list ([InitialsSearch.NAMES_ASSET]) is read here with the
 * index, once; if it is missing or unreadable the index is built without it and Expand works without name blocking.
 * A search that runs past [BUDGET_MS] or is [cancel]led stops between two model steps. Answers are posted to the main
 * thread only while they are still the latest request. Nothing is kept between requests but the index.
 */
class ExpandWorker(context: Context, private val main: Handler) {
    /**
     * [millis] is the search's own time, after the model and index are ready; dumpsys prints the last one.
     * [Found.alternative] is the initials reading's sentences when the run's first chunk was searched as a listed name
     * ([ExpandRequest.choose] places one of them); empty otherwise, or when the second search ran out of time.
     * [Found.form] is the form that was searched and [Found.templates] what the phrase store would remember for each
     * sentence ([ExpandRequest.Companion.Searched]); the store itself is never read or written here.
     */
    sealed interface Answer {
        class Found(val results: List<InitialsSearch.Result>, val millis: Long, val alternative: List<InitialsSearch.Result> = emptyList(),
            val form: String = "", val templates: Map<String, String> = emptyMap(), val literals: Set<String> = emptySet()) : Answer
        /** A retry never falls through to a remembered or ordinary reading, even on timeout. */
        class Retry(val results: List<InitialsSearch.Result>?, val millis: Long) : Answer
        class TooSlow(val millis: Long, val form: String = "", val literals: Set<String> = emptySet()) : Answer
        data object Unavailable : Answer
    }

    /** What one search needs, held here and not by the queued task, so [cancel] lets go of it at once. */
    private class Job(val id: Long, val typed: String, val sentenceStart: Boolean, val context: String,
        val options: InitialsSearch.Options, val retry: Boolean, val publish: (Answer) -> Unit)

    private val assets = context.applicationContext.assets
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var search: InitialsSearch? = null
    @Volatile private var job: Job? = null
    @Volatile private var latest = 0L
    @Volatile private var closed = false

    // Default priority, not background: someone tapped Expand and is waiting for it, and Android may schedule a
    // background-priority thread in a restricted group.
    private fun handler(): Handler = worker ?: HandlerThread("localtype-expand", Process.THREAD_PRIORITY_DEFAULT).let {
        it.start()
        thread = it
        Handler(it.looper).also { h -> worker = h }
    }

    /**
     * Searches for the run [typed] ([ExpandRequest.typed]) after [context]; [publish] runs on the main thread unless a
     * newer request or [cancel] came. The form to search is made here, on the worker, where the names list is
     * ([ExpandRequest.search]): the list is loaded on this thread and never on the typing thread. When that keeps
     * a first chunk as a listed name, the initials reading is searched too, inside the same [BUDGET_MS].
     *
     * The queued task holds only [id]. The text waits in [job], which [cancel] empties, so a request that is
     * dismissed while the model is still loading leaves nothing of what was typed behind; a search already running
     * drops it when it notices the cancel, between two model steps.
     */
    fun expand(id: Long, typed: String, sentenceStart: Boolean, context: String, options: InitialsSearch.Options, retry: Boolean = false, publish: (Answer) -> Unit) {
        if (closed) return
        latest = id
        job = Job(id, typed, sentenceStart, context, options, retry, publish)
        val h = handler()
        h.removeCallbacksAndMessages(TOKEN)
        h.postAtTime({ run(id) }, TOKEN, SystemClock.uptimeMillis())
    }

    private fun run(id: Long) {
        if (closed || latest != id) return
        val index = try {
            search ?: NeuralPredictionWorker.sharedModel(assets)?.let { InitialsSearch(it, names()) }?.also { search = it }
        } catch (_: Exception) {
            null
        }
        // Read only now: a request cancelled while the model loaded is gone, and nothing is searched for it.
        val job = this.job?.takeIf { it.id == id } ?: return
        val answer = if (index == null) Answer.Unavailable else try { search(index, job) } catch (_: Exception) { Answer.Unavailable }
        val publish = job.publish
        main.post { if (!closed && latest == id) publish(answer) }
    }

    private fun search(index: InitialsSearch, job: Job): Answer {
        // The budget starts with the search: reading the model and building the index happen once.
        val started = System.nanoTime()
        if (job.retry) {
            val short = ExpandRequest.searchForm(job.typed, job.sentenceStart)
            val results = index.retry(short, job.context, ASKED, job.sentenceStart, started + BUDGET_MS * 1_000_000) {
                closed || latest != job.id
            }
            return Answer.Retry(results, (System.nanoTime() - started) / 1_000_000)
        }
        val searched = ExpandRequest.search(index, job.typed, job.sentenceStart, job.context, ASKED, job.options,
            started + BUDGET_MS * 1_000_000) { closed || latest != job.id }
        val literals = index.literalWords(searched.form)
        val millis = (System.nanoTime() - started) / 1_000_000
        return if (searched.found != null) Answer.Found(searched.found, millis, searched.alternative, searched.form, searched.templates, literals)
        else Answer.TooSlow(millis, searched.form, literals)
    }

    /** The bundled first names, or none when the file cannot be read: Expand then runs without name blocking. */
    private fun names(): Set<String> = try {
        assets.open(InitialsSearch.NAMES_ASSET).bufferedReader().useLines(InitialsSearch::namesOf)
    } catch (_: Exception) {
        emptySet()
    }

    /** Drops the waiting request and stops a running one at its next step. */
    fun cancel() {
        latest++
        job = null
        worker?.removeCallbacksAndMessages(TOKEN)
    }

    fun close() {
        closed = true
        cancel()
        worker?.post { search = null }
        thread?.quitSafely()
    }

    companion object {
        /** Sentences shown, at most. */
        const val SHOWN = 3

        /**
         * Sentences asked for: enough beyond the three shown that both filters after the search (words the strip would
         * not offer, then echoes) still leave sentences that expand when there are any.
         */
        const val ASKED = 10

        /**
         * A search's time, at most: over eight times the Pixel 9a's slowest twentieth at beam 32 (356 ms warm, 399 ms
         * in a fresh VM), so a phone that is busy or has just been updated still answers.
         */
        const val BUDGET_MS = 3_000L

        private val TOKEN = Any()
    }
}
