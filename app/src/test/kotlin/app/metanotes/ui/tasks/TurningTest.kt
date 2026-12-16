package app.metanotes.ui.tasks

import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TurningTest {
    private fun row(id: Long, done: Boolean) = TaskRow(
        id = id, listId = 1, uid = "$id", summary = "Task $id", done = done, completedAt = null, priority = 0, dueDay = null, dueMinute = null,
        dueAt = null, tags = "", parentUid = null, sortOrder = null, hideSubtasks = false, repeats = false, hasAlarms = false,
        state = TaskState.SYNCED, inConflict = false, modified = 0, hasNotes = false,
    )

    private fun rows(vararg done: Boolean) = done.mapIndexed { i, d -> row(i + 1L, d) }

    /** What is seen: which tasks are placed as done, and which are turning. */
    private fun PlacedRows.seen() = rows.filter { it.done }.map { it.id } to turning

    @Test fun aTickedTaskLeavesOnceAfterItsAnimation() = runTest {
        val db = MutableStateFlow(rows(false, false))
        val out = ArrayList<Pair<List<Long>, Set<Long>>>()
        val job = launch { db.placed({ 600 }, { 250 }).collect { out += it.seen() } }
        runCurrent()
        db.value = rows(true, false)
        runCurrent()
        // Another change meanwhile doesn't send it off early.
        advanceTimeBy(300)
        db.value = rows(true, false).map { it.copy(modified = 5) }
        runCurrent()
        assertEquals(emptyList<Long>() to setOf(1L), out.last())
        advanceTimeBy(301)
        runCurrent()
        assertEquals(listOf(1L) to emptySet<Long>(), out.last())
        assertEquals(1, out.count { it.first == listOf(1L) })
        // Opened again, for example with Undo.
        db.value = rows(false, false)
        runCurrent()
        assertEquals(listOf(1L) to setOf(1L), out.last())
        advanceTimeBy(251)
        runCurrent()
        assertEquals(emptyList<Long>() to emptySet<Long>(), out.last())
        job.cancel()
    }

    @Test fun tickedAndUndoneAtOnceStays() = runTest {
        val db = MutableStateFlow(rows(false))
        var last: PlacedRows? = null
        val job = launch { db.placed({ 600 }, { 250 }).collect { last = it } }
        runCurrent()
        db.value = rows(true)
        runCurrent()
        db.value = rows(false)
        runCurrent()
        assertEquals(emptyList<Long>() to emptySet<Long>(), last!!.seen())
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(emptyList<Long>() to emptySet<Long>(), last!!.seen())
        job.cancel()
    }

    @Test fun withoutAnimationsAtOnce() = runTest {
        val db = MutableStateFlow(rows(false, true))
        var last: PlacedRows? = null
        val job = launch { db.placed({ 0 }, { 0 }).collect { last = it } }
        runCurrent()
        assertEquals(listOf(2L) to emptySet<Long>(), last!!.seen())
        db.value = rows(true, true)
        runCurrent()
        assertEquals(listOf(1L, 2L) to emptySet<Long>(), last!!.seen())
        job.cancel()
    }
}
