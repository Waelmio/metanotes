package app.metanotes.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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
    /** For a task issue: the task, and its title. */
    val taskId: Long? = null,
    val taskTitle: String? = null,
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
    val readOnly: Boolean,
)

@Dao
interface NoteDao {
    /**
     * Notes whose title or text match [query], a search-index query (`lentil* soup*`: every word must start a
     * word of the note; case and accents don't matter). Deleted notes are left out; conflict copies are in.
     * Newest first, at most [limit].
     */
    @Query(
        """SELECT n.id, n.title, n.content, n.folder, n.favourite, n.modified, n.state, n.readOnly FROM notes n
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

    @Query("SELECT * FROM sync_issues WHERE accountId = :accountId AND noteId IS :noteId AND taskId IS :taskId AND kind = :kind LIMIT 1")
    suspend fun find(accountId: Long, noteId: Long?, kind: SyncIssueKind, taskId: Long? = null): SyncIssueEntity?

    @Insert
    suspend fun insert(issue: SyncIssueEntity): Long

    @Update
    suspend fun update(issue: SyncIssueEntity)

    @Query(
        """SELECT i.id, i.noteId, i.kind, i.message, i.firstSeen, i.retryCount, n.title AS noteTitle, n.state AS noteState,
                  n.conflictOf, o.title AS ownerTitle, i.taskId, t.summary AS taskTitle
           FROM sync_issues i LEFT JOIN notes n ON n.id = i.noteId LEFT JOIN notes o ON o.id = n.conflictOf
           LEFT JOIN tasks t ON t.id = i.taskId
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

    @Query("DELETE FROM sync_issues WHERE taskId = :taskId AND kind IN (:kinds)")
    suspend fun clearForTask(taskId: Long, kinds: List<String>)

    @Query("DELETE FROM sync_issues WHERE accountId = :accountId AND noteId IS NULL AND taskId IS NULL AND kind IN (:kinds)")
    suspend fun clearAccountWide(accountId: Long, kinds: List<String>)

    /** Issues about notes that no longer exist (or, for two versions, a copy that is no longer a conflict copy). */
    @Query(
        """DELETE FROM sync_issues WHERE noteId IS NOT NULL AND (noteId NOT IN (SELECT id FROM notes)
           OR (kind = 'TWO_VERSIONS' AND noteId NOT IN (SELECT id FROM notes WHERE state = 'CONFLICT_COPY')))
           OR (taskId IS NOT NULL AND (taskId NOT IN (SELECT id FROM tasks)
           OR (kind IN ('TWO_VERSIONS', 'REFUSED') AND taskId IN (SELECT id FROM tasks WHERE conflictIcs IS NULL AND state = 'SYNCED'))))""",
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

    /** The notes of the account (not deleted) whose text may show a picture. */
    @Query("SELECT id FROM notes WHERE accountId = :accountId AND state != 'DELETED' AND instr(content, '![') > 0")
    suspend fun notesWithPictures(accountId: Long): List<Long>

    /** How many notes of the account (not deleted) contain [link] in their text. */
    @Query("SELECT COUNT(*) FROM notes WHERE accountId = :accountId AND state != 'DELETED' AND instr(content, :link) > 0")
    suspend fun notesMentioning(accountId: Long, link: String): Int
}

/** A task as the lists show it: the copied fields, without the text. */
data class TaskRow(
    val id: Long,
    val listId: Long,
    val uid: String,
    val summary: String,
    val done: Boolean,
    val completedAt: Long?,
    val priority: Int,
    val dueDay: Long?,
    val dueMinute: Int?,
    val dueAt: Long?,
    val tags: String,
    val parentUid: String?,
    val sortOrder: Long?,
    val hideSubtasks: Boolean,
    val repeats: Boolean,
    val hasAlarms: Boolean,
    val state: TaskState,
    /** Both sides changed it: waiting for "Use mine" or "Keep this". */
    val inConflict: Boolean,
    val modified: Long,
    /** The text has a description (the list shows a small mark). */
    val hasNotes: Boolean,
    /** CREATED (milliseconds), for "My order" without X-APPLE-SORT-ORDER. */
    val createdAt: Long? = null,
)

/** Open and done tasks in one list. */
data class TaskListCount(val listId: Long, val open: Int, val done: Int)

/** A task's link to the server, for comparing with what the server lists. */
data class TaskRef(val id: Long, val href: String, val etag: String?, val state: TaskState, val inConflict: Boolean)

/** A task change waiting to be sent, for the Sync status page. */
data class WaitingTask(val id: Long, val summary: String, val state: TaskState)

/** A task search result. */
data class TaskSearchRow(
    val id: Long,
    val listId: Long,
    val summary: String,
    val description: String,
    val tags: String,
    val done: Boolean,
    val priority: Int,
    val dueDay: Long?,
    val dueMinute: Int?,
)

@Dao
interface TaskListDao {
    @Query("SELECT * FROM task_lists WHERE accountId = :accountId ORDER BY id")
    fun observe(accountId: Long): Flow<List<TaskListEntity>>

    @Query("SELECT * FROM task_lists WHERE accountId = :accountId ORDER BY id")
    suspend fun all(accountId: Long): List<TaskListEntity>

    @Query("SELECT * FROM task_lists WHERE id = :id")
    suspend fun get(id: Long): TaskListEntity?

    @Insert
    suspend fun insert(list: TaskListEntity): Long

    @Update
    suspend fun updateAll(list: TaskListEntity)

    /**
     * Writes everything but whether the list is hidden and an order waiting to be sent, which stay as they are now: a
     * sync or a change on the server takes a while, and what was changed here meanwhile must not be lost.
     */
    @Transaction
    suspend fun update(list: TaskListEntity) {
        val now = get(list.id) ?: return
        updateAll(
            list.copy(
                hidden = now.hidden, ringMissed = now.ringMissed,
                serverOrder = if (now.orderWaiting) now.serverOrder else list.serverOrder, orderWaiting = now.orderWaiting,
            ),
        )
    }

    /** A list's place chosen on this phone; [waiting]: the server is told at the next sync. */
    @Query("UPDATE task_lists SET serverOrder = :order, orderWaiting = :waiting WHERE id = :id")
    suspend fun setOrder(id: Long, order: Int, waiting: Boolean)

    /** The server has [order] now; a newer one chosen meanwhile still waits. */
    @Query("UPDATE task_lists SET orderWaiting = 0 WHERE id = :id AND serverOrder = :order")
    suspend fun orderSent(id: Long, order: Int)

    /** Hides a list, or shows it again (then the reminders it missed ring). */
    @Query("UPDATE task_lists SET hidden = :hidden, ringMissed = NOT :hidden WHERE id = :id AND hidden != :hidden")
    suspend fun setHidden(id: Long, hidden: Boolean)

    /** Lists shown again whose missed reminders haven't rung yet. */
    @Query("SELECT id FROM task_lists WHERE ringMissed = 1 AND hidden = 0")
    suspend fun toRingMissed(): List<Long>

    @Query("UPDATE task_lists SET ringMissed = 0 WHERE id IN (:ids) AND hidden = 0")
    suspend fun missedRung(ids: List<Long>)

    /** Removes the list and its tasks. */
    @Query("DELETE FROM task_lists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM task_lists WHERE accountId = :accountId")
    suspend fun deleteAll(accountId: Long)
}

private const val ROW = """id, listId, uid, summary, done, completedAt, priority, dueDay, dueMinute, dueAt, tags, parentUid, sortOrder,
    hideSubtasks, repeats, hasAlarms, state, (conflictIcs IS NOT NULL) AS inConflict, modified, (description != '') AS hasNotes, createdAt"""

@Dao
interface TaskDao {
    /** Every task shown (deleted ones left out), for both views of the Tasks home. */
    @Query("SELECT $ROW FROM tasks WHERE accountId = :accountId AND state != 'DELETED'")
    fun observeRows(accountId: Long): Flow<List<TaskRow>>

    /** Open tasks due today or earlier, in lists not hidden: the Tasks tab's badge. */
    @Query(
        """SELECT COUNT(*) FROM tasks WHERE accountId = :accountId AND state != 'DELETED' AND done = 0
           AND dueDay IS NOT NULL AND dueDay <= :today
           AND listId NOT IN (SELECT id FROM task_lists WHERE hidden = 1)""",
    )
    fun observeDueCount(accountId: Long, today: Long): Flow<Int>

    /** The same tasks as [observeDueCount], their titles, the longest late first: the summary notification. */
    @Query(
        """SELECT summary FROM tasks WHERE accountId = :accountId AND state != 'DELETED' AND done = 0
           AND dueDay IS NOT NULL AND dueDay <= :today
           AND listId NOT IN (SELECT id FROM task_lists WHERE hidden = 1)
           ORDER BY dueDay, id""",
    )
    fun observeDueTitles(accountId: Long, today: Long): Flow<List<String>>

    @Query("SELECT * FROM tasks WHERE id = :id")
    fun observe(id: Long): Flow<TaskEntity?>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun get(id: Long): TaskEntity?

    @Insert
    suspend fun insert(task: TaskEntity): Long

    @Update
    suspend fun update(task: TaskEntity)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM tasks WHERE accountId = :accountId AND href = :href LIMIT 1")
    suspend fun byHref(accountId: Long, href: String): TaskEntity?

    /** A task by its UID; one still shown before a deleted one. */
    @Query("SELECT * FROM tasks WHERE listId = :listId AND uid = :uid ORDER BY state = 'DELETED', id LIMIT 1")
    suspend fun byUid(listId: Long, uid: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE listId = :listId")
    suspend fun inList(listId: Long): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE accountId = :accountId")
    suspend fun all(accountId: Long): List<TaskEntity>

    /** The subtasks of a task (deleted ones left out). */
    @Query("SELECT * FROM tasks WHERE listId = :listId AND parentUid = :uid AND state != 'DELETED' ORDER BY id")
    suspend fun subtasks(listId: Long, uid: String): List<TaskEntity>

    @Query("SELECT id, href, etag, state, (conflictIcs IS NOT NULL) AS inConflict FROM tasks WHERE listId = :listId AND href IS NOT NULL")
    suspend fun refs(listId: Long): List<TaskRef>

    /** New and changed tasks waiting to be sent, oldest first. */
    @Query("SELECT id FROM tasks WHERE accountId = :accountId AND state IN ('NEW', 'DIRTY') ORDER BY id")
    suspend fun toSend(accountId: Long): List<Long>

    /** Tasks deleted here that the server still has. */
    @Query("SELECT id FROM tasks WHERE accountId = :accountId AND state = 'DELETED' AND href IS NOT NULL ORDER BY id")
    suspend fun toDelete(accountId: Long): List<Long>

    /** The copies a moved task left in its old lists, not removed there yet (newest first). */
    @Query("SELECT * FROM tasks WHERE movedToId = :id AND state = 'DELETED' ORDER BY id DESC")
    suspend fun leftBehind(id: Long): List<TaskEntity>

    /** Is a task still shown linked to this address? Then it must never be deleted there. */
    @Query("SELECT * FROM tasks WHERE accountId = :accountId AND href = :href AND state != 'DELETED' LIMIT 1")
    suspend fun liveAt(accountId: Long, href: String): TaskEntity?

    /** Tasks with changes not sent (a moved task and the copy it left count once). */
    @Query(
        """SELECT COUNT(DISTINCT COALESCE(movedToId, id)) FROM tasks
           WHERE accountId = :accountId AND (state IN ('NEW', 'DIRTY') OR (state = 'DELETED' AND href IS NOT NULL))""",
    )
    suspend fun unsentCount(accountId: Long): Int

    /** Open and done tasks per list, for Manage lists ("9 open · 5 done"). */
    @Query(
        """SELECT listId, SUM(CASE WHEN done = 0 THEN 1 ELSE 0 END) AS open, SUM(CASE WHEN done = 1 THEN 1 ELSE 0 END) AS done
           FROM tasks WHERE accountId = :accountId AND state != 'DELETED' GROUP BY listId""",
    )
    fun observeListCounts(accountId: Long): Flow<List<TaskListCount>>

    /** Changes in a list not sent yet (new, changed, deleted, or kept from a conflict; not what moved to another list). */
    @Query("SELECT COUNT(*) FROM tasks WHERE listId = :listId AND movedToId IS NULL AND (state != 'SYNCED' OR conflictIcs IS NOT NULL)")
    suspend fun unsentInList(listId: Long): Int

    /** Tasks deleted here that never reached the server. */
    @Query("SELECT id FROM tasks WHERE accountId = :accountId AND state = 'DELETED' AND href IS NULL")
    suspend fun deletedUnsent(accountId: Long): List<Long>

    @Query(
        """SELECT t.id, t.summary, t.state FROM tasks t JOIN task_lists l ON l.id = t.listId
           WHERE t.accountId = :accountId AND l.href IS NOT NULL AND (t.state IN ('NEW', 'DIRTY') OR (t.state = 'DELETED' AND t.href IS NOT NULL))
           AND NOT EXISTS (SELECT 1 FROM tasks m WHERE m.id = t.movedToId AND m.state IN ('NEW', 'DIRTY'))
           ORDER BY t.modified DESC, t.id DESC""",
    )
    fun observeWaiting(accountId: Long): Flow<List<WaitingTask>>

    /** Tasks in lists not hidden whose title, notes or tags match [query] (a search-index query, as for notes). Open first, then by due day. */
    @Query(
        """SELECT t.id, t.listId, t.summary, t.description, t.tags, t.done, t.priority, t.dueDay, t.dueMinute FROM tasks t
           JOIN tasks_fts ON tasks_fts.rowid = t.id
           WHERE tasks_fts MATCH :query AND t.accountId = :accountId AND t.state != 'DELETED'
           AND t.listId NOT IN (SELECT id FROM task_lists WHERE hidden = 1)
           ORDER BY t.done, t.dueDay IS NULL, t.dueDay, t.id DESC LIMIT :limit""",
    )
    fun search(accountId: Long, query: String, limit: Int): Flow<List<TaskSearchRow>>

    /** Open tasks with reminders the phone rings (none in hidden lists), for setting the next alarm. */
    @Query("""SELECT * FROM tasks WHERE state != 'DELETED' AND done = 0 AND (hasAlarms = 1 OR snoozedUntil IS NOT NULL OR remindingFor IS NOT NULL)
        AND listId NOT IN (SELECT id FROM task_lists WHERE hidden = 1)""")
    suspend fun withAlarms(): List<TaskEntity>

    /** The same, followed: the reminders are planned again whenever one of these tasks changes. */
    @Query("""SELECT * FROM tasks WHERE state != 'DELETED' AND done = 0 AND (hasAlarms = 1 OR snoozedUntil IS NOT NULL OR remindingFor IS NOT NULL)
        AND listId NOT IN (SELECT id FROM task_lists WHERE hidden = 1)""")
    fun observeWithAlarms(): Flow<List<TaskEntity>>

    /** This phone's own reminder state (never sent): done with up to [handledUntil], ring again at [snoozedUntil]. */
    @Query("UPDATE tasks SET alarmsHandledUntil = :handledUntil, snoozedUntil = :snoozedUntil WHERE id = :id")
    suspend fun setAlarmState(id: Long, handledUntil: Long, snoozedUntil: Long?)

    /** "Keep reminding" (this phone only, never sent), see [TaskEntity.remindingFor]. */
    @Query("UPDATE tasks SET remindingFor = :remindingFor WHERE id = :id")
    suspend fun setReminding(id: Long, remindingFor: Long?)

    /** Ticked, or in a hidden list: it doesn't come back, also not when opened or shown again. (A deletion can be undone.) */
    @Query(
        """UPDATE tasks SET remindingFor = NULL WHERE remindingFor IS NOT NULL
           AND (done = 1 OR listId IN (SELECT id FROM task_lists WHERE hidden = 1))""",
    )
    suspend fun forgetReminding()
}
