package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.VTodo
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.backend.tasks.CreateResult
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.Clock
import app.metanotes.data.DeleteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskState
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.fakeserver.FakeTasksStore
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.UploadProgress
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tasks the whole way on the phone: the fake Nextcloud's CalDAV (inside the test, over HTTPS), the app's CalDAV
 * reader, the task sync and the database, with the never-lose-data cases of choices 9, 10 and 21.
 */
@RunWith(AndroidJUnit4::class)
class TasksSyncTest {
    private val zone = ZoneId.systemDefault()
    private val notesStore = FakeNotesStore { System.currentTimeMillis() }
    private val store = FakeTasksStore(zone).apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(notesStore, store, ca = ca)
    private val clock = Clock { System.currentTimeMillis() }
    private lateinit var client: OkHttpClient
    private lateinit var db: NotesDatabase
    private lateinit var repo: TasksRepository
    private lateinit var sync: NotesSync
    private var accountId = 0L
    /** Lose the answer of the next create (the server stores it; the phone hears nothing). */
    private var loseCreate = false
    private val held = mutableSetOf<Long>()

    @Before
    fun setUp() = runTest {
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
        client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        val notes = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        val tasksSync = TasksSync(db, { backend() }, clock, { it in held }, TimeZoneSource { zone })
        sync = NotesSync(db, { notes }, clock, { false }, DeleteHolds { false }, PictureFiles(File(context.cacheDir, "tasks-test-pictures")), UploadProgress(), tasksSync)
        accountId = NotesRepository(db, clock).createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = FakeServer.DEFAULT_USER),
        )!!
        repo.turnOn(accountId)
    }

    @After
    fun tearDown() {
        db.close()
        server.close()
    }

    private fun backend(): TasksBackend {
        val real = CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        return object : TasksBackend by real, AutoCloseable {
            override suspend fun create(list: String, fileName: String, ics: String): CreateResult {
                val r = real.create(list, fileName, ics)
                if (loseCreate) {
                    loseCreate = false
                    throw BackendException.Unreachable(IOException("answer lost"))
                }
                return r
            }

            override fun close() = real.close()
        }
    }

    private suspend fun syncOk(): SyncResult = sync.sync().also { assertFalse("sync failed: $it", it is SyncResult.Failed) }
    private suspend fun phone(uid: String): TaskEntity = db.tasks().all(accountId).first { it.uid == uid && it.state != TaskState.DELETED }
    private suspend fun phoneOrNull(uid: String): TaskEntity? = db.tasks().all(accountId).firstOrNull { it.uid == uid }
    private fun serverIcs(list: String, uid: String) = store.objects(list).first { it.uid == uid }.ics
    private fun serverSummary(list: String, uid: String) = VTodo.parse(serverIcs(list, uid), zone)!!.summary
    private fun lf(s: String) = s.replace("\r\n", "\n")
    private suspend fun issues() = db.issues().all(accountId)

    @Test
    fun firstSyncBringsTheListsAndTasksAsTheyAre() = runTest {
        syncOk()
        assertEquals(emptyList<String>(), issues().map { it.message })
        val lists = db.taskLists().all(accountId)
        assertEquals(listOf("Inbox", "Home", "Work", "Groceries", "Club (shared, read-only)"), lists.map { it.name })
        assertFalse(lists.last().writable)
        val serverTasks = store.lists().filter { it.takesTasks }.sumOf { l -> store.objects(l.id).count { it.isTask } }
        assertEquals(serverTasks, db.tasks().all(accountId).size)
        // The text as the server has it (line ends aside, choice 26), and the copies made from it.
        val bike = phone("bike-brake")
        assertEquals(lf(serverIcs("home", "bike-brake")), lf(bike.ics))
        assertEquals("Fix the bike brake", bike.summary)
        assertEquals(1, bike.priority)
        assertEquals(LocalDate.now(zone).toEpochDay(), bike.dueDay)
        assertEquals(18 * 60, bike.dueMinute)
        assertTrue(bike.hasAlarms)
        assertEquals("bike-brake", phone("brake-video").parentUid)
        assertTrue(phone("brake-pads").done)
        // Nothing changed since: nothing to do.
        assertEquals(SyncResult.NothingNew, syncOk())
    }

    @Test
    fun aChangeHereIsSentAndChangesOnlyItsLines() = runTest {
        syncOk()
        val before = serverIcs("home", "bike-brake")
        assertTrue(repo.edit(phone("bike-brake").id) { ICalEdit.summary(it, "Fix the front brake") })
        assertEquals(TaskState.DIRTY, phone("bike-brake").state)
        syncOk()
        val after = serverIcs("home", "bike-brake")
        assertEquals("Fix the front brake", serverSummary("home", "bike-brake"))
        val touched = listOf("SUMMARY", "LAST-MODIFIED", "DTSTAMP", "SEQUENCE")
        fun rest(s: String) = lf(s).split("\n").filterNot { l -> touched.any { l.startsWith(it) } }
        assertEquals(rest(before), rest(after))
        assertTrue(after.contains("\r\n")) // sent with CRLF
        assertEquals(TaskState.SYNCED, phone("bike-brake").state)
        assertNull(phone("bike-brake").baseIcs)
    }

    @Test
    fun bothChangedOtherFieldsBothAreKept() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.priority(it, 1) }
        store.setSummary("home", "electricity.ics", "Pay the power bill")
        syncOk()
        val s = VTodo.parse(serverIcs("home", "electricity"), zone)!!
        assertEquals("Pay the power bill", s.summary)
        assertEquals(1, s.priority)
        val p = phone("electricity")
        assertEquals("Pay the power bill", p.summary)
        assertEquals(1, p.priority)
        assertNull(p.conflictIcs)
        assertTrue(issues().isEmpty())
    }

    @Test
    fun bothChangedTheTitleBothVersionsAreKeptThenUseMine() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.summary(it, "Phone title") }
        store.setSummary("home", "electricity.ics", "Server title")
        syncOk()
        assertEquals("Server title", serverSummary("home", "electricity"))
        val p = phone("electricity")
        assertEquals("Server title", p.summary)
        assertEquals("Phone title", VTodo.parse(p.conflictIcs!!, zone)!!.summary)
        assertEquals("TITLE", p.conflictFields)
        assertEquals(SyncIssueKind.TWO_VERSIONS, issues().single().kind)
        assertEquals(p.id, issues().single().taskId)

        repo.useMine(p.id)
        syncOk()
        assertEquals("Phone title", serverSummary("home", "electricity"))
        assertNull(phone("electricity").conflictIcs)
        assertTrue(issues().isEmpty())
    }

    @Test
    fun deletedHereButChangedThereComesBack() = runTest {
        syncOk()
        val ids = repo.delete(phone("electricity").id)
        store.setSummary("home", "electricity.ics", "Changed there")
        syncOk()
        assertEquals(1, ids.size)
        assertEquals("Changed there", phone("electricity").summary)
        assertEquals(TaskState.SYNCED, phone("electricity").state)
        assertEquals(SyncIssueKind.NOT_DELETED, issues().single().kind)
    }

    @Test
    fun deletingWaitsForUndoThenTakesSubtasksAlong() = runTest {
        syncOk()
        val ids = repo.delete(phone("weekend-trip").id)
        assertEquals(5, ids.size) // the trip and its 4 subtasks
        held += ids
        syncOk()
        assertNotNull(store.objects("home").firstOrNull { it.uid == "weekend-trip" })
        held.clear()
        repo.finishDelete(ids)
        syncOk()
        assertTrue(store.objects("home").none { it.uid == "weekend-trip" || it.uid!!.startsWith("trip-") })
        assertTrue(ids.all { db.tasks().get(it) == null })
    }

    @Test
    fun changedHereButDeletedThereIsSentAgain() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.summary(it, "Still needed") }
        store.delete("home", "electricity.ics", null)
        syncOk()
        assertEquals("Still needed", serverSummary("home", "electricity"))
        assertEquals(TaskState.SYNCED, phone("electricity").state)
        assertEquals(SyncIssueKind.RECREATED, issues().single().kind)
    }

    @Test
    fun aNewTaskWhoseAnswerWasLostIsNotDoubled() = runTest {
        syncOk()
        val inbox = db.taskLists().all(accountId).first { it.name == "Inbox" }
        val id = repo.add(inbox.id, "Buy stamps", tags = listOf("errands"), priority = 5)!!
        val uid = db.tasks().get(id)!!.uid
        loseCreate = true
        assertTrue(sync.sync() is SyncResult.Failed)
        syncOk()
        assertEquals(1, store.objects("inbox").count { it.uid == uid })
        val t = db.tasks().get(id)!!
        assertEquals(TaskState.SYNCED, t.state)
        assertNotNull(t.href)
        assertEquals(listOf("errands"), VTodo.parse(serverIcs("inbox", uid), zone)!!.categories)
        assertEquals(1, db.tasks().all(accountId).count { it.uid == uid })
    }

    @Test
    fun aListThatTurnedReadOnlyKeepsThePhonesVersion() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.summary(it, "Mine") }
        store.setReadOnly("home", true)
        syncOk()
        assertEquals("Pay the electricity bill", serverSummary("home", "electricity"))
        val p = phone("electricity")
        assertEquals("Pay the electricity bill", p.summary)
        assertEquals("Mine", VTodo.parse(p.conflictIcs!!, zone)!!.summary)
        assertEquals(SyncIssueKind.REFUSED, issues().single().kind)
        assertFalse(db.taskLists().all(accountId).first { it.name == "Home" }.writable)
        // A read-only list can't be changed on the phone.
        assertFalse(repo.edit(p.id) { ICalEdit.summary(it, "Again") })
    }

    @Test
    fun aListRemovedThereKeepsUnsentTasksHere() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.summary(it, "Unsent change") }
        store.removeList("home")
        syncOk()
        val kept = db.taskLists().all(accountId).single { it.keptFrom == "Home" }
        assertNull(kept.href)
        val left = db.tasks().inList(kept.id)
        assertEquals(listOf("Unsent change"), left.map { it.summary })
        assertEquals(TaskState.SYNCED, left.single().state)
        assertNull(phoneOrNull("bike-brake"))
        assertEquals(SyncIssueKind.LIST_REMOVED, issues().single().kind)
    }

    @Test
    fun withoutAValidTokenTheFullListIsRead() = runTest {
        syncOk()
        store.tokensExpired = true
        store.delete("home", "brake-cable.ics", null)
        store.setSummary("work", "slides.ics", "New slides")
        syncOk()
        assertNull(phoneOrNull("brake-cable"))
        assertEquals("New slides", phone("slides").summary)
    }

    @Test
    fun tickingParentsSubtasksAndRepeats() = runTest {
        syncOk()
        repo.setDone(phone("weekend-trip").id, true)
        assertTrue((0..3).all { runCatchingDone("trip-$it") })
        repo.setDone(phone("trip-1").id, false)
        assertFalse(phone("weekend-trip").done)
        assertFalse(phone("trip-1").done)

        val dueBefore = LocalDate.ofEpochDay(phone("kettle").dueDay!!)
        repo.setDone(phone("kettle").id, true)
        val k = phone("kettle")
        assertFalse(k.done)
        assertEquals(dueBefore.plusMonths(1), LocalDate.ofEpochDay(k.dueDay!!))
        syncOk()
        val s = VTodo.parse(serverIcs("home", "kettle"), zone)!!
        assertEquals("FREQ=MONTHLY;INTERVAL=1", s.rrule)
        assertFalse(s.done)
        assertTrue(VTodo.parse(serverIcs("home", "trip-0"), zone)!!.done)
    }

    /** A repeat set on the phone: sent, moved on by each tick with its subtasks open again, and closed after the last time. */
    @Test
    fun aRepeatSetHereMovesOnAndEnds() = runTest {
        syncOk()
        val id = phone("weekend-trip").id
        val today = LocalDate.of(2026, 12, 14) // a Monday
        fun dueIs(ics: String) = VTodo.parse(ics, zone)!!.due!!.date
        repo.edit(id) { app.metanotes.backend.ical.ICalEdit.due(it, app.metanotes.backend.ical.TaskTime.Day(today)) }
        val rule = app.metanotes.backend.ical.Repeats.Rule("WEEKLY", count = 2, days = listOf(java.time.DayOfWeek.THURSDAY))
        repo.edit(id) { app.metanotes.backend.ical.Repeats.set(it, rule, today, zone) }
        syncOk()
        assertEquals("FREQ=WEEKLY;BYDAY=TH;COUNT=2", VTodo.parse(serverIcs("home", "weekend-trip"), zone)!!.rrule)
        assertEquals(LocalDate.of(2026, 12, 17), dueIs(serverIcs("home", "weekend-trip")))
        assertTrue(phone("weekend-trip").repeats)

        repo.setDone(phone("trip-0").id, true)
        repo.setDone(phone("trip-1").id, true)
        repo.setDone(id, true)
        assertFalse(phone("weekend-trip").done)
        assertTrue("open again for the next round", (0..3).none { runCatchingDone("trip-$it") })
        syncOk()
        assertEquals(LocalDate.of(2026, 12, 24), dueIs(serverIcs("home", "weekend-trip")))
        assertFalse(VTodo.parse(serverIcs("home", "trip-0"), zone)!!.done)
        // The last time closes it, subtasks too.
        repo.setDone(id, true)
        assertTrue(phone("weekend-trip").done)
        assertTrue((0..3).all { runCatchingDone("trip-$it") })
    }

    /** The repeat changed on both sides: the server's stays, the phone's is kept for "Use mine". */
    @Test
    fun aRepeatChangedOnBothSidesIsAConflict() = runTest {
        syncOk()
        val id = phone("kettle").id
        repo.edit(id) { app.metanotes.backend.ical.Repeats.set(it, app.metanotes.backend.ical.Repeats.Rule("YEARLY"), LocalDate.now(), zone) }
        val k = store.objects("home").first { it.uid == "kettle" }
        backend().use2 { b ->
            val on = b.fetch(db.taskLists().get(phone("kettle").listId)!!.href!!, listOf(phone("kettle").href!!)).single()
            b.update(on.href, app.metanotes.backend.ical.ICalEdit.rrule(on.ics, "FREQ=WEEKLY"), on.etag!!)
        }
        assertFalse(k.ics == serverIcs("home", "kettle"))
        syncOk()
        assertEquals("REPEAT", phone("kettle").conflictFields)
        assertEquals("FREQ=WEEKLY", VTodo.parse(phone("kettle").ics, zone)!!.rrule)
        repo.useMine(id)
        syncOk()
        assertEquals("FREQ=YEARLY", VTodo.parse(serverIcs("home", "kettle"), zone)!!.rrule)
    }

    private suspend fun TasksBackend.use2(f: suspend (TasksBackend) -> Unit) {
        try { f(this) } finally { (this as? AutoCloseable)?.close() }
    }

    private suspend fun runCatchingDone(uid: String) = phone(uid).done

    @Test
    fun turningTasksOffRemovesThemFromThePhoneOnly() = runTest {
        syncOk()
        repo.turnOff(accountId)
        assertTrue(db.taskLists().all(accountId).isEmpty())
        syncOk()
        assertTrue(db.tasks().all(accountId).isEmpty())
        assertTrue(store.objects("home").isNotEmpty())
    }
}
