package app.metanotes.sync

import androidx.room.withTransaction
import app.metanotes.data.Clock
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.SyncIssueEntity
import app.metanotes.data.db.SyncIssueKind

/**
 * Fills the `sync_issues` table, which the Sync status page (Step 5) lists under "Needs attention".
 * The same issue seen again only counts up its retries. The messages are short English details for the log
 * and the page; the page words each kind itself.
 */
class SyncIssues internal constructor(private val db: NotesDatabase, private val clock: Clock) {
    suspend fun report(accountId: Long, noteId: Long?, kind: SyncIssueKind, message: String) = db.withTransaction {
        // Logged out meanwhile, or the note is gone: nothing to report (and the row would point nowhere).
        if (db.accounts().get(accountId) == null) return@withTransaction
        if (noteId != null && db.notes().get(noteId) == null) return@withTransaction
        val dao = db.issues()
        val old = dao.find(accountId, noteId, kind)
        if (old == null) dao.insert(SyncIssueEntity(accountId = accountId, noteId = noteId, kind = kind, message = message, firstSeen = clock.now()))
        else dao.update(old.copy(message = message, retryCount = old.retryCount + 1))
    }

    /** Like [report], for a task (and for task-list issues without a task: [taskId] null). */
    suspend fun reportTask(accountId: Long, taskId: Long?, kind: SyncIssueKind, message: String) = db.withTransaction {
        if (db.accounts().get(accountId) == null) return@withTransaction
        if (taskId != null && db.tasks().get(taskId) == null) return@withTransaction
        val dao = db.issues()
        val old = dao.find(accountId, null, kind, taskId)
        if (old == null) dao.insert(SyncIssueEntity(accountId = accountId, taskId = taskId, kind = kind, message = message, firstSeen = clock.now()))
        else dao.update(old.copy(message = message, retryCount = old.retryCount + 1))
    }

    /** The task went through: "try again later" problems are over. */
    suspend fun taskSent(taskId: Long) = db.issues().clearForTask(taskId, RETRIED)

    /** The task lists could be read again. */
    suspend fun tasksAvailable(accountId: Long) = db.issues().clearAccountWide(accountId, listOf(SyncIssueKind.TASKS_UNAVAILABLE.name))

    /** The note went through: problems that were only "try again later" are over. */
    suspend fun noteSent(noteId: Long) = db.issues().clearForNote(noteId, RETRIED)

    /** A whole run went through: the login works, the certificate is trusted and the files aren't locked. */
    suspend fun runDone(accountId: Long) {
        db.issues().clearAccountWide(accountId, ACCOUNT_WIDE)
        db.issues().deleteStale()
    }

    private companion object {
        val RETRIED = listOf(SyncIssueKind.FILE_LOCKED, SyncIssueKind.REFUSED).map { it.name }
        val ACCOUNT_WIDE = listOf(SyncIssueKind.LOGIN_REVOKED, SyncIssueKind.FILE_LOCKED, SyncIssueKind.CERTIFICATE).map { it.name }
    }
}
