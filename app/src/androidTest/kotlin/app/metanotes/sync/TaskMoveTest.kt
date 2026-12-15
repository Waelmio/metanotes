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
import app.metanotes.backend.tasks.TaskDeleteResult
import app.metanotes.backend.tasks.TaskUpdateResult
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.Clock
import app.metanotes.data.DeleteHolds
import app.metanotes.data.MoveResult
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
 * Moving tasks between lists, the whole way to the fake Nextcloud: whatever goes wrong halfway, each task is in at
 * least one list on the server or on the phone, and changes made on either side are kept.
 */
@RunWith(AndroidJUnit4::class)
class TaskMoveTest {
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
    /** Run once while a request is on its way: after the server did it, before the phone hears. */
    private var duringCreate: (suspend () -> Unit)? = null
    private var duringUpdate: (suspend () -> Unit)? = null
    private var duringDelete: (suspend () -> Unit)? = null
    /** What the server was asked, in order. */
    private val asked = mutableListOf<String>()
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
        sync = NotesSync(db, { notes }, clock, { false }, DeleteHolds { false }, PictureFiles(File(context.cacheDir, "moves-test-pictures")), UploadProgress(), tasksSync)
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
                asked += "create ${list.trimEnd('/').substringAfterLast('/')}/$fileName"
                duringCreate?.let { duringCreate = null; it() }
                if (loseCreate) {
                    loseCreate = false
                    throw BackendException.Unreachable(IOException("answer lost"))
                }
                return r
            }

            override suspend fun update(href: String, ics: String, ifMatch: String): TaskUpdateResult {
                val r = real.update(href, ics, ifMatch)
                duringUpdate?.let { duringUpdate = null; it() }
                return r
            }

            override suspend fun delete(href: String, ifMatch: String?): TaskDeleteResult {
                assertNotNull("a delete without If-Match: $href", ifMatch)
                val r = real.delete(href, ifMatch)
                asked += "delete ${href.substringAfter("/alex/")}"
                duringDelete?.let { duringDelete = null; it() }
                return r
            }

            override fun close() = real.close()
        }
    }

    private suspend fun syncOk(): SyncResult = sync.sync().also { assertFalse("sync failed: $it", it is SyncResult.Failed) }
    private suspend fun phone(uid: String): TaskEntity = db.tasks().all(accountId).first { it.uid == uid && it.state != TaskState.DELETED }
    private suspend fun phoneOrNull(uid: String): TaskEntity? = db.tasks().all(accountId).firstOrNull { it.uid == uid && it.state != TaskState.DELETED }
    private fun serverIcs(list: String, uid: String) = store.objects(list).first { it.uid == uid }.ics
    private fun serverSummary(list: String, uid: String) = VTodo.parse(serverIcs(list, uid), zone)!!.summary
    private fun lf(s: String) = s.replace("\r\n", "\n")
    private suspend fun issues() = db.issues().all(accountId)

    private suspend fun listId(name: String) = db.taskLists().all(accountId).first { it.name == name }.id
    private fun uids(list: String) = store.objects(list).map { it.uid }
    private suspend fun hidden() = db.tasks().all(accountId).filter { it.state == TaskState.DELETED }
    private fun fields(ics: String) = lf(ics).split("\n").filterNot { l -> listOf("LAST-MODIFIED", "DTSTAMP", "SEQUENCE").any { l.startsWith(it) } }

    @Test
    fun aTaskMovesWithItsSubtasksAndEveryField() = runTest {
        syncOk()
        val before = serverIcs("home", "bike-brake")
        val id = phone("bike-brake").id
        assertEquals(MoveResult.Moved(4), repo.move(id, listId("Work")))
        // At once on the phone, the same task (its page stays open).
        assertEquals(listId("Work"), db.tasks().get(id)!!.listId)
        assertEquals(3, repo.subtasksOf(id).size)
        assertEquals(4, db.tasks().unsentCount(accountId))
        syncOk()
        for (uid in listOf("bike-brake", "brake-pads", "brake-video", "brake-cable")) {
            assertTrue(uid, uid in uids("work"))
            assertFalse(uid, uid in uids("home"))
            assertEquals(TaskState.SYNCED, phone(uid).state)
            // Made in the new list before it was removed from the old one.
            assertTrue(asked.indexOf("create work/$uid.ics") in 0 until asked.indexOf("delete home/$uid.ics"))
        }
        assertEquals(fields(before), fields(serverIcs("work", "bike-brake")))
        assertEquals("bike-brake", phone("brake-video").parentUid)
        assertTrue(hidden().isEmpty())
        assertTrue(issues().isEmpty())
        assertEquals(SyncResult.NothingNew, syncOk())
    }

    @Test
    fun aSubtaskMovedAloneBecomesATaskOfItsOwn() = runTest {
        syncOk()
        assertEquals(MoveResult.Moved(1), repo.move(phone("trip-1").id, listId("Inbox")))
        syncOk()
        assertNull(phone("trip-1").parentUid)
        assertNull(VTodo.parse(serverIcs("inbox", "trip-1"), zone)!!.parentUid)
        assertTrue("weekend-trip" in uids("home"))
        // Back before anything was sent: the same copy, under its parent again, and nothing deleted.
        val id = phone("trip-2").id
        repo.move(id, listId("Inbox"))
        repo.move(id, listId("Home"))
        assertEquals("weekend-trip", phone("trip-2").parentUid)
        assertTrue(hidden().isEmpty())
        asked.clear()
        syncOk()
        assertEquals(emptyList<String>(), asked)
        assertTrue("trip-2" in uids("home"))
        assertEquals("weekend-trip", VTodo.parse(serverIcs("home", "trip-2"), zone)!!.parentUid)
    }

    @Test
    fun aLostAnswerNeitherLosesNorDoubles() = runTest {
        syncOk()
        repo.move(phone("electricity").id, listId("Work"))
        loseCreate = true
        assertTrue(sync.sync() is SyncResult.Failed)
        // The phone doesn't know the copy arrived: the old one must still be there.
        assertTrue("electricity" in uids("home"))
        repo.edit(phone("electricity").id) { ICalEdit.priority(it, 1) }
        syncOk()
        assertFalse("electricity" in uids("home"))
        assertEquals(1, uids("work").count { it == "electricity" })
        assertEquals(1, VTodo.parse(serverIcs("work", "electricity"), zone)!!.priority)
        assertEquals(1, db.tasks().all(accountId).count { it.uid == "electricity" })
        assertTrue(issues().isEmpty())
    }

    @Test
    fun theOldCopyChangedOnTheServerStaysToo() = runTest {
        syncOk()
        repo.move(phone("electricity").id, listId("Work"))
        store.setSummary("home", "electricity.ics", "Changed there")
        syncOk()
        assertEquals("Changed there", serverSummary("home", "electricity"))
        assertEquals("Pay the electricity bill", serverSummary("work", "electricity"))
        val both = db.tasks().all(accountId).filter { it.uid == "electricity" }
        assertEquals(setOf("Changed there", "Pay the electricity bill"), both.map { it.summary }.toSet())
        assertTrue(both.all { it.state == TaskState.SYNCED && it.movedToId == null })
        assertEquals(SyncIssueKind.NOT_DELETED, issues().single().kind)
        // The two can't be put into one list, where one would replace the other.
        assertEquals(MoveResult.AlreadyThere, repo.move(both.first { it.listId == listId("Work") }.id, listId("Home")))
    }

    @Test
    fun aListThatRefusesSendsTheTaskBack() = runTest {
        syncOk()
        val work = listId("Work")
        repo.move(phone("weekend-trip").id, work)
        repo.edit(phone("weekend-trip").id) { ICalEdit.priority(it, 1) }
        store.setReadOnly("work", true)
        syncOk()
        val t = phone("weekend-trip")
        assertEquals(listId("Home"), t.listId)
        assertEquals(1, t.priority)
        assertEquals(4, repo.subtasksOf(t.id).size)
        syncOk()
        assertEquals(1, VTodo.parse(serverIcs("home", "weekend-trip"), zone)!!.priority)
        assertTrue((0..3).all { "trip-$it" in uids("home") })
        assertFalse("weekend-trip" in uids("work"))
        assertTrue(hidden().isEmpty())
        assertTrue(issues().all { it.kind == SyncIssueKind.REFUSED })
        // Read-only lists are refused at once when the phone knows.
        assertEquals(MoveResult.NotPossible, repo.move(t.id, work))
        assertEquals(MoveResult.NotPossible, repo.move(phone("club-chairs").id, listId("Home")))
    }

    @Test
    fun theNewListRemovedOnTheServerSendsTheTaskBack() = runTest {
        syncOk()
        repo.move(phone("electricity").id, listId("Work"))
        store.removeList("work")
        syncOk()
        assertEquals(listId("Home"), phone("electricity").listId)
        assertTrue("electricity" in uids("home"))
        assertTrue(hidden().isEmpty())
    }

    @Test
    fun movedOnWhileTheCopyIsBeingSent() = runTest {
        syncOk()
        val id = phone("electricity").id
        repo.move(id, listId("Work"))
        val groceries = listId("Groceries")
        duringCreate = { assertEquals(MoveResult.Moved(1), repo.move(id, groceries)) }
        syncOk(); syncOk()
        assertFalse("electricity" in uids("home"))
        assertFalse("electricity" in uids("work"))
        assertTrue("electricity" in uids("groceries"))
        assertEquals(1, db.tasks().all(accountId).count { it.uid == "electricity" })
        assertTrue(issues().isEmpty())
    }

    @Test
    fun movedWhileAChangeIsBeingSent() = runTest {
        syncOk()
        val id = phone("electricity").id
        repo.edit(id) { ICalEdit.summary(it, "New title") }
        val work = listId("Work")
        duringUpdate = { repo.move(id, work) }
        syncOk(); syncOk()
        assertFalse("electricity" in uids("home"))
        assertEquals("New title", serverSummary("work", "electricity"))
        assertEquals(1, db.tasks().all(accountId).count { it.uid == "electricity" })
        assertTrue(issues().isEmpty())
    }

    @Test
    fun movedBackWhileTheOldCopyIsBeingRemoved() = runTest {
        syncOk()
        val id = phone("electricity").id
        repo.move(id, listId("Work"))
        val home = listId("Home")
        duringDelete = { assertEquals(MoveResult.Moved(1), repo.move(id, home)) }
        syncOk(); syncOk()
        assertTrue("electricity" in uids("home"))
        assertFalse("electricity" in uids("work"))
        assertEquals(TaskState.SYNCED, db.tasks().get(id)!!.state)
        assertEquals(home, db.tasks().get(id)!!.listId)
        assertEquals(1, db.tasks().all(accountId).count { it.uid == "electricity" })
    }

    @Test
    fun toAndFromAListOnThisPhone() = runTest {
        syncOk()
        val local = db.taskLists().insert(app.metanotes.data.db.TaskListEntity(accountId = accountId, name = "Only here"))
        val id = phone("bike-brake").id
        repo.move(id, local)
        assertEquals(TaskState.SYNCED, db.tasks().get(id)!!.state)
        syncOk()
        assertFalse("bike-brake" in uids("home"))
        assertEquals(local, db.tasks().get(id)!!.listId)
        assertEquals(3, repo.subtasksOf(id).size)
        repo.move(id, listId("Groceries"))
        syncOk()
        assertTrue(listOf("bike-brake", "brake-pads", "brake-video", "brake-cable").all { it in uids("groceries") })
        assertTrue(db.tasks().inList(local).isEmpty())
    }

    @Test
    fun deletedAfterTheMoveIsGoneFromBoth() = runTest {
        syncOk()
        val id = phone("electricity").id
        repo.move(id, listId("Work"))
        val ids = repo.delete(id)
        held += ids
        syncOk()
        assertTrue("electricity" in uids("home")) // "Undo" is still offered
        repo.undoDelete(ids)
        assertEquals(listId("Work"), phone("electricity").listId)
        repo.delete(id)
        held.clear()
        repo.finishDelete(ids)
        syncOk()
        assertFalse("electricity" in uids("home"))
        assertFalse("electricity" in uids("work"))
        assertNull(phoneOrNull("electricity"))
    }

    @Test
    fun aTaskWithTwoVersionsIsDecidedFirst() = runTest {
        syncOk()
        repo.edit(phone("electricity").id) { ICalEdit.summary(it, "Phone title") }
        store.setSummary("home", "electricity.ics", "Server title")
        syncOk()
        assertEquals(MoveResult.InConflict, repo.move(phone("electricity").id, listId("Work")))
        assertEquals(listId("Home"), phone("electricity").listId)
    }
}
