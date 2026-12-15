package app.metanotes.tasks

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.NotesRepository
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskListEntity
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The scheduler's choices on the phone (choices 18, 19 and 44): which reminders ring at a given moment, which
 * are passed over quietly, snoozes, and ticking from the notification. The moment is a test clock, so nothing
 * waits; the times themselves are covered on the PC (RemindersTest, AlarmTimesTest).
 */
@RunWith(AndroidJUnit4::class)
class ReminderSchedulerTest {
    private val zone = ZoneId.systemDefault()
    private var now = Instant.parse("2026-12-14T16:00:00Z").toEpochMilli()
    private val clock = Clock { now }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var context: Context
    private lateinit var db: NotesDatabase
    private lateinit var repo: TasksRepository
    private lateinit var scheduler: ReminderScheduler
    private lateinit var notifier: ReminderNotifier
    private var listId = 0L
    private lateinit var storeFile: File

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        storeFile = File(context.cacheDir, "reminder-test-${System.nanoTime()}.preferences_pb")
        val settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { storeFile })
        notifier = ReminderNotifier(context)
        scheduler = ReminderScheduler(context, db, settings, notifier, repo, clock, TimeZoneSource { zone }, scope)
        val account = NotesRepository(db, clock).createLocalAccount()
        listId = db.taskLists().insert(TaskListEntity(accountId = account, name = "Home"))
    }

    @After
    fun tearDown() = runTest {
        for (t in db.tasks().withAlarms()) notifier.cancel(t.id)
        db.close()
        scope.cancel()
        storeFile.delete()
    }

    /** A task due at [due] with a reminder [before] it, as the reminder sheet writes it. */
    private suspend fun task(title: String, due: Instant, before: Duration = Duration.ZERO): Long {
        val id = repo.add(listId, title, TaskTime.At(LocalDateTime.ofInstant(due, ZoneOffset.UTC), TaskTime.Zone.Utc))!!
        repo.edit(id) { ICalEdit.addAlarm(it, app.metanotes.backend.ical.VTodo.Trigger.Relative(before.negated(), true), title) }
        return id
    }

    @Test
    fun ringsWhatCameDueOnceAndPassesOverOldOnes() = runTest {
        val soon = task("Soon", Instant.parse("2026-12-14T16:30:00Z"))
        val old = task("Old", Instant.parse("2026-12-10T16:00:00Z"))
        now = Instant.parse("2026-12-14T16:30:00Z").toEpochMilli()
        scheduler.run()
        // Rung (handled up to now), and the old one, days late, only marked as done with.
        assertEquals(now, db.tasks().get(soon)!!.alarmsHandledUntil)
        assertEquals(now, db.tasks().get(old)!!.alarmsHandledUntil)
        assertTrue(soon in notifier.showing() || !notifier.enabled())
        assertTrue(old !in notifier.showing())
        // A second run at the same moment rings nothing again.
        val before = db.tasks().get(soon)!!
        scheduler.run()
        assertEquals(before, db.tasks().get(soon))
    }

    @Test
    fun snoozeRingsOnceMoreThenStops() = runTest {
        val id = task("Bike", Instant.parse("2026-12-14T17:00:00Z"))
        now = Instant.parse("2026-12-14T17:00:00Z").toEpochMilli()
        scheduler.run()
        scheduler.snooze(id, now + 15 * 60_000L)
        assertEquals(now + 15 * 60_000L, db.tasks().get(id)!!.snoozedUntil)
        assertTrue(id !in notifier.showing())
        now += 15 * 60_000L
        scheduler.run()
        val t = db.tasks().get(id)!!
        assertNull(t.snoozedUntil)
        assertEquals(now, t.alarmsHandledUntil)
    }

    @Test
    fun aReminderAddedForAPastTimeDoesNotRing() = runTest {
        val id = repo.add(listId, "Late", TaskTime.At(LocalDateTime.of(2026, 12, 14, 15, 0), TaskTime.Zone.Utc))!!
        repo.alarmsHandledNow(id)
        repo.edit(id) { ICalEdit.addAlarm(it, VTodo.Trigger.Relative(Duration.ZERO, true), "Late") }
        scheduler.run()
        assertTrue(id !in notifier.showing())
        // Kept in the task all the same.
        assertEquals(1, VTodo.parse(db.tasks().get(id)!!.ics)!!.alarms.size)
    }

    /** A notification can't ask: with open subtasks its Done opens the app, also when they change while it shows. */
    @Test
    fun doneAsksWhileThereAreOpenSubtasks() = runTest {
        val id = task("Trip", Instant.parse("2026-12-14T16:30:00Z"))
        now = Instant.parse("2026-12-14T16:30:00Z").toEpochMilli()
        scheduler.run()
        if (!notifier.enabled()) return@runTest
        assertEquals(false, awaitDoneAsks(id, false))
        val sub = repo.add(listId, "Hotel", null, emptyList(), 0, db.tasks().get(id)!!.uid)!!
        scheduler.run()
        assertEquals(true, awaitDoneAsks(id, true))
        repo.setDone(sub, true)
        scheduler.run()
        assertEquals(false, awaitDoneAsks(id, false))
    }

    /** Android shows a notification a moment after it is posted. */
    private fun awaitDoneAsks(id: Long, want: Boolean): Boolean? {
        repeat(50) { if (notifier.doneAsks(id) == want) return want else Thread.sleep(50) }
        return notifier.doneAsks(id)
    }

    @Test
    fun doneTasksNeverRing() = runTest {
        val id = task("Done already", Instant.parse("2026-12-14T16:10:00Z"))
        repo.setDone(id, true)
        now = Instant.parse("2026-12-14T16:10:00Z").toEpochMilli()
        scheduler.run()
        assertEquals(0L, db.tasks().get(id)!!.alarmsHandledUntil)
        assertTrue(id !in notifier.showing())
    }
}
