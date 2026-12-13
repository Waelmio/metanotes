package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.data.Clock
import app.metanotes.data.ConflictChoice
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.editor.core.LineDiff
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
 * Step 5: the four answers of the conflict screen. Each test starts from a real conflict (the phone and the
 * in-memory server both changed note 1), then checks the texts after the choice, what is sent (once), and
 * that no version is lost unless the choice replaced it — and even then it stays in "Conflict copies".
 */
@RunWith(AndroidJUnit4::class)
class ConflictChoiceTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var sync: NotesSync
    private val server = MemoryBackend()
    private var time = 9_000_000L
    private val clock = Clock { time++ }
    private var accountId = 0L
    private var noteId = 0L
    private var copyId = 0L

    private val phoneText = "Groceries\n- [ ] Oat milk\n- [ ] Coffee beans\n- [x] Rice\r\n😀"
    private val serverText = "Groceries\n- [ ] Oat milk\n- [ ] Eggs (6)\n- [x] Rice\r\n😀"

    @Before
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = NotesRepository(db, clock)
        sync = NotesSync(db, { server }, clock, { false })
        accountId = repo.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@test", serverUrl = "https://test", userName = "alex"),
        )!!
        server.put(1, "Groceries\n- [ ] Oat milk\n- [x] Rice\r\n😀", 100)
        sync.sync()
        noteId = db.notes().byRemoteId(accountId, "1")!!.id
        repo.saveContent(noteId, phoneText)
        server.put(1, serverText, 200)
        sync.sync()
        copyId = db.notes().observeConflictCopies(noteId).first().single()
        server.writes.clear()
        server.sentChanges.clear()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun note(id: Long): NoteEntity = repo.note(id)!!
    private suspend fun openConflicts() = repo.openConflicts(noteId).first()

    @Test
    fun theConflictIsOpenWithTheServersTimeOnTheNote() = runTest {
        assertEquals(serverText, note(noteId).content)
        assertEquals(phoneText, note(copyId).content)
        assertEquals(200_000L, note(noteId).modified) // the server's time, for "changed on the server (…)"
        assertTrue(note(copyId).modified >= 9_000_000L) // the phone's time of the edit
        assertEquals(listOf(copyId), openConflicts())
        assertEquals(SyncIssueKind.TWO_VERSIONS, db.issues().all(accountId).single().kind)
    }

    @Test
    fun useServerKeepsTheTextsAndSendsNothing() = runTest {
        assertEquals(noteId, repo.resolveConflict(copyId, ConflictChoice.USE_SERVER))
        assertEquals(serverText, note(noteId).content)
        assertEquals(NoteState.SYNCED, note(noteId).state)
        // The phone's version is still there, now settled.
        assertEquals(phoneText, note(copyId).content)
        assertEquals(NoteState.CONFLICT_COPY, note(copyId).state)
        assertTrue(openConflicts().isEmpty())
        assertTrue(db.issues().all(accountId).isEmpty())
        sync.sync()
        assertTrue(server.writes.isEmpty())
        assertEquals(serverText, server.content(1))
    }

    @Test
    fun usePhoneSendsThePhonesTextOnceAndKeepsTheServersAsTheCopy() = runTest {
        val etag = note(noteId).etag
        assertEquals(noteId, repo.resolveConflict(copyId, ConflictChoice.USE_PHONE))
        assertEquals(phoneText, note(noteId).content)
        assertEquals(NoteState.DIRTY, note(noteId).state)
        assertEquals(serverText, note(copyId).content)
        assertTrue(openConflicts().isEmpty())
        sync.sync()
        assertEquals(listOf("PUT 1"), server.writes)
        assertEquals(phoneText, server.content(1))
        assertEquals(phoneText, server.sentChanges.single().content)
        assertTrue(etag != note(noteId).etag)
        assertEquals(NoteState.SYNCED, note(noteId).state)
        // Both texts still exist, byte for byte.
        assertEquals(setOf(phoneText, serverText), setOf(note(noteId).content, note(copyId).content))
    }

    @Test
    fun mergeByHandPutsBothVersionsLinesInTheNoteAndSendsItOnce() = runTest {
        assertEquals(noteId, repo.resolveConflict(copyId, ConflictChoice.MERGE))
        val merged = note(noteId).content
        assertEquals(LineDiff.combine(serverText, phoneText), merged)
        assertEquals("Groceries\n- [ ] Oat milk\n- [ ] Coffee beans\n- [ ] Eggs (6)\n- [x] Rice\r\n😀", merged)
        assertEquals(phoneText, note(copyId).content)
        sync.sync()
        assertEquals(listOf("PUT 1"), server.writes)
        assertEquals(merged, server.content(1))
        // Tidying it afterwards is a normal edit.
        repo.saveContent(noteId, "Groceries\n- [ ] Oat milk\n- [ ] Coffee beans\n- [x] Rice\r\n😀")
        sync.sync()
        assertEquals(listOf("PUT 1", "PUT 1"), server.writes)
    }

    @Test
    fun keepBothMakesThePhonesVersionANoteOfItsOwn() = runTest {
        assertNull(repo.resolveConflict(copyId, ConflictChoice.KEEP_BOTH))
        val kept = note(copyId)
        assertEquals(NoteState.NEW, kept.state)
        assertNull(kept.conflictOf)
        assertTrue(openConflicts().isEmpty())
        assertTrue(db.notes().observeConflictCopies(noteId).first().isEmpty())
        sync.sync()
        assertEquals(listOf("POST"), server.writes)
        assertEquals(setOf(serverText, phoneText), server.notes.values.map { it.content }.toSet())
        assertEquals(NoteState.SYNCED, note(copyId).state)
        assertTrue(db.issues().all(accountId).isEmpty())
    }

    @Test
    fun aChoiceIsMadeOnlyOnce() = runTest {
        repo.resolveConflict(copyId, ConflictChoice.USE_PHONE)
        // A second tap (or a second screen) finds the conflict settled and changes nothing.
        assertNull(repo.resolveConflict(copyId, ConflictChoice.KEEP_BOTH))
        assertEquals(NoteState.CONFLICT_COPY, note(copyId).state)
        sync.sync()
        assertEquals(listOf("PUT 1"), server.writes)
    }

    @Test
    fun aNewServerChangeAfterUsePhoneIsAnotherConflictNotALoss() = runTest {
        repo.resolveConflict(copyId, ConflictChoice.USE_PHONE)
        server.put(1, "Groceries\nthird version", 300)
        sync.sync()
        assertEquals("Groceries\nthird version", note(noteId).content)
        val texts = db.notes().observeConflictCopies(noteId).first().map { note(it).content }.toSet()
        assertEquals(setOf(phoneText, serverText), texts)
        assertEquals(1, openConflicts().size)
    }

    @Test
    fun aReadOnlyNoteCanOnlyBeKeptOrLeft() = runTest {
        server.put(1, serverText, 400, readOnly = true) // shared read-only meanwhile
        sync.sync()
        assertTrue(note(noteId).readOnly)
        assertNull(repo.resolveConflict(copyId, ConflictChoice.USE_PHONE))
        assertNull(repo.resolveConflict(copyId, ConflictChoice.MERGE))
        assertEquals(listOf(copyId), openConflicts()) // still waiting
        assertEquals(noteId, repo.resolveConflict(copyId, ConflictChoice.USE_SERVER))
        assertEquals(serverText, note(noteId).content)
        sync.sync()
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun whenTheNoteIsGoneTheCopyCanBeKeptAsANote() = runTest {
        db.notes().delete(noteId)
        assertNull(repo.resolveConflict(copyId, ConflictChoice.USE_PHONE))
        assertNull(repo.resolveConflict(copyId, ConflictChoice.MERGE))
        assertEquals(NoteState.CONFLICT_COPY, note(copyId).state)
        assertNull(repo.resolveConflict(copyId, ConflictChoice.KEEP_BOTH))
        assertEquals(NoteState.NEW, note(copyId).state)
        assertEquals(phoneText, note(copyId).content)
    }
}
