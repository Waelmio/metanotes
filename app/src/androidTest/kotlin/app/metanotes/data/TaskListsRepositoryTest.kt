package app.metanotes.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.backend.tasks.TasksBackend
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskState
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.fakeserver.FakeTasksStore
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.UploadProgress
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncResult
import app.metanotes.sync.TaskListLock
import app.metanotes.sync.TasksSync
import java.io.File
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.flow.first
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

/** Manage lists against the fake Nextcloud (inside the test, over HTTPS): changes go to the server first (choice 2). */
@RunWith(AndroidJUnit4::class)
class TaskListsRepositoryTest {
    private val zone = ZoneId.systemDefault()
    private val store = FakeTasksStore(zone).apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(FakeNotesStore { System.currentTimeMillis() }, store, ca = ca)
    private val clock = Clock { System.currentTimeMillis() }
    private lateinit var client: OkHttpClient
    private lateinit var db: NotesDatabase
    private lateinit var tasks: TasksRepository
    private lateinit var lists: TaskListsRepository
    private lateinit var sync: NotesSync
    private var accountId = 0L
    private var offline = false
    private var refuseOrder = false

    @Before
    fun setUp() = runTest {
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
        client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        tasks = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        val lock = TaskListLock()
        lists = TaskListsRepository(db, { backend() }, lock)
        val notes = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        val tasksSync = TasksSync(db, { backend() }, clock, { false }, TimeZoneSource { zone }, lock)
        sync = NotesSync(db, { notes }, clock, { false }, DeleteHolds { false }, PictureFiles(File(context.cacheDir, "lists-test-pictures")), UploadProgress(), tasksSync)
        accountId = NotesRepository(db, clock).createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = FakeServer.DEFAULT_USER),
        )!!
        tasks.turnOn(accountId)
    }

    @After
    fun tearDown() {
        db.close()
        server.close()
    }

    private fun backend(): TasksBackend {
        if (offline) throw BackendException.Unreachable(IOException("offline"))
        val b = CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        if (!refuseOrder) return b
        return object : TasksBackend by b {
            override suspend fun updateList(href: String, name: String?, color: String?, order: Int?) = throw BackendException.NotWritable()
        }
    }

    private suspend fun syncOk() = sync.sync().also { assertFalse("sync failed: $it", it is SyncResult.Failed) }
    private suspend fun list(name: String): TaskListEntity = db.taskLists().all(accountId).single { it.name == name }

    /** Hidden on this phone only: out of the badge and search, still synced, and no sync or change brings it back. */
    @Test
    fun aHiddenListStaysHiddenAndSyncs() = runTest {
        syncOk()
        val today = java.time.LocalDate.now()
        val home = list("Home")
        val id = tasks.add(home.id, "Zebra crossing", app.metanotes.backend.ical.TaskTime.Day(today))!!
        syncOk()
        val due = tasks.dueCount(accountId, today).first()
        val inHome = tasks.rows(accountId).first().count { it.listId == home.id && !it.done && it.dueDay != null && it.dueDay!! <= today.toEpochDay() }
        val before = store.list("home")
        lists.setHidden(home, true)
        assertTrue(inHome > 0)
        assertEquals(due - inHome, tasks.dueCount(accountId, today).first())
        assertTrue(tasks.search(accountId, "zebra*").first().isEmpty())
        assertEquals("nothing is sent", before, store.list("home"))
        // Its changes still go out, and come in.
        tasks.edit(id) { app.metanotes.backend.ical.ICalEdit.summary(it, "Zebra crossing 2") }
        syncOk()
        assertEquals(app.metanotes.data.db.TaskState.SYNCED, tasks.task(id)!!.state)
        // New name, colour and order, made with a row read before it was hidden: it stays hidden.
        assertEquals(ListChange.Done, lists.rename(home, "House"))
        assertEquals(ListChange.Done, lists.recolor(home, "#2E7D32"))
        lists.reorder(accountId, db.taskLists().all(accountId).map { it.id }.reversed())
        syncOk()
        db.taskLists().update(home.copy(name = "House"))
        assertTrue(list("House").hidden)
        lists.setHidden(home, false)
        assertEquals(1, tasks.search(accountId, "zebra*").first().size)
        assertEquals(due, tasks.dueCount(accountId, today).first())
    }

    /** Removed on the server with unsent tasks: they exist only here now, so the list shows again. */
    @Test
    fun aHiddenListKeptFromTheServerShowsAgain() = runTest {
        syncOk()
        val home = list("Home")
        lists.setHidden(home, true)
        // Changed on the server while hidden: its reminders before now still count as missed.
        val bill = tasks.rows(accountId).first().first { it.listId == home.id && it.hasAlarms && !it.done }.id
        val handled = tasks.task(bill)!!.alarmsHandledUntil
        val b = backend()
        val on = b.fetch(home.href!!, listOf(tasks.task(bill)!!.href!!)).single()
        b.update(on.href, app.metanotes.backend.ical.ICalEdit.summary(on.ics, "Changed on the web"), on.etag!!)
        syncOk()
        assertEquals("Changed on the web", tasks.task(bill)!!.summary)
        assertEquals(handled, tasks.task(bill)!!.alarmsHandledUntil)
        tasks.add(home.id, "Only here")
        b.deleteList(home.href!!)
        (b as? AutoCloseable)?.close()
        syncOk()
        val kept = db.taskLists().get(home.id)!!
        assertEquals("Home", kept.keptFrom)
        assertFalse(kept.hidden)
        assertTrue("what it missed rings", kept.ringMissed)
    }

    @Test
    fun aNewListIsMadeOnTheServerAndStaysAfterSync() = runTest {
        syncOk()
        val last = db.taskLists().all(accountId).mapNotNull { it.serverOrder }.max()
        assertEquals(ListChange.Done, lists.create(accountId, "Garden & bikes", "#2E7D32"))
        val made = list("Garden & bikes")
        assertEquals("/remote.php/dav/calendars/alex/garden-bikes/", made.href)
        assertEquals("#2E7D32", made.color)
        // After the lists already there.
        assertEquals(last + 1, made.serverOrder)
        val onServer = store.list("garden-bikes")!!
        assertEquals("Garden & bikes", onServer.name)
        assertEquals(setOf("VTODO"), onServer.components)
        // The next sync finds it on the server and keeps the same row, now with its sync token.
        syncOk()
        val after = list("Garden & bikes")
        assertEquals(made.id, after.id)
        assertNotNull(after.syncToken)
        // A task added in it goes to the server.
        tasks.add(made.id, "Oil the chain")
        syncOk()
        assertEquals(listOf("Oil the chain"), store.objects("garden-bikes").map { app.metanotes.fakeserver.FakeIcs.value(it.ics, "SUMMARY") })
    }

    @Test
    fun renameRecolourReorderAndDelete() = runTest {
        syncOk()
        val work = list("Work")
        assertEquals(ListChange.Done, lists.rename(work, "Job"))
        assertEquals("Job", store.list("work")!!.name)
        assertEquals(ListChange.Done, lists.recolor(list("Job"), "#D81B60"))
        assertEquals("#D81B60", store.list("work")!!.color)
        assertEquals("#D81B60", list("Job").color)
        // Job first: every list whose place changed gets it on the server.
        val ids = db.taskLists().all(accountId).sortedBy { it.serverOrder }.map { it.id }.toMutableList()
        ids.remove(work.id)
        ids.add(0, work.id)
        lists.reorder(accountId, ids)
        assertEquals("on the phone at once", 0, list("Job").serverOrder)
        syncOk()
        assertEquals("on the server with the next sync", 0, store.list("work")!!.order)
        assertEquals(listOf("Job"), db.taskLists().all(accountId).filter { it.serverOrder == 0 }.map { it.name })
        // Delete: the calendar goes to the server's trash, and the list and its tasks leave the phone.
        val job = list("Job")
        val inIt = db.tasks().all(accountId).count { it.listId == job.id }
        assertTrue(inIt > 0)
        assertEquals(ListChange.Done, lists.delete(job))
        assertNull(store.list("work"))
        assertEquals("Job", store.trash.single().name)
        assertTrue(db.taskLists().all(accountId).none { it.id == job.id })
        assertEquals(0, db.tasks().all(accountId).count { it.listId == job.id })
        syncOk()
        assertTrue(db.taskLists().all(accountId).none { it.name == "Job" })
    }

    @Test
    fun offlineNothingChanges() = runTest {
        syncOk()
        offline = true
        val home = list("Home")
        assertEquals(ListChange.Offline, lists.create(accountId, "Later", null))
        assertEquals(ListChange.Offline, lists.rename(home, "House"))
        assertEquals(ListChange.Offline, lists.delete(home))
        assertEquals("Home", list("Home").name)
        assertEquals("Home", store.list("home")!!.name)
        assertTrue(db.taskLists().all(accountId).none { it.name == "Later" })
        assertNull(store.list("later"))
        assertNull(lists.eventOnlyCalendars())
        offline = false
        assertEquals(1, lists.eventOnlyCalendars())
    }

    @Test
    fun aSharedListIsTheOwnersToChange() = runTest {
        syncOk()
        val club = list("Club (shared, read-only)")
        assertEquals("Sam", club.sharedBy)
        assertNull(list("Home").sharedBy)
        assertEquals(ListChange.Refused, lists.rename(club, "Mine"))
        assertEquals(ListChange.Refused, lists.delete(club))
        assertEquals("Club (shared, read-only)", store.list("shared")!!.name)
        // Even when the app is asked anyway, the server refuses.
        assertEquals(ListChange.Refused, lists.rename(club.copy(sharedBy = null), "Mine"))
        assertEquals("Club (shared, read-only)", list("Club (shared, read-only)").name)
    }

    private suspend fun names() = app.metanotes.ui.tasks.TaskViews.sortLists(db.taskLists().all(accountId)).map { it.name }

    @Test
    fun theOrderIsKeptOfflineAndSentLater() = runTest {
        syncOk()
        val before = names()
        val wanted = before.reversed()
        val byName = db.taskLists().all(accountId).associateBy { it.name }
        offline = true
        lists.reorder(accountId, wanted.map { byName[it]!!.id })
        assertEquals(wanted, names())
        offline = false
        // Meanwhile the order also changed on the server: the one chosen here wins, once.
        val work = byName["Work"]!!
        store.updateList("work", null, null, 77)
        syncOk()
        assertEquals(wanted, names())
        assertEquals(wanted.indexOf("Work"), store.list("work")!!.order)
        assertFalse(db.taskLists().get(work.id)!!.orderWaiting)
        // From then on the server's order counts again.
        store.updateList("work", null, null, 99)
        syncOk()
        assertEquals("Work", names().last())
    }

    @Test
    fun aListTheServerDoesNotLetMoveStaysWhereItWasPutHere() = runTest {
        syncOk()
        refuseOrder = true
        val club = list("Club (shared, read-only)")
        lists.reorder(accountId, listOf(club.id) + db.taskLists().all(accountId).map { it.id }.filter { it != club.id })
        syncOk()
        syncOk()
        assertEquals(club.name, names().first())
        assertTrue(list(club.name).orderWaiting)
        // Nextcloud does let a shared list be placed.
        refuseOrder = false
        syncOk()
        assertEquals(0, store.list("shared")!!.order)
    }

    @Test
    fun deletingSaysWhatWasNotSent() = runTest {
        syncOk()
        val home = list("Home")
        assertEquals(0, lists.unsentIn(home.id))
        tasks.add(home.id, "Not sent yet")
        assertEquals(1, lists.unsentIn(home.id))
        val counts = lists.counts(accountId).first().single { it.listId == home.id }
        assertEquals(db.tasks().all(accountId).count { it.listId == home.id && it.state != TaskState.DELETED && !it.done }, counts.open)
    }

    @Test
    fun listsOnThisPhoneOnly() = runTest {
        db.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        tasks = TasksRepository(db, clock, zone = TimeZoneSource { zone })
        offline = true // no server is ever asked
        lists = TaskListsRepository(db, { backend() }, TaskListLock())
        accountId = NotesRepository(db, clock).createLocalAccount()
        tasks.turnOn(accountId)
        assertEquals(ListChange.Done, lists.create(accountId, "Shopping", "#F9A825"))
        val shopping = list("Shopping")
        assertNull(shopping.href)
        assertEquals(ListChange.Done, lists.rename(shopping, "Shops"))
        assertEquals(ListChange.Done, lists.recolor(list("Shops"), "#00897B"))
        assertEquals("#00897B", list("Shops").color)
        lists.reorder(accountId, listOf(shopping.id, list("Inbox").id))
        assertFalse(list("Shops").orderWaiting)
        assertEquals(0, list("Shops").serverOrder)
        assertEquals(1, list("Inbox").serverOrder)
        tasks.add(shopping.id, "Bread")
        assertEquals(ListChange.Done, lists.delete(list("Shops")))
        assertEquals(listOf("Inbox"), db.taskLists().all(accountId).map { it.name })
        assertTrue(db.tasks().all(accountId).isEmpty())
    }
}
