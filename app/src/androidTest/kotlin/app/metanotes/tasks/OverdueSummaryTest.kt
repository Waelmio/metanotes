package app.metanotes.tasks

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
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
import app.metanotes.data.OverdueTasks
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskListEntity
import java.io.File
import java.time.Instant
import java.time.LocalDate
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
 * Settings → Overdue tasks → Summary notification on the phone: what it counts, when it goes, a swipe, and the
 * reminders ringing once alongside it. When it shows is on the PC too (OverdueRulesTest).
 */
@RunWith(AndroidJUnit4::class)
class OverdueSummaryTest {
    private val zone = ZoneId.systemDefault()
    private var now = LocalDate.of(2026, 12, 14).atTime(16, 0).atZone(zone).toInstant().toEpochMilli()
    private val clock = Clock { now }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var context: Context
    private lateinit var db: NotesDatabase
    private lateinit var repo: TasksRepository
    private lateinit var settings: AppSettings
    private lateinit var summary: OverdueSummary
    private lateinit var storeFile: File
    private var account = 0L
    private var listId = 0L
    private val shade get() = context.getSystemService(NotificationManager::class.java)
    private val today get() = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        if (android.os.Build.VERSION.SDK_INT >= 33) androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        storeFile = File(context.cacheDir, "overdue-test-${System.nanoTime()}.preferences_pb")
        settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { storeFile })
        summary = OverdueSummary(context, db, settings, clock, TimeZoneSource { zone }, scope)
        // "Use without a server", tasks turned on.
        account = NotesRepository(db, clock).createLocalAccount()
        db.accounts().update(db.accounts().get(account)!!.copy(tasksOn = true))
        listId = db.taskLists().insert(TaskListEntity(accountId = account, name = "Home"))
        settings.setOverdueTasks(OverdueTasks.SUMMARY)
    }

    @After
    fun tearDown() = runTest {
        shade.cancelAll()
        db.close()
        scope.cancel()
        storeFile.delete()
    }

    private suspend fun task(title: String, daysFromToday: Long?, list: Long = listId): Long =
        repo.add(list, title, daysFromToday?.let { TaskTime.Day(today.plusDays(it)) })!!

    /** The number the notification shows; null when it isn't showing. Android lists it a moment after it is posted. */
    private fun shown(want: Int?): Int? {
        repeat(60) { if (summary.showing() == want) return want else Thread.sleep(50) }
        return summary.showing()
    }

    @Test
    fun notificationsHaveTheLogoInTheChosenIconsColour() = runTest {
        settings.setAppIcon(app.metanotes.data.AppIcon.TEAL)
        task("Call Anna", 0)
        summary.refresh()
        assertEquals(1, shown(1))
        val n = shade.activeNotifications.single { it.tag == OverdueSummary.TAG }.notification
        assertEquals(app.metanotes.R.drawable.ic_notification, n.smallIcon.resId)
        assertEquals(context.getColor(app.metanotes.R.color.icon_teal), n.color)
    }

    @Test
    fun countsWhatTheBadgeCounts() = runTest {
        val late = task("Pay rent", -3)
        val due = task("Call Anna", 0)
        task("Tomorrow", 1)
        task("No date", null)
        repo.setDone(task("Done already", -1), true)
        val hidden = db.taskLists().insert(TaskListEntity(accountId = account, name = "Hidden"))
        task("In a hidden list", -1, hidden)
        db.taskLists().setHidden(hidden, true)
        summary.refresh()
        assertEquals(2, shown(2))
        assertEquals(2, repo.dueCount(account, today).first())
        val n = shade.activeNotifications.single { it.tag == OverdueSummary.TAG }.notification
        assertEquals("2 tasks due today or overdue", n.extras.getString(NotificationCompat.EXTRA_TITLE))
        // The longest late first.
        assertEquals("Pay rent, Call Anna", n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        // Its own quiet channel.
        assertEquals(NotificationManager.IMPORTANCE_LOW, shade.getNotificationChannel(OverdueSummary.CHANNEL).importance)
        // Ticked one by one: the number follows, and at 0 it goes.
        repo.setDone(late, true)
        summary.refresh()
        assertEquals(1, shown(1))
        repo.setDone(due, true)
        summary.refresh()
        assertNull(shown(null))
    }

    @Test
    fun theNextDayCountsAgain() = runTest {
        task("Tomorrow", 1)
        summary.refresh()
        assertNull(shown(null))
        now += 24 * 3_600_000L
        summary.refresh()
        assertEquals(1, shown(1))
    }

    @Test
    fun swipedAwayItComesBackWithANewTaskDueOrTheNextDay() = runTest {
        val a = task("A", -1)
        task("B", 0)
        summary.refresh()
        assertEquals(2, shown(2))
        // What the receiver does when it is swiped away.
        shade.cancel(OverdueSummary.TAG, 1)
        summary.swiped(2)
        summary.refresh()
        assertNull(shown(null))
        // A task ticked: still away.
        repo.setDone(a, true)
        summary.refresh()
        Thread.sleep(300)
        assertNull(summary.showing())
        // One more due: back.
        task("C", 0)
        summary.refresh()
        assertEquals(2, shown(2))
        // Swiped again; the next day it is back with the same tasks.
        shade.cancel(OverdueSummary.TAG, 1)
        summary.swiped(2)
        summary.refresh()
        assertNull(shown(null))
        now += 24 * 3_600_000L
        summary.refresh()
        assertEquals(2, shown(2))
    }

    @Test
    fun goesWithAnotherChoiceOrTasksTurnedOff() = runTest {
        task("A", -1)
        summary.refresh()
        assertEquals(1, shown(1))
        settings.setOverdueTasks(OverdueTasks.KEEP_REMINDING)
        summary.refresh()
        assertNull(shown(null))
        settings.setOverdueTasks(OverdueTasks.SUMMARY)
        summary.refresh()
        assertEquals(1, shown(1))
        repo.turnOff(account)
        summary.refresh()
        assertNull(shown(null))
    }

    /** With the summary chosen, reminders ring once, as with "Remind once". */
    @Test
    fun remindersRingOnceAlongsideIt() = runTest {
        val notifier = ReminderNotifier(context)
        val scheduler = ReminderScheduler(context, db, settings, notifier, repo, clock, TimeZoneSource { zone }, scope)
        val dueAt = Instant.ofEpochMilli(now).plusSeconds(1800)
        val id = repo.add(listId, "Bike", TaskTime.At(LocalDateTime.ofInstant(dueAt, ZoneOffset.UTC), TaskTime.Zone.Utc))!!
        repo.edit(id) { ICalEdit.addAlarm(it, VTodo.Trigger.Relative(java.time.Duration.ZERO, true), "Bike") }
        now = dueAt.toEpochMilli()
        scheduler.run()
        assertTrue(await { id in notifier.showing() })
        // Swiped away: it stays away.
        shade.cancel(ReminderNotifier.TAG, notifierId(id))
        notifier.swiped(id)
        scheduler.run()
        Thread.sleep(300)
        assertTrue(id !in notifier.showing())
        assertNull(db.tasks().get(id)!!.remindingFor)
        // And the summary counts it.
        summary.refresh()
        assertEquals(1, shown(1))
    }

    private fun notifierId(taskId: Long) = (taskId xor (taskId ushr 32)).toInt()

    private fun await(what: () -> Boolean): Boolean {
        repeat(60) { if (what()) return true else Thread.sleep(50) }
        return false
    }
}
