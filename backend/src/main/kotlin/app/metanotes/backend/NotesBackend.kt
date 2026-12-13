package app.metanotes.backend

/**
 * Where an account's notes live on a server. The sync code only knows this interface, so a plain WebDAV
 * folder of `.md` files can be added later next to Nextcloud. Local-only notes have no backend at all.
 *
 * Every function may throw [BackendException].
 */
interface NotesBackend {
    /** Checks that the server offers what the app needs, and reads its settings. */
    suspend fun checkServer(): ServerInfo

    /**
     * One piece of the list of notes. Start with [ListRequest.chunkCursor] null; while the answer has a
     * [ListPage.nextCursor], ask again with it. Only the last piece ([ListPage.isLast]) lists every note, so
     * only that one may be used to find notes deleted on the server.
     */
    suspend fun listNotes(request: ListRequest): ListPage

    /** One note in full. Throws [BackendException.NotFound] if the server no longer has it. */
    suspend fun fetchNote(remoteId: String): RemoteNote

    /** Makes a new note on the server. Returns it as the server stored it (with its id and ETag). */
    suspend fun createNote(note: NoteChanges): RemoteNote

    /**
     * Changes a note, but only if the server still has the version [ifMatch] (its ETag): otherwise nothing is
     * changed and the answer is [UpdateResult.Conflict] with the server's current note. Only the fields set in
     * [changes] are sent. Throws [BackendException.NotFound] if the note is gone and
     * [BackendException.NotWritable] if it is read-only on the server.
     */
    suspend fun updateNote(remoteId: String, changes: NoteChanges, ifMatch: String): UpdateResult

    /**
     * Deletes a note, but only if the server still has the version [ifMatch]: a note changed on the server
     * since is left alone ([DeleteResult.Changed]). Throws [BackendException.NotWritable] if it is read-only.
     */
    suspend fun deleteNote(remoteId: String, ifMatch: String?): DeleteResult

    /**
     * Uploads a picture (or any file) for the note [remoteId]. Returns the path the note should link to, relative
     * to the note's folder, exactly as the server gave it (for example `.attachments.123/IMG_1.jpg`; the server
     * may change the name). [progress] is told how many bytes went out so far, out of the file's size.
     * Only for servers with [ServerInfo.picturesSupported]. Throws [BackendException.NotFound] if the note is gone.
     */
    suspend fun uploadAttachment(
        remoteId: String,
        fileName: String,
        mimeType: String,
        file: java.io.File,
        progress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    ): String

    /**
     * Writes the file at [path] (relative to the note [remoteId]'s folder, not URL-encoded) to [out].
     * Throws [BackendException.NotFound] if the note or the file is gone.
     */
    suspend fun downloadAttachment(remoteId: String, path: String, out: java.io.OutputStream)

    /** Deletes the file at [path] from the note [remoteId]'s own attachment folder. */
    suspend fun deleteAttachment(remoteId: String, path: String): AttachmentDeleteResult
}

sealed interface AttachmentDeleteResult {
    data object Deleted : AttachmentDeleteResult

    /** The server no longer had it (or the note is gone). */
    data object Gone : AttachmentDeleteResult

    /** The server can't delete single files (Notes app before 6.1). */
    data object NotSupported : AttachmentDeleteResult
}

/** What to write. A null field is not sent (the server keeps its value). */
data class NoteChanges(
    val content: String? = null,
    /** The title, which Nextcloud also uses as the file name; it may tidy it or add a number. */
    val title: String? = null,
    val folder: String? = null,
    val favourite: Boolean? = null,
) {
    val isEmpty: Boolean get() = content == null && title == null && folder == null && favourite == null
}

sealed interface UpdateResult {
    /** Written; the note as the server now has it (new ETag). */
    data class Saved(val note: RemoteNote) : UpdateResult

    /** Refused because the note changed on the server since [ifMatch] (HTTP 412); its current version. */
    data class Conflict(val current: RemoteNote) : UpdateResult
}

sealed interface DeleteResult {
    data object Deleted : DeleteResult

    /** The server no longer had the note: nothing left to delete. */
    data object Gone : DeleteResult

    /** The note changed on the server since [ifMatch], so it was not deleted; its current version. */
    data class Changed(val current: RemoteNote) : DeleteResult
}

/** What the server offers. */
data class ServerInfo(
    /** The API version the app will use, for example "1.4". */
    val apiVersion: String,
    /** The notes folder on the server, for example "Notes". */
    val notesPath: String?,
    /** The file ending of new notes, for example ".md". */
    val fileSuffix: String?,
) {
    /** Pictures can be uploaded and downloaded (Notes API 1.4, Notes app 4.12.3 and newer). */
    val picturesSupported: Boolean get() = supportsPictures(apiVersion)

    companion object {
        /** True for a Notes API version of 1.4 or newer. */
        fun supportsPictures(apiVersion: String?): Boolean {
            val p = apiVersion?.trim()?.split('.') ?: return false
            val major = p.getOrNull(0)?.toIntOrNull() ?: return false
            val minor = p.getOrNull(1)?.toIntOrNull() ?: 0
            return major > 1 || (major == 1 && minor >= 4)
        }
    }
}

/**
 * What to ask for. [listEtag] and [since] come from the last complete list ([ListPage.listEtag],
 * [ListPage.lastModified]); both may be null for a first sync. Keep [since] the same for every piece of one list.
 */
data class ListRequest(
    val listEtag: String? = null,
    /** Notes unchanged before this time (seconds since 1970) come back as just their id. */
    val since: Long? = null,
    val chunkCursor: String? = null,
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE = 100
    }
}

/** One piece of the list. */
data class ListPage(
    /** True if the server said "nothing changed since [ListRequest.listEtag]": [notes] is then empty. */
    val notModified: Boolean,
    val notes: List<ListedNote>,
    /** Where the next piece starts; null on the last piece. */
    val nextCursor: String?,
    /** The list's ETag, to send as [ListRequest.listEtag] next time. */
    val listEtag: String?,
    /** The list's change time (seconds since 1970), to send as [ListRequest.since] next time. */
    val lastModified: Long?,
) {
    val isLast: Boolean get() = nextCursor == null
}

/** A note in a list: in full, or only its id when it has not changed since [ListRequest.since]. */
sealed interface ListedNote {
    val remoteId: String

    data class Full(val note: RemoteNote) : ListedNote {
        override val remoteId: String get() = note.remoteId
    }

    data class Unchanged(override val remoteId: String) : ListedNote
}

/** A note as the server has it, in words every backend can fill in. */
data class RemoteNote(
    /** The server's id, as text (Nextcloud's number; a file path for WebDAV later). */
    val remoteId: String,
    val etag: String?,
    val title: String,
    /** The note's text. Empty when [error] is true: the server could not read it. */
    val content: String,
    /** Folder path such as "Work/Clients"; "" = no folder. */
    val folder: String,
    val favourite: Boolean,
    /** Last change, in milliseconds since 1970. */
    val modified: Long,
    /** The note may not be changed on the phone (its favourite still may). */
    val readOnly: Boolean,
    /** The server could not read the note; [errorMessage] says why. Such a note is never sent back. */
    val error: Boolean = false,
    val errorMessage: String? = null,
)

/** Why a server call failed, in kinds the app can explain and act on. */
sealed class BackendException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** No answer: no network, server down, name not found, timeout. Try again later. */
    class Unreachable(cause: Throwable) : BackendException("Server not reachable: ${cause.message}", cause)

    /**
     * The server's certificate is not trusted by the phone and was not approved by the user (or it changed since).
     * [refused] holds the certificate to show for approval, when it could be read.
     */
    class Untrusted(cause: Throwable, val refused: UntrustedCertificateException? = null) :
        BackendException("Certificate not trusted: ${cause.message}", cause)

    /** 401: wrong user name or password, or the app password was revoked. */
    class Unauthorized : BackendException("Login refused (401)")

    /** 423: the note's file is locked on the server. Try again later. */
    class Locked : BackendException("File locked (423)")

    /** 404 for one note. */
    class NotFound : BackendException("Not found (404)")

    /** 403 when writing: the note is read-only on the server (shared without edit rights). */
    class NotWritable : BackendException("Read-only on the server (403)")

    /** The address answers, but no Notes app is there. */
    class NoNotesApp(detail: String) : BackendException("No Notes app found: $detail")

    /** The Notes app is there but older than the app needs. */
    class TooOld(val offered: String) : BackendException("Notes app too old (offers API $offered, needs 1.2 or newer)")

    /** The address answers, but it isn't a Nextcloud (no Login Flow there). */
    class NoNextcloud(detail: String) : BackendException("No Nextcloud found: $detail")

    /** Nobody approved the browser login in time (Nextcloud forgets the request after 20 minutes). */
    class LoginExpired : BackendException("The browser login was not approved in time")

    /** The server doesn't offer this call (HTTP 405, for example pictures on an old Notes app). */
    class Unsupported(detail: String) : BackendException("Not supported by the server: $detail")

    /** Any other answer the app can't use: a 5xx, an unexpected status, or text that isn't the expected JSON. */
    class BadAnswer(val code: Int, detail: String) : BackendException("Unexpected answer ($code): $detail")
}
