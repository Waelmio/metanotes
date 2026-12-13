package app.metanotes.fakeserver

import app.metanotes.backend.AttachmentDeleteResult
import app.metanotes.backend.BackendException
import app.metanotes.backend.DeleteResult
import app.metanotes.backend.NoteChanges
import app.metanotes.backend.UpdateResult
import app.metanotes.backend.ListRequest
import app.metanotes.backend.ListedNote
import app.metanotes.backend.NextcloudNotesApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates

/** The app's Nextcloud reader against the fake server, over HTTPS: the two must agree. */
class FakeServerTest {
    private var now = 1_000L
    private val store = FakeNotesStore { now }.apply { seed() }
    private val ca = FakeServer.testCa()
    private val server = FakeServer(store, ca = ca).apply { start() }
    private val client = OkHttpClient.Builder()
        .sslSocketFactory(
            HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().let { it.sslSocketFactory() },
            HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().trustManager,
        )
        .build()
    private val api = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)

    @AfterTest fun stop() = server.close()

    /** Reads the whole list in pieces, like the sync does. */
    private fun readAll(req: ListRequest) = runBlocking {
        val pages = mutableListOf(api.listNotes(req))
        while (!pages.last().isLast) pages += api.listNotes(req.copy(chunkCursor = pages.last().nextCursor))
        pages
    }

    @Test fun serverCheck() = runBlocking {
        val info = api.checkServer()
        assertEquals("1.4", info.apiVersion)
        assertEquals("Notes", info.notesPath)
        assertEquals(".md", info.fileSuffix)
        // Settings changed from the app: tidied folder, a bad ending ignored, a good one taken.
        val changed = api.updateSettings(notesPath = " Notizen / Privat ", fileSuffix = "md")
        assertEquals("Notizen/Privat", changed.notesPath)
        assertEquals(".md", changed.fileSuffix)
        assertEquals(".txt", api.updateSettings(fileSuffix = ".txt").fileSuffix)
        assertEquals("Notizen/Privat", api.checkServer().notesPath)
        store.apiLevel = ApiLevel.OLD
        assertFailsWith<BackendException.TooOld> { api.checkServer() }
        store.apiLevel = ApiLevel.NONE
        assertFailsWith<BackendException.NoNotesApp> { api.checkServer() }
        Unit
    }

    @Test fun picturesFollowNotesRules() = runBlocking {
        val note = store.all().first { it.category == "Home" }
        val file = kotlin.io.path.createTempFile("pic", ".jpg").toFile().apply { writeBytes(ByteArray(3000) { 7 }) }
        // Notes 6.1: into the note's own folder, name kept, " (1)" when taken.
        assertEquals(".attachments.${note.id}/IMG_1.jpg", api.uploadAttachment(note.id.toString(), "IMG_1.jpg", "image/jpeg", file))
        assertEquals(".attachments.${note.id}/IMG_1 (1).jpg", api.uploadAttachment(note.id.toString(), "IMG_1.jpg", "image/jpeg", file))
        assertTrue(store.allFiles().containsKey("Home/.attachments.${note.id}/IMG_1.jpg"))
        val out = java.io.ByteArrayOutputStream()
        api.downloadAttachment(note.id.toString(), ".attachments.${note.id}/IMG_1.jpg", out)
        assertEquals(3000, out.size())
        assertFailsWith<BackendException.NotFound> { api.downloadAttachment(note.id.toString(), "nothing.jpg", java.io.ByteArrayOutputStream()) }
        assertFailsWith<BackendException.NotFound> { api.uploadAttachment("999", "a.jpg", "image/jpeg", file) }
        // Moving the note to another folder takes its pictures along; the link stays the same.
        api.updateNote(note.id.toString(), NoteChanges(folder = "Work"), note.etag)
        assertTrue(store.allFiles().keys.all { it.startsWith("Work/.attachments.${note.id}/") })
        api.downloadAttachment(note.id.toString(), ".attachments.${note.id}/IMG_1 (1).jpg", java.io.ByteArrayOutputStream())
        // One picture deleted; then the rest with the note.
        assertEquals(AttachmentDeleteResult.Deleted, api.deleteAttachment(note.id.toString(), ".attachments.${note.id}/IMG_1.jpg"))
        assertEquals(AttachmentDeleteResult.Gone, api.deleteAttachment(note.id.toString(), ".attachments.${note.id}/IMG_1.jpg"))
        store.delete(note.id)
        assertTrue(store.allFiles().isEmpty())
        // Notes 6.0 and older: a random name next to the note, no single delete.
        store.oldPictureNames = true
        val other = store.all().first { it.category == "Work/Clients" }
        val old = api.uploadAttachment(other.id.toString(), "IMG_2.jpg", "image/jpeg", file)
        assertTrue(Regex("[0-9a-f]{32}\\.jpg").matches(old), old)
        api.downloadAttachment(other.id.toString(), old, java.io.ByteArrayOutputStream())
        assertEquals(AttachmentDeleteResult.NotSupported, api.deleteAttachment(other.id.toString(), old))
        // A server without API 1.4 refuses pictures.
        store.apiLevel = ApiLevel.NO_PICTURES
        assertEquals("1.3", api.checkServer().apiVersion)
        assertFailsWith<BackendException.Unsupported> { api.uploadAttachment(other.id.toString(), "a.jpg", "image/jpeg", file) }
        file.delete()
        Unit
    }

    @Test fun chunksPruningAndNothingChanged() {
        // First sync, 2 notes a piece: every note comes in full exactly once; the last piece lists them all.
        val first = readAll(ListRequest(chunkSize = 2))
        assertEquals(3, first.size)
        val full = first.flatMap { p -> p.notes.filterIsInstance<ListedNote.Full>() }.map { it.note }
        assertEquals(store.all().map { it.id.toString() }, full.map { it.remoteId })
        assertEquals(store.all().map { it.id.toString() }.toSet(), first.last().notes.map { it.remoteId }.toSet())
        val last = first.last()
        assertEquals(1_000L, last.lastModified)
        val broken = full.single { it.title == "Broken file" }
        assertTrue(broken.error && broken.readOnly && broken.content.isEmpty())
        assertTrue(full.single { it.title.startsWith("Lemon") }.readOnly)
        assertEquals("Work/Clients", full.single { it.title == "Client meeting" }.folder)

        // Nothing changed since: the same question again gets "not modified".
        now = 2_000
        val next = ListRequest(listEtag = last.listEtag, since = last.lastModified, chunkSize = 100)
        // The notes made at second 1000 come again in full (changed "at or after"), so the first answer is a list...
        val again = readAll(next)
        // ...and from then on, with nothing changed, the same question gets "not modified". (The ETag belongs to
        // one answer: after a list in several pieces, the first piece of the next sync can't match it.)
        val settled = ListRequest(listEtag = again.last().listEtag, since = again.last().lastModified, chunkSize = 100)
        assertTrue(runBlocking { api.listNotes(settled) }.notModified)

        // A change and a deletion on the server: the changed note comes in full, the deleted one is missing.
        now = 3_000
        store.change(2) { it.copy(content = "Shopping list\n\n- [x] Bread\n") }
        store.delete(3)
        val changed = readAll(settled)
        val notes = changed.flatMap { it.notes }
        // (Notes changed at or after `since` come in full: here the ones from second 1000 too.)
        val changedNote = notes.filterIsInstance<ListedNote.Full>().single { it.remoteId == "2" }.note
        assertEquals("Shopping list\n\n- [x] Bread\n", changedNote.content)
        assertEquals(3_000_000L, changedNote.modified)
        assertTrue(notes.none { it.remoteId == "3" })
        assertEquals(3_000L, changed.last().lastModified)
    }

    @Test fun oneNoteAndErrors() = runBlocking {
        assertEquals("Client meeting", api.fetchNote("3").title)
        assertFailsWith<BackendException.NotFound> { api.fetchNote("999") }
        store.locked = true
        assertFailsWith<BackendException.Locked> { api.listNotes(ListRequest()) }
        store.locked = false
        store.revoked = true
        assertFailsWith<BackendException.Unauthorized> { api.listNotes(ListRequest()) }
        store.revoked = false
        val wrong = NextcloudNotesApi(client, server.apiUrl, FakeServer.DEFAULT_USER, "nope")
        assertFailsWith<BackendException.Unauthorized> { wrong.checkServer() }
        Unit
    }

    @Test fun writesFollowTheNotesApiRules() = runBlocking {
        // Create: the title is tidied and numbered like Nextcloud's file names.
        val made = api.createNote(NoteChanges(content = "Shopping list\nnew", title = "Shopping list", folder = "Home"))
        assertEquals("Shopping list (2)", made.title)
        assertEquals("Home", made.folder)
        assertEquals("Shopping list\nnew", store.get(made.remoteId.toLong())!!.content)

        // Update with the right version: written, new ETag.
        val saved = api.updateNote(made.remoteId, NoteChanges(content = "Shopping list\nnewer"), made.etag!!) as UpdateResult.Saved
        assertTrue(saved.note.etag != made.etag)
        assertEquals("Shopping list\nnewer", saved.note.content)

        // Update with an old version: refused, with the server's note.
        now = 1_500
        store.change(made.remoteId.toLong()) { it.copy(content = "changed on the server") }
        val refused = api.updateNote(made.remoteId, NoteChanges(content = "mine"), saved.note.etag!!) as UpdateResult.Conflict
        assertEquals("changed on the server", refused.current.content)
        assertEquals("changed on the server", store.get(made.remoteId.toLong())!!.content)

        // Read-only: text refused, favourite allowed.
        val lemon = api.fetchNote("5")
        assertFailsWith<BackendException.NotWritable> { api.updateNote("5", NoteChanges(content = "x"), lemon.etag!!) }
        assertTrue((api.updateNote("5", NoteChanges(favourite = true), lemon.etag!!) as UpdateResult.Saved).note.favourite)

        // One locked note: writes get 423, reading still works.
        store.setLocked(1, true)
        val welcome = api.fetchNote("1")
        assertFailsWith<BackendException.Locked> { api.updateNote("1", NoteChanges(content = "x"), welcome.etag!!) }
        store.setLocked(1, false)

        // Delete: only the version the phone knew.
        now = 1_600
        val shop = api.fetchNote("2")
        store.change(2) { it.copy(favorite = false) }
        assertTrue(api.deleteNote("2", shop.etag) is DeleteResult.Changed)
        assertTrue(store.get(2) != null)
        assertEquals(DeleteResult.Deleted, api.deleteNote("2", api.fetchNote("2").etag))
        assertEquals(null, store.get(2))
        assertEquals(DeleteResult.Gone, api.deleteNote("2", "whatever"))
        assertFailsWith<BackendException.NotFound> { api.updateNote("2", NoteChanges(content = "x"), "e") }
        Unit
    }

    @Test fun untrustedWithoutTheCertificateAuthority() = runBlocking {
        val plain = NextcloudNotesApi(OkHttpClient(), server.apiUrl, FakeServer.DEFAULT_USER, FakeServer.DEFAULT_PASSWORD)
        assertFailsWith<BackendException.Untrusted> { plain.checkServer() }
        Unit
    }
}
