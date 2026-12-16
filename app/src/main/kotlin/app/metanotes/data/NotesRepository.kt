package app.metanotes.data

import androidx.room.withTransaction
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.FolderEntity
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NoteSummary
import app.metanotes.data.db.SearchRow
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.IssueRow
import app.metanotes.data.db.StoredText
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.data.db.WaitingNote
import app.metanotes.editor.core.LineDiff
import app.metanotes.editor.core.NoteTitle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Everything the screens do with notes and folders goes through here, into the database. Sync reads the states
 * this sets: a change to a note of a server account marks it to be sent (and asks for a sync a few seconds
 * later); local notes stay SYNCED.
 */
@Singleton
class NotesRepository @Inject constructor(
    private val db: NotesDatabase,
    private val clock: Clock,
    private val syncRequests: SyncRequests = SyncRequests { },
    private val holds: DeleteHolds = DeleteHolds { false },
) {
    private val accounts = db.accounts()
    private val notes = db.notes()
    private val folders = db.folders()

    val currentAccount: Flow<AccountEntity?> = accounts.observeCurrent()

    /** "Use without a server": the notes stay on this phone. */
    suspend fun createLocalAccount(): Long = db.withTransaction {
        accounts.current()?.id ?: accounts.insert(AccountEntity(type = AccountType.LOCAL, displayName = "This phone"))
    }

    /**
     * Adds a server account (the server was checked first). There is one set of notes at a time, so this only
     * works while there is no account yet. Returns the new account's id, or null if there already is one.
     * [beforeCommit] runs with the new id before the account becomes visible (to store its password); if it
     * fails, no account is made.
     */
    suspend fun createServerAccount(account: AccountEntity, beforeCommit: suspend (Long) -> Unit = {}): Long? = db.withTransaction {
        if (accounts.current() != null) return@withTransaction null
        val id = accounts.insert(account.copy(id = 0))
        beforeCommit(id)
        id
    }

    /** Stores changed account details (server settings, list bookmarks). */
    suspend fun updateAccount(account: AccountEntity) = accounts.update(account)

    /** Removes an account and everything of it on this phone (its notes, folders and sync issues). */
    suspend fun removeAccount(id: Long) = accounts.delete(id)

    /** After logging in again: the "login no longer valid" and "certificate" entries are settled. */
    suspend fun clearLoginIssues(accountId: Long) =
        db.issues().clearAccountWide(accountId, listOf(SyncIssueKind.LOGIN_REVOKED.name, SyncIssueKind.CERTIFICATE.name))

    /** How many notes with text the account has (for "Upload your 12 notes to Nextcloud?"). */
    suspend fun notesWithText(accountId: Long): Int = notes.countWithText(accountId)

    /**
     * "Sync with Nextcloud" from notes kept on this phone (one set of notes at a time): the local account
     * becomes [server]'s account, and every note on the phone becomes a new note for the server, sent at the
     * next sync. Folders stay, and so do pictures: each is sent after its note, and its link corrected to the
     * server's place. [beforeCommit] stores the password inside the same step. False if the current account is
     * not that local account.
     */
    suspend fun turnLocalIntoServer(accountId: Long, server: AccountEntity, beforeCommit: suspend (Long) -> Unit): Boolean =
        db.withTransaction {
            val a = accounts.current()
            if (a == null || a.id != accountId || a.type != AccountType.LOCAL) return@withTransaction false
            notes.purgeDeleted(accountId)
            notes.markAllNew(accountId)
            db.attachments().sendAllAgain(accountId)
            // Tasks stay as they were: lists made on this phone stay on this phone (choice 30).
            accounts.update(server.copy(id = accountId, listEtag = null, lastModified = null, chunkCursor = null, lastFullSync = null, tasksOn = a.tasksOn))
            beforeCommit(accountId)
            true
        }

    /**
     * Log out, keeping the notes: the account becomes a set of notes on this phone only. Every note stays as it
     * is on the phone (changes not sent stay in the text), conflict copies become normal notes, and nothing is
     * read-only any more. Sync issues go.
     */
    suspend fun turnServerIntoLocal(accountId: Long) = db.withTransaction {
        val a = accounts.get(accountId) ?: return@withTransaction
        notes.purgeDeleted(accountId)
        notes.markAllLocal(accountId)
        keepTasksOnPhone(db, accountId)
        db.issues().deleteAll(accountId)
        accounts.update(AccountEntity(id = a.id, type = AccountType.LOCAL, displayName = "This phone", tasksOn = a.tasksOn))
    }

    fun summaries(accountId: Long): Flow<List<NoteSummary>> =
        notes.observeSummaries(accountId).map { list -> list.map { it.copy(preview = StoredText.decode(it.preview)) } }

    /**
     * Searches titles and texts ([query] as made by `SearchText.indexQuery`), newest first. The texts come back
     * as typed. An empty query finds nothing.
     */
    fun search(accountId: Long, query: String, limit: Int = SEARCH_LIMIT): Flow<List<SearchRow>> =
        if (query.isBlank()) kotlinx.coroutines.flow.flowOf(emptyList())
        else notes.search(accountId, query, limit).map { list -> list.map { it.copy(content = StoredText.decode(it.content)) } }

    /** The note with its text as typed ([StoredText] undone). */
    fun observeNote(id: Long): Flow<NoteEntity?> = notes.observe(id).map { it?.decoded() }

    suspend fun note(id: Long): NoteEntity? = notes.get(id)?.decoded()

    private fun NoteEntity.decoded() =
        copy(content = StoredText.decode(content), baseContent = baseContent?.let(StoredText::decode))

    /** The conflict copies of a note (the phone's versions kept when both sides changed it), newest first. */
    fun conflictCopies(noteId: Long): Flow<List<Long>> = notes.observeConflictCopies(noteId)

    /** The conflict copies of a note that still wait for a choice on the conflict screen, newest first. */
    fun openConflicts(noteId: Long): Flow<List<Long>> = notes.observeOpenConflicts(noteId)

    // ---- sync status ----

    /** What the Sync status page lists under "Needs attention", oldest first. */
    fun issues(accountId: Long): Flow<List<IssueRow>> = db.issues().observeRows(accountId)

    /** Changes waiting to be sent, newest first. */
    fun waiting(accountId: Long): Flow<List<WaitingNote>> = notes.observeWaiting(accountId)

    /** "OK" on an issue that only told what happened (a note sent again, a deletion not made). */
    suspend fun dismissIssue(id: Long) = db.issues().delete(id)

    // ---- conflicts ----

    /**
     * Settles a conflict from the conflict screen. [copyId] is the conflict copy (the phone's version); its
     * note holds the server's. Nothing is thrown away: whatever is chosen, the version not chosen stays in
     * "Conflict copies" until you delete it (as the mockup says), and the copy no longer waits for a choice.
     * - [ConflictChoice.MERGE]: the note gets both versions' lines (shared lines once), for you to tidy.
     * - [ConflictChoice.USE_PHONE]: the note gets the phone's text; the copy now holds the server's.
     * - [ConflictChoice.USE_SERVER]: the texts stay as they are.
     * - [ConflictChoice.KEEP_BOTH]: the copy becomes a normal note of its own (sent to the server as new).
     * A changed note is saved as a normal edit, so the next sync sends it once, with `If-Match`.
     * Returns the note to open afterwards (null for Keep both, or if nothing could be done: the copy or its note
     * is gone, the conflict was settled already, or the note is read-only and the choice would change its text).
     */
    suspend fun resolveConflict(copyId: Long, choice: ConflictChoice): Long? {
        var send = false
        val open = db.withTransaction {
            val copy = notes.get(copyId) ?: return@withTransaction null
            if (copy.state != NoteState.CONFLICT_COPY) return@withTransaction null
            val note = copy.conflictOf?.let { notes.get(it) }?.takeIf { it.state != NoteState.DELETED }
            // Settled already (a second tap, a second screen): nothing more to do. A copy whose note is gone can
            // always be kept as a note.
            if (note != null && db.issues().conflictIssueCount(copyId) == 0) return@withTransaction null
            val result: Long? = when (choice) {
                ConflictChoice.KEEP_BOTH -> {
                    val local = accounts.get(copy.accountId)?.type == AccountType.LOCAL
                    notes.update(
                        copy.copy(
                            state = if (local) NoteState.SYNCED else NoteState.NEW,
                            conflictOf = null,
                            modified = clock.now(),
                            editCounter = copy.editCounter + 1,
                        ),
                    )
                    send = !local
                    null
                }
                ConflictChoice.USE_SERVER -> note?.id ?: return@withTransaction null
                ConflictChoice.USE_PHONE -> {
                    if (note == null || note.readOnly) return@withTransaction null
                    if (note.content != copy.content) {
                        notes.update(changed(note).copy(content = copy.content, title = copy.title))
                        notes.update(copy.copy(content = note.content, title = note.title, modified = note.modified))
                        send = true
                    }
                    note.id
                }
                ConflictChoice.MERGE -> {
                    if (note == null || note.readOnly) return@withTransaction null
                    val merged = LineDiff.combine(StoredText.decode(note.content), StoredText.decode(copy.content))
                    val stored = StoredText.encode(merged)
                    if (stored != note.content) {
                        notes.update(changed(note).copy(content = stored, title = NoteTitle.of(merged)))
                        send = true
                    }
                    note.id
                }
            }
            db.issues().clearForNote(copyId, CONFLICT_ISSUES)
            result ?: -1L
        }
        if (send) requestSync()
        return open?.takeIf { it >= 0 }
    }

    /** Every folder: those with notes, empty ones made on the phone, and the parents of both. Sorted A–Z. */
    fun folders(accountId: Long): Flow<List<String>> =
        combine(notes.observeNoteFolders(accountId), folders.observePaths(accountId)) { a, b ->
            val all = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
            for (p in a + b) {
                val parts = p.split('/')
                for (i in 1..parts.size) all.add(parts.take(i).joinToString("/"))
            }
            all.toList()
        }

    suspend fun createNote(accountId: Long, folder: String, content: String): Long {
        val account = accounts.current() ?: error("No account")
        check(account.id == accountId) { "Not the current account" }
        val now = clock.now()
        // (An empty new note is not sent: sync waits for its first text, and it is dropped if left empty.)
        if (content.isNotBlank()) requestSync(account)
        return notes.insert(
            NoteEntity(
                accountId = accountId,
                title = NoteTitle.of(content),
                content = StoredText.encode(content),
                folder = folder,
                modified = now,
                state = if (account.type == AccountType.LOCAL) NoteState.SYNCED else NoteState.NEW,
                editCounter = 1,
            ),
        )
    }

    /**
     * Saves the note's text as typed. The title follows the first line. Does nothing if the text is unchanged.
     *
     * The editor passes [expected], the text the database had when the editor last read or wrote it, and [base],
     * the server version its text grew from. If sync put a newer server version into the database meanwhile
     * (while you were typing), the typed text did not grow from that one: it is saved with the editor's base
     * instead, so sending it meets the server's newer version as a conflict, and both are kept. Without this,
     * the server's change would be silently replaced.
     */
    suspend fun saveContent(id: Long, content: String, expected: String? = null, base: EditBase? = null) {
        val saved = db.withTransaction {
            val note = notes.get(id) ?: return@withTransaction false
            if (note.readOnly) return@withTransaction false
            val stored = StoredText.encode(content)
            if (note.content == stored) return@withTransaction false
            val replacedBehindEditor = expected != null && base != null && note.remoteId != null &&
                StoredText.decode(note.content) != expected
            val updated = if (!replacedBehindEditor) {
                changed(note)
            } else {
                note.copy(
                    modified = clock.now(),
                    editCounter = note.editCounter + 1,
                    state = if (note.state == NoteState.SYNCED) NoteState.DIRTY else note.state,
                    etag = base!!.etag,
                    baseContent = StoredText.encode(base.content),
                    baseFolder = note.folder,
                    baseFavourite = note.favourite,
                )
            }
            notes.update(updated.copy(content = stored, title = NoteTitle.of(content)))
            true
        }
        if (saved) requestSync()
    }

    suspend fun setFavourite(id: Long, favourite: Boolean) {
        val saved = db.withTransaction {
            val note = notes.get(id) ?: return@withTransaction false
            if (note.favourite == favourite) return@withTransaction false
            notes.update(changed(note).copy(favourite = favourite))
            true
        }
        if (saved) requestSync()
    }

    suspend fun moveToFolder(id: Long, folder: String) {
        val saved = db.withTransaction {
            val note = notes.get(id) ?: return@withTransaction false
            if (note.readOnly) return@withTransaction false
            val path = normalizeFolder(folder)
            if (note.folder == path) return@withTransaction false
            notes.update(changed(note).copy(folder = path))
            true
        }
        if (saved) requestSync()
    }

    /** Moves the note out of the lists. Returns its state before, for [undoDelete]; null if there is no such note. */
    suspend fun delete(id: Long): NoteState? = db.withTransaction {
        val note = notes.get(id) ?: return@withTransaction null
        notes.setState(id, NoteState.DELETED)
        note.state
    }

    suspend fun undoDelete(id: Long, previous: NoteState) {
        val send = db.withTransaction { bringBack(id, previous) }
        if (send) requestSync()
    }

    /** "Undo" for [gone]: its folders and notes come back as they were. */
    suspend fun undoDelete(gone: Undoable.NotesDeleted) {
        db.withTransaction {
            if (accounts.get(gone.accountId) == null) return@withTransaction // logged out meanwhile
            for (f in gone.folders) folders.insert(FolderEntity(gone.accountId, f))
            for ((id, previous) in gone.notes) bringBack(id, previous)
        }
        requestSync()
    }

    /**
     * A deleted note returns, with the state that fits what sync did to its row meanwhile: it may have got its
     * server id just then (it is compared and sent again, not made twice), or the server may have deleted it too
     * (it is sent as a new note). Returns true if there is something for sync to do.
     */
    private suspend fun bringBack(id: Long, previous: NoteState): Boolean {
        val n = notes.get(id) ?: return false
        if (n.state != NoteState.DELETED) return false
        val account = accounts.get(n.accountId) ?: return false
        val state = when {
            previous == NoteState.CONFLICT_COPY -> NoteState.CONFLICT_COPY
            account.type == AccountType.LOCAL -> NoteState.SYNCED
            n.remoteId == null -> NoteState.NEW
            previous == NoteState.SYNCED -> NoteState.SYNCED
            else -> NoteState.DIRTY
        }
        notes.setState(id, state)
        // A list read meanwhile passed over this note: read the whole list again, in case the server's copy changed.
        if (state == NoteState.SYNCED && account.type != AccountType.LOCAL) {
            accounts.update(account.copy(listEtag = null, lastModified = null, chunkCursor = null))
        }
        return state != NoteState.CONFLICT_COPY
    }

    /**
     * The Undo time is over: removes deleted notes for good where nothing needs to be told to a server (every
     * deleted note of a local account, and deleted notes that never reached the server), and asks sync to send
     * the other deletions. Notes an Undo bar still offers are left alone.
     */
    suspend fun finishDeletes() {
        val account = db.withTransaction {
            val account = accounts.current() ?: return@withTransaction null
            for (id in notes.deletedUnsent(account.id)) if (!holds.isHeld(id)) notes.delete(id)
            account
        }
        if (account != null) requestSync(account)
    }

    /** Removes a note that was made and left empty in the same visit. */
    suspend fun discardEmpty(id: Long) {
        val note = note(id) ?: return
        if (note.content.isBlank() && note.remoteId == null) notes.delete(id)
    }

    // ---- folders ----

    suspend fun createFolder(accountId: Long, path: String): String? {
        val p = normalizeFolder(path)
        if (p.isEmpty()) return null
        folders.insert(FolderEntity(accountId, p))
        return p
    }

    /**
     * Renames a folder and its sub-folders (the new name may also move it under another folder). On a server
     * this changes the category of each note in it, sent at the next sync. Notes that are read-only on the
     * server can't move: they stay in the old folder (which then stays too).
     */
    suspend fun renameFolder(accountId: Long, from: String, to: String): Boolean = db.withTransaction {
        val old = normalizeFolder(from)
        val new = normalizeFolder(to)
        if (old.isEmpty() || new.isEmpty() || old == new || new.startsWith("$old/")) return@withTransaction false
        fun moved(path: String) = if (path == old) new else new + path.substring(old.length)
        for (n in notes.inFolder(accountId, old)) if (!n.readOnly) notes.update(changed(n).copy(folder = moved(n.folder)))
        val paths = folders.pathsInTree(accountId, old)
        folders.deleteTree(accountId, old)
        for (p in paths) folders.insert(FolderEntity(accountId, moved(p)))
        true
    }.also { if (it) requestSync() }

    /**
     * Deletes a folder and its sub-folders; their notes are deleted too, or moved to "No folder". Notes that are
     * read-only on the server can be neither deleted nor moved: they stay (and so does their folder).
     * [hold] is told the notes before they are marked deleted. Returns what went, for [undoDelete].
     */
    suspend fun deleteFolder(
        accountId: Long,
        path: String,
        deleteNotes: Boolean,
        hold: (List<Long>) -> Unit = {},
    ): Undoable.NotesDeleted = db.withTransaction {
        val p = normalizeFolder(path)
        if (p.isEmpty()) return@withTransaction Undoable.NotesDeleted(accountId, emptyMap())
        val inside = notes.inFolder(accountId, p).filter { !it.readOnly && it.state != NoteState.DELETED }
        if (deleteNotes) hold(inside.map { it.id })
        for (n in inside) {
            if (deleteNotes) notes.setState(n.id, NoteState.DELETED) else notes.update(changed(n).copy(folder = ""))
        }
        val paths = folders.pathsInTree(accountId, p)
        folders.deleteTree(accountId, p)
        Undoable.NotesDeleted(accountId, if (deleteNotes) inside.associate { it.id to it.state } else emptyMap(), paths)
    }.also { finishDeletes() }

    suspend fun notesInFolder(accountId: Long, path: String): Int =
        notes.inFolder(accountId, normalizeFolder(path)).count { it.state != NoteState.DELETED && it.state != NoteState.CONFLICT_COPY }

    /**
     * A note after a change on the phone: newer time, one more edit, and marked to be sent if it belongs to a
     * server. On the first change after a sync, the note as the server had it (text, folder, favourite) is kept
     * as the base. Works on the row as stored (text kept in its [StoredText] form).
     */
    private suspend fun changed(note: NoteEntity): NoteEntity {
        val account = accounts.current()
        val local = account == null || account.type == AccountType.LOCAL
        if (local || note.state != NoteState.SYNCED) {
            return note.copy(modified = clock.now(), editCounter = note.editCounter + 1)
        }
        return note.copy(
            modified = clock.now(),
            editCounter = note.editCounter + 1,
            state = NoteState.DIRTY,
            baseContent = note.content,
            baseFolder = note.folder,
            baseFavourite = note.favourite,
        )
    }

    private suspend fun requestSync(account: AccountEntity? = null) {
        val a = account ?: accounts.current() ?: return
        if (a.type != AccountType.LOCAL) syncRequests.changed()
    }

    companion object {
        /** The most search results shown (newest first). */
        const val SEARCH_LIMIT = 200

        private val CONFLICT_ISSUES = listOf(SyncIssueKind.TWO_VERSIONS, SyncIssueKind.REFUSED).map { it.name }

        /** "  Work / Clients/ " → "Work/Clients": no empty parts, no spaces around the slashes. */
        fun normalizeFolder(path: String): String =
            path.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")
    }
}

/** The four answers of the conflict screen. */
enum class ConflictChoice { MERGE, USE_PHONE, USE_SERVER, KEEP_BOTH }

/** The server version an editor's text grew from: its ETag and its text. */
data class EditBase(val etag: String?, val content: String)

/** Told when a note of a server account changed on the phone, so a sync runs soon. */
fun interface SyncRequests {
    fun changed()
}

/** The time, replaceable in tests. */
fun interface Clock {
    fun now(): Long
}
