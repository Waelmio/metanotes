package app.metanotes.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.AttachmentDeleteResult
import app.metanotes.backend.BackendException
import app.metanotes.backend.DeleteResult
import app.metanotes.backend.ListPage
import app.metanotes.backend.ListRequest
import app.metanotes.backend.ListedNote
import app.metanotes.backend.NoteChanges
import app.metanotes.backend.NotesBackend
import app.metanotes.backend.RemoteNote
import app.metanotes.backend.ServerInfo
import app.metanotes.backend.UpdateResult
import app.metanotes.data.Clock
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import java.io.IOException
import app.metanotes.data.db.SyncIssueKind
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
 * A server kept in memory: ids, pruning, pieces, "nothing changed", writes with the Notes API's rules
 * (If-Match → conflict, read-only, locked, deleted), and switches to make it fail.
 */
class MemoryBackend : NotesBackend {
    val notes = sortedMapOf<Long, RemoteNote>()
    val requests = mutableListOf<ListRequest>()
    val fetched = mutableListOf<String>()
    /** Every write, in order: "POST", "PUT 3", "DELETE 3". */
    val writes = mutableListOf<String>()
    val sentChanges = mutableListOf<NoteChanges>()
    /** Ids that are listed but gone by the time they are fetched. */
    val goneOnFetch = mutableSetOf<String>()
    val locked = mutableSetOf<Long>()
    /** Throw "no connection" on this list call (1 = the first). */
    var failOnListCall: Int? = null
    var onList: suspend () -> Unit = {}
    /** Runs at the start of every write (to change things "during" a request). */
    var onWrite: suspend (String) -> Unit = {}
    /** Every write fails with this, if set. */
    var failWrites: BackendException? = null
    private var nextId = 100L
    /** The server's clock for writes, in seconds. */
    var clock = 1_000L

    fun put(id: Long, content: String, modifiedSec: Long, folder: String = "", favourite: Boolean = false, readOnly: Boolean = false, error: Boolean = false) {
        notes[id] = RemoteNote(
            remoteId = id.toString(),
            etag = "e$id-${(content + "|" + folder + "|" + favourite).hashCode()}-$modifiedSec-$error-$readOnly",
            title = content.lineSequence().first().trimStart('#', ' ').ifEmpty { "Server title $id" },
            content = if (error) "" else content,
            folder = folder,
            favourite = favourite,
            modified = modifiedSec * 1000,
            readOnly = readOnly || error,
            error = error,
            errorMessage = if (error) "Could not read" else null,
        )
    }

    fun content(id: Long) = notes[id]?.content

    private fun etag() = "list-" + notes.values.joinToString { it.etag.orEmpty() }.hashCode()

    /** What `checkServer` answers. */
    var info = ServerInfo("1.4", "Notes", ".md")

    override suspend fun checkServer() = info

    override suspend fun listNotes(request: ListRequest): ListPage {
        requests += request
        onList()
        if (requests.size == failOnListCall) throw BackendException.Unreachable(IOException("cut off"))
        val lastModified = notes.values.maxOfOrNull { it.modified / 1000 }
        if (request.chunkCursor == null && request.listEtag == etag()) return ListPage(true, emptyList(), null, request.listEtag, request.since)
        val after = request.chunkCursor?.let { it.removePrefix("after:").toLongOrNull() ?: throw BackendException.BadAnswer(400, "bad cursor") }
        val full = notes.values.filter { request.since == null || it.modified / 1000 >= request.since!! }
            .filter { after == null || it.remoteId.toLong() > after }
        val chunk = full.take(request.chunkSize)
        val last = chunk.size == full.size
        val list = chunk.map { ListedNote.Full(it) } +
            if (last) notes.values.filter { it !in chunk }.map { ListedNote.Unchanged(it.remoteId) } else emptyList()
        return ListPage(false, list, if (last) null else "after:${chunk.last().remoteId}", etag(), lastModified)
    }

    override suspend fun fetchNote(remoteId: String): RemoteNote {
        fetched += remoteId
        if (remoteId in goneOnFetch) throw BackendException.NotFound()
        return notes[remoteId.toLong()] ?: throw BackendException.NotFound()
    }

    override suspend fun createNote(note: NoteChanges): RemoteNote {
        onWrite("POST")
        failWrites?.let { throw it }
        writes += "POST"
        sentChanges += note
        val id = nextId++
        put(id, note.content ?: "", clock++, note.folder ?: "", note.favourite ?: false)
        return notes[id]!!
    }

    override suspend fun updateNote(remoteId: String, changes: NoteChanges, ifMatch: String): UpdateResult {
        onWrite("PUT $remoteId")
        failWrites?.let { throw it }
        writes += "PUT $remoteId"
        sentChanges += changes
        val id = remoteId.toLong()
        val cur = notes[id] ?: throw BackendException.NotFound()
        if (cur.etag != ifMatch) return UpdateResult.Conflict(cur)
        if (cur.readOnly && (changes.content != null || changes.folder != null || changes.title != null)) throw BackendException.NotWritable()
        if (id in locked) throw BackendException.Locked()
        put(id, changes.content ?: cur.content, clock++, changes.folder ?: cur.folder, changes.favourite ?: cur.favourite, cur.readOnly)
        return UpdateResult.Saved(notes[id]!!)
    }

    override suspend fun deleteNote(remoteId: String, ifMatch: String?): DeleteResult {
        onWrite("DELETE $remoteId")
        failWrites?.let { throw it }
        val id = remoteId.toLong()
        val cur = notes[id] ?: return DeleteResult.Gone
        if (cur.etag != ifMatch) return DeleteResult.Changed(cur)
        if (cur.readOnly) throw BackendException.NotWritable()
        if (id in locked) throw BackendException.Locked()
        writes += "DELETE $remoteId"
        notes.remove(id)
        files.keys.removeAll { it.first == id }
        return DeleteResult.Deleted
    }

    // ---- pictures, with Notes 6.1's rules (or 6.0's random names when [oldPictureNames]) ----

    /** Pictures by (note id, path relative to the note's folder). */
    val files = linkedMapOf<Pair<Long, String>, ByteArray>()
    var oldPictureNames = false
    /** Every attachment call, in order: "UPLOAD 3 IMG.jpg", "GET 3 path", "DELETE-FILE 3 path". */
    val fileCalls = mutableListOf<String>()
    var failFiles: BackendException? = null

    override suspend fun uploadAttachment(
        remoteId: String, fileName: String, mimeType: String, file: java.io.File, progress: (Long, Long) -> Unit,
    ): String {
        failFiles?.let { throw it }
        fileCalls += "UPLOAD $remoteId $fileName"
        val id = remoteId.toLong()
        if (id !in notes) throw BackendException.NotFound()
        progress(file.length(), file.length())
        val path = if (oldPictureNames) "r${files.size}x${fileName.hashCode().toUInt()}.${fileName.substringAfterLast('.')}" else {
            var name = fileName
            var i = 1
            while ((id to ".attachments.$id/$name") in files) name = fileName.substringBeforeLast('.') + " (${i++})." + fileName.substringAfterLast('.')
            ".attachments.$id/$name"
        }
        files[id to path] = file.readBytes()
        return path
    }

    override suspend fun downloadAttachment(remoteId: String, path: String, out: java.io.OutputStream) {
        failFiles?.let { throw it }
        fileCalls += "GET $remoteId $path"
        val bytes = files[remoteId.toLong() to path] ?: throw BackendException.NotFound()
        out.write(bytes)
    }

    override suspend fun deleteAttachment(remoteId: String, path: String): AttachmentDeleteResult {
        failFiles?.let { throw it }
        fileCalls += "DELETE-FILE $remoteId $path"
        if (oldPictureNames) return AttachmentDeleteResult.NotSupported
        return if (files.remove(remoteId.toLong() to path) != null) AttachmentDeleteResult.Deleted else AttachmentDeleteResult.Gone
    }
}

@RunWith(AndroidJUnit4::class)
class NotesSyncTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var sync: NotesSync
    private val server = MemoryBackend()
    private var time = 5_000_000L
    private var accountId = 0L

    @Before
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        val clock = Clock { time++ }
        repo = NotesRepository(db, clock)
        sync = NotesSync(db, { server }, clock, { false })
        accountId = repo.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@test", serverUrl = "https://test", userName = "alex"),
        )!!
    }

    @After
    fun tearDown() = db.close()

    private suspend fun local(remoteId: Long): NoteEntity? = db.notes().byRemoteId(accountId, remoteId.toString())?.let { repo.note(it.id) }
    private suspend fun account() = db.accounts().get(accountId)!!
    private suspend fun count() = db.notes().remoteRefs(accountId).size
    private suspend fun issues() = db.issues().all(accountId)
    private suspend fun copiesOf(noteId: Long) = db.notes().observeConflictCopies(noteId).first().map { repo.note(it)!! }

    private fun fiveNotes() {
        server.put(1, "# Welcome\nhello", 100)
        server.put(2, "Shopping\n- [ ] Bread", 101, folder = "Home", favourite = true)
        server.put(3, "Client meeting", 102, folder = "/Work/Clients/")
        server.put(4, "Shared recipe", 103, folder = "Recipes", readOnly = true)
        server.put(5, "Broken", 104, folder = "Ideas", error = true)
    }

    @Test
    fun firstSyncStoresEveryNoteInPieces() = runTest {
        fiveNotes()
        assertEquals(SyncResult.Done(5), sync.sync(chunkSize = 2))
        assertEquals(3, server.requests.size)
        val welcome = local(1)!!
        assertEquals("# Welcome\nhello", welcome.content)
        assertEquals("Welcome", welcome.title)
        assertEquals(NoteState.SYNCED, welcome.state)
        assertEquals(100_000L, welcome.modified)
        assertEquals(server.notes[1]!!.etag, welcome.etag)
        assertTrue(local(2)!!.favourite)
        assertEquals("Home", local(2)!!.folder)
        assertEquals("Work/Clients", local(3)!!.folder) // folder path tidied
        assertTrue(local(4)!!.readOnly)
        val broken = local(5)!!
        assertTrue(broken.serverError && broken.readOnly)
        assertEquals("", broken.content)
        assertEquals("Could not read", broken.serverMessage)
        assertEquals("Broken", broken.title) // no text: the server's title
        val a = account()
        assertNull(a.chunkCursor)
        assertEquals(104L, a.lastModified)
        // The list came in pieces: its last piece's ETag can't answer "nothing changed?" next time, so none is kept.
        assertNull(a.listEtag)
        assertNotNull(a.lastFullSync)
        // The second piece asked for the right place; "changed since" only on the first.
        assertEquals("after:2", server.requests[1].chunkCursor)
        assertNull(server.requests[0].listEtag)
    }

    @Test
    fun nothingChangedIsCheap() = runTest {
        fiveNotes()
        sync.sync()
        assertEquals(SyncResult.NothingNew, sync.sync())
        val r = server.requests.last()
        assertEquals(account().listEtag, r.listEtag)
        assertEquals(104L, r.since)
    }

    @Test
    fun interruptedSyncCarriesOnAndOnlyThenRemovesDeletedNotes() = runTest {
        fiveNotes()
        sync.sync()
        // On the server: note 1 deleted, note 2 changed, three new notes.
        server.notes.remove(1)
        server.put(2, "Shopping\n- [x] Bread", 200, folder = "Home")
        server.put(6, "six", 201)
        server.put(7, "seven", 202)
        server.put(8, "eight", 203)
        server.failOnListCall = server.requests.size + 2 // cut off after the first piece
        val failed = sync.sync(chunkSize = 2)
        assertEquals(SyncFailure.OFFLINE, (failed as SyncResult.Failed).reason)
        // The first piece is kept, with where to carry on...
        // (Since 104, in id order: 2, 5, 6, 7, 8; the first piece is 2 and 5.)
        assertEquals("Shopping\n- [x] Bread", local(2)!!.content)
        assertNull(local(6))
        assertEquals("after:5", account().chunkCursor)
        assertEquals(104L, account().lastModified) // unchanged until the last piece
        // ...and nothing is removed before the last piece, which lists every note.
        assertNotNull(local(1))

        server.failOnListCall = null
        val calls = server.requests.size
        assertEquals(SyncResult.Done(4), sync.sync(chunkSize = 2)) // 6, 7 and 8 added, 1 removed
        assertEquals("after:5", server.requests[calls].chunkCursor) // carried on, didn't start over
        assertEquals(104L, server.requests[calls].since)
        assertNull(local(1))
        assertNotNull(local(8))
        assertEquals(7, count())
        assertNull(account().chunkCursor)
        assertEquals(203L, account().lastModified)
    }

    @Test
    fun changesOnBothSidesAreSettledAndNothingIsLost() = runTest {
        fiveNotes()
        sync.sync()
        val n1 = local(1)!!.id
        val n3 = local(3)!!.id
        repo.saveContent(n1, "# Welcome\nedited on the phone")
        repo.setFavourite(n3, true)
        val newNote = repo.createNote(accountId, "", "only on the phone")
        repo.delete(local(2)!!.id)
        // The server changes note 1 too, deletes note 3 (changed on the phone) and note 2 (deleted on the phone).
        server.put(1, "# Welcome\nedited on the server", 300)
        server.notes.remove(3)
        server.notes.remove(2)
        sync.sync()
        // Note 1: both texts kept, byte for byte.
        assertEquals("# Welcome\nedited on the server", repo.note(n1)!!.content)
        assertEquals(NoteState.SYNCED, repo.note(n1)!!.state)
        val copy = copiesOf(n1).single()
        assertEquals("# Welcome\nedited on the phone", copy.content)
        assertEquals("# Welcome\nedited on the server", server.content(1)) // the copy stays on the phone
        // Note 3: changed here, deleted there → sent again as a new note.
        val three = repo.note(n3)!!
        assertEquals(NoteState.SYNCED, three.state)
        assertEquals("Client meeting", server.content(three.remoteId!!.toLong()))
        assertTrue(issues().any { it.kind == SyncIssueKind.RECREATED && it.noteId == n3 })
        // Note 2: deleted on both sides. The phone-only note reached the server.
        assertNull(local(2))
        val sent = repo.note(newNote)!!
        assertEquals(NoteState.SYNCED, sent.state)
        assertEquals("only on the phone", server.content(sent.remoteId!!.toLong()))
    }

    @Test
    fun unknownUnchangedNotesAreFetched() = runTest {
        fiveNotes()
        sync.sync()
        db.notes().delete(local(3)!!.id) // the phone lost note 3 (it is listed by id only from now on)
        server.put(1, "# Welcome\nchanged", 400)
        sync.sync()
        assertEquals(listOf("3"), server.fetched)
        assertEquals("Client meeting", local(3)!!.content)
        // A note listed by id but deleted before it could be fetched is simply skipped.
        db.notes().delete(local(4)!!.id)
        server.put(1, "# Welcome\nagain", 401)
        server.goneOnFetch += "4"
        assertEquals(SyncResult.Done(1), sync.sync())
        assertNull(local(4))
    }

    @Test
    fun serverErrorKeepsTheTextThePhoneHas() = runTest {
        fiveNotes()
        sync.sync()
        server.put(1, "# Welcome\nhello", 500, error = true)
        sync.sync()
        val n = local(1)!!
        assertEquals("# Welcome\nhello", n.content)
        assertTrue(n.serverError && n.readOnly)
        server.put(1, "# Welcome\nreadable again", 501)
        sync.sync()
        val back = local(1)!!
        assertEquals("# Welcome\nreadable again", back.content)
        assertFalse(back.serverError || back.readOnly)
        assertNull(back.serverMessage)
    }

    @Test
    fun aStaleCursorStartsOver() = runTest {
        fiveNotes()
        db.accounts().update(account().copy(chunkCursor = "from-a-restarted-server"))
        assertEquals(SyncResult.Done(5), sync.sync())
        assertEquals("from-a-restarted-server", server.requests[0].chunkCursor)
        assertNull(server.requests[1].chunkCursor)
        assertNull(account().chunkCursor)
    }

    @Test
    fun loggingOutDuringASyncStoresNothing() = runTest {
        fiveNotes()
        server.onList = { repo.removeAccount(accountId) }
        assertEquals(SyncResult.NoServer, sync.sync())
        assertEquals(0, count())
    }

    @Test
    fun localAccountsHaveNothingToSync() = runTest {
        repo.removeAccount(accountId)
        repo.createLocalAccount()
        assertEquals(SyncResult.NoServer, sync.sync())
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun aBlockedLocalNetworkIsSaidBeforeTrying() = runTest {
        val blocked = NotesSync(db, { server }, Clock { time++ }, { true })
        assertEquals(SyncResult.Failed(SyncFailure.LOCAL_NETWORK), blocked.sync())
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun failuresAreReported() = runTest {
        server.onList = { throw BackendException.Unauthorized() }
        assertEquals(SyncResult.Failed(SyncFailure.LOGIN), sync.sync())
        assertEquals(SyncResult.Failed(SyncFailure.LOGIN), sync.status.value.last)
        assertFalse(sync.status.value.running)
    }
}
