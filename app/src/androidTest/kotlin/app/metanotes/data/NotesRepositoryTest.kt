package app.metanotes.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotesRepositoryTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private var time = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = NotesRepository(db, Clock { time++ })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun localNoteLifecycle() = runTest {
        val acc = repo.createLocalAccount()
        assertEquals(acc, repo.createLocalAccount()) // only one account
        val id = repo.createNote(acc, "", "")
        repo.saveContent(id, "# Groceries\n- [ ] milk")
        val n = repo.note(id)!!
        assertEquals("Groceries", n.title)
        assertEquals(NoteState.SYNCED, n.state) // local notes have nothing to send
        assertNull(n.baseContent)
        assertEquals(2, n.editCounter)

        repo.setFavourite(id, true)
        val list = repo.summaries(acc).first()
        assertEquals(1, list.size)
        assertTrue(list[0].favourite)
        assertTrue(list[0].preview.startsWith("# Groceries"))
    }

    @Test
    fun deleteUndoAndFinish() = runTest {
        val acc = repo.createLocalAccount()
        val id = repo.createNote(acc, "", "text")
        val before = repo.delete(id)!!
        assertEquals(0, repo.summaries(acc).first().size)
        repo.undoDelete(id, before)
        assertEquals(1, repo.summaries(acc).first().size)
        repo.delete(id)
        repo.finishDeletes()
        assertNull(repo.note(id))
    }

    @Test
    fun emptyNoteIsDiscarded() = runTest {
        val acc = repo.createLocalAccount()
        val empty = repo.createNote(acc, "", "")
        val kept = repo.createNote(acc, "", "x")
        repo.discardEmpty(empty)
        repo.discardEmpty(kept)
        assertNull(repo.note(empty))
        assertEquals("x", repo.note(kept)!!.content)
    }

    @Test
    fun foldersRenameAndDelete() = runTest {
        val acc = repo.createLocalAccount()
        val a = repo.createNote(acc, "Work", "a")
        val b = repo.createNote(acc, "Work/Clients", "b")
        repo.createFolder(acc, " Work / Empty ")
        assertEquals(listOf("Work", "Work/Clients", "Work/Empty"), repo.folders(acc).first())

        assertFalse(repo.renameFolder(acc, "Work", "Work/Inside")) // not into itself
        assertTrue(repo.renameFolder(acc, "Work", "Job"))
        assertEquals("Job", repo.note(a)!!.folder)
        assertEquals("Job/Clients", repo.note(b)!!.folder)
        assertEquals(listOf("Job", "Job/Clients", "Job/Empty"), repo.folders(acc).first())

        repo.deleteFolder(acc, "Job/Clients", deleteNotes = false)
        assertEquals("", repo.note(b)!!.folder)
        repo.deleteFolder(acc, "Job", deleteNotes = true)
        assertNull(repo.note(a))
        assertEquals(emptyList<String>(), repo.folders(acc).first())
    }

    @Test
    fun serverNoteIsMarkedForSendingAndKeepsItsBase() = runTest {
        val acc = db.accounts().insert(AccountEntity(type = AccountType.NEXTCLOUD, displayName = "server"))
        val id = repo.createNote(acc, "", "new")
        assertEquals(NoteState.NEW, repo.note(id)!!.state)
        db.notes().setState(id, NoteState.SYNCED)
        repo.saveContent(id, "changed")
        repo.saveContent(id, "changed again")
        val n = repo.note(id)!!
        assertEquals(NoteState.DIRTY, n.state)
        assertEquals("new", n.baseContent) // the text as last synced, for merging later
    }

    @Test
    fun serverFolderRenameSendsEachNoteAndLeavesReadOnlyOnes() = runTest {
        val acc = db.accounts().insert(AccountEntity(type = AccountType.NEXTCLOUD, displayName = "server"))
        val a = repo.createNote(acc, "Work", "a")
        val ro = repo.createNote(acc, "Work", "read-only")
        for (id in listOf(a, ro)) db.notes().update(db.notes().get(id)!!.copy(state = NoteState.SYNCED, remoteId = "r$id", etag = "e"))
        db.notes().update(db.notes().get(ro)!!.copy(readOnly = true))

        assertTrue(repo.renameFolder(acc, "Work", "Job"))
        val moved = repo.note(a)!!
        assertEquals("Job", moved.folder)
        assertEquals(NoteState.DIRTY, moved.state) // its new category is sent at the next sync
        assertEquals("Work", moved.baseFolder)
        val stayed = repo.note(ro)!!
        assertEquals("Work", stayed.folder)
        assertEquals(NoteState.SYNCED, stayed.state)
        assertEquals(listOf("Job", "Work"), repo.folders(acc).first())

        // Deleting the old folder can't delete or move the read-only note either.
        repo.deleteFolder(acc, "Work", deleteNotes = true)
        assertEquals(NoteState.SYNCED, repo.note(ro)!!.state)
        repo.deleteFolder(acc, "Job", deleteNotes = false)
        assertEquals("", repo.note(a)!!.folder)
    }

    @Test
    fun searchIndexFollowsNotes() = runTest {
        val acc = repo.createLocalAccount()
        val id = repo.createNote(acc, "", "Café au lait")
        val c = db.openHelper.readableDatabase.query("SELECT rowid FROM notes_fts WHERE notes_fts MATCH 'cafe'")
        c.use { assertTrue(c.moveToFirst()); assertEquals(id, c.getLong(0)) }
    }
}
