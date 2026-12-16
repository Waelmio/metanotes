package app.metanotes.sync

import androidx.room.withTransaction
import app.metanotes.backend.BackendException
import app.metanotes.backend.DeleteResult
import app.metanotes.backend.ListRequest
import app.metanotes.backend.ListedNote
import app.metanotes.backend.NotesBackend
import app.metanotes.backend.RemoteNote
import app.metanotes.backend.UpdateResult
import app.metanotes.data.Clock
import app.metanotes.data.DeleteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.StoredText
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.editor.core.NoteTitle
import app.metanotes.pictures.PictureFiles
import app.metanotes.pictures.PictureLinks
import app.metanotes.pictures.UploadProgress
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How the last sync ended. */
sealed interface SyncResult {
    /**
     * The phone and the server are in step; [changed] notes were sent, added, changed or removed. [notSent] notes
     * could not be sent this time (file locked, refused by the server): they are tried again later.
     */
    data class Done(val changed: Int, val notSent: Int = 0) : SyncResult

    /** Nothing to send, and the server said nothing changed since the last sync. */
    data object NothingNew : SyncResult

    /** Not run, or stopped: "Only on Wi-Fi" is on and the phone isn't on Wi-Fi. It runs by itself once it is. */
    data object WaitsForWifi : SyncResult

    /** The account has no server (local only). */
    data object NoServer : SyncResult

    data class Failed(val reason: SyncFailure, val detail: String? = null) : SyncResult
}

enum class SyncFailure { OFFLINE, LOCAL_NETWORK, UNTRUSTED, LOGIN, LOCKED, NO_NOTES_APP, TOO_OLD, SERVER }

data class SyncStatus(
    val running: Boolean = false,
    val last: SyncResult? = null,
    /** When the last sync ended, in milliseconds. */
    val lastEnded: Long? = null,
)

/**
 * Keeps the phone and the server in step. The rules are in `in-work/phase2-plan.md`, "How sync works".
 *
 * One run, under a lock so only one runs at a time:
 * 1. **Send deletions.** A note deleted on the phone is deleted on the server only if the server still has the
 *    version the phone knew; if it changed there since, the note comes back with the server's text.
 * 2. **Send changes.** New notes are created; changed notes are sent with `If-Match` (only the parts that
 *    changed). If the server refuses because it changed too (412), phone, server and base are compared
 *    ([ConflictRules]): one side changed → that side wins; both changed the text → **both are kept** (the note
 *    takes the server's version and the phone's becomes a conflict copy). Typing during a send is never lost:
 *    the edit counter shows it, and the note stays to be sent again.
 * 3. **Read the list**, in pieces, with "only if changed" and "unchanged notes as ids only". Each piece is
 *    stored in one database step with where the next one starts, so a run stopped half-way carries on.
 *    Notes waiting to be sent are never overwritten here.
 * 4. Only after the last piece, which lists every note: notes the server no longer has are removed, unless
 *    they hold unsent changes (those are sent again as new notes).
 *
 * A failing note never stops the others; it is noted in `sync_issues` and tried again later. No connection,
 * a refused login and similar failures stop the run.
 */
@Singleton
class NotesSync @Inject constructor(
    private val db: NotesDatabase,
    private val backends: BackendProvider,
    private val clock: Clock,
    private val localNetwork: LocalNetworkCheck,
    private val holds: DeleteHolds = DeleteHolds { false },
    pictureFiles: PictureFiles = PictureFiles(File(System.getProperty("java.io.tmpdir"), "metanotes-no-pictures")),
    uploadProgress: UploadProgress = UploadProgress(),
    private val tasks: TasksSyncStep = TasksSyncStep.None,
) {
    private val lock = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status
    private val issues = SyncIssues(db, clock)
    private val pictures = PictureSync(db, pictureFiles, uploadProgress, issues)
    /** When each account's pictures were last cleaned up (once a day is enough). */
    private val lastCleanUp = HashMap<Long, Long>()
    /** When each account's server was last asked which Notes API it offers (once a day is enough). */
    private val lastServerCheck = HashMap<Long, Long>()

    // "Run once more" requests: many requests during a run become one more round.
    private val flags = Any()
    private var active = false
    private var again = false
    private var leftover = false

    /** If a sync is running, asks it to run one more round when it ends, and returns true. */
    fun runAgainIfRunning(): Boolean = synchronized(flags) {
        if (active) again = true
        active
    }

    /**
     * Runs [block] while no sync runs (and none starts): for turning an account from local to server or back,
     * which must not mix with a sync of the old kind.
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

    /** Forgets the last result (after logging in again or out), so screens don't show an old failure. */
    fun clearLast() {
        _status.update { it.copy(last = null) }
    }

    /** True (once) if a request came in that the last sync could not serve (it failed, or ran its rounds). */
    fun takeLeftover(): Boolean = synchronized(flags) { leftover.also { leftover = false } }

    /** Syncs the current account. Safe to call any time; a call during a run waits for it, then runs again. */
    suspend fun sync(chunkSize: Int = ListRequest.DEFAULT_CHUNK_SIZE): SyncResult = lock.withLock {
        synchronized(flags) {
            active = true
            again = false
        }
        _status.update { it.copy(running = true) }
        var result: SyncResult = SyncResult.NoServer
        var changed = 0
        var rounds = 0
        try {
            while (true) {
                result = try {
                    runOnce(chunkSize)
                } catch (e: BackendException) {
                    e.toFailure()
                }
                if (result is SyncResult.Done) changed += result.changed
                rounds++
                val more = synchronized(flags) {
                    val wanted = again
                    again = false
                    val go = wanted && result !is SyncResult.Failed && rounds < MAX_ROUNDS
                    if (!go) {
                        if (wanted) leftover = true
                        active = false
                    }
                    go
                }
                if (!more) break
            }
        } catch (e: CancellationException) {
            synchronized(flags) { active = false }
            _status.update { it.copy(running = false) }
            throw e
        }
        if (rounds > 1 && changed > 0) {
            result = when (val r = result) {
                is SyncResult.Done -> r.copy(changed = changed)
                SyncResult.NothingNew -> SyncResult.Done(changed)
                else -> r
            }
        }
        _status.value = SyncStatus(running = false, last = result, lastEnded = clock.now())
        result
    }

    private suspend fun runOnce(chunkSize: Int): SyncResult {
        val account = db.accounts().current() ?: return SyncResult.NoServer
        if (account.type == AccountType.LOCAL) return SyncResult.NoServer
        val backend = backends.backendFor(account) ?: return SyncResult.Failed(SyncFailure.LOGIN, "No password stored")
        if (localNetwork.blocked(account.serverUrl.orEmpty())) return SyncResult.Failed(SyncFailure.LOCAL_NETWORK)
        val run = Run(account.id, backend)
        val listed = try {
            run.sendDeletions()
            run.sendChanges()
            run.sendPictures(checkServer(account, backend))
            run.readList(account, chunkSize).also {
                if (it != null) {
                    run.cleanUpPictures(account)
                    // Tasks after notes, in the same run (Phase 3, choice 6).
                    db.accounts().get(account.id)?.let { fresh -> run.add(tasks.run(fresh, issues)) }
                }
            }
        } catch (e: BackendException.Unauthorized) {
            issues.report(account.id, null, SyncIssueKind.LOGIN_REVOKED, "The server refused the login (401)")
            throw e
        } catch (e: BackendException.Locked) {
            issues.report(account.id, null, SyncIssueKind.FILE_LOCKED, "The server's files are locked (423)")
            throw e
        } catch (e: BackendException.Untrusted) {
            issues.report(account.id, null, SyncIssueKind.CERTIFICATE, "The server's certificate is not trusted")
            throw e
        }
        if (listed == null) return SyncResult.NoServer // logged out meanwhile
        issues.runDone(account.id)
        if (run.sendAgain) synchronized(flags) { again = true }
        return if (run.changed == 0 && run.notSent == 0 && listed == ListOutcome.NOT_MODIFIED) SyncResult.NothingNew
        else SyncResult.Done(run.changed, run.notSent)
    }

    /**
     * Once a day per account, asks the server which Notes API it offers and keeps the answer, so pictures
     * become possible when the Notes app is updated (API 1.3 to 1.4), and stop if it goes back. Returns the
     * account as it is now. A failed check changes nothing: the rest of the sync shows any real problem.
     */
    private suspend fun checkServer(account: AccountEntity, backend: NotesBackend): AccountEntity {
        val now = clock.now()
        val last = lastServerCheck[account.id]
        if (last != null && now - last < SERVER_CHECK_EVERY) return account
        val info = try {
            backend.checkServer()
        } catch (e: BackendException) {
            if (e is BackendException.Unauthorized || e is BackendException.Locked || e is BackendException.Untrusted) throw e
            return account
        }
        lastServerCheck[account.id] = now
        return db.withTransaction {
            val stored = db.accounts().get(account.id) ?: return@withTransaction account
            val fresh = stored.copy(
                apiVersion = info.apiVersion,
                notesPath = info.notesPath ?: stored.notesPath,
                fileSuffix = info.fileSuffix ?: stored.fileSuffix,
            )
            if (fresh != stored) db.accounts().update(fresh)
            fresh
        }
    }

    private enum class ListOutcome { NOT_MODIFIED, READ }

    /** One run for one account: what it counted, and each step. */
    private inner class Run(private val accountId: Long, private val backend: NotesBackend) {
        private val notes = db.notes()
        var changed = 0
        var notSent = 0
        /** Something turned up that needs another round (a note deleted on the server to be sent again). */
        var sendAgain = false

        fun add(t: TaskCounts) {
            changed += t.changed
            notSent += t.notSent
            if (t.sendAgain) sendAgain = true
        }

        // ---- 1. deletions ----

        suspend fun sendDeletions() {
            // Deleted before it ever reached the server: nothing to tell it.
            db.withTransaction { for (id in notes.deletedUnsent(accountId)) if (!holds.isHeld(id)) notes.delete(id) }
            for (id in notes.toDelete(accountId)) {
                if (holds.isHeld(id)) continue // "Note deleted · Undo" is still offered
                val row = notes.get(id) ?: continue
                val remoteId = row.remoteId ?: continue
                val result = try {
                    backend.deleteNote(remoteId, row.etag)
                } catch (e: BackendException.NotWritable) {
                    val current = fetchFor(row) ?: continue
                    bringBack(row, current, SyncIssueKind.REFUSED, "Read-only on the server, so it can't be deleted")
                    continue
                } catch (e: BackendException) {
                    failed(row, e)
                    continue
                }
                when (result) {
                    DeleteResult.Deleted, DeleteResult.Gone -> {
                        db.withTransaction {
                            if (notes.get(id)?.state == NoteState.DELETED) notes.delete(id)
                        }
                        changed++
                    }
                    is DeleteResult.Changed ->
                        bringBack(row, result.current, SyncIssueKind.NOT_DELETED, "Changed on the server after it was deleted here, so it was kept")
                }
            }
        }

        /** A deletion the server didn't take: the note returns with the server's version. */
        private suspend fun bringBack(row: NoteEntity, server: RemoteNote, kind: SyncIssueKind, message: String) {
            val done = db.withTransaction {
                val now = notes.get(row.id) ?: return@withTransaction false
                if (now.state != NoteState.DELETED) return@withTransaction false // Undo was tapped meanwhile
                notes.update(fromServer(now, server))
                true
            }
            if (done) {
                issues.report(accountId, row.id, kind, message)
                changed++
            }
        }

        // ---- 2. changes (and pictures) ----

        /** Pictures added on the phone go to the server; notes whose links change are sent again at once. */
        suspend fun sendPictures(account: AccountEntity) {
            val sent = pictures.send(account, backend)
            notSent += sent.failed
            if (sent.notesToCorrect > 0) sendChanges()
        }

        /** The text to send for [row]: its picture links corrected to the server's names (see [PictureSync]). */
        private suspend fun outgoing(row: NoteEntity, text: String = row.content): String =
            if (row.readOnly) text else PictureLinks.correct(text, pictures.corrections(row.id))

        suspend fun cleanUpPictures(account: AccountEntity) {
            val now = clock.now()
            val last = lastCleanUp[account.id]
            if (last != null && now - last < PictureSync.CLEAN_UP_EVERY) return
            pictures.cleanUp(account, backend, now)
            lastCleanUp[account.id] = now
        }

        suspend fun sendChanges() {
            for (id in notes.toSend(accountId)) {
                var tries = 0
                var more = true
                while (more && tries < MAX_TRIES) {
                    tries++
                    more = sendOne(id)
                }
                // Still changing after several tries (someone keeps editing it on the server): next time.
                if (more) notSent++
            }
        }

        /** Sends one note. Returns true if it must be sent again at once (a merged version, a re-creation). */
        private suspend fun sendOne(id: Long): Boolean {
            val row = notes.get(id)?.decoded() ?: return false
            return when (row.state) {
                NoteState.NEW -> create(row)
                NoteState.DIRTY -> update(row)
                else -> false
            }
        }

        private suspend fun create(row: NoteEntity): Boolean {
            if (row.content.isBlank()) return false // an empty new note waits for its first text
            val text = outgoing(row)
            val r = try {
                backend.createNote(ConflictRules.forCreate(NoteVersion(text, row.folder, row.favourite)))
            } catch (e: BackendException) {
                failed(row, e)
                return false
            }
            stored(row, r, text)
            return false
        }

        private suspend fun update(row: NoteEntity): Boolean {
            val remoteId = row.remoteId ?: return false
            val text = outgoing(row)
            val phone = NoteVersion(text, row.folder, row.favourite)
            val base = BaseVersion(row.baseContent, row.baseFolder, row.baseFavourite)
            // A read-only note whose text or folder differs (it became read-only while you typed): the server
            // won't take it, so it goes the conflict way and the text is kept as a copy.
            if (row.readOnly && (phone.content != base.content || phone.folder != base.folder)) {
                val current = fetchFor(row) ?: return false
                return resolve(row, current, refused = true)
            }
            val changes = ConflictRules.changesToSend(phone, base, row.readOnly)
            if (changes.isEmpty) {
                // Changed and changed back: nothing to send.
                db.withTransaction {
                    val now = notes.get(row.id) ?: return@withTransaction
                    if (now.editCounter == row.editCounter && now.state == NoteState.DIRTY) notes.update(now.synced())
                }
                return false
            }
            val result = try {
                val etag = row.etag
                if (etag == null) UpdateResult.Conflict(backend.fetchNote(remoteId)) else backend.updateNote(remoteId, changes, etag)
            } catch (e: BackendException.NotFound) {
                return recreate(row.id)
            } catch (e: BackendException.NotWritable) {
                val current = fetchFor(row) ?: return false
                return resolve(row, current, refused = true)
            } catch (e: BackendException) {
                failed(row, e)
                return false
            }
            return when (result) {
                is UpdateResult.Saved -> {
                    stored(row, result.note, text)
                    false
                }
                is UpdateResult.Conflict -> resolve(row, result.current, refused = false)
            }
        }

        /**
         * The server took the note ([r] is its new version, [text] what was sent). If nothing was typed meanwhile
         * (edit counter unchanged), the note is in step, and holds the text sent (which differs from the phone's
         * only in corrected picture links). Otherwise the server's version becomes the new base and the note
         * stays to be sent: nothing typed is lost.
         */
        private suspend fun stored(sent: NoteEntity, r: RemoteNote, text: String) {
            db.withTransaction {
                val now = notes.get(sent.id) ?: return@withTransaction // logged out, or dropped while sending
                val folder = NotesRepository.normalizeFolder(r.folder)
                val updated = when {
                    now.state != NoteState.DELETED && now.editCounter == sent.editCounter -> now.copy(
                        title = if (text == sent.content) now.title else NoteTitle.of(text),
                        content = if (text == sent.content) now.content else StoredText.encode(text),
                        remoteId = r.remoteId,
                        etag = r.etag,
                        folder = folder,
                        favourite = r.favourite,
                        modified = r.modified,
                        readOnly = r.readOnly,
                    ).synced()
                    else -> now.copy(
                        remoteId = r.remoteId,
                        etag = r.etag,
                        // Deleted meanwhile: it stays deleted, now with the server's version (Undo then compares with it).
                        state = if (now.state == NoteState.DELETED) NoteState.DELETED else NoteState.DIRTY,
                        baseContent = if (r.error) now.baseContent else StoredText.encode(r.content),
                        baseFolder = folder,
                        baseFavourite = r.favourite,
                    )
                }
                notes.update(updated)
                if (updated.state == NoteState.DIRTY) sendAgain = true
            }
            issues.noteSent(sent.id)
            changed++
        }

        /**
         * The server has another version than the one the phone's change grew from (412), or refused the change
         * ([refused]: read-only). Compares phone, server and base; keeps both texts when both changed.
         * Returns true if the merged note must be sent again (with the server's ETag).
         */
        private suspend fun resolve(sent: NoteEntity, server: RemoteNote, refused: Boolean): Boolean {
            if (server.error) {
                // The server can't read its own copy: nothing to compare with. The phone's version waits.
                failed(sent, BackendException.BadAnswer(412, "The server can't read this note right now"))
                return false
            }
            var copyId: Long? = null
            val again = db.withTransaction {
                val raw = notes.get(sent.id) ?: return@withTransaction false
                // Deleted meanwhile: left as it is. Its old version makes the deletion find the server's change.
                if (raw.state == NoteState.DELETED || raw.state == NoteState.SYNCED) return@withTransaction false
                val now = raw.decoded()
                // Picture links corrected on both the phone's text and its base, so a correction the server
                // already has does not count as a change on both sides.
                val phone = NoteVersion(outgoing(now), now.folder, now.favourite)
                val baseText = now.baseContent?.let { outgoing(now, it) }
                val serverVersion = NoteVersion(server.content, NotesRepository.normalizeFolder(server.folder), server.favourite)
                val m = ConflictRules.merge(BaseVersion(baseText, now.baseFolder, now.baseFavourite), phone, serverVersion, server.readOnly || refused)
                if (m.keepPhoneCopy) {
                    copyId = notes.insert(
                        NoteEntity(
                            accountId = accountId,
                            title = NoteTitle.of(phone.content),
                            content = StoredText.encode(phone.content),
                            folder = phone.folder,
                            modified = now.modified,
                            state = NoteState.CONFLICT_COPY,
                            conflictOf = now.id,
                            editCounter = 1,
                        ),
                    )
                }
                val inStep = m.result == serverVersion
                val text = m.result.content
                notes.update(
                    raw.copy(
                        title = if (text == server.content) titleOf(server) else NoteTitle.of(text),
                        content = StoredText.encode(text),
                        folder = m.result.folder,
                        favourite = m.result.favourite,
                        // With a copy made, the note holds the server's text: it shows the server's time (the copy
                        // keeps the phone's), which the conflict screen tells apart.
                        modified = if (m.keepPhoneCopy) server.modified else maxOf(now.modified, server.modified),
                        etag = server.etag,
                        readOnly = server.readOnly,
                        serverError = false,
                        serverMessage = null,
                        state = if (inStep) NoteState.SYNCED else NoteState.DIRTY,
                        baseContent = if (inStep) null else StoredText.encode(server.content),
                        baseFolder = if (inStep) null else serverVersion.folder,
                        baseFavourite = if (inStep) null else serverVersion.favourite,
                    ),
                )
                !inStep
            }
            copyId?.let {
                if (refused || server.readOnly) issues.report(accountId, it, SyncIssueKind.REFUSED, "Read-only on the server: your version is kept as a copy")
                else issues.report(accountId, it, SyncIssueKind.TWO_VERSIONS, "Changed on the server and on this phone: both versions kept")
            }
            issues.noteSent(sent.id)
            changed++
            return again
        }

        /** Changed on the phone but deleted on the server: kept, and sent again as a new note. */
        private suspend fun recreate(id: Long): Boolean {
            val again = db.withTransaction {
                val now = notes.get(id) ?: return@withTransaction false
                if (now.state == NoteState.DELETED) {
                    if (holds.isHeld(id)) goneThere(now) else notes.delete(id) // deleted on both sides
                    return@withTransaction false
                }
                notes.update(asNew(now))
                db.attachments().sendAgain(id) // the server deleted its pictures with it
                true
            }
            if (again) issues.report(accountId, id, SyncIssueKind.RECREATED, "Deleted on the server while changed here: sent again as a new note")
            return again
        }

        /** Deleted on the server while "Note deleted · Undo" shows here: an Undo sends it as a new note. */
        private suspend fun goneThere(n: NoteEntity) {
            notes.update(asNew(n).copy(state = NoteState.DELETED))
            db.attachments().sendAgain(n.id)
        }

        /** The server's current version of a note, to settle a refused change; null if it can't be had now. */
        private suspend fun fetchFor(row: NoteEntity): RemoteNote? = try {
            backend.fetchNote(row.remoteId ?: return null)
        } catch (e: BackendException.NotFound) {
            if (row.state != NoteState.DELETED && recreate(row.id)) sendAgain = true
            null
        } catch (e: BackendException) {
            failed(row, e)
            null
        }

        /** One note failed: noted, and tried again later. A failure of the whole connection stops the run. */
        private suspend fun failed(row: NoteEntity, e: BackendException) {
            when (e) {
                is BackendException.Locked -> issues.report(accountId, row.id, SyncIssueKind.FILE_LOCKED, "The note's file is locked on the server (423)")
                is BackendException.BadAnswer -> issues.report(
                    accountId, row.id, SyncIssueKind.REFUSED,
                    if (e.code == 507) "The server is out of storage (507)" else e.message ?: "Refused (${e.code})",
                )
                is BackendException.NotFound, is BackendException.NotWritable -> issues.report(accountId, row.id, SyncIssueKind.REFUSED, e.message ?: "Refused")
                else -> throw e
            }
            notSent++
        }

        // ---- 3 and 4. the list ----

        /** Reads the server's list and stores it. Returns null if the account was removed meanwhile. */
        suspend fun readList(account: AccountEntity, chunkSize: Int): ListOutcome? {
            val start = db.accounts().get(account.id) ?: return null
            var cursor = start.chunkCursor
            var restarted = false
            while (true) {
                val request = ListRequest(start.listEtag, start.lastModified, cursor, chunkSize)
                val page = try {
                    backend.listNotes(request)
                } catch (e: BackendException.BadAnswer) {
                    // A saved cursor the server no longer knows (it was restarted, or a long time passed): start over once.
                    if (cursor == null || restarted || e.code != 400) throw e
                    restarted = true
                    cursor = null
                    continue
                }
                if (page.notModified) {
                    db.withTransaction {
                        val now = db.accounts().get(account.id) ?: return@withTransaction
                        db.accounts().update(now.copy(lastFullSync = clock.now(), chunkCursor = null))
                    }
                    return ListOutcome.NOT_MODIFIED
                }
                // Ids the phone doesn't know yet, listed without their text: fetch them one by one (outside the database step).
                val fetched = page.notes.filterIsInstance<ListedNote.Unchanged>()
                    .filter { notes.byRemoteId(accountId, it.remoteId) == null }
                    .mapNotNull { fetchOrNull(it.remoteId) }
                val stillThere = db.withTransaction {
                    val now = db.accounts().get(accountId) ?: return@withTransaction false // logged out meanwhile
                    for (n in page.notes) if (n is ListedNote.Full && store(n.note)) changed++
                    for (n in fetched) if (store(n)) changed++
                    if (page.isLast) changed += removeMissing(page.notes.mapTo(HashSet()) { it.remoteId })
                    db.accounts().update(
                        if (page.isLast) {
                            // The list's ETag answers "nothing changed?" next time only if this list came in one
                            // piece: the server gives each piece its own ETag, and only the first piece is asked.
                            val oneEtag = if (cursor == null) page.listEtag else null
                            now.copy(chunkCursor = null, listEtag = oneEtag, lastModified = page.lastModified, lastFullSync = clock.now())
                        } else {
                            now.copy(chunkCursor = page.nextCursor)
                        },
                    )
                    true
                }
                if (!stillThere) return null
                if (page.isLast) return ListOutcome.READ
                cursor = page.nextCursor
            }
        }

        private suspend fun fetchOrNull(remoteId: String): RemoteNote? = try {
            backend.fetchNote(remoteId)
        } catch (e: BackendException.NotFound) {
            null // deleted since the list was made
        }

        /** Stores the server's version of a note. Returns true if the phone's copy changed. */
        private suspend fun store(r: RemoteNote): Boolean {
            val local = notes.byRemoteId(accountId, r.remoteId)
            if (local == null) {
                notes.insert(fromServer(NoteEntity(accountId = accountId, title = "", content = "", modified = 0), r))
                return true
            }
            // Changes on the phone that the server hasn't had yet: not overwritten. Sending them meets this
            // server version as a conflict (412), settled by the rules above.
            if (local.state != NoteState.SYNCED) return false
            val updated = fromServer(local, r)
            if (updated == local) return false
            notes.update(updated)
            return true
        }

        /** After the last piece: settles notes the server no longer lists. Returns how many were removed. */
        private suspend fun removeMissing(listed: Set<String>): Int {
            var removed = 0
            for (ref in notes.remoteRefs(accountId)) {
                if (ref.remoteId in listed) continue
                when (ref.state) {
                    // Unchanged on the phone, or deleted on both sides: nothing to keep.
                    NoteState.SYNCED, NoteState.DELETED -> {
                        if (ref.state == NoteState.DELETED && holds.isHeld(ref.id)) {
                            notes.get(ref.id)?.let { goneThere(it) }
                            continue
                        }
                        notes.delete(ref.id)
                        removed++
                    }
                    // Changed on the phone but deleted on the server: kept, and sent again as a new note.
                    NoteState.DIRTY, NoteState.NEW -> {
                        notes.get(ref.id)?.let { notes.update(asNew(it)) }
                        db.attachments().sendAgain(ref.id)
                        issues.report(accountId, ref.id, SyncIssueKind.RECREATED, "Deleted on the server while changed here: sent again as a new note")
                        sendAgain = true
                    }
                    NoteState.CONFLICT_COPY -> Unit
                }
            }
            return removed
        }
    }

    /** The server's version of a note, over the phone's row [local] (text kept as is if the server can't read it). */
    private fun fromServer(local: NoteEntity, r: RemoteNote): NoteEntity {
        val folder = NotesRepository.normalizeFolder(r.folder)
        val base = local.copy(
            remoteId = r.remoteId,
            folder = folder,
            favourite = r.favourite,
            readOnly = r.readOnly,
            state = NoteState.SYNCED,
            baseContent = null,
            baseFolder = null,
            baseFavourite = null,
        )
        // The server can't read the file right now: keep the text the phone has, show the server's message.
        if (r.error) {
            val firstSeen = local.etag == null
            return base.copy(
                serverError = true,
                serverMessage = r.errorMessage,
                title = local.title.ifEmpty { r.title },
                etag = if (firstSeen) r.etag else local.etag,
                modified = if (firstSeen) r.modified else local.modified,
            )
        }
        return base.copy(
            title = titleOf(r),
            content = StoredText.encode(r.content),
            modified = r.modified,
            etag = r.etag,
            serverError = false,
            serverMessage = null,
        )
    }

    private fun NoteEntity.decoded() =
        copy(content = StoredText.decode(content), baseContent = baseContent?.let(StoredText::decode))

    private fun NoteEntity.synced() = copy(state = NoteState.SYNCED, baseContent = null, baseFolder = null, baseFavourite = null)

    /** A note to be sent again as a new note (the server deleted it). */
    private fun asNew(n: NoteEntity) = n.copy(
        remoteId = null,
        etag = null,
        state = NoteState.NEW,
        baseContent = null,
        baseFolder = null,
        baseFavourite = null,
        readOnly = false,
        serverError = false,
        serverMessage = null,
    )

    /** Like notes made on the phone, the title is the first line; the server's title only when there is no text. */
    private fun titleOf(r: RemoteNote) = if (r.error || r.content.isBlank()) r.title else NoteTitle.of(r.content)

    companion object {
        /** Rounds in one call when changes keep coming in during the run; more wait for the next request. */
        const val MAX_ROUNDS = 3

        /** Sends of one note in one round (412 → merged → sent again…), so a note that keeps changing can't loop. */
        const val MAX_TRIES = 3

        /** How often sync asks the server again which Notes API it offers (milliseconds). */
        const val SERVER_CHECK_EVERY = 24L * 60 * 60 * 1000

        /** For tests and the account screen: a short account label such as "alex@cloud.example.org". */
        fun label(account: AccountEntity): String =
            "${account.userName}@${account.serverUrl?.substringAfter("://")?.trimEnd('/')}"
    }
}

/** A server failure in the words the screens use. */
fun BackendException.toFailure(): SyncResult.Failed = when (this) {
    is BackendException.Unreachable -> SyncResult.Failed(SyncFailure.OFFLINE, cause?.message)
    is BackendException.Untrusted -> SyncResult.Failed(SyncFailure.UNTRUSTED, cause?.message)
    is BackendException.Unauthorized -> SyncResult.Failed(SyncFailure.LOGIN)
    is BackendException.Locked -> SyncResult.Failed(SyncFailure.LOCKED)
    is BackendException.NoNotesApp -> SyncResult.Failed(SyncFailure.NO_NOTES_APP, message)
    is BackendException.TooOld -> SyncResult.Failed(SyncFailure.TOO_OLD, offered)
    is BackendException.NoNextcloud -> SyncResult.Failed(SyncFailure.NO_NOTES_APP, message)
    is BackendException.NotFound, is BackendException.NotWritable, is BackendException.BadAnswer, is BackendException.Unsupported,
    is BackendException.LoginExpired -> SyncResult.Failed(SyncFailure.SERVER, message)
}
