package app.metanotes.backend.tasks

/**
 * Where an account's tasks live on a server: task lists (CalDAV calendars that take tasks) holding one calendar
 * object (`.ics` text) per task. The sync code only knows this interface; [CalDavTasks] is the CalDAV one, which
 * works with Nextcloud and any other CalDAV server. Local-only tasks have no backend at all.
 *
 * Tasks and lists are named by their address on the server, as a path (for example
 * `/remote.php/dav/calendars/alex/home/` and `/remote.php/dav/calendars/alex/home/3f2a….ics`).
 *
 * Every function may throw [app.metanotes.backend.BackendException], with the same kinds as for notes.
 */
interface TasksBackend {
    /** Every calendar of the user's, with what it takes and its change markers. Lists that don't take tasks are included, marked. */
    suspend fun lists(): List<RemoteTaskList>

    /**
     * What changed in [list] since [syncToken] (from [RemoteTaskList.syncToken] or the last [TaskChanges.syncToken]).
     * Without a token, or when the server no longer accepts it, the answer is the full list of tasks
     * ([TaskChanges.full] true): every task the list holds, so anything not in it is gone.
     */
    suspend fun changes(list: String, syncToken: String?): TaskChanges

    /** The tasks at [hrefs] in [list], with their text and ETags. Ones the server no longer has are left out. */
    suspend fun fetch(list: String, hrefs: List<String>): List<RemoteTask>

    /**
     * Stores a new task as [fileName] in [list] (`If-None-Match: *`, so nothing already there is overwritten).
     * [CreateResult.Taken] means a file of that name exists: possibly this phone's own earlier request whose answer
     * was lost, so look at it before trying another name.
     */
    suspend fun create(list: String, fileName: String, ics: String): CreateResult

    /** Replaces the task at [href], but only if the server still has the version [ifMatch]. */
    suspend fun update(href: String, ics: String, ifMatch: String): TaskUpdateResult

    /** Deletes the task at [href], but only if the server still has the version [ifMatch] (when given). */
    suspend fun delete(href: String, ifMatch: String?): TaskDeleteResult

    /**
     * Makes a new list (a calendar that takes tasks only) named [name], with [color] (`#RRGGBB`) and [order] when
     * given. Its address is made from the name. Gives the list as [lists] would.
     */
    suspend fun createList(name: String, color: String?, order: Int?): RemoteTaskList

    /** Changes a list's name, colour or order (only the ones given). Refused for lists the user may not change. */
    suspend fun updateList(href: String, name: String? = null, color: String? = null, order: Int? = null)

    /** Deletes a whole list with its tasks. Nextcloud keeps it in its trash bin for a while. */
    suspend fun deleteList(href: String)
}

/** A calendar on the server. */
data class RemoteTaskList(
    /** Its path, ending with `/`. */
    val href: String,
    val name: String,
    /** `#RRGGBB`, or null when the server has none. */
    val color: String?,
    /** Changes whenever anything in the list changes (older servers); null if not offered. */
    val ctag: String?,
    /** For asking "what changed since" ([TasksBackend.changes]); null if the server can't. */
    val syncToken: String?,
    /** The user may add, change and delete tasks in it. */
    val writable: Boolean,
    /** The calendar takes tasks (VTODO). Calendars for events only are not task lists. */
    val takesTasks: Boolean,
    /** Order chosen in Nextcloud (`calendar-order`), smaller first; null if not set. */
    val order: Int?,
    /** For a calendar someone shared with the user: their name (Nextcloud's owner display name); null for the user's own. */
    val sharedBy: String? = null,
)

data class TaskRef(val href: String, val etag: String?)

data class TaskChanges(
    /** Tasks added or changed (or, when [full], every task in the list). */
    val changed: List<TaskRef>,
    /** Tasks removed since the token (always empty when [full]). */
    val removed: List<String>,
    /** True: [changed] is everything the list holds. */
    val full: Boolean,
    /** Token for next time; null if the server gives none. */
    val syncToken: String?,
)

/** A task as the server has it: its calendar object text, exactly as sent. */
data class RemoteTask(val href: String, val etag: String?, val ics: String)

sealed interface CreateResult {
    /** Stored at [href]. [etag] may be null when the server changed the text while storing it: fetch it then. */
    data class Created(val href: String, val etag: String?) : CreateResult

    /** A file of that name is already there (412): nothing was written. */
    data class Taken(val href: String) : CreateResult
}

sealed interface TaskUpdateResult {
    /** Written. [etag] may be null when the server changed the text while storing it: fetch it then. */
    data class Saved(val etag: String?) : TaskUpdateResult

    /** Refused: the task changed on the server since [TasksBackend.update]'s `ifMatch` (412). Fetch the current one. */
    data object Conflict : TaskUpdateResult

    /** The server no longer has the task (404 / 410). */
    data object Gone : TaskUpdateResult
}

sealed interface TaskDeleteResult {
    data object Deleted : TaskDeleteResult

    /** It was already gone. */
    data object Gone : TaskDeleteResult

    /** It changed on the server since `ifMatch` (412), so it was not deleted. Fetch the current one. */
    data object Changed : TaskDeleteResult
}
