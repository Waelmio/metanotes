package app.metanotes.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.backend.BackendException
import app.metanotes.backend.ServerInfo
import app.metanotes.data.Clock
import app.metanotes.data.DeleteHolds
import app.metanotes.data.EditBase
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.PictureState
import app.metanotes.pictures.AddResult
import app.metanotes.pictures.MissingReason
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureResult
import app.metanotes.pictures.PictureStore
import app.metanotes.pictures.UploadProgress
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Pictures on the phone and in sync: adding, sending, link correction, downloading, clean-up. */
@RunWith(AndroidJUnit4::class)
class PictureSyncTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private lateinit var sync: NotesSync
    private lateinit var store: PictureStore
    private lateinit var dir: File
    private val server = MemoryBackend()
    private var time = 5_000_000L
    private var accountId = 0L

    @Before
    fun setUp() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        dir = File(context.cacheDir, "pictures-test-" + UUID.randomUUID())
        val files = PictureFiles(dir)
        val clock = Clock { time++ }
        repo = NotesRepository(db, clock)
        store = PictureStore(db, files, { server }, clock)
        sync = NotesSync(db, { server }, clock, { false }, DeleteHolds { false }, files, UploadProgress())
        accountId = repo.createServerAccount(
            AccountEntity(type = AccountType.NEXTCLOUD, displayName = "alex@test", serverUrl = "https://test", userName = "alex", apiVersion = "1.4"),
        )!!
    }

    @After
    fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun picture(w: Int = 40, h: Int = 30, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG, colour: Int = Color.RED): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(colour)
        return ByteArrayOutputStream().also { b.compress(format, 90, it) }.toByteArray()
    }

    private suspend fun add(noteId: Long, bytes: ByteArray = picture(), mime: String = "image/png", shrink: Boolean = false): String {
        val r = store.add(noteId, mime, shrink) { bytes.inputStream() }
        return (r as AddResult.Added).link
    }

    private suspend fun text(id: Long) = repo.note(id)!!.content
    private suspend fun rows(id: Long) = db.attachments().forNote(id)
    private suspend fun synced(remoteId: Long) = db.notes().byRemoteId(accountId, remoteId.toString())!!.id
    private fun serverText(remoteId: Long) = server.content(remoteId)!!
    private fun days(n: Int) = n * 24L * 60 * 60 * 1000

    @Test
    fun aPictureInASyncedNoteIsSentOnceAndItsLinkStays() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        assertTrue(link, link.matches(Regex("""\.attachments\.1/IMG_\d{8}_\d{6}\.png""")))
        repo.saveContent(id, "Shelf\n\n![]($link)\n")
        sync.sync()
        assertEquals(listOf("UPLOAD 1 ${link.substringAfter('/')}"), server.fileCalls)
        assertEquals(listOf("PUT 1"), server.writes) // the text once; no second send for the link
        assertEquals("Shelf\n\n![]($link)\n", serverText(1))
        assertTrue(server.files.containsKey(1L to link))
        assertEquals(PictureState.UPLOADED, rows(id).single().state)
        sync.sync()
        assertEquals(1, server.fileCalls.size)
    }

    @Test
    fun aNewNoteIsCreatedThenItsPictureSentThenItsLinkCorrected() = runTest {
        val id = repo.createNote(accountId, "", "")
        val link = add(id)
        assertTrue(link, link.startsWith(".attachments.new/IMG_"))
        val name = link.substringAfter('/')
        repo.saveContent(id, "Trip\n\n![]($link)\n")
        val r = sync.sync()
        assertTrue(r.toString(), r is SyncResult.Done)
        assertEquals(listOf("POST", "PUT 100"), server.writes)
        assertEquals(listOf("UPLOAD 100 $name"), server.fileCalls)
        val corrected = "Trip\n\n![](.attachments.100/$name)\n"
        assertEquals(corrected, serverText(100))
        assertEquals("the phone keeps the corrected text", corrected, text(id))
        assertEquals(NoteState.SYNCED, repo.note(id)!!.state)
        assertTrue(db.issues().all(accountId).isEmpty())
        // Both forms of the link show the picture.
        assertTrue(store.get(id, link) is PictureResult.Ready)
        assertTrue(store.get(id, ".attachments.100/$name") is PictureResult.Ready)
        assertTrue(server.fileCalls.none { it.startsWith("GET") })
    }

    @Test
    fun anOlderNotesAppsOwnNameIsFollowed() = runTest {
        server.oldPictureNames = true
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "Shelf\n![]($link)\nend")
        sync.sync()
        val serverName = server.files.keys.single().second
        assertFalse(serverName.startsWith(".attachments"))
        assertEquals("Shelf\n![]($serverName)\nend", serverText(1))
        assertEquals(serverText(1), text(id))
        assertEquals(listOf("PUT 1", "PUT 1"), server.writes)
    }

    @Test
    fun aTakenNameGetsTheServersNumberWrittenForALink() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        server.files[1L to link] = byteArrayOf(1) // a picture of that name is there already (from the web page)
        repo.saveContent(id, "![]($link)")
        sync.sync()
        val expected = link.removeSuffix(".png") + "%20%281%29.png" // "IMG_… (1).png", spaces written as %20
        assertEquals("![]($expected)", serverText(1))
        assertTrue(store.get(id, expected) is PictureResult.Ready)
    }

    @Test
    fun offlineThePictureWaits() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "Shelf ![]($link)")
        server.failFiles = BackendException.Unreachable(IOException("no network"))
        val r = sync.sync()
        assertEquals(SyncFailure.OFFLINE, (r as SyncResult.Failed).reason)
        assertEquals("the note itself went", "Shelf ![]($link)", serverText(1))
        assertEquals(PictureState.PENDING, rows(id).single().state)
        server.failFiles = null
        sync.sync()
        assertEquals(PictureState.UPLOADED, rows(id).single().state)
        assertEquals(1, server.files.size)
    }

    @Test
    fun aPictureTakenOutAgainIsNotSent() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        add(id)
        repo.saveContent(id, "Shelf and no picture")
        sync.sync()
        assertTrue(server.fileCalls.isEmpty())
        assertEquals(PictureState.PENDING, rows(id).single().state)
    }

    @Test
    fun typingWhileTheCorrectedTextIsSentIsKept() = runTest {
        val id = repo.createNote(accountId, "", "")
        val link = add(id)
        val typed = "Trip\n\n![]($link)\n"
        repo.saveContent(id, typed)
        // While the corrected text is being sent, more is typed (the editor still shows the placeholder).
        var once = true
        server.onWrite = { w ->
            if (w.startsWith("PUT") && once) {
                once = false
                repo.saveContent(id, typed + "more\n")
            }
        }
        sync.sync()
        val name = link.substringAfter('/')
        assertEquals("Trip\n\n![](.attachments.100/$name)\nmore\n", serverText(100))
        assertEquals(serverText(100), text(id))
        assertEquals(NoteState.SYNCED, repo.note(id)!!.state)
        assertTrue(db.notes().observeConflictCopies(id).first().isEmpty())
        assertTrue(db.issues().all(accountId).isEmpty())
    }

    @Test
    fun anEditorThatMissedTheCorrectionMakesNoConflictCopy() = runTest {
        server.oldPictureNames = true // the server renames the picture, so the link is corrected
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        val typed = "Shelf\n![]($link)\n"
        repo.saveContent(id, typed)
        // The editor follows the note until the corrected text comes in while you type: its version then is the
        // one after the first send.
        var editorEtag: String? = null
        server.onWrite = { w -> if (w == "PUT 1" && server.writes.size == 1) editorEtag = server.notes[1L]!!.etag }
        sync.sync()
        val corrected = serverText(1)
        assertFalse(corrected.contains(link))
        assertEquals(corrected, text(id))
        // What you typed is saved on the text the editor showed: the database has the corrected one meanwhile.
        repo.saveContent(id, typed + "typed\n", expected = typed, base = EditBase(editorEtag, typed))
        sync.sync()
        assertEquals(corrected + "typed\n", serverText(1))
        assertTrue(db.notes().observeConflictCopies(id).first().isEmpty())
        assertTrue(db.issues().all(accountId).isEmpty())
    }

    @Test
    fun picturesFromTheServerAreDownloadedOnceWhenShown() = runTest {
        val bytes = picture(10, 10)
        server.put(1, "![](.attachments.1/web.png)\n![](.attachments.1/my%20pic.png)", 100)
        server.files[1L to ".attachments.1/web.png"] = bytes
        server.files[1L to ".attachments.1/my pic.png"] = bytes
        sync.sync()
        val id = synced(1)
        val r = store.get(id, ".attachments.1/web.png") as PictureResult.Ready
        assertArrayEquals(bytes, r.file.readBytes())
        assertEquals("image/png", r.mimeType)
        store.get(id, ".attachments.1/web.png")
        assertEquals(listOf("GET 1 .attachments.1/web.png"), server.fileCalls)
        assertEquals(PictureState.DOWNLOADED, rows(id).single().state)
        assertTrue(store.get(id, ".attachments.1/my%20pic.png") is PictureResult.Ready)
        assertEquals("GET 1 .attachments.1/my pic.png", server.fileCalls.last())

        assertEquals(PictureResult.Missing(MissingReason.NOT_ON_SERVER), store.get(id, ".attachments.1/gone.png"))
        assertEquals(PictureResult.Missing(MissingReason.NOT_A_FILE), store.get(id, "https://example.org/a.png"))
        server.failFiles = BackendException.Unreachable(IOException("no network"))
        assertEquals(PictureResult.Missing(MissingReason.OFFLINE), store.get(id, ".attachments.1/other.png"))
        // Downloaded pictures are never sent back.
        server.failFiles = null
        sync.sync()
        assertTrue(server.fileCalls.none { it.startsWith("UPLOAD") })
    }

    @Test
    fun anOldNotesAppServesNoPictures() = runTest {
        server.info = ServerInfo("1.3", "Notes", ".md")
        server.put(1, "![](a.png)", 100)
        sync.sync()
        assertEquals("1.3", db.accounts().get(accountId)!!.apiVersion)
        val id = synced(1)
        assertEquals(PictureResult.Missing(MissingReason.NOT_SUPPORTED), store.get(id, "a.png"))
        val link = add(id)
        repo.saveContent(id, "![]($link)")
        sync.sync()
        assertTrue(server.fileCalls.isEmpty())
        assertEquals(PictureState.PENDING, rows(id).single().state)
    }

    @Test
    fun anUpdatedNotesAppTakesPicturesFromTheNextDay() = runTest {
        server.info = ServerInfo("1.3", "Notes", ".md")
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "Shelf\n\n![]($link)")
        server.info = ServerInfo("1.4", "Notes", ".md")
        sync.sync()
        assertTrue("not asked again within a day", server.fileCalls.isEmpty())
        time += NotesSync.SERVER_CHECK_EVERY
        sync.sync()
        assertEquals("1.4", db.accounts().get(accountId)!!.apiVersion)
        assertEquals(PictureState.UPLOADED, rows(id).single().state)
        assertTrue(server.content(1)!!.contains("![](.attachments.1/"))
    }

    @Test
    fun picturesNoNoteShowsAreDeletedAfter30Days() = runTest {
        server.put(1, "Shelf", 100)
        server.put(2, "![](.attachments.2/web.png)", 100)
        server.files[2L to ".attachments.2/web.png"] = picture()
        sync.sync()
        val id = synced(1)
        val webId = synced(2)
        val link = add(id)
        repo.saveContent(id, "Shelf\n![]($link)")
        sync.sync()
        store.get(webId, ".attachments.2/web.png")
        val files = (rows(id) + rows(webId)).map { File(dir, it.file) }
        assertTrue(files.all { it.exists() })
        // The pictures are taken out of both notes.
        repo.saveContent(id, "Shelf")
        repo.saveContent(webId, "no picture")
        sync.sync()
        time += days(1)
        sync.sync() // noted as unused from now
        time += days(29)
        sync.sync()
        assertEquals("not yet", 2, db.attachments().all(accountId).size)
        time += days(2)
        sync.sync()
        assertTrue(db.attachments().all(accountId).isEmpty())
        assertTrue(files.none { it.exists() })
        // Only the picture this phone sent is deleted on the server.
        assertEquals(listOf("DELETE-FILE 1 ${link}"), server.fileCalls.filter { it.startsWith("DELETE") })
        assertFalse(server.files.containsKey(1L to link))
        assertTrue(server.files.containsKey(2L to ".attachments.2/web.png"))
    }

    @Test
    fun aPictureShownAgainIsKept() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "![]($link)")
        sync.sync()
        repo.saveContent(id, "gone")
        sync.sync()
        time += days(1)
        sync.sync()
        assertTrue(rows(id).single().unlinkedSince != null)
        repo.saveContent(id, "back ![]($link)") // Undo, or pasted again
        time += days(1)
        sync.sync()
        assertNull(rows(id).single().unlinkedSince)
        time += days(40)
        sync.sync()
        assertEquals(1, rows(id).size)
    }

    @Test
    fun aDeletedNoteTakesItsPicturesAlong() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "![]($link)")
        sync.sync()
        val file = File(dir, rows(id).single().file)
        repo.delete(id)
        repo.finishDeletes()
        sync.sync()
        assertTrue(db.attachments().all(accountId).isEmpty())
        assertTrue(server.files.isEmpty()) // the server deletes them with the note
        time += days(1)
        sync.sync()
        assertFalse(file.exists())
    }

    @Test
    fun notesKeptOnThePhoneTakeTheirPicturesToNextcloud() = runTest {
        repo.removeAccount(accountId)
        val local = repo.createLocalAccount()
        val id = repo.createNote(local, "", "")
        val link = add(id)
        assertTrue(link.startsWith(".attachments.new/"))
        repo.saveContent(id, "Kept here\n![]($link)")
        assertTrue(repo.turnLocalIntoServer(local, AccountEntity(type = AccountType.NEXTCLOUD, displayName = "a", serverUrl = "https://test", userName = "a", apiVersion = "1.4")) {})
        accountId = local
        sync.sync()
        assertEquals(listOf("POST", "PUT 100"), server.writes)
        assertEquals("Kept here\n![](.attachments.100/${link.substringAfter('/')})", serverText(100))
        assertEquals(serverText(100), text(id))
    }

    @Test
    fun aNoteDeletedOnTheServerWhileChangedSendsItsPicturesAgain() = runTest {
        server.put(1, "Shelf", 100)
        sync.sync()
        val id = synced(1)
        val link = add(id)
        repo.saveContent(id, "![]($link)")
        sync.sync()
        server.notes.remove(1L)
        server.files.clear()
        repo.saveContent(id, "![]($link)\nchanged")
        sync.sync()
        val newId = repo.note(id)!!.remoteId!!.toLong()
        assertEquals("![](.attachments.$newId/${link.substringAfter('/')})\nchanged", serverText(newId))
        assertTrue(server.files.containsKey(newId to ".attachments.$newId/${link.substringAfter('/')}"))
    }

    @Test
    fun makingSmallerTurnsUprightAndDropsDetails() = runTest {
        val id = repo.createNote(accountId, "", "")
        // A photo 3000 × 1000 whose camera says "turn 90° to show".
        val photo = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "photo-${UUID.randomUUID()}.jpg")
        photo.writeBytes(picture(3000, 1000, Bitmap.CompressFormat.JPEG, Color.BLUE))
        ExifInterface(photo.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "48/1,51/1,0/1")
            saveAttributes()
        }
        val small = add(id, photo.readBytes(), "image/jpeg", shrink = true)
        assertTrue(small.endsWith(".jpg"))
        val stored = File(dir, rows(id).single().file)
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(stored.path, b)
        assertEquals(667, b.outWidth)
        assertEquals(2000, b.outHeight)
        assertNull(ExifInterface(stored.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))

        // Kept as it is: the same bytes.
        add(id, photo.readBytes(), "image/jpeg", shrink = false)
        assertArrayEquals(photo.readBytes(), File(dir, rows(id).last().file).readBytes())
        assertTrue("two pictures of the same second get _2", rows(id).last().target.contains("_2.jpg"))

        // A PNG stays a PNG; a text file is no picture; over 50 MB is refused.
        assertTrue(add(id, picture(), "image/png", shrink = true).endsWith(".png"))
        assertEquals(AddResult.NotAPicture, store.add(id, "text/plain", true) { "hello".byteInputStream() })
        val huge = object : InputStream() {
            var left = 50L * 1024 * 1024 + 1
            override fun read(): Int = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(len.toLong(), left).toInt()
                left -= n
                return n
            }
        }
        assertEquals(AddResult.TooBig, store.add(id, "image/jpeg", false) { huge })
        assertEquals(3, rows(id).size)
        assertTrue("no pieces left behind", dir.listFiles()!!.none { it.name.endsWith(".part") })
        photo.delete()
    }
}
