package app.metanotes.data

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Tasks whose deletion can still be undone: sync leaves them alone. */
fun interface TaskDeleteHolds {
    fun isHeld(taskId: Long): Boolean
}

/** A deletion offered for "Undo": the task's title and every id it took along. */
data class PendingTaskDelete(val title: String, val ids: List<Long>)

/** Carries a task deletion to the screen that shows "Task deleted · Undo"; like [UndoDelete] for notes. */
@Singleton
class TaskUndo @Inject constructor() : TaskDeleteHolds {
    private val _pending = MutableStateFlow<PendingTaskDelete?>(null)
    val pending: StateFlow<PendingTaskDelete?> = _pending
    private val held: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    fun offer(p: PendingTaskDelete) {
        held += p.ids
        _pending.value = p
    }

    /** The bar is gone (Undo pressed, or timed out): the hold ends. */
    fun release(p: PendingTaskDelete) {
        held -= p.ids.toSet()
        if (_pending.value == p) _pending.value = null
    }

    override fun isHeld(taskId: Long): Boolean = taskId in held
}
