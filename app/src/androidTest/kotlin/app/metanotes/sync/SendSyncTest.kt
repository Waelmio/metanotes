package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.NoteChanges
import app.metanotes.data.Clock
import app.metanotes.data.DeleteHolds
import app.metanotes.data.EditBase
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueKind
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
 * Step 4: sending changes. Each test starts from three notes synced from the in-memory server, then changes
 * things on the phone, on the server, or both. The core rule checked throughout: no text is ever lost, and
 * nothing is overwritten silently.
 */
@RunWith(AndroidJUnit4::class)
class SendSyncTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var sync: NotesSync
    private val server = MemoryBackend()
    private var time = 5_000_000L
    private val clock = Clock { time++ }
    private var accountId = 0L
    private val held = mutableSetOf<Long>()

    @Before
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = NotesRepository(db, clock)
        sync = NotesSync(db, { server }, clock, { false }, DeleteHolds { it in held })
        accountId = repo.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@test", serverUrl = "https://test", userName = "alex"),
        )!!
        server.put(1, "# Welcome\nhello", 100)
        server.put(2, "Shopping\n- [ ] Bread", 101, folder = "Home")
        server.put(3, "Lemon cake", 102, folder = "Recipes", readOnly = true)
        sync.sync()
        server.writes.clear()
        server.sentChanges.clear()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun id(remoteId: Long) = db.notes().byRemoteId(accountId, remoteId.toString())!!.id
    private suspend fun note(id: Long): NoteEntity = repo.note(id)!!
    private suspend fun issues() = db.issues().all(accountId)
    private suspend fun copiesOf(noteId: Long) = db.notes().observeConflictCopies(noteId).first().map { note(it) }

    // ---- sending ----

    @Test
    fun aNewNoteIsCreatedOnTheServer() = runTest {
        val empty = repo.createNote(accountId, "", "")
        val n = repo.createNote(accountId, "Work", "# Plan\nstep one 😀\r\nstep two")
        assertTrue(sync.sync() is SyncResult.Done)
        assertEquals(listOf("POST"), server.writes) // the empty note is not sent
        assertEquals(NoteState.NEW, note(empty).state)
        val sent = note(n)
        assertEquals(NoteState.SYNCED, sent.state)
        val remote = server.notes[sent.remoteId!!.toLong()]!!
        assertEquals("# Plan\nstep one 😀\r\nstep two", remote.content)
        assertEquals("Work", remote.folder)
        assertEquals(NoteChanges("# Plan\nstep one 😀\r\nstep two", "Plan", "Work", null), server.sentChanges.single())
        assertEquals(remote.etag, sent.etag)
        // The next list brings it back as already known: no second copy.
        sync.sync()
        assertEquals(1, db.notes().remoteRefs(accountId).count { it.remoteId == sent.remoteId })
    }

    @Test
    fun aChangedNoteIsSentWithItsVersionAndOnlyTheChangedParts() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nhello again")
        val dirty = note(n)
        assertEquals(NoteState.DIRTY, dirty.state)
        assertEquals("# Welcome\nhello", dirty.baseContent)
        sync.sync()
        assertEquals(listOf("PUT 1"), server.writes)
        assertEquals(NoteChanges(content = "# Welcome\nhello again"), server.sentChanges.single()) // same first line: no rename
        assertEquals("# Welcome\nhello again", server.content(1))
        val synced = note(n)
        assertEquals(NoteState.SYNCED, synced.state)
        assertNull(synced.baseContent)
        assertEquals(server.notes[1]!!.etag, synced.etag)
        // A favourite and a move send only those.
        repo.setFavourite(n, true)
        repo.moveToFolder(n, "Ideas")
        sync.sync()
        assertEquals(NoteChanges(folder = "Ideas", favourite = true), server.sentChanges.last())
        assertTrue(server.notes[1]!!.favourite)
    }

    @Test
    fun aReadOnlyNoteSendsOnlyItsFavourite() = runTest {
        repo.saveContent(id(3), "changed?") // refused on the phone already
        repo.setFavourite(id(3), true)
        sync.sync()
        assertEquals(NoteChanges(favourite = true), server.sentChanges.single())
        assertEquals("Lemon cake", note(id(3)).content)
        assertEquals(NoteState.SYNCED, note(id(3)).state)
    }

    // ---- conflicts (412) ----

    @Test
    fun bothChangedTheTextSoBothAreKept() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nphone line\r\n😀")
        server.put(1, "# Welcome\nserver line", 200)
        val result = sync.sync()
        assertTrue(result is SyncResult.Done)
        // The note takes the server's version...
        val kept = note(n)
        assertEquals("# Welcome\nserver line", kept.content)
        assertEquals(NoteState.SYNCED, kept.state)
        assertEquals(server.notes[1]!!.etag, kept.etag)
        // ...the phone's is a conflict copy, byte for byte, never sent...
        val copy = copiesOf(n).single()
        assertEquals("# Welcome\nphone line\r\n😀", copy.content)
        assertEquals(NoteState.CONFLICT_COPY, copy.state)
        assertNull(copy.remoteId)
        assertEquals("# Welcome\nserver line", server.content(1))
        // ...and Sync status will list it.
        val issue = issues().single()
        assertEquals(SyncIssueKind.TWO_VERSIONS, issue.kind)
        assertEquals(copy.id, issue.noteId)
        // Nothing more to send; the copy stays put.
        server.writes.clear()
        sync.sync()
        assertTrue(server.writes.isEmpty())
        // Deleting the copy ends the issue.
        repo.delete(copy.id)
        repo.finishDeletes()
        sync.sync()
        assertTrue(issues().isEmpty())
    }

    @Test
    fun onlyThePhoneChangedTheTextSoItIsSentAgainOverTheServersMove() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nphone line")
        server.put(1, "# Welcome\nhello", 200, folder = "Moved") // the server only moved it
        sync.sync()
        assertEquals(listOf("PUT 1", "PUT 1"), server.writes) // refused, then sent with the server's version
        assertEquals("# Welcome\nphone line", server.content(1))
        assertEquals("Moved", server.notes[1]!!.folder)
        val now = note(n)
        assertEquals("Moved", now.folder)
        assertEquals(NoteState.SYNCED, now.state)
        assertTrue(copiesOf(n).isEmpty())
    }

    @Test
    fun onlyTheServerChangedTheTextSoItIsTakenAndThePhonesFavouriteStays() = runTest {
        val n = id(2)
        repo.setFavourite(n, true)
        server.put(2, "Shopping\n- [x] Bread", 200, folder = "Home")
        sync.sync()
        assertEquals("Shopping\n- [x] Bread", note(n).content)
        assertTrue(note(n).favourite)
        assertTrue(server.notes[2]!!.favourite)
        assertEquals("Shopping\n- [x] Bread", server.content(2))
        assertTrue(copiesOf(n).isEmpty())
    }

    @Test
    fun readOnlyOnTheServerKeepsThePhoneTextAsACopy() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nmine")
        server.put(1, "# Welcome\nhello", 200, readOnly = true) // shared read-only meanwhile
        sync.sync()
        assertEquals("# Welcome\nhello", note(n).content)
        assertTrue(note(n).readOnly)
        assertEquals("# Welcome\nmine", copiesOf(n).single().content)
        assertEquals(SyncIssueKind.REFUSED, issues().single().kind)
    }

    @Test
    fun aNoteThatKeepsChangingIsNotSentForever() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nmine")
        // Every send meets a newer server version (only its favourite changes, so no copy is needed).
        server.onWrite = { w -> if (w == "PUT 1") server.put(1, "# Welcome\nhello", server.clock++, favourite = server.notes[1]!!.favourite.not()) }
        val result = sync.sync()
        assertEquals(NotesSync.MAX_TRIES, server.writes.size)
        assertEquals(1, (result as SyncResult.Done).notSent)
        assertEquals("# Welcome\nmine", note(n).content)
        assertEquals(NoteState.DIRTY, note(n).state)
        assertTrue(copiesOf(n).isEmpty())
        // When it calms down, it goes through.
        server.onWrite = {}
        sync.sync()
        assertEquals("# Welcome\nmine", server.content(1))
    }

    // ---- typing while sync runs ----

    @Test
    fun typingDuringASendIsKeptAndSentNext() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nfirst")
        var typed = false
        server.onWrite = { if (!typed) { typed = true; repo.saveContent(n, "# Welcome\nfirst, then more") } }
        sync.sync()
        assertEquals(listOf("PUT 1", "PUT 1"), server.writes)
        assertEquals("# Welcome\nfirst, then more", server.content(1))
        assertEquals(NoteState.SYNCED, note(n).state)
        assertTrue(copiesOf(n).isEmpty()) // our own first send is not a conflict
    }

    @Test
    fun anEditorTypingOnAnOldVersionMeetsTheServersChangeAsAConflict() = runTest {
        // The editor opened note 1 at its synced version...
        val n = id(1)
        val opened = note(n)
        val base = EditBase(opened.etag, opened.content)
        // ...sync brought a newer server version while you were typing (unsaved)...
        server.put(1, "# Welcome\nchanged on the server", 200)
        sync.sync()
        assertEquals("# Welcome\nchanged on the server", note(n).content)
        // ...then the editor saves the text it typed on top of the old version.
        repo.saveContent(n, "# Welcome\nhello, typed here", expected = opened.content, base = base)
        val saved = note(n)
        assertEquals(opened.etag, saved.etag) // the editor's version, not the newer one
        assertEquals("# Welcome\nhello", saved.baseContent)
        sync.sync()
        // The server's change was not replaced: both versions exist.
        assertEquals("# Welcome\nchanged on the server", server.content(1))
        assertEquals("# Welcome\nchanged on the server", note(n).content)
        assertEquals("# Welcome\nhello, typed here", copiesOf(n).single().content)
    }

    @Test
    fun requestsDuringARunBecomeOneMoreRound() = runTest {
        var asked = 0
        server.onList = { if (server.requests.size == 1) repeat(3) { if (sync.runAgainIfRunning()) asked++ } }
        server.requests.clear()
        sync.sync()
        assertEquals(3, asked)
        assertEquals(2, server.requests.size) // three requests, one more round
        assertFalse(sync.runAgainIfRunning()) // not running any more
    }

    // ---- deleting ----

    @Test
    fun aDeletionIsSentOnceUndoIsOver() = runTest {
        val n = id(2)
        repo.delete(n)
        held += n
        sync.sync()
        assertTrue(server.writes.isEmpty()) // Undo is still offered
        assertNotNull(server.notes[2])
        held -= n
        sync.sync()
        assertEquals(listOf("DELETE 2"), server.writes)
        assertNull(server.notes[2])
        assertNull(db.notes().get(n))
    }

    @Test
    fun aNoteDeletedHereButChangedThereComesBack() = runTest {
        val n = id(2)
        repo.delete(n)
        server.put(2, "Shopping\n- [x] Bread\n- [ ] Eggs", 200, folder = "Home")
        sync.sync()
        assertTrue(server.writes.isEmpty())
        val back = note(n)
        assertEquals(NoteState.SYNCED, back.state)
        assertEquals("Shopping\n- [x] Bread\n- [ ] Eggs", back.content)
        assertEquals(SyncIssueKind.NOT_DELETED, issues().single().kind)
    }

    @Test
    fun aNoteChangedHereButDeletedThereIsSentAgain() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nkeep me")
        server.notes.remove(1)
        sync.sync()
        val again = note(n)
        assertEquals(NoteState.SYNCED, again.state)
        assertTrue(again.remoteId != "1")
        assertEquals("# Welcome\nkeep me", server.content(again.remoteId!!.toLong()))
        assertEquals(SyncIssueKind.RECREATED, issues().single().kind)
    }

    @Test
    fun aNeverSentNoteThatIsDeletedIsJustDropped() = runTest {
        val n = repo.createNote(accountId, "", "draft")
        repo.delete(n)
        repo.finishDeletes()
        assertNull(db.notes().get(n))
        sync.sync()
        assertTrue(server.writes.isEmpty())
    }

    // ---- failures ----

    @Test
    fun aLockedNoteDoesNotStopTheOthersAndIsTriedAgain() = runTest {
        repo.saveContent(id(1), "# Welcome\nlocked change")
        repo.saveContent(id(2), "Shopping\n- [x] Bread")
        server.locked += 1
        val result = sync.sync() as SyncResult.Done
        assertEquals(1, result.notSent)
        assertEquals("Shopping\n- [x] Bread", server.content(2))
        assertEquals(NoteState.DIRTY, note(id(1)).state)
        val issue = issues().single()
        assertEquals(SyncIssueKind.FILE_LOCKED, issue.kind)
        assertEquals(id(1), issue.noteId)
        sync.sync()
        assertEquals(1, issues().single().retryCount) // seen again
        server.locked.clear()
        sync.sync()
        assertEquals("# Welcome\nlocked change", server.content(1))
        assertTrue(issues().isEmpty())
    }

    @Test
    fun offlineChangesWaitAndGoOutWhenTheNetworkIsBack() = runTest {
        val n = id(1)
        repo.saveContent(n, "# Welcome\nwritten offline")
        server.failWrites = BackendException.Unreachable(IOException("no network"))
        assertEquals(SyncFailure.OFFLINE, (sync.sync() as SyncResult.Failed).reason)
        assertEquals(NoteState.DIRTY, note(n).state)
        assertEquals("# Welcome\nwritten offline", note(n).content)
        server.failWrites = null
        assertTrue(sync.sync() is SyncResult.Done)
        assertEquals("# Welcome\nwritten offline", server.content(1))
        assertEquals(NoteState.SYNCED, note(n).state)
    }

    @Test
    fun aRefusedLoginIsNotedUntilItWorksAgain() = runTest {
        repo.saveContent(id(1), "# Welcome\nx")
        server.failWrites = BackendException.Unauthorized()
        assertEquals(SyncFailure.LOGIN, (sync.sync() as SyncResult.Failed).reason)
        val issue = issues().single()
        assertEquals(SyncIssueKind.LOGIN_REVOKED, issue.kind)
        assertNull(issue.noteId)
        server.failWrites = null
        sync.sync()
        assertTrue(issues().isEmpty())
    }
}
