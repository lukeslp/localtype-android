package dev.localtype.keyboard

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.AtomicFile
import java.io.File
import java.io.IOException

/**
 * Expand's remembered phrases on disk: one small file in noBackupFilesDir, so neither backup nor a device-to-device
 * transfer copies it, and Save a copy leaves it out. One worker thread reads and writes it, in order, each write
 * replacing the whole file through [AtomicFile]. The keyboard and settings share one [ExpandPhrases] per process
 * ([open]), so forgetting a phrase in settings reaches an open keyboard at once.
 *
 * Forgetting is durable before it returns, as in [DomainStore]: an empty save, and [forget] itself, leave a marker
 * file on the calling thread. A process killed before the worker catches up finds the marker at its next [load] and
 * deletes the phrases' file instead of reading it. The worker removes the marker only after a write that was queued
 * after the newest forget.
 */
class ExpandPhraseStore private constructor(private val file: AtomicFile, private val forget: File) : ExpandPhrases.Store {
    /** On the worker, once, while [open] builds the list. No file yet, or one that can't be read, is an empty list. */
    override fun load(): List<ExpandPhrases.Entry> {
        if (forget.exists()) {
            file.delete()
            if (!file.baseFile.exists()) forget.delete()
            return emptyList()
        }
        return try {
            ExpandPhraseCodec.decode(String(file.readFully(), Charsets.UTF_8))
        } catch (_: IOException) {
            emptyList()
        }
    }

    override fun save(entries: List<ExpandPhrases.Entry>) {
        if (entries.isEmpty()) mark(forget)
        val queuedAfter = forgets.get()
        worker.post { write(entries, queuedAfter) }
    }

    /** [queuedAfter] is how many forgets had been asked for when this write was queued. */
    private fun write(entries: List<ExpandPhrases.Entry>, queuedAfter: Int) {
        if (entries.isEmpty()) {
            file.delete()
            if (!file.baseFile.exists()) unmark(forget, queuedAfter)
            return
        }
        val bytes = ExpandPhraseCodec.encode(entries).toByteArray(Charsets.UTF_8)
        val out = try {
            file.startWrite()
        } catch (_: IOException) {
            return
        }
        try {
            out.write(bytes)
            file.finishWrite(out)
            // What is on disk now was all kept after the newest forget, unless another one has come since.
            unmark(forget, queuedAfter)
        } catch (_: IOException) {
            file.failWrite(out)
        }
    }

    companion object {
        private const val FILE_NAME = "expand_phrases.txt"
        private const val FORGET_SUFFIX = ".forget"

        /** Forgets asked for in this process, counted on the main thread and read on the worker. */
        private val forgets = java.util.concurrent.atomic.AtomicInteger()

        /** Counting a forget and leaving its marker are one step, and so are checking the count and removing it. */
        private val markerLock = Any()

        private fun mark(forget: File) = synchronized(markerLock) {
            forgets.incrementAndGet()
            runCatching { forget.createNewFile() }
        }

        /** Removes the marker unless a forget has been asked for since the write that calls this was queued. */
        private fun unmark(forget: File, queuedAfter: Int) = synchronized(markerLock) {
            if (queuedAfter == forgets.get()) forget.delete()
        }

        private val worker: Handler by lazy { Handler(HandlerThread("localtype-expand-phrases").apply { start() }.looper) }
        private val main = Handler(Looper.getMainLooper())

        // Main thread only.
        private var shared: ExpandPhrases? = null
        private val waiting = ArrayList<(ExpandPhrases) -> Unit>()

        /**
         * Forget learned words, and Forget all on the phrases' own list. The marker is left first, on the calling
         * thread, so the phrases are gone for good from the moment this returns, even when the list has not been read
         * yet and the process dies before it is.
         */
        fun forget(context: Context, done: () -> Unit) {
            mark(File(context.applicationContext.noBackupFilesDir, "$FILE_NAME$FORGET_SUFFIX"))
            open(context) { phrases ->
                phrases.clear()
                done()
            }
        }

        /** Calls [onReady] on the main thread with this process's remembered phrases, reading the file first the first time. */
        fun open(context: Context, onReady: (ExpandPhrases) -> Unit) {
            shared?.let { return onReady(it) }
            waiting += onReady
            if (waiting.size > 1) return
            val file = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
            worker.post {
                val phrases = ExpandPhrases(ExpandPhraseStore(AtomicFile(file), File(file.path + FORGET_SUFFIX)))
                main.post {
                    shared = phrases
                    val ready = waiting.toList()
                    waiting.clear()
                    ready.forEach { it(phrases) }
                }
            }
        }
    }
}
