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
 */
enum class SyncIssueKind { LOGIN_REVOKED, FILE_LOCKED, TWO_VERSIONS, REFUSED, RECREATED, NOT_DELETED, CERTIFICATE }

/** What the Sync status page lists under "Needs attention". */
@Entity(
    tableName = "sync_issues",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("accountId"), Index("noteId")],
)
data class SyncIssueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val noteId: Long? = null,
    val kind: SyncIssueKind,
    val message: String,
    val firstSeen: Long,
    @ColumnInfo(defaultValue = "0") val retryCount: Int = 0,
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
