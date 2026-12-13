package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.ListRequest
import app.metanotes.backend.NextcloudNotesApi
import app.metanotes.backend.NotesBackend
import app.metanotes.data.Clock
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NotesDatabase
import app.metanotes.fakeserver.FakeNotesStore
import app.metanotes.fakeserver.FakeServer
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole way on the phone: the fake Nextcloud (running inside the test, over HTTPS), the Nextcloud reader,
 * the sync and the database. Includes the chunk-resume check: a sync cut off after its first piece carries on
 * from there.
 */
@RunWith(AndroidJUnit4::class)
class FakeServerSyncTest {
    private var now = 1_000L
    private val store = FakeNotesStore { now }.apply { seed(); addMany(20) }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(store, ca = ca)
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var api: NotesBackend
    private var cutOnCall = 0
    private var calls = 0

    @Before
    fun setUp() = runTest {
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        val real = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        // The real reader, with a switch to lose the network on one call.
        api = object : NotesBackend by real {
            override suspend fun listNotes(request: ListRequest) = real.listNotes(request).also {
                if (++calls == cutOnCall) throw BackendException.Unreachable(IOException("network lost"))
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = NotesRepository(db, Clock { System.currentTimeMillis() })
        repo.createServerAccount(AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@fake", serverUrl = server.apiUrl, userName = "alex"))
    }

    @After
    fun tearDown() {
        db.close()
        server.close()
    }

    private suspend fun phoneNotes(): Map<String, String> {
        val acc = db.accounts().current()!!.id
        return db.notes().remoteRefs(acc).associate { it.remoteId to repo.note(it.id)!!.content }
    }

    private fun serverNotes() = store.all().filter { !it.error }.associate { it.id.toString() to it.content }

    @Test
    fun cutOffSyncCarriesOnAndEndsLikeTheServer() = runTest {
        val sync = NotesSync(db, { api }, Clock { System.currentTimeMillis() }, { false })
        cutOnCall = 2 // the second piece is lost on the way
        val cut = sync.sync(chunkSize = 10)
        assertEquals(SyncResult.Failed(SyncFailure.OFFLINE, "network lost"), cut)
        assertEquals(10, phoneNotes().size) // the first piece is kept
        val cursor = db.accounts().current()!!.chunkCursor
        assertTrue(cursor != null)

        cutOnCall = 0
        assertTrue(sync.sync(chunkSize = 10) is SyncResult.Done)
        assertEquals(store.all().size, phoneNotes().size)
        val phone = phoneNotes()
        for ((id, text) in serverNotes()) assertEquals(text, phone[id])

        // Changes on the server: the phone follows; then nothing new.
        now = 2_000
        store.change(2) { it.copy(content = "Shopping list\n\n- [x] Bread\n") }
        store.delete(3)
        assertTrue(sync.sync(chunkSize = 10) is SyncResult.Done)
        assertEquals("Shopping list\n\n- [x] Bread\n", phoneNotes()["2"])
        assertTrue("3" !in phoneNotes())
        assertTrue(sync.sync(chunkSize = 100) is SyncResult.Done) // notes from second 2000 come once more in full
        assertEquals(SyncResult.NothingNew, sync.sync(chunkSize = 100))
    }

    /** Sending over real HTTPS: a new note, an edit, a conflict with both versions kept, a deletion. */
    @Test
    fun sendingAndConflictsAgainstTheFakeServer() = runTest {
        val sync = NotesSync(db, { api }, Clock { System.currentTimeMillis() }, { false })
        sync.sync()
        val acc = db.accounts().current()!!.id
        fun localId(remoteId: Long) = kotlinx.coroutines.runBlocking { db.notes().byRemoteId(acc, remoteId.toString())!!.id }

        // New note and an edit.
        val made = repo.createNote(acc, "Ideas", "Idea from the phone\n\nwith ümlauts and 😀")
        repo.saveContent(localId(2), "Shopping list\n\n- [x] Bread\n- [ ] Coffee beans\n")
        now = 2_000
        assertTrue(sync.sync() is SyncResult.Done)
        val remote = repo.note(made)!!.remoteId!!.toLong()
        assertEquals("Idea from the phone\n\nwith ümlauts and 😀", store.get(remote)!!.content)
        assertEquals("Ideas", store.get(remote)!!.category)
        assertEquals("Shopping list\n\n- [x] Bread\n- [ ] Coffee beans\n", store.get(2)!!.content)

        // Both sides change note 1: both versions kept.
        repo.saveContent(localId(1), "# Welcome\n\nEdited on the phone.\n")
        now = 3_000
        store.change(1) { it.copy(content = "# Welcome\n\nEdited on the server.\n") }
        assertTrue(sync.sync() is SyncResult.Done)
        assertEquals("# Welcome\n\nEdited on the server.\n", repo.note(localId(1))!!.content)
        assertEquals("# Welcome\n\nEdited on the server.\n", store.get(1)!!.content)
        val copy = db.notes().observeConflictCopies(localId(1)).first().single()
        assertEquals("# Welcome\n\nEdited on the phone.\n", repo.note(copy)!!.content)

        // A deletion.
        repo.delete(localId(4))
        assertTrue(sync.sync() is SyncResult.Done)
        assertEquals(null, store.get(4))
        assertTrue(store.recentRequests().any { it.contains("DELETE notes/4") })
    }
}
