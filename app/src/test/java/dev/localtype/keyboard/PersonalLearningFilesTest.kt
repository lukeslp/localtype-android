package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Forget learned words has to remove every copy of the personal-learning snapshot, for every language, whether
 * or not its store was opened in this process. The store itself needs Android, so the file rules it follows are
 * the pure [PersonalLearningFiles], and the last test checks that the store uses them.
 */
class PersonalLearningFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val words = "meet me at the harbor".toByteArray()

    private fun base(name: String = "personal_learning.bin"): File = File(temporary.root, name)

    private fun sibling(base: File, suffix: String): File = File(base.path + suffix).apply { writeBytes(words) }

    private fun names(): List<String> = temporary.root.list()!!.sorted()

    @Test
    fun `forget removes every quarantined copy`() {
        val base = base().apply { writeBytes(words) }
        sibling(base, ".damaged-1001")
        sibling(base, ".bak.damaged-1002")
        sibling(base, ".new.damaged-1003")

        assertTrue(PersonalLearningFiles.deleteLeftovers(base))

        // The store then replaces the base file with an empty snapshot; nothing else is left.
        assertEquals(listOf("personal_learning.bin"), names())
    }

    @Test
    fun `forget removes the backup, the unfinished write and the staging file`() {
        val base = base()
        sibling(base, ".bak")
        sibling(base, ".new")
        sibling(base, ".tmp")

        assertTrue(PersonalLearningFiles.deleteLeftovers(base))

        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun `forget leaves its own marker and other languages alone`() {
        val base = base()
        sibling(base, ".forget")
        sibling(base, ".damaged-7")
        val spanish = base("personal_learning_es.bin").apply { writeBytes(words) }
        sibling(spanish, ".damaged-8")

        assertTrue(PersonalLearningFiles.deleteLeftovers(base))
        assertEquals(listOf("personal_learning.bin.forget", "personal_learning_es.bin", "personal_learning_es.bin.damaged-8"), names())

        assertTrue(PersonalLearningFiles.deleteLeftovers(spanish))
        assertEquals(listOf("personal_learning.bin.forget", "personal_learning_es.bin"), names())
    }

    @Test
    fun `a language with only a backup, an unfinished write or a quarantined copy is not skipped`() {
        for (suffix in listOf("", ".bak", ".new", ".tmp", ".damaged-42", ".bak.damaged-43", ".new.damaged-44")) {
            val folder = temporary.newFolder()
            val base = File(folder, "personal_learning_es.bin")
            File(base.path + suffix).writeBytes(words)
            assertTrue("held with only personal_learning_es.bin$suffix", PersonalLearningFiles.held(base))
            // Another language's files are not this one's.
            assertFalse(PersonalLearningFiles.held(File(folder, "personal_learning.bin")))
            assertFalse(PersonalLearningFiles.held(File(folder, "personal_learning_pt.bin")))
        }
        assertFalse(PersonalLearningFiles.held(File(temporary.newFolder(), "personal_learning.bin")))
    }

    @Test
    fun `a copy that cannot be deleted is reported`() {
        val base = base()
        sibling(base, ".damaged-1")
        // A directory that is not empty stands in for a file the system refuses to delete.
        val stuck = File(base.path + ".damaged-2").apply { mkdir() }
        File(stuck, "held").writeBytes(words)

        assertFalse(PersonalLearningFiles.deleteLeftovers(base))

        assertEquals(listOf("personal_learning.bin.damaged-2"), names())
    }

    @Test
    fun `quarantine keeps only the newest failure`() {
        val base = base().apply { writeBytes(words) }
        sibling(base, ".bak")
        assertTrue(PersonalLearningFiles.quarantine(base, 1L))
        assertEquals(listOf("personal_learning.bin.bak.damaged-1", "personal_learning.bin.damaged-1"), names())

        base.writeBytes(words)
        assertTrue(PersonalLearningFiles.quarantine(base, 2L))
        assertEquals(listOf("personal_learning.bin.damaged-2"), names())
        assertEquals(listOf("personal_learning.bin.damaged-2"), PersonalLearningFiles.damaged(base).map { it.name })
    }

    @Test
    fun `the store follows these rules`() {
        val store = File("src/main/java/dev/localtype/keyboard/PersonalLearningStore.kt").readText()
        // Forget opens a language's store when any copy is there, and its worker deletes them all.
        assertTrue(store.contains("PersonalLearningFiles.held(File(context.noBackupFilesDir, fileName(language)))"))
        assertTrue(store.contains("PersonalLearningFiles.deleteLeftovers(base)"))
        assertTrue(store.contains("PersonalLearningFiles.quarantine(base, System.nanoTime())"))
        assertFalse("quarantine names are built in one place", store.contains(".damaged-"))
    }
}
