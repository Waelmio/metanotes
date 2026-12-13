package app.metanotes.data

import app.metanotes.data.db.NoteState
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A note just deleted, while "Note deleted · Undo" is offered. */
data class PendingDelete(val noteId: Long, val previous: NoteState)

/** Notes whose deletion must not be sent yet (Undo is still offered). */
fun interface DeleteHolds {
    fun isHeld(noteId: Long): Boolean
}

/**
 * Carries a deletion from the editor to the notes list, which shows the Undo bar. While the bar is up, the note
 * is held: sync leaves its deletion alone, so Undo still works. Holds live in memory only: after the app is
 * closed, the deletion is final (the next start finishes it).
 */
@Singleton
class UndoDelete @Inject constructor() : DeleteHolds {
    private val _pending = MutableStateFlow<PendingDelete?>(null)
    val pending: StateFlow<PendingDelete?> = _pending
    private val held: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    fun offer(p: PendingDelete) {
        held += p.noteId
        _pending.value = p
    }

    fun take(): PendingDelete? = _pending.value.also { _pending.value = null }

    /** Undo was tapped or its time is over. */
    fun release(noteId: Long) {
        held -= noteId
    }

    override fun isHeld(noteId: Long): Boolean = noteId in held
}
