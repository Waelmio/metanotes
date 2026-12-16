package app.metanotes.data

import app.metanotes.data.db.NoteState
import app.metanotes.di.ApplicationScope
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/** Notes whose deletion must not be sent yet (Undo is still offered). */
fun interface DeleteHolds {
    fun isHeld(noteId: Long): Boolean
}

/** Tasks whose deletion can still be undone: sync leaves them alone. */
fun interface TaskDeleteHolds {
    fun isHeld(taskId: Long): Boolean
}

/**
 * The notes held while their Undo bar shows. Holds live in memory only: once the app is closed, a deletion is
 * final (the next start, or the next sync, finishes it).
 */
@Singleton
class NoteHolds @Inject constructor() : DeleteHolds {
    private val held: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    fun hold(ids: Collection<Long>) { held += ids }
    fun release(ids: Collection<Long>) { held -= ids.toSet() }
    override fun isHeld(noteId: Long): Boolean = noteId in held
}

/** [NoteHolds] for tasks. */
@Singleton
class TaskHolds @Inject constructor() : TaskDeleteHolds {
    private val held: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    fun hold(ids: Collection<Long>) { held += ids }
    fun release(ids: Collection<Long>) { held -= ids.toSet() }
    override fun isHeld(taskId: Long): Boolean = taskId in held
}

/** Something just done that the bar at the bottom can take back. */
sealed interface Undoable {
    /** Deleted notes with their states before, and the folders deleted with them. */
    data class NotesDeleted(val accountId: Long, val notes: Map<Long, NoteState>, val folders: List<String> = emptyList()) : Undoable

    /** A deleted task and the subtasks it took along. */
    data class TasksDeleted(val ids: List<Long>) : Undoable

    /** A completed task (with the subtasks completed with it), or a repeating one moved to its next date. */
    data class TaskDone(val tick: Tick) : Undoable
}

/** How long the bar shows, in milliseconds (longer when the phone's accessibility settings ask for it). */
fun interface UndoTime {
    fun millis(): Long
}

/**
 * Deleting and completing with an Undo bar. There is one offer at a time for the whole app, whichever screen
 * shows it, so leaving a screen doesn't end it; the next offer makes the one before final.
 *
 * A deletion is only marked while the bar shows, and sync leaves it alone ([NoteHolds], [TaskHolds]), so a note's
 * pictures, a task's reminders and everything else are still there for Undo. A completed task is not held: it may
 * be sent meanwhile, and Undo is then one more change (see [TasksRepository.undoTick]).
 */
@Singleton
class Undo @Inject constructor(
    private val notes: NotesRepository,
    private val tasks: TasksRepository,
    private val noteHolds: NoteHolds,
    private val taskHolds: TaskHolds,
    private val time: UndoTime,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val _offer = MutableStateFlow<Undoable?>(null)
    val offer: StateFlow<Undoable?> = _offer.asStateFlow()

    /** Deletes a note and offers Undo. An empty one just goes. */
    suspend fun deleteNote(id: Long) {
        val note = notes.note(id) ?: return
        if (note.state == NoteState.DELETED) return // already on its way (a second tap)
        // Held first: a sync running right now must not see the deletion before the hold.
        noteHolds.hold(listOf(id))
        val before = notes.delete(id)
        if (before == null || note.content.isBlank()) {
            noteHolds.release(listOf(id))
            notes.finishDeletes()
        } else {
            offer(Undoable.NotesDeleted(note.accountId, mapOf(id to before)))
        }
    }

    /** Deletes a folder; with [deleteNotes] its notes go too, and Undo brings back all of it. */
    suspend fun deleteFolder(accountId: Long, path: String, deleteNotes: Boolean) {
        val gone = notes.deleteFolder(accountId, path, deleteNotes, hold = noteHolds::hold)
        if (gone.notes.isNotEmpty()) offer(gone)
    }

    /** Deletes a task with its subtasks and offers Undo. */
    suspend fun deleteTask(id: Long) {
        val ids = tasks.delete(id, hold = taskHolds::hold)
        if (ids.isNotEmpty()) offer(Undoable.TasksDeleted(ids))
    }

    /** A task was completed (or moved to its next date). */
    suspend fun completed(tick: Tick) = offer(Undoable.TaskDone(tick))

    /** The task [id] was opened again by hand: nothing left to undo about it. */
    fun reopened(id: Long) {
        val o = _offer.value
        if (o is Undoable.TaskDone && o.tick.tasks.any { it.before.id == id }) _offer.compareAndSet(o, null)
    }

    private suspend fun offer(o: Undoable) {
        val before = _offer.getAndUpdate { o }
        scope.launch {
            delay(time.millis())
            // Exactly one of "time is over", "Undo" and "something newer" takes an offer.
            if (_offer.value === o && _offer.compareAndSet(o, null)) finish(o)
        }
        before?.let { finish(it) }
    }

    /** "Undo" was tapped on [o]. Null if its time was just over. */
    fun undo(o: Undoable): Job? {
        if (_offer.value !== o || !_offer.compareAndSet(o, null)) return null
        return scope.launch {
            when (o) {
                is Undoable.NotesDeleted -> {
                    notes.undoDelete(o)
                    noteHolds.release(o.notes.keys)
                }
                is Undoable.TasksDeleted -> {
                    tasks.undoDelete(o.ids)
                    taskHolds.release(o.ids)
                }
                is Undoable.TaskDone -> tasks.undoTick(o.tick)
            }
        }
    }

    private suspend fun finish(o: Undoable) {
        when (o) {
            is Undoable.NotesDeleted -> {
                noteHolds.release(o.notes.keys)
                notes.finishDeletes()
            }
            is Undoable.TasksDeleted -> {
                taskHolds.release(o.ids)
                tasks.finishDelete(o.ids)
            }
            is Undoable.TaskDone -> Unit
        }
    }
}
