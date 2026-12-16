package app.metanotes.tasks

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.backend.ical.Repeats
import app.metanotes.data.Clock
import app.metanotes.data.NoteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.TaskHolds
import app.metanotes.data.TasksRepository
import app.metanotes.data.Undo
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskListEntity
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Ticking a task with open subtasks asks first: All, Only this task, or Cancel. */
@RunWith(AndroidJUnit4::class)
class TaskTicksTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: TasksRepository
    private lateinit var ticks: TaskTicks
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var listId = 0L

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), NotesDatabase::class.java).build()
        val clock = Clock { System.currentTimeMillis() }
        repo = TasksRepository(db, clock)
        ticks = TaskTicks(repo, Undo(NotesRepository(db, clock), repo, NoteHolds(), TaskHolds(), { 10_000 }, scope), scope)
        listId = db.taskLists().insert(TaskListEntity(accountId = NotesRepository(db, clock).createLocalAccount(), name = "Home"))
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun add(title: String, parent: Long? = null, due: LocalDate? = null): Long =
        repo.add(listId, title, due?.let { TaskTime.Day(it) }, emptyList(), 0, parent?.let { db.tasks().get(it)!!.uid })!!

    private suspend fun done(id: Long) = db.tasks().get(id)!!.done

    @Test
    fun aNewTaskFromItsPageIsSavedWhole() = runBlocking {
        var ics = ICalEdit.description(ICalEdit.newTask("Trip", java.time.Instant.EPOCH), "By train")
        ics = ICalEdit.addAlarm(ICalEdit.due(ics, TaskTime.Day(LocalDate.of(2026, 12, 1))), VTodo.Trigger.Relative(java.time.Duration.ofHours(-1), true), "Trip")
        val id = repo.addDraft(listId, ics, listOf("Hotel", "Train"))!!
        val t = db.tasks().get(id)!!
        assertEquals("Trip", t.summary)
        assertEquals("By train", t.description)
        assertTrue("its reminder is for a time already past and stays quiet", t.alarmsHandledUntil > 0)
        assertEquals(listOf("Hotel", "Train"), repo.subtasksOf(id).map { it.summary }.sorted())
        assertNull("no such list", repo.addDraft(999, ics, emptyList()))
    }

    /** Trip with one done and two open subtasks, one of them a subtask of a subtask. */
    private suspend fun trip(): List<Long> {
        val trip = add("Trip")
        val hotel = add("Hotel", trip)
        val price = add("Compare prices", hotel)
        val train = add("Train", trip)
        ticks.setDone(train, true).join()
        assertTrue("no open subtasks: ticked at once", done(train))
        return listOf(trip, hotel, price, train)
    }

    @Test
    fun allTicksEverythingBelow() = runBlocking {
        val (trip, hotel, price) = trip()
        ticks.setDone(trip, true).join()
        assertEquals(TickQuestion(trip, "Trip", 2), ticks.question.value)
        assertFalse("nothing before the answer", done(trip))
        ticks.answer(TickAnswer.ALL)!!.join()
        assertNull(ticks.question.value)
        assertTrue(done(trip) && done(hotel) && done(price))
    }

    @Test
    fun onlyThisTaskLeavesTheSubtasksOpen() = runBlocking {
        val (trip, hotel, price) = trip()
        ticks.setDone(trip, true).join()
        ticks.answer(TickAnswer.ONLY_THIS)!!.join()
        assertTrue(done(trip))
        assertFalse(done(hotel) || done(price))
        // Un-ticking never asks.
        ticks.setDone(trip, false).join()
        assertNull(ticks.question.value)
        assertFalse(done(trip))
    }

    @Test
    fun cancelChangesNothing() = runBlocking {
        val (trip, hotel) = trip()
        val before = db.tasks().get(trip)
        ticks.setDone(trip, true).join()
        assertNull(ticks.answer(TickAnswer.CANCEL))
        assertNull(ticks.question.value)
        assertEquals(before, db.tasks().get(trip))
        assertFalse(done(hotel))
    }

    /** Quick add's "@every month 31 jan". */
    @Test
    fun addedWithARepeatItMovesOnWhenTicked() = runBlocking {
        val due = LocalDate.of(2027, 1, 31)
        val id = repo.add(listId, "Rent", TaskTime.Day(due), repeat = Repeats.Rule("MONTHLY"))!!
        assertEquals("the 31st is named, for the short months", "FREQ=MONTHLY;BYMONTHDAY=-1", VTodo.parse(db.tasks().get(id)!!.ics)!!.rrule)
        assertEquals(due.toEpochDay(), db.tasks().get(id)!!.dueDay)
        ticks.setDone(id, true).join()
        assertFalse(done(id))
        assertEquals(LocalDate.of(2027, 2, 28).toEpochDay(), db.tasks().get(id)!!.dueDay)
    }

    @Test
    fun aRepeatingTaskThatMovesDoesNotAsk() = runBlocking {
        val due = LocalDate.now()
        val kettle = add("Kettle", due = due)
        val vinegar = add("Buy vinegar", kettle)
        repo.edit(kettle) { ICalEdit.rrule(it, "FREQ=MONTHLY") }
        ticks.setDone(kettle, true).join()
        assertNull(ticks.question.value)
        assertFalse(done(kettle) || done(vinegar))
        assertEquals(due.plusMonths(1).toEpochDay(), db.tasks().get(kettle)!!.dueDay)
        // Its last time closes it: that asks.
        repo.edit(kettle) { ICalEdit.rrule(it, "FREQ=MONTHLY;COUNT=1") }
        ticks.setDone(kettle, true).join()
        assertEquals(TickQuestion(kettle, "Kettle", 1), ticks.question.value)
    }
}
