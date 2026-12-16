package app.metanotes.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Where an account's notes live. Local = on this phone only, no server. */
enum class AccountType { LOCAL, NEXTCLOUD }

/**
 * Sync state of a note.
 * - SYNCED: the server has this version (or, for local notes, there is nothing to send).
 * - DIRTY: changed on the phone, not sent yet. NEW: never sent. DELETED: deleted on the phone, deletion not sent.
 * - CONFLICT_COPY: the phone's version kept after a conflict (it stays on the phone, see [NoteEntity.conflictOf]).
 */
enum class NoteState { SYNCED, DIRTY, NEW, DELETED, CONFLICT_COPY }

/** One set of notes: on this phone only, or on a server. The password is never stored here. */
@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: AccountType,
    val displayName: String,
    val serverUrl: String? = null,
    val userName: String? = null,
    /** Notes API version the server offers, for example "1.4". */
    val apiVersion: String? = null,
    /** Server settings: the notes folder and the file suffix. */
    val notesPath: String? = null,
    val fileSuffix: String? = null,
    /** List ETag from the last full list, for `If-None-Match`. */
    val listEtag: String? = null,
    /** `Last-Modified` of the last list, for `pruneBefore` (seconds). */
    val lastModified: Long? = null,
    /** Chunk cursor while a sync is half done. */
    val chunkCursor: String? = null,
    val lastFullSync: Long? = null,
    /** Tasks switched on in Settings (off until then: setup asks only about notes). */
    @ColumnInfo(defaultValue = "0") val tasksOn: Boolean = false,
)

@Entity(
    tableName = "notes",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("accountId"), Index("accountId", "remoteId"), Index("conflictOf")],
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    /** The server's id for the note, as text (Nextcloud's number; a file path for WebDAV later). Null until sent. */
    val remoteId: String? = null,
    /** Shown title: the note's first line ([app.metanotes.editor.core.NoteTitle]) or what the server returned. */
    val title: String,
    /** The note's text, exactly as typed: never rewritten. Stored in [StoredText] form; the repository undoes it. */
    val content: String,
    /** Folder path such as "Work/Clients"; "" = no folder. */
    val folder: String = "",
    val favourite: Boolean = false,
    /** Last change, in milliseconds since 1970. */
    val modified: Long,
    val etag: String? = null,
    /**
     * The base version: the note as the server had it at the last sync, kept from the first change on the phone
     * after it until the change is sent. Comparing phone, server and base tells who changed what. The text is in
     * [StoredText] form like [content].
     */
    val baseContent: String? = null,
    val baseFolder: String? = null,
    val baseFavourite: Boolean? = null,
    val state: NoteState = NoteState.SYNCED,
    /** For a conflict copy: the note it belongs to. */
    val conflictOf: Long? = null,
    val readOnly: Boolean = false,
    /** The server could not read this note; it is shown with [serverMessage] and never sent back. */
    val serverError: Boolean = false,
    val serverMessage: String? = null,
    /** Goes up on every save on the phone, so a sync can tell whether you typed while it was sending. */
    val editCounter: Long = 0,
    /** Small JSON text for fields only one backend knows. */
    val backendData: String? = null,
)

/** Search index over title and text, kept in step with `notes` by Room. Accents are ignored. */
@Fts4(contentEntity = NoteEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "notes_fts")
data class NoteFtsEntity(
    val title: String,
    val content: String,
)

/** A folder made on the phone that has no notes in it yet (a folder with notes needs no row here). */
@Entity(
    tableName = "folders",
    primaryKeys = ["accountId", "path"],
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
)
data class FolderEntity(
    val accountId: Long,
    val path: String,
)

/**
 * - LOGIN_REVOKED: the server refused the login (account-wide, no note).
 * - FILE_LOCKED: the note's file (or, without a note, the server's files) is locked; retried later.
 * - TWO_VERSIONS: both sides changed the note; [SyncIssueEntity.noteId] is the conflict copy holding the phone's version.
 * - REFUSED: the server would not take a change (read-only, server error, full); the message says which.
 * - RECREATED: a note changed on the phone was deleted on the server, so it was sent again as a new note.
 * - NOT_DELETED: a note deleted on the phone had changed on the server, so it was kept, with the server's text.
 * - CERTIFICATE: the server's certificate is not trusted (it changed since you approved it, for example); account-wide.
 *
 * Tasks use the same kinds, with [SyncIssueEntity.taskId] (TWO_VERSIONS: the task itself holds the phone's version),
 * plus:
 * - LIST_REMOVED: a task list was removed on the server; its tasks with changes not sent are kept on this phone.
 * - TASKS_UNAVAILABLE: the server's task lists could not be read (no CalDAV, for example); account-wide.
 */
enum class SyncIssueKind {
    LOGIN_REVOKED, FILE_LOCKED, TWO_VERSIONS, REFUSED, RECREATED, NOT_DELETED, CERTIFICATE, LIST_REMOVED, TASKS_UNAVAILABLE,
}

/** What the Sync status page lists under "Needs attention". */
@Entity(
    tableName = "sync_issues",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("accountId"), Index("noteId"), Index("taskId")],
)
data class SyncIssueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val noteId: Long? = null,
    val kind: SyncIssueKind,
    val message: String,
    val firstSeen: Long,
    @ColumnInfo(defaultValue = "0") val retryCount: Int = 0,
    /** The task it is about, for task issues (then [noteId] is null). */
    val taskId: Long? = null,
)

/**
 * Where a picture of a note stands.
 * - PENDING: added on this phone, not on the server yet (also every picture of a note kept without a server).
 * - UPLOADED: added on this phone and sent; [AttachmentEntity.serverTarget] is the link the server's name gives.
 * - DOWNLOADED: a picture the server had (added elsewhere), copied to the phone when it was first shown.
 */
enum class PictureState { PENDING, UPLOADED, DOWNLOADED }

/**
 * A picture file kept on the phone for a note. The note's text stays the only record of which pictures it shows:
 * this row only says where the phone has the file and whether the server has it. Removed with its note (the file
 * itself is removed by the next clean-up, which deletes files no row knows).
 */
@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = NoteEntity::class, parentColumns = ["id"], childColumns = ["noteId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("accountId"), Index("noteId")],
)
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val noteId: Long,
    /** The link as this phone wrote it into the text (or found it there), for example `.attachments.new/IMG_1.jpg`. */
    val target: String,
    /** After the upload: the link to the name the server gave (usually the same as [target]). */
    val serverTarget: String? = null,
    /** The file's name in the app's picture folder. */
    val file: String,
    val state: PictureState,
    val mimeType: String,
    val size: Long,
    val created: Long,
    /** Since when no note links to the picture (checked once a day); null while one does. */
    val unlinkedSince: Long? = null,
)

/**
 * Sync state of a task. SYNCED: the server has this version (or the list is on this phone only). DIRTY: changed
 * here, not sent. NEW: never sent. DELETED: deleted here, deletion not sent.
 */
enum class TaskState { SYNCED, DIRTY, NEW, DELETED }

/**
 * A task list: a calendar on the server that takes tasks, or a list on this phone only ([href] null: the
 * "Inbox" of an account without a server, or a list removed on the server whose unsent tasks were kept).
 */
@Entity(
    tableName = "task_lists",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("accountId")],
)
data class TaskListEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    /** The calendar's path on the server, ending with `/`; null for a list on this phone only. */
    val href: String? = null,
    val name: String,
    /** `#RRGGBB`, or null. */
    val color: String? = null,
    /** The order chosen in Nextcloud, smaller first; null if none. */
    val serverOrder: Int? = null,
    val writable: Boolean = true,
    /** "What changed since" bookmark from the last sync of this list. */
    val syncToken: String? = null,
    /** For a list removed on the server whose unsent tasks were kept here: the list's name then. */
    val keptFrom: String? = null,
    /** A calendar someone shared with the user: their name ("Shared by Sam"); null for the user's own lists. */
    val sharedBy: String? = null,
    /** Hidden in Manage lists, on this phone only: not in the views, the badge, search or the pickers, and its reminders don't ring. Changed only by `setHidden`. */
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    /** Shown again just now: the reminders that came due while it was hidden ring at the next planning, which clears this. */
    @ColumnInfo(defaultValue = "0") val ringMissed: Boolean = false,
    /** [serverOrder] was changed on this phone and the server hasn't got it yet: until then the phone's order counts. Changed only by `setOrder` and `orderSent`. */
    @ColumnInfo(defaultValue = "0") val orderWaiting: Boolean = false,
)

/**
 * A task: its whole calendar object text ([ics], as received, never rewritten: edits change only their own
 * lines), plus copies of the fields the lists sort and filter on (made from the text by `TaskFields`).
 * The text is stored as it is (a calendar object never starts with a byte-order mark).
 */
@Entity(
    tableName = "tasks",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TaskListEntity::class, parentColumns = ["id"], childColumns = ["listId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("accountId"), Index("listId"), Index("accountId", "href"), Index("accountId", "uid"), Index("parentUid")],
)
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val listId: Long,
    /** Its path on the server; null until sent (and for lists on this phone only). */
    val href: String? = null,
    val etag: String? = null,
    val uid: String,
    val ics: String,
    /** The server's version at the last sync, kept from the first change here until the change is sent. */
    val baseIcs: String? = null,
    val state: TaskState = TaskState.SYNCED,
    /**
     * Both sides changed the same field: [ics] holds the server's value and this the phone's whole version, until
     * "Use mine" or "Keep this" ([conflictFields]: the fields, by `TaskMerge.Field` name, comma-separated).
     */
    val conflictIcs: String? = null,
    val conflictFields: String? = null,
    // Copies of the text's fields, for the lists (see TaskFields).
    val summary: String,
    val description: String = "",
    val done: Boolean = false,
    /** When it was ticked (milliseconds), from COMPLETED. */
    val completedAt: Long? = null,
    /** 0 none, 1–9 (1 highest). */
    val priority: Int = 0,
    /** The due day in the phone's time zone (days since 1970), and for a due time also the minute of that day and the moment. */
    val dueDay: Long? = null,
    val dueMinute: Int? = null,
    val dueAt: Long? = null,
    /** Tags, one per line. */
    val tags: String = "",
    val parentUid: String? = null,
    val sortOrder: Long? = null,
    val hideSubtasks: Boolean = false,
    val repeats: Boolean = false,
    /** It has reminders the phone can ring. */
    val hasAlarms: Boolean = false,
    /** Last change on this phone or from the server (milliseconds). */
    val modified: Long,
    /** Goes up on every change here, so a sync can tell whether it changed while being sent. */
    val editCounter: Long = 0,
    /** Reminders due at or before this moment are done with (rung, or already past when they arrived by sync). */
    val alarmsHandledUntil: Long = 0,
    /** "Snooze" / "Later…": ring again at this moment. */
    val snoozedUntil: Long? = null,
    /**
     * "Keep reminding" is on and this task has rung: its notification comes back until it is dealt with. The
     * reminder's time, to see when it has moved; [REMINDING_SNOOZE] when only a snooze rang.
     */
    val remindingFor: Long? = null,
    /**
     * For the hidden record of a task moved to another list (state DELETED, the old list and address): the moved
     * task's id. Its deletion is sent only once the moved copy is on the server (Phase 4, choice 8).
     */
    val movedToId: Long? = null,
    /** CREATED, for "My order" when the task has no X-APPLE-SORT-ORDER (milliseconds). */
    val createdAt: Long? = null,
)

/** Search index over tasks' titles, notes and tags. */
@Fts4(contentEntity = TaskEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "tasks_fts")
data class TaskFtsEntity(
    val summary: String,
    val description: String,
    val tags: String,
)

/** [TaskEntity.remindingFor] for a snooze that rang with no reminder of the task past. */
const val REMINDING_SNOOZE = -1L
