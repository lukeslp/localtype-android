package dev.localtype.keyboard

import java.io.File

/**
 * Every file one language's personal-learning snapshot can leave beside it, so Forget learned words can find
 * and delete them all. Pure file rules; [PersonalLearningStore] calls them on its worker.
 *
 * Beside the base file there can be AtomicFile's `.bak` and `.new`, a `.tmp`, and the copies [quarantine] set
 * aside when a snapshot would not load. Each holds learned words as plain text. The `.forget` marker holds none
 * and belongs to the store.
 */
internal object PersonalLearningFiles {
    private const val DAMAGED = ".damaged-"

    /** The files a snapshot is read from: the base file and the two AtomicFile may hold in its place. */
    fun sources(base: File): List<File> = listOf(base, File(base.path + ".bak"), File(base.path + ".new"))

    /** Quarantined copies of this language's snapshot. Another language's base name never starts with this one's. */
    fun damaged(base: File): List<File> =
        base.parentFile?.listFiles { file -> file.name.startsWith(base.name + ".") && file.name.contains(DAMAGED) }
            ?.sortedBy { it.name }.orEmpty()

    private fun leftovers(base: File): List<File> = sources(base).drop(1) + File(base.path + ".tmp") + damaged(base)

    /** Whether any copy is on disk. A language with only a backup or a quarantined copy still has words to forget. */
    fun held(base: File): Boolean = base.exists() || leftovers(base).any { it.exists() }

    /**
     * Deletes every copy but the base file, which the store then replaces with an empty snapshot. False when one
     * is still there afterwards, so the caller keeps its forget marker and tries again.
     */
    fun deleteLeftovers(base: File): Boolean {
        var gone = true
        for (file in leftovers(base)) if (file.exists() && !file.delete()) gone = false
        return gone
    }

    /**
     * Sets aside a snapshot that would not load, for diagnosis, and deletes the copies set aside before it, so
     * at most the newest failure is kept. False when a source could not be moved; the caller must not write over it.
     */
    fun quarantine(base: File, stamp: Long): Boolean {
        damaged(base).forEach { it.delete() }
        var moved = true
        for (source in sources(base).filter { it.exists() }) {
            if (!source.renameTo(File(base.parentFile, "${source.name}$DAMAGED$stamp"))) moved = false
        }
        return moved
    }
}
