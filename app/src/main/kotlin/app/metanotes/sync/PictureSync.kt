package app.metanotes.sync

import androidx.room.withTransaction
import app.metanotes.backend.BackendException
import app.metanotes.backend.NotesBackend
import app.metanotes.backend.ServerInfo
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.PictureState
import app.metanotes.data.db.StoredText
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureLinks
import app.metanotes.pictures.UploadProgress

/**
 * The picture part of a sync (see `in-work/phase2b-plan.md`):
 * - **Sending.** After the notes are sent, each picture added on the phone goes to the server, once its note has
 *   a server id and as long as the note's text still shows it. If the server names it differently from the link
 *   in the text (a note that had no server id yet, or an older Notes app's own names), the note is marked to be
 *   sent again: the link is corrected in the text that is sent ([corrections]), and only then on the phone.
 * - **Clean-up**, once a day: a picture no note of the account has shown for 14 days (counted only while its
 *   note is in step with the server) is deleted, on the server too if this phone sent it.
 */
internal class PictureSync(
    private val db: NotesDatabase,
    private val files: PictureFiles,
    private val progress: UploadProgress,
    private val issues: SyncIssues,
) {
    /**
     * The link changes to make in the text of note [noteId] before it is sent (and before comparing it with the
     * server's version): placeholder or guessed name → the name the server gave.
     */
    suspend fun corrections(noteId: Long): Map<String, String> =
        db.attachments().forNote(noteId)
            .filter { it.serverTarget != null && it.serverTarget != it.target }
            .associate { it.target to it.serverTarget!! }

    /** What [send] did: notes whose links must be corrected (sent again), and pictures that failed. */
    data class Sent(val uploaded: Int, val notesToCorrect: Int, val failed: Int)

    /** Sends the pictures waiting on this phone. A lost connection stops it (and the run); other failures are noted. */
    suspend fun send(account: AccountEntity, backend: NotesBackend): Sent {
        if (account.apiVersion != null && !ServerInfo.supportsPictures(account.apiVersion)) return Sent(0, 0, 0)
        val notes = db.notes()
        var uploaded = 0
        var correct = 0
        var failed = 0
        for (p in db.attachments().pending(account.id)) {
            val note = notes.get(p.noteId) ?: continue
            val remoteId = note.remoteId ?: continue // not on the server yet: after the note is created
            if (note.state == NoteState.DELETED || note.state == NoteState.CONFLICT_COPY || note.readOnly) continue
            // Taken out of the text again (or undone): not sent. The clean-up removes it after a while.
            if (!PictureLinks.links(StoredText.decode(note.content), p.target)) continue
            val file = files.file(p.file)
            if (!file.exists()) continue
            val path = try {
                backend.uploadAttachment(remoteId, PictureLinks.fileName(p.target), p.mimeType, file) { sent, total ->
                    if (total > 0) progress.set(p.id, sent.toFloat() / total)
                }
            } catch (e: BackendException.Unsupported) {
                return Sent(uploaded, correct, failed) // an old Notes app: nothing to send pictures to
            } catch (e: BackendException.NotFound) {
                continue // the note is gone on the server: reading the list settles it
            } catch (e: BackendException) {
                when (e) {
                    is BackendException.Locked -> issues.report(account.id, note.id, SyncIssueKind.FILE_LOCKED, "A picture could not be sent: the note's folder is locked (423)")
                    is BackendException.NotWritable, is BackendException.BadAnswer ->
                        issues.report(account.id, note.id, SyncIssueKind.REFUSED, "A picture could not be sent: " + (e.message ?: "refused"))
                    else -> throw e
                }
                failed++
                continue
            } finally {
                progress.done(p.id)
            }
            val link = PictureLinks.encodePath(path)
            val needsCorrection = db.withTransaction {
                val row = db.attachments().get(p.id) ?: return@withTransaction false
                db.attachments().update(row.copy(serverTarget = link, state = PictureState.UPLOADED, unlinkedSince = null))
                if (link == row.target) return@withTransaction false
                // The text must change: a note in step is marked to be sent (with the server's text as its base).
                val n = notes.get(row.noteId) ?: return@withTransaction false
                if (n.state == NoteState.SYNCED) {
                    notes.update(n.copy(state = NoteState.DIRTY, baseContent = n.content, baseFolder = n.folder, baseFavourite = n.favourite))
                }
                true
            }
            uploaded++
            if (needsCorrection) correct++
        }
        return Sent(uploaded, correct, failed)
    }

    /**
     * The daily clean-up (after the list was read, so the phone is in step). Server deletions that fail are
     * tried again the next day. Returns how many pictures went.
     */
    suspend fun cleanUp(account: AccountEntity, backend: NotesBackend?, now: Long): Int {
        var removed = 0
        val dao = db.attachments()
        for (a in dao.all(account.id)) {
            val linked = dao.notesMentioning(account.id, a.target) > 0 ||
                (a.serverTarget != null && dao.notesMentioning(account.id, a.serverTarget) > 0)
            if (linked) {
                if (a.unlinkedSince != null) dao.update(a.copy(unlinkedSince = null))
                continue
            }
            val note = db.notes().get(a.noteId)
            // Changes not sent yet: the phone's text is not the last word. Counted again once it is.
            if (note != null && note.state != NoteState.SYNCED) continue
            val since = a.unlinkedSince
            if (since == null) {
                dao.update(a.copy(unlinkedSince = now))
                continue
            }
            if (now - since < UNUSED_FOR) continue
            val serverLink = a.serverTarget
            val remoteId = note?.remoteId
            if (a.state == PictureState.UPLOADED && serverLink != null && remoteId != null && backend != null) {
                try {
                    backend.deleteAttachment(remoteId, PictureLinks.serverPath(serverLink)) // deleted, gone or "can't": all fine
                } catch (e: BackendException) {
                    if (e is BackendException.Unreachable || e is BackendException.Unauthorized || e is BackendException.Untrusted) throw e
                    continue // refused now (locked, read-only…): tomorrow
                }
            }
            dao.delete(a.id)
            files.file(a.file).delete()
            removed++
        }
        files.sweep(dao.allFiles().toHashSet(), now)
        return removed
    }

    companion object {
        /** A picture no note shows for this long is deleted (Nextcloud's trash bin then keeps it about 30 days more). */
        const val UNUSED_FOR = 14L * 24 * 60 * 60 * 1000

        /** The clean-up runs at most this often. */
        const val CLEAN_UP_EVERY = 24L * 60 * 60 * 1000
    }
}
