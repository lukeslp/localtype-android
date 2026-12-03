package dev.localtype.keyboard

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock

/**
 * Expand's own worker thread: it builds the initials index over the process's copy of Chime once, then runs one search
 * at a time, never on the typing thread. A search that runs past [BUDGET_MS] or is [cancel]led stops between two
 * model steps. Answers are posted to the main thread only while they are still the latest request. Nothing is kept
 * between requests but the index.
 */
class ExpandWorker(context: Context, private val main: Handler) {
    /** [millis] is the search's own time, after the model and index are ready; dumpsys prints the last one. */
    sealed interface Answer {
        class Found(val results: List<InitialsSearch.Result>, val millis: Long) : Answer
        class TooSlow(val millis: Long) : Answer
        data object Unavailable : Answer
    }

    private val assets = context.applicationContext.assets
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var search: InitialsSearch? = null
    @Volatile private var latest = 0L
    @Volatile private var closed = false

    // Default priority, not background: someone tapped Expand and is waiting for it, and Android may schedule a
    // background-priority thread in a restricted group.
    private fun handler(): Handler = worker ?: HandlerThread("localtype-expand", Process.THREAD_PRIORITY_DEFAULT).let {
        it.start()
        thread = it
        Handler(it.looper).also { h -> worker = h }
    }

    /** Searches for [short] after [context]; [publish] runs on the main thread unless a newer request or [cancel] came. */
    fun expand(id: Long, short: String, context: String, options: InitialsSearch.Options, publish: (Answer) -> Unit) {
        if (closed) return
        latest = id
        val h = handler()
        h.removeCallbacksAndMessages(TOKEN)
        h.postAtTime({
            if (closed || latest != id) return@postAtTime
            val answer = try {
                val index = search ?: NeuralPredictionWorker.sharedModel(assets)?.let(::InitialsSearch)?.also { search = it }
                if (index == null) Answer.Unavailable else {
                    // The budget starts with the search: reading the model and building the index happen once.
                    val started = System.nanoTime()
                    val found = index.expand(short, context, ASKED, options, started + BUDGET_MS * 1_000_000) { closed || latest != id }
                    val millis = (System.nanoTime() - started) / 1_000_000
                    if (found != null) Answer.Found(found, millis) else Answer.TooSlow(millis)
                }
            } catch (_: Exception) {
                Answer.Unavailable
            }
            main.post { if (!closed && latest == id) publish(answer) }
        }, TOKEN, SystemClock.uptimeMillis())
    }

    /** Drops the waiting request and stops a running one at its next step. */
    fun cancel() {
        latest++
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
