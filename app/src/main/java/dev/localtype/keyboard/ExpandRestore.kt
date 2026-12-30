package dev.localtype.keyboard

import java.security.MessageDigest

/**
 * One explicit Expand selection, in memory for this editor only. Keep the short form and an exact
 * fingerprint of a bounded field, never another copy of the surrounding conversation. The caret can
 * move, so comparing only the words behind it would allow undo at a duplicate occurrence.
 */
internal class ExpandRestore private constructor(
    val generation: Long,
    val end: Int,
    val replacement: WordEdits.Replacement,
    private val fingerprint: ByteArray,
) {
    fun matches(snapshot: VerifiedWordTransaction.Snapshot?): Boolean {
        val text = complete(snapshot) ?: return false
        return digest(text).contentEquals(fingerprint)
    }

    /** No retries. Check again after the editor moves the caret and pass that receipt to the verified edit. */
    fun restore(
        active: () -> Boolean,
        read: () -> VerifiedWordTransaction.Snapshot?,
        move: (Int) -> Boolean,
        replace: (WordEdits.Replacement, VerifiedWordTransaction.Snapshot) -> Boolean,
    ): Boolean {
        if (!active()) return false
        var live = read() ?: return false
        if (!matches(live) || !active()) return false
        if (live.selection.start != end) {
            if (!move(end) || !active()) return false
            live = read() ?: return false
            if (live.selection.start != end || !matches(live) || !active()) return false
        }
        return replace(replacement, live)
    }

    companion object {
        private fun complete(snapshot: VerifiedWordTransaction.Snapshot?): String? {
            val s = snapshot ?: return null
            if (!s.beforeComplete || !s.selection.collapsed || s.selected != null ||
                s.before.length != s.selection.start || s.before.length + s.after.length >= ExpandRequest.LIMIT) return null
            return s.before + s.after
        }

        private fun digest(text: String): ByteArray {
            // Compare UTF-16 units exactly, including isolated surrogates an editor might return.
            val hash = MessageDigest.getInstance("SHA-256")
            for (c in text) {
                hash.update((c.code ushr 8).toByte())
                hash.update(c.code.toByte())
            }
            return hash.digest()
        }

        fun capture(request: ExpandRequest, committed: String, receipt: VerifiedWordTransaction.Snapshot?): ExpandRestore? {
            if (complete(request.snapshot) == null || committed.isEmpty() || complete(receipt) == null) return null
            val expected = request.snapshot.before.dropLast(request.replaced.length) + committed
            if (receipt == null || receipt.before != expected || receipt.after != request.snapshot.after) return null
            return ExpandRestore(request.generation, expected.length,
                WordEdits.Replacement(committed.length, 0, request.replaced), digest(expected + receipt.after))
        }
    }
}
