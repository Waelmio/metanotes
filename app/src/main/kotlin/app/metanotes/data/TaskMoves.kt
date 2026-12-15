package app.metanotes.data

import app.metanotes.backend.ical.ICalEdit
import app.metanotes.data.db.TaskDao
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskState
import app.metanotes.tasks.TaskFields
import app.metanotes.tasks.with
import java.time.ZoneId

/** What asking for a move came to. */
sealed interface MoveResult {
    data class Moved(val count: Int) : MoveResult

    /** The old or the new list is read-only, or one of them is gone. */
    data object NotPossible : MoveResult

    /** The task or a subtask has two versions waiting for a decision: that comes first. */
    data object InConflict : MoveResult

    /** The new list already has this task (the same UID): moving would make one overwrite the other. */
    data object AlreadyThere : MoveResult
}

/**
 * Moving between lists (Phase 4). CalDAV has no safe "move": the task is made in the new list, then deleted from
 * the old one. The moved task keeps its row (so its page and reminders go on); the copy in the old list becomes a
 * hidden row in state DELETED with [TaskEntity.movedToId], which the sync deletes on the server only once the
 * moved task is there. Everything here runs inside the caller's transaction.
 */
internal object TaskMoves {
    /** The hidden row for the copy the server still has in [t]'s present list. */
    fun leftBehind(t: TaskEntity, editCounter: Long = t.editCounter) =
        t.copy(id = 0, state = TaskState.DELETED, movedToId = t.id, hasAlarms = false, snoozedUntil = null, remindingFor = null, editCounter = editCounter)

    /**
     * The moved task [m] goes back to the copy [old] it left behind: no new copy, no deletion. It is sent as a
     * change to that copy, with its version, so a change made there meanwhile is merged and never overwritten.
     */
    suspend fun goBack(tasks: TaskDao, m: TaskEntity, old: TaskEntity, zone: ZoneId) {
        val parent = old.parentUid
        val text = when {
            m.editCounter == old.editCounter -> old.ics
            parent != null && m.parentUid != parent && tasks.byUid(old.listId, parent)?.state.let { it != null && it != TaskState.DELETED } ->
                ICalEdit.parent(m.ics, parent)
            else -> m.ics
        }
        val n = m.copy(
            listId = old.listId, href = old.href, etag = old.etag, ics = text, baseIcs = old.baseIcs ?: old.ics,
            state = if (m.state == TaskState.DELETED) TaskState.DELETED else TaskState.DIRTY, editCounter = m.editCounter + 1,
        )
        tasks.update(TaskFields.of(text, zone)?.let { n.with(it) } ?: n)
        tasks.delete(old.id)
    }
}
