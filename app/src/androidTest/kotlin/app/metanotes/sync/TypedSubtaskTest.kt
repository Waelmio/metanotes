package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.ical.VTodo
import app.metanotes.backend.tasks.CalDavTasks
import app.metanotes.data.Clock
import app.metanotes.data.NoteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.TaskHolds
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskState
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import app.metanotes.fakeserver.FakeTasksStore
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.UploadProgress
import java.io.File
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Add a subtask" makes the subtask at the first letter and follows the line as it is typed; emptied, the subtask
 * goes again: never sent when it was not, deleted on the server when it was.
 */
@RunWith(AndroidJUnit4::class)
class TypedSubtaskTest {
    private val zone = ZoneId.systemDefault()
    private val clock = Clock { System.currentTimeMillis() }
    private val tasksServer = FakeTasksStore(zone).apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(FakeNotesStore { System.currentTimeMillis() }, tasksServer, ca = ca)
    private lateinit var client: OkHttpClient
    private lateinit var db: NotesDatabase
    private lateinit var files: PictureFiles
    private lateinit var scope: CoroutineScope
    private lateinit var tasks: TasksRepository
    private lateinit var sync: NotesSync
    private var accountId = 0L

    @Before
    fun setUp() = runBlocking {
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
        client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        files = PictureFiles(File(context.cacheDir, "typed-test-" + UUID.randomUUID()))
        val taskHolds = TaskHolds()
        val z = TimeZoneSource { zone }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val notes = NotesRepository(db, clock, holds = NoteHolds())
        tasks = TasksRepository(db, clock, zone = z, holds = taskHolds)
        val step = TasksSync(db, { CalDavTasks(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD) }, clock, taskHolds, z)
        sync = NotesSync(db, { MemoryBackend() }, clock, { false }, NoteHolds(), files, UploadProgress(), step)
        accountId = notes.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = FakeServer.DEFAULT_USER, apiVersion = "1.4"),
        )!!
        tasks.turnOn(accountId)
        syncOk()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        server.close()
        files.dir.deleteRecursively()
    }

    private suspend fun syncOk() {
        val r = sync.sync()
        assertFalse("sync failed: $r", r is SyncResult.Failed)
    }

    private suspend fun list(name: String) = db.taskLists().all(accountId).first { it.name.startsWith(name) }
    private suspend fun task(uid: String): TaskEntity? = db.tasks().all(accountId).firstOrNull { it.uid == uid }
    private fun there(uid: String) = tasksServer.objects("home").firstOrNull { it.uid == uid }?.let { VTodo.parse(it.ics, zone)!! }

    /** Waits for what the typing does in the background. */
    private suspend fun until(what: String, ok: suspend () -> Boolean) = withTimeout(5_000) {
        while (!ok()) delay(20)
    }.also { assertTrue(what, ok()) }

    @Test
    fun theSubtaskIsMadeAtTheFirstLetterAndSentAsTyped() = runBlocking {
        val t = tasks.typedSubtasks(scope, list("Home").id, "weekend-trip")
        t.type("B")
        val uid = t.key.value!!
        until("made at the first letter") { task(uid)?.summary == "B" }
        assertEquals("weekend-trip", task(uid)!!.parentUid)
        t.type("Bo")
        t.type("Book the ferry")
        until("renamed as typed") { task(uid)?.summary == "Book the ferry" }
        t.next()
        syncOk()
        assertEquals("Book the ferry", there(uid)!!.summary)
        assertEquals(TaskState.SYNCED, task(uid)!!.state)
    }

    @Test
    fun emptiedBeforeASyncItIsNeverSent() = runBlocking {
        val t = tasks.typedSubtasks(scope, list("Home").id, "weekend-trip")
        t.type("x")
        val uid = t.key.value!!
        until("made") { task(uid) != null }
        t.type("")
        assertNull(t.key.value)
        until("gone from the phone") { task(uid) == null }
        syncOk()
        assertNull(there(uid))
    }

    @Test
    fun emptiedAfterASyncItIsDeletedThere() = runBlocking {
        val t = tasks.typedSubtasks(scope, list("Home").id, "weekend-trip")
        t.type("Pack snacks")
        val uid = t.key.value!!
        until("made") { task(uid) != null }
        syncOk()
        assertEquals("Pack snacks", there(uid)!!.summary)
        t.type("")
        until("deleted") { task(uid)?.state == TaskState.DELETED }
        syncOk()
        assertNull(there(uid))
        assertNull(task(uid))
    }

    @Test
    fun nothingIsMadeInAReadOnlyList() = runBlocking {
        val shared = list("Club")
        assertFalse(shared.writable)
        val t = tasks.typedSubtasks(scope, shared.id, "club-chairs")
        t.type("Chairs")
        val uid = t.key.value!!
        delay(300)
        assertNull(task(uid))
        t.type("")
        delay(100)
        assertNull(task(uid))
    }
}
