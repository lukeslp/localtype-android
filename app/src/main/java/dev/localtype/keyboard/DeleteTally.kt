package dev.localtype.keyboard

/**
 * Waits for the deletes one Forget started on the stores' worker threads. [onDone] runs once, on the thread of
 * the last report, with whether every one of them succeeded, so the screen can say what happened and not what
 * was asked for.
 */
class DeleteTally(expected: Int, private val onDone: (Boolean) -> Unit) {
    private var left = expected
    private var allGone = true

    init {
        require(expected > 0)
    }

    fun report(gone: Boolean) {
        val finished = synchronized(this) {
            if (left == 0) return
            if (!gone) allGone = false
            --left == 0
        }
        if (finished) onDone(allGone)
    }
}
