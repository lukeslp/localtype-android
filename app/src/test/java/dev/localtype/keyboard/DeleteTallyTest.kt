package dev.localtype.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class DeleteTallyTest {
    @Test
    fun `reports success once, after the last delete`() {
        val results = ArrayList<Boolean>()
        val tally = DeleteTally(3) { results += it }
        tally.report(true)
        tally.report(true)
        assertEquals(emptyList<Boolean>(), results)
        tally.report(true)
        assertEquals(listOf(true), results)
        tally.report(false)
        assertEquals(listOf(true), results)
    }

    @Test
    fun `one failed delete makes the whole forget a failure`() {
        val results = ArrayList<Boolean>()
        val tally = DeleteTally(3) { results += it }
        tally.report(true)
        tally.report(false)
        assertEquals(emptyList<Boolean>(), results)
        tally.report(true)
        assertEquals(listOf(false), results)
    }

    @Test
    fun `reports from several threads are all counted`() {
        val results = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        val tally = DeleteTally(64) { results += it }
        val threads = List(8) { Thread { repeat(8) { tally.report(true) } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(listOf(true), results)
    }
}
