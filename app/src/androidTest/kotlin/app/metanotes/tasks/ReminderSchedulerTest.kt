package app.metanotes.tasks

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Reminders.Preset
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.DefaultReminders
import app.metanotes.data.NotesRepository
import app.metanotes.data.OverdueTasks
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
import kotlinx.coroutines.flow.first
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
    private lateinit var settings: AppSettings
    private var listId = 0L
    private lateinit var storeFile: File

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        // So the notifications really show (Android 13+ asks for it).
        if (android.os.Build.VERSION.SDK_INT >= 33) androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        storeFile = File(context.cacheDir, "reminder-test-${System.nanoTime()}.preferences_pb")
        settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { storeFile })
        // These tests were written for "Remind once" (the default before "Overdue tasks"); some choose another.
        settings.setOverdueTasks(OverdueTasks.REMIND_ONCE)
        notifier = ReminderNotifier(context)
        scheduler = ReminderScheduler(context, db, settings, notifier, repo, clock, TimeZoneSource { zone }, scope)
        val account = NotesRepository(db, clock).createLocalAccount()
        listId = db.taskLists().insert(TaskListEntity(accountId = account, name = "Home"))
    }

    @After
    fun tearDown() = runTest {
        shade.cancelAll()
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
    fun defaultRemindersComeWithTheFirstDueDateOnly() = runTest {
        settings.setDefaultReminders(setOf(Preset.AT_DUE, Preset.DAY_1))
        assertEquals(setOf(Preset.AT_DUE, Preset.DAY_1), settings.defaultReminders.first())
        val withDefaults = TasksRepository(db, clock, zone = TimeZoneSource { zone }, defaultReminders = { DefaultReminders(settings.defaultReminders.first()) })
        fun at(s: String) = TaskTime.At(LocalDateTime.ofInstant(Instant.parse(s), ZoneOffset.UTC), TaskTime.Zone.Utc)
        suspend fun alarms(id: Long) = VTodo.parse(db.tasks().get(id)!!.ics, zone)!!.alarms.size

        val quick = withDefaults.add(listId, "Quick add", at("2026-12-20T10:00:00Z"))!!
        assertEquals(2, alarms(quick))
        assertTrue(db.tasks().get(quick)!!.hasAlarms)

        // No date, no reminder; then a date from the task's page. It is due in an hour: only "At due time" is still to come.
        val page = withDefaults.add(listId, "Page")!!
        assertEquals(0, alarms(page))
        withDefaults.editDates(page) { ICalEdit.due(it, at("2026-12-14T17:00:00Z")) }
        assertEquals(1, alarms(page))
        // Removed by hand: another date doesn't bring it back.
        withDefaults.edit(page) { ICalEdit.removeAlarm(it, 0) }
        withDefaults.editDates(page) { ICalEdit.due(it, at("2026-12-21T17:00:00Z")) }
        assertEquals(0, alarms(page))

        // A repeating task has the one for yesterday too, for its next dates: it must not ring now.
        val weekly = withDefaults.add(listId, "Weekly", at("2026-12-14T18:00:00Z"), repeat = Repeats.Rule("WEEKLY"))!!
        assertEquals(2, alarms(weekly))
        scheduler.run()
        assertTrue(weekly !in notifier.showing())
        now = Instant.parse("2026-12-14T18:00:00Z").toEpochMilli()
        scheduler.run()
        assertTrue(weekly in notifier.showing() || !notifier.enabled())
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

    /** Hidden: silent, also snoozed ones, and what shows goes. Shown again: what it missed rings once, whatever its age. */
    @Test
    fun aHiddenListIsSilentAndRingsWhatItMissedWhenShownAgain() = runTest {
        val rung = task("Rung before", Instant.parse("2026-12-14T16:10:00Z"))
        val snoozed = task("Snoozed", Instant.parse("2026-12-14T16:10:00Z"))
        val missed = task("Missed", Instant.parse("2026-12-14T18:00:00Z"), Duration.ofHours(1))
        val ticked = task("Ticked meanwhile", Instant.parse("2026-12-14T18:00:00Z"))
        val future = task("Future", Instant.parse("2027-02-01T10:00:00Z"))
        now = Instant.parse("2026-12-14T16:10:00Z").toEpochMilli()
        scheduler.run()
        val before = now
        scheduler.snooze(snoozed, now + 15 * 60_000L)
        if (notifier.enabled()) assertTrue(await { rung in notifier.showing() })

        db.taskLists().setHidden(listId, true)
        scheduler.run()
        assertTrue(await { notifier.showing().isEmpty() })
        now = Instant.parse("2026-12-30T12:00:00Z").toEpochMilli()
        scheduler.run()
        assertTrue(notifier.showing().isEmpty())
        assertEquals("not marked as rung", 0L, db.tasks().get(missed)!!.alarmsHandledUntil)
        repo.setDone(ticked, true)

        db.taskLists().setHidden(listId, false)
        scheduler.run()
        assertEquals(now, db.tasks().get(missed)!!.alarmsHandledUntil)
        assertEquals(now, db.tasks().get(snoozed)!!.alarmsHandledUntil)
        assertNull(db.tasks().get(snoozed)!!.snoozedUntil)
        assertEquals("had rung before", before, db.tasks().get(rung)!!.alarmsHandledUntil)
        assertEquals(0L, db.tasks().get(ticked)!!.alarmsHandledUntil)
        if (notifier.enabled()) assertTrue(await { notifier.showing().toSet() == setOf(missed, snoozed) })
        assertTrue(db.taskLists().toRingMissed().isEmpty())
        // The next ones ring as usual.
        now = Instant.parse("2027-02-01T10:00:00Z").toEpochMilli()
        scheduler.run()
        assertEquals(now, db.tasks().get(future)!!.alarmsHandledUntil)
    }

    private val shade get() = context.getSystemService(android.app.NotificationManager::class.java)
    private fun onScreen(): Set<Long> = shade.activeNotifications.filter { it.tag == ReminderNotifier.TAG }.map { it.id.toLong() }.toSet()

    /** The user swipes the notification away. */
    private suspend fun swipe(id: Long) {
        assertTrue(await { id in onScreen() })
        shade.cancel(ReminderNotifier.TAG, id.toInt())
        assertTrue(await { id !in onScreen() })
        notifier.swiped(id)
        scheduler.run()
    }

    private fun at(s: String) = Instant.parse(s).toEpochMilli()

    @Test
    fun remindsOnceUnlessAskedToKeepReminding() = runTest {
        val id = task("Bike", Instant.parse("2026-12-14T16:30:00Z"))
        now = at("2026-12-14T16:30:00Z")
        scheduler.run()
        swipe(id)
        Thread.sleep(300)
        assertTrue(id !in onScreen())
        // Turned on now: what was swiped away stays away; nothing is showing to keep.
        scheduler.setOverdueTasks(OverdueTasks.KEEP_REMINDING)
        Thread.sleep(300)
        assertTrue(onScreen().isEmpty())
        assertNull(db.tasks().get(id)!!.remindingFor)
    }

    @Test
    fun aKeptReminderComesBackUntilDealtWith() = runTest {
        settings.setOverdueTasks(OverdueTasks.KEEP_REMINDING)
        val ticked = task("Ticked", Instant.parse("2026-12-14T16:30:00Z"))
        val snoozed = task("Snoozed", Instant.parse("2026-12-14T16:30:00Z"))
        val later = task("Moved", Instant.parse("2026-12-14T16:30:00Z"))
        val repeating = task("Repeats", Instant.parse("2026-12-14T16:30:00Z"))
        repo.edit(repeating) { ICalEdit.rrule(it, "FREQ=DAILY") }
        val all = setOf(ticked, snoozed, later, repeating)
        now = at("2026-12-14T16:30:00Z")
        scheduler.run()
        assertTrue(await { onScreen() == all })
        for (id in all) swipe(id)
        assertTrue("all back", await { onScreen() == all })
        // A restart of the phone: nothing showing, and the app starts afresh. Two days later they still come back.
        shade.cancelAll()
        assertTrue(await { onScreen().isEmpty() })
        now = at("2026-12-16T09:00:00Z")
        notifier = ReminderNotifier(context)
        scheduler = ReminderScheduler(context, db, settings, notifier, repo, clock, TimeZoneSource { zone }, scope)
        scheduler.run()
        assertTrue(await { onScreen() == all })
        // Each way of dealing with it.
        repo.setDone(ticked, true)
        scheduler.snooze(snoozed, now + 15 * 60_000L)
        repo.edit(later) { ICalEdit.due(it, TaskTime.At(LocalDateTime.of(2026, 12, 20, 16, 30), TaskTime.Zone.Utc)) }
        // Its next date (the 15th) is past too: ticked is ticked.
        repo.setDone(repeating, true)
        scheduler.run()
        assertTrue("dealt with: ${onScreen()}", await { onScreen().isEmpty() })
        // Opened again: it doesn't come back.
        repo.setDone(ticked, false)
        scheduler.run()
        Thread.sleep(300)
        assertTrue(onScreen().isEmpty())
        // The snooze rings, and is kept again.
        now += 15 * 60_000L
        scheduler.run()
        swipe(snoozed)
        assertTrue(await { onScreen() == setOf(snoozed) })
    }

    @Test
    fun hidingDeletingAndTurningItOffEndIt() = runTest {
        val id = task("Bike", Instant.parse("2026-12-14T16:30:00Z"))
        now = at("2026-12-14T16:30:00Z")
        scheduler.run()
        assertTrue(await { id in onScreen() })
        // Turned on while it shows: kept from now on.
        scheduler.setOverdueTasks(OverdueTasks.KEEP_REMINDING)
        swipe(id)
        assertTrue(await { id in onScreen() })
        // Deleted: gone; Undo: back.
        repo.delete(id)
        scheduler.run()
        assertTrue(await { onScreen().isEmpty() })
        repo.undoDelete(listOf(id))
        scheduler.run()
        assertTrue(await { id in onScreen() })
        // Turned off: gone, and it stays gone.
        scheduler.setOverdueTasks(OverdueTasks.REMIND_ONCE)
        assertTrue(await { onScreen().isEmpty() })
        assertNull(db.tasks().get(id)!!.remindingFor)
        // Hidden: gone, and not back when shown again, as it had rung.
        now = at("2026-12-14T18:00:00Z")
        settings.setOverdueTasks(OverdueTasks.KEEP_REMINDING)
        scheduler.snooze(id, now)
        assertTrue(await { id in onScreen() })
        db.taskLists().setHidden(listId, true)
        scheduler.run()
        assertTrue(await { onScreen().isEmpty() })
        db.taskLists().setHidden(listId, false)
        scheduler.run()
        Thread.sleep(300)
        assertTrue(onScreen().isEmpty())
    }

    private fun await(what: () -> Boolean): Boolean {
        repeat(60) { if (what()) return true else Thread.sleep(50) }
        return false
    }

    /** A notification can't ask: with open subtasks its Done opens the app, also when they change while it shows. */
    @Test
    fun doneAsksWhileThereAreOpenSubtasks() = runTest {
        // Android drops updates of a notification past about 5 a second, and the tests before posted many.
        Thread.sleep(1500)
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
