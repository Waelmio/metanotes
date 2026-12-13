package app.metanotes.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY id LIMIT 1")
    fun observeCurrent(): Flow<AccountEntity?>

    @Query("SELECT * FROM accounts ORDER BY id LIMIT 1")
    suspend fun current(): AccountEntity?

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: Long): AccountEntity?

    @Insert
    suspend fun insert(account: AccountEntity): Long

    @Update
    suspend fun update(account: AccountEntity)

    /** Removes the account; its notes, folders and sync issues go with it. */
    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: Long)
}

/** A note's link to the server, for finding notes the server no longer has. */
data class RemoteRef(val id: Long, val remoteId: String, val state: NoteState)

/** A change waiting to be sent, for the Sync status page. */
data class WaitingNote(val id: Long, val title: String, val state: NoteState)

/** A sync issue with the titles the Sync status page shows: its note's, and for a conflict copy, its note's. */
data class IssueRow(
    val id: Long,
    val noteId: Long?,
    val kind: SyncIssueKind,
    val message: String,
    val firstSeen: Long,
    val retryCount: Int,
    val noteTitle: String?,
    val noteState: NoteState?,
    /** For a conflict copy: the note it belongs to, and that note's title. */
    val conflictOf: Long?,
    val ownerTitle: String?,
)

/** A note as the lists show it: everything but the full text, plus the start of the text for the preview. */
data class NoteSummary(
    val id: Long,
    val title: String,
    val preview: String,
    val folder: String,
    val favourite: Boolean,
    val modified: Long,
    val state: NoteState,
    val readOnly: Boolean,
    val serverError: Boolean,
    /** For a conflict copy: the note it belongs to. */
    val conflictOf: Long?,
)

/** A search result: the note's row with its whole text (for the line shown under the title). */
data class SearchRow(
    val id: Long,
    val title: String,
    val content: String,
    val folder: String,
    val favourite: Boolean,
    val modified: Long,
    val state: NoteState,
)

@Dao
interface NoteDao {
    /**
     * Notes whose title or text match [query], a search-index query (`lentil* soup*`: every word must start a
     * word of the note; case and accents don't matter). Deleted notes are left out; conflict copies are in.
     * Newest first, at most [limit].
     */
    @Query(
        """SELECT n.id, n.title, n.content, n.folder, n.favourite, n.modified, n.state FROM notes n
           JOIN notes_fts ON notes_fts.rowid = n.id
           WHERE notes_fts MATCH :query AND n.accountId = :accountId AND n.state != 'DELETED'
           ORDER BY n.modified DESC, n.id DESC LIMIT :limit""",
    )
    fun search(accountId: Long, query: String, limit: Int): Flow<List<SearchRow>>

    /**
     * Notes shown in the lists (deleted notes left out), newest first. Conflict copies are included: the home
     * shows them only under "Conflict copies".
     */
    @Query(
        """SELECT id, title, substr(content, 1, 600) AS preview, folder, favourite, modified, state, readOnly, serverError, conflictOf FROM notes
           WHERE accountId = :accountId AND state != 'DELETED'
           ORDER BY modified DESC, id DESC""",
    )
    fun observeSummaries(accountId: Long): Flow<List<NoteSummary>>

    /** Changes waiting to be sent: new and changed notes, oldest first. */
    @Query("SELECT id FROM notes WHERE accountId = :accountId AND state IN ('NEW', 'DIRTY') ORDER BY id")
    suspend fun toSend(accountId: Long): List<Long>

    /** Notes deleted on the phone that the server still has. */
    @Query("SELECT id FROM notes WHERE accountId = :accountId AND state = 'DELETED' AND remoteId IS NOT NULL ORDER BY id")
    suspend fun toDelete(accountId: Long): List<Long>

    /** Notes deleted on the phone that never reached the server. */
    @Query("SELECT id FROM notes WHERE accountId = :accountId AND state = 'DELETED' AND remoteId IS NULL")
    suspend fun deletedUnsent(accountId: Long): List<Long>

    /** The conflict copies of a note, newest first. */
    @Query("SELECT id FROM notes WHERE conflictOf = :noteId AND state = 'CONFLICT_COPY' ORDER BY id DESC")
    fun observeConflictCopies(noteId: Long): Flow<List<Long>>

    /**
     * The conflict copies of a note that still wait for a choice on the conflict screen, newest first. A copy
     * waits while its "two versions" (or "refused", for a read-only note) issue is there; choosing clears it.
     */
    @Query(
        """SELECT n.id FROM notes n WHERE n.conflictOf = :noteId AND n.state = 'CONFLICT_COPY'
           AND EXISTS (SELECT 1 FROM sync_issues i WHERE i.noteId = n.id AND i.kind IN ('TWO_VERSIONS', 'REFUSED'))
           ORDER BY n.id DESC""",
    )
    fun observeOpenConflicts(noteId: Long): Flow<List<Long>>

    /** Notes with changes the server hasn't had yet, newest first (empty new notes are never sent, so left out). */
    @Query(
        """SELECT id, title, state FROM notes WHERE accountId = :accountId AND (
             (state = 'DIRTY') OR (state = 'NEW' AND trim(content, ' ' || char(9) || char(10) || char(13)) != '')
             OR (state = 'DELETED' AND remoteId IS NOT NULL))
           ORDER BY modified DESC, id DESC""",
    )
    fun observeWaiting(accountId: Long): Flow<List<WaitingNote>>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: Long): NoteEntity?

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observe(id: Long): Flow<NoteEntity?>

    @Insert
    suspend fun insert(note: NoteEntity): Long

    @Query("SELECT * FROM notes WHERE accountId = :accountId AND remoteId = :remoteId ORDER BY id LIMIT 1")
    suspend fun byRemoteId(accountId: Long, remoteId: String): NoteEntity?

    @Query("SELECT id, remoteId, state FROM notes WHERE accountId = :accountId AND remoteId IS NOT NULL")
    suspend fun remoteRefs(accountId: Long): List<RemoteRef>

    @Update
    suspend fun update(note: NoteEntity)

    @Query("UPDATE notes SET favourite = :favourite, modified = :modified WHERE id = :id")
    suspend fun setFavourite(id: Long, favourite: Boolean, modified: Long)

    @Query("UPDATE notes SET folder = :folder, modified = :modified WHERE id = :id")
    suspend fun setFolder(id: Long, folder: String, modified: Long)

    @Query("UPDATE notes SET state = :state WHERE id = :id")
    suspend fun setState(id: Long, state: NoteState)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM notes WHERE accountId = :accountId AND state = 'DELETED'")
    suspend fun purgeDeleted(accountId: Long)

    /** Notes with some text, not deleted: what "Upload your N notes to Nextcloud?" counts. */
    @Query(
        """SELECT COUNT(*) FROM notes WHERE accountId = :accountId AND state != 'DELETED'
           AND trim(content, ' ' || char(9) || char(10) || char(13)) != ''""",
    )
    suspend fun countWithText(accountId: Long): Int

    /** Notes on this phone become new notes for the server (each is sent with POST at the next sync). */
    @Query(
        """UPDATE notes SET state = 'NEW', remoteId = NULL, etag = NULL, baseContent = NULL, baseFolder = NULL,
           baseFavourite = NULL, conflictOf = NULL, readOnly = 0, serverError = 0, serverMessage = NULL
           WHERE accountId = :accountId AND state != 'DELETED'""",
    )
    suspend fun markAllNew(accountId: Long)

    /**
     * A server's notes stay on this phone as notes without a server: no server id, nothing waiting, nothing
     * read-only. Conflict copies become normal notes (nothing is lost).
     */
    @Query(
        """UPDATE notes SET state = 'SYNCED', remoteId = NULL, etag = NULL, baseContent = NULL, baseFolder = NULL,
           baseFavourite = NULL, conflictOf = NULL, readOnly = 0, serverError = 0, serverMessage = NULL
           WHERE accountId = :accountId AND state != 'DELETED'""",
    )
    suspend fun markAllLocal(accountId: Long)

    /** Every folder path that has at least one note. */
    @Query("SELECT DISTINCT folder FROM notes WHERE accountId = :accountId AND folder != '' AND state NOT IN ('DELETED', 'CONFLICT_COPY')")
    fun observeNoteFolders(accountId: Long): Flow<List<String>>

    @Query("SELECT * FROM notes WHERE accountId = :accountId AND (folder = :path OR folder LIKE :path || '/%')")
    suspend fun inFolder(accountId: Long, path: String): List<NoteEntity>
}

@Dao
interface SyncIssueDao {
    @Query("SELECT * FROM sync_issues WHERE accountId = :accountId ORDER BY firstSeen, id")
    fun observe(accountId: Long): Flow<List<SyncIssueEntity>>

    @Query("SELECT * FROM sync_issues WHERE accountId = :accountId ORDER BY firstSeen, id")
    suspend fun all(accountId: Long): List<SyncIssueEntity>

    @Query("SELECT * FROM sync_issues WHERE accountId = :accountId AND noteId IS :noteId AND kind = :kind LIMIT 1")
    suspend fun find(accountId: Long, noteId: Long?, kind: SyncIssueKind): SyncIssueEntity?

    @Insert
    suspend fun insert(issue: SyncIssueEntity): Long

    @Update
    suspend fun update(issue: SyncIssueEntity)

    @Query(
        """SELECT i.id, i.noteId, i.kind, i.message, i.firstSeen, i.retryCount, n.title AS noteTitle, n.state AS noteState,
                  n.conflictOf, o.title AS ownerTitle
           FROM sync_issues i LEFT JOIN notes n ON n.id = i.noteId LEFT JOIN notes o ON o.id = n.conflictOf
           WHERE i.accountId = :accountId ORDER BY i.firstSeen, i.id""",
    )
    fun observeRows(accountId: Long): Flow<List<IssueRow>>

    /** Whether a conflict copy still waits for a choice (its "two versions" or "refused" issue is there). */
    @Query("SELECT COUNT(*) FROM sync_issues WHERE noteId = :copyId AND kind IN ('TWO_VERSIONS', 'REFUSED')")
    suspend fun conflictIssueCount(copyId: Long): Int

    @Query("DELETE FROM sync_issues WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM sync_issues WHERE accountId = :accountId")
    suspend fun deleteAll(accountId: Long)

    @Query("DELETE FROM sync_issues WHERE noteId = :noteId AND kind IN (:kinds)")
    suspend fun clearForNote(noteId: Long, kinds: List<String>)

    @Query("DELETE FROM sync_issues WHERE accountId = :accountId AND noteId IS NULL AND kind IN (:kinds)")
    suspend fun clearAccountWide(accountId: Long, kinds: List<String>)

    /** Issues about notes that no longer exist (or, for two versions, a copy that is no longer a conflict copy). */
    @Query(
        """DELETE FROM sync_issues WHERE noteId IS NOT NULL AND (noteId NOT IN (SELECT id FROM notes)
           OR (kind = 'TWO_VERSIONS' AND noteId NOT IN (SELECT id FROM notes WHERE state = 'CONFLICT_COPY')))""",
    )
    suspend fun deleteStale()
}

@Dao
interface FolderDao {
    @Query("SELECT path FROM folders WHERE accountId = :accountId")
    fun observePaths(accountId: Long): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(folder: FolderEntity)

    @Query("DELETE FROM folders WHERE accountId = :accountId AND (path = :path OR path LIKE :path || '/%')")
    suspend fun deleteTree(accountId: Long, path: String)

    @Query("SELECT path FROM folders WHERE accountId = :accountId AND (path = :path OR path LIKE :path || '/%')")
    suspend fun pathsInTree(accountId: Long, path: String): List<String>
}

@Dao
interface AttachmentDao {
    @Insert
    suspend fun insert(attachment: AttachmentEntity): Long

    @Update
    suspend fun update(attachment: AttachmentEntity)

    @Query("DELETE FROM attachments WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM attachments WHERE id = :id")
    suspend fun get(id: Long): AttachmentEntity?

    @Query("SELECT * FROM attachments WHERE noteId = :noteId ORDER BY id")
    suspend fun forNote(noteId: Long): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE accountId = :accountId ORDER BY id")
    suspend fun all(accountId: Long): List<AttachmentEntity>

    /** The picture a link shows: the note's own first, then any note of the account (a link copied elsewhere). */
    @Query(
        """SELECT * FROM attachments WHERE accountId = :accountId AND (target = :link OR serverTarget = :link)
           ORDER BY (noteId = :noteId) DESC, id DESC LIMIT 1""",
    )
    suspend fun find(accountId: Long, noteId: Long, link: String): AttachmentEntity?

    @Query("SELECT * FROM attachments WHERE accountId = :accountId AND state = 'PENDING' ORDER BY id")
    suspend fun pending(accountId: Long): List<AttachmentEntity>

    /** Pictures waiting to be sent, for screens ("Waiting to upload"). */
    @Query("SELECT * FROM attachments WHERE noteId = :noteId AND state = 'PENDING'")
    fun observePending(noteId: Long): Flow<List<AttachmentEntity>>

    @Query("SELECT file FROM attachments")
    suspend fun allFiles(): List<String>

    /**
     * The note is new to the server again (the server deleted it, or the notes were kept without a server): its
     * pictures are to be sent again. The link the text has now is the one to correct.
     */
    @Query("UPDATE attachments SET target = COALESCE(serverTarget, target), serverTarget = NULL, state = 'PENDING' WHERE noteId = :noteId")
    suspend fun sendAgain(noteId: Long)

    @Query("UPDATE attachments SET target = COALESCE(serverTarget, target), serverTarget = NULL, state = 'PENDING' WHERE accountId = :accountId")
    suspend fun sendAllAgain(accountId: Long)

    /** How many notes of the account (not deleted) contain [link] in their text. */
    @Query("SELECT COUNT(*) FROM notes WHERE accountId = :accountId AND state != 'DELETED' AND instr(content, :link) > 0")
    suspend fun notesMentioning(accountId: Long, link: String): Int
}
