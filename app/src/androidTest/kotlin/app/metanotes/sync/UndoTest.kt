package app.metanotes.sync

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.VTodo
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.data.Clock
import app.metanotes.data.NoteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.TaskHolds
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.Undo
import app.metanotes.data.Undoable
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskState
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.fakeserver.FakeTasksStore
import app.metanotes.pictures.AddResult
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureResult
import app.metanotes.pictures.PictureStore
import app.metanotes.pictures.UploadProgress
import app.metanotes.tasks.TaskTicks
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Undo after deleting a note or a task and after completing a task: before and after a sync, with the server
 * changing the same thing meanwhile, when the time is over, and after the app was closed. Nothing may get lost.
 */
@RunWith(AndroidJUnit4::class)
class UndoTest {
    private val zone = ZoneId.systemDefault()
    private val clock = Clock { System.currentTimeMillis() }
    private val notesServer = MemoryBackend()
    private val tasksServer = FakeTasksStore(zone).apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(FakeNotesStore { System.currentTimeMillis() }, tasksServer, ca = ca)
    private lateinit var client: OkHttpClient
    private lateinit var db: NotesDatabase
    private lateinit var files: PictureFiles
    private lateinit var scope: CoroutineScope
    private lateinit var notes: NotesRepository
    private lateinit var tasks: TasksRepository
    private lateinit var undo: Undo
    private lateinit var ticks: TaskTicks
    private lateinit var sync: NotesSync
    private var accountId = 0L
    private var shownFor = 60_000L

    @Before
    fun setUp() = runBlocking {
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
        client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        files = PictureFiles(File(context.cacheDir, "undo-test-" + UUID.randomUUID()))
        openApp()
        accountId = notes.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = FakeServer.DEFAULT_USER, apiVersion = "1.4"),
        )!!
        tasks.turnOn(accountId)
        notesServer.put(1, "# Shelf\nwood", 100, folder = "Home/Garage")
        notesServer.put(2, "Shopping", 101)
        syncOk()
        notesServer.writes.clear()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        server.close()
        files.dir.deleteRecursively()
    }

    /** Everything the app keeps in memory, new: as after its process was stopped, with the database as it was left. */
    private fun openApp() {
        val noteHolds = NoteHolds()
        val taskHolds = TaskHolds()
        val z = TimeZoneSource { zone }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        notes = NotesRepository(db, clock, holds = noteHolds)
        tasks = TasksRepository(db, clock, zone = z, holds = taskHolds)
        undo = Undo(notes, tasks, noteHolds, taskHolds, { shownFor }, scope)
        ticks = TaskTicks(tasks, undo, scope)
        val step = TasksSync(db, { CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD) }, clock, taskHolds, z)
        sync = NotesSync(db, { notesServer }, clock, { false }, noteHolds, files, UploadProgress(), step)
    }

    private suspend fun closeAndOpenApp() {
        scope.cancel()
        openApp()
        notes.finishDeletes()
        tasks.finishDeletes()
    }

    private suspend fun syncOk() {
        val r = sync.sync()
        assertFalse("sync failed: $r", r is SyncResult.Failed)
    }

    private suspend fun undoNow() = undo.undo(undo.offer.value!!)!!.join()
    private suspend fun noteId(remote: Long) = db.notes().byRemoteId(accountId, remote.toString())!!.id
    private suspend fun task(uid: String): TaskEntity = db.tasks().all(accountId).first { it.uid == uid }
    private suspend fun taskOrNull(uid: String) = db.tasks().all(accountId).firstOrNull { it.uid == uid }
    private fun there(uid: String) = tasksServer.objects("home").firstOrNull { it.uid == uid }?.let { VTodo.parse(it.ics, zone)!! }

    /** Adds a picture to a note; returns its link. */
    private suspend fun picture(note: Long): String {
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
        val link = (pictures().add(note, "image/png", false) { png.inputStream() } as AddResult.Added).link
        notes.saveContent(note, notes.note(note)!!.content + "\n![]($link)")
        return link
    }

    private fun pictures() = PictureStore(db, files, { notesServer }, clock)
    private suspend fun pictureShows(note: Long, link: String) = (pictures().get(note, link) as? PictureResult.Ready)?.file?.exists() == true

    // ---- notes ----

    @Test
    fun aNoteComesBackWithItsPictures() = runBlocking {
        val id = noteId(1)
        val sent = picture(id)
        syncOk()
        val waiting = picture(id) // not sent yet
        val before = db.notes().get(id)
        notesServer.writes.clear()

        undo.deleteNote(id)
        assertFalse(notes.summaries(accountId).first().any { it.id == id })
        syncOk()
        assertTrue("nothing is deleted there while Undo shows", notesServer.writes.none { it.startsWith("DELETE") })
        undoNow()
        assertNull(undo.offer.value)
        assertEquals(before, db.notes().get(id))
        assertTrue(pictureShows(id, sent) && pictureShows(id, waiting))
        syncOk()
        assertEquals(NoteState.SYNCED, notes.note(id)!!.state)
        assertEquals(2, notesServer.files.size)
        assertTrue(notesServer.content(1)!!.contains(waiting))
    }

    @Test
    fun whenTheTimeIsOverTheNoteGoes() = runBlocking {
        shownFor = 50
        val id = noteId(1)
        undo.deleteNote(id)
        withTimeout(5_000) { undo.offer.first { it == null } }
        delay(200)
        syncOk()
        assertNull(db.notes().get(id))
        assertNull(notesServer.content(1))
    }

    @Test
    fun afterTheAppWasClosedADeletionIsFinal() = runBlocking {
        val never = notes.createNote(accountId, "", "never sent")
        syncOk()
        val draft = notes.createNote(accountId, "", "draft")
        undo.deleteNote(draft)
        undo.deleteNote(noteId(1)) // the draft is final now
        assertNull(db.notes().get(draft))
        closeAndOpenApp()
        assertNull(undo.offer.value)
        syncOk()
        assertNull(notesServer.content(1))
        assertEquals("the others stay", setOf(noteId(2), never), notes.summaries(accountId).first().map { it.id }.toSet())
    }

    /** The screen is opened again (not the app): the start's clean-up leaves what Undo still offers. */
    @Test
    fun theStartsCleanUpLeavesWhatUndoOffers() = runBlocking {
        val draft = notes.createNote(accountId, "", "draft")
        undo.deleteNote(draft)
        notes.finishDeletes()
        undoNow()
        assertEquals("draft", notes.note(draft)!!.content)
        assertEquals(NoteState.NEW, notes.note(draft)!!.state)
    }

    @Test
    fun aNoteDeletedWhileItWasBeingSentIsNotSentTwice() = runBlocking {
        val id = notes.createNote(accountId, "", "Plan")
        notesServer.onWrite = { if (it == "POST") undo.deleteNote(id) }
        syncOk()
        notesServer.onWrite = {}
        undoNow()
        syncOk()
        syncOk()
        assertEquals(1, notesServer.writes.count { it == "POST" })
        assertEquals(1, notesServer.notes.values.count { it.content == "Plan" })
        assertEquals(NoteState.SYNCED, notes.note(id)!!.state)
    }

    @Test
    fun aNoteDeletedThereToo() = runBlocking {
        val id = noteId(1)
        undo.deleteNote(id)
        notesServer.notes.remove(1)
        syncOk()
        undoNow()
        assertEquals("# Shelf\nwood", notes.note(id)!!.content)
        syncOk()
        assertEquals("sent again as a new note", "# Shelf\nwood", notesServer.content(notes.note(id)!!.remoteId!!.toLong()))
        assertNotEquals("1", notes.note(id)!!.remoteId)
    }

    @Test
    fun aNoteChangedThereMeanwhileShowsThatVersion() = runBlocking {
        val id = noteId(1)
        undo.deleteNote(id)
        notesServer.put(1, "# Shelf\nsteel", 300, folder = "Home/Garage")
        syncOk()
        undoNow()
        syncOk()
        assertEquals("# Shelf\nsteel", notes.note(id)!!.content)
        assertEquals(NoteState.SYNCED, notes.note(id)!!.state)
    }

    @Test
    fun aFolderComesBackWithItsNotes() = runBlocking {
        notes.createFolder(accountId, "Home/Empty")
        undo.deleteFolder(accountId, "Home", deleteNotes = true)
        assertTrue(notes.folders(accountId).first().isEmpty())
        syncOk()
        undoNow()
        assertEquals(listOf("Home", "Home/Empty", "Home/Garage"), notes.folders(accountId).first())
        assertEquals("Home/Garage", notes.note(noteId(1))!!.folder)
        syncOk()
        assertTrue(notesServer.writes.isEmpty())
    }

    @Test
    fun withoutAServer() = runBlocking {
        notes.removeAccount(accountId)
        val local = notes.createLocalAccount()
        val id = notes.createNote(local, "", "Kept here")
        val link = picture(id)
        undo.deleteNote(id)
        undoNow()
        assertEquals(NoteState.SYNCED, notes.note(id)!!.state)
        assertTrue(pictureShows(id, link))
        undo.deleteNote(id)
        closeAndOpenApp()
        assertNull(db.notes().get(id))
    }

    // ---- tasks ----

    @Test
    fun aDeletedTaskComesBackWithItsSubtasks() = runBlocking {
        val before = db.tasks().all(accountId).associate { it.id to it.ics }
        undo.deleteTask(task("weekend-trip").id)
        assertEquals(5, (undo.offer.value as Undoable.TasksDeleted).ids.size)
        syncOk()
        assertNotNull(there("weekend-trip"))
        undoNow()
        syncOk()
        assertEquals(before, db.tasks().all(accountId).associate { it.id to it.ics })
        assertTrue(db.tasks().all(accountId).all { it.state == TaskState.SYNCED })
        assertNotNull(there("trip-0"))
    }

    @Test
    fun aDeletedTaskChangedOrDeletedThereMeanwhile() = runBlocking {
        undo.deleteTask(task("electricity").id)
        tasksServer.setSummary("home", "electricity.ics", "Changed there")
        syncOk()
        undoNow()
        syncOk()
        assertEquals("Changed there", task("electricity").summary)

        undo.deleteTask(task("electricity").id)
        tasksServer.delete("home", "electricity.ics", null)
        syncOk()
        undoNow()
        syncOk()
        assertEquals("made again there", "Changed there", there("electricity")!!.summary)
    }

    @Test
    fun aDeletedTaskIsFinalAfterTheAppWasClosed() = runBlocking {
        val list = db.taskLists().all(accountId).first { it.name == "Inbox" }.id
        val new = tasks.add(list, "Never sent")!!
        undo.deleteTask(new)
        closeAndOpenApp()
        assertNull(db.tasks().get(new))
        undo.deleteTask(task("electricity").id)
        closeAndOpenApp()
        syncOk()
        assertNull(there("electricity"))
        assertNull(taskOrNull("electricity"))
    }

    @Test
    fun completedThenUndoneWithAndWithoutASync() = runBlocking {
        for (syncBetween in listOf(false, true)) {
            val id = task("electricity").id
            ticks.setDone(id, true).join()
            assertTrue(task("electricity").done)
            if (syncBetween) {
                syncOk()
                assertTrue(there("electricity")!!.done)
            }
            undoNow()
            assertFalse(task("electricity").done)
            syncOk()
            val s = there("electricity")!!
            assertFalse(s.done)
            assertEquals(TaskState.SYNCED, task("electricity").state)
        }
    }

    @Test
    fun undoKeepsWhatWasChangedElsewhere() = runBlocking {
        ticks.setDone(task("electricity").id, true).join()
        syncOk()
        tasksServer.setSummary("home", "electricity.ics", "Pay it today")
        syncOk()
        undoNow()
        syncOk()
        assertEquals("Pay it today", there("electricity")!!.summary)
        assertFalse(there("electricity")!!.done)
        assertEquals("Pay it today", task("electricity").summary)
    }

    @Test
    fun undoAfterTheAppWasClosedIsGoneButTheTickStays() = runBlocking {
        ticks.setDone(task("electricity").id, true).join()
        closeAndOpenApp()
        assertNull(undo.offer.value)
        syncOk()
        assertTrue(there("electricity")!!.done)
    }

    /** Ticking a repeating task moves its dates: Undo moves them back, with its subtasks as they were. */
    @Test
    fun aRepeatingTaskGoesBackToItsDate() = runBlocking {
        val kettle = task("kettle")
        val sub = tasks.add(kettle.listId, "Buy vinegar", parentUid = "kettle")!!
        tasks.setDone(sub, true)
        tasks.edit(kettle.id) { ICalEdit.rrule(it, "FREQ=MONTHLY;COUNT=3") }
        val due = task("kettle").dueDay!!
        syncOk()
        ticks.setDone(kettle.id, true).join()
        assertEquals(LocalDate.ofEpochDay(due).plusMonths(1), (undo.offer.value as Undoable.TaskDone).tick.movedTo)
        assertFalse(db.tasks().get(sub)!!.done)
        syncOk()
        undoNow()
        syncOk()
        assertEquals(due, task("kettle").dueDay)
        assertTrue(db.tasks().get(sub)!!.done)
        assertEquals("FREQ=MONTHLY;COUNT=3", there("kettle")!!.rrule)
    }

    @Test
    fun subtasksCompletedAlongAreOpenAgain() = runBlocking {
        val trip = task("weekend-trip").id
        val open = tasks.subtasksOf(trip).filter { !it.done }.map { it.id }
        val done = tasks.subtasksOf(trip).filter { it.done }.map { it.id }
        ticks.setDone(trip, true).join()
        ticks.answer(app.metanotes.tasks.TickAnswer.ALL)!!.join()
        assertEquals(open.size + 1, (undo.offer.value as Undoable.TaskDone).tick.tasks.size)
        undoNow()
        assertTrue(open.isNotEmpty() && open.none { db.tasks().get(it)!!.done })
        assertTrue(done.all { db.tasks().get(it)!!.done })
        // Opened again by hand: nothing to undo.
        ticks.setDone(open.first(), true).join()
        ticks.setDone(open.first(), false).join()
        assertNull(undo.offer.value)
    }
}
