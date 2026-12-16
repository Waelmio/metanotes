package app.metanotes.tasks

import app.metanotes.data.TasksRepository
import app.metanotes.data.Undo
import app.metanotes.di.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** "Also tick its [openSubtasks] open subtasks?", for the task [title]. */
data class TickQuestion(val taskId: Long, val title: String, val openSubtasks: Int)

enum class TickAnswer { ALL, ONLY_THIS, CANCEL }

/**
 * Every tick box goes through here: ticking a task that still has open subtasks asks first (over whichever screen
 * is open, see AppNavigation); everything else happens at once. It outlives the screen: a tick right before
 * leaving still counts.
 */
@Singleton
class TaskTicks @Inject constructor(
    private val repo: TasksRepository,
    private val undo: Undo,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    private val asking = MutableStateFlow<TickQuestion?>(null)
    val question: StateFlow<TickQuestion?> = asking.asStateFlow()

    fun setDone(id: Long, done: Boolean): Job = scope.launch {
        val open = if (done) repo.openSubtasksWhenTicked(id) else 0
        if (open == 0) tick(id, done)
        else asking.value = TickQuestion(id, repo.task(id)?.summary.orEmpty(), open)
    }

    fun answer(answer: TickAnswer): Job? {
        val q = asking.value ?: return null
        asking.value = null
        if (answer == TickAnswer.CANCEL) return null
        return scope.launch { tick(q.taskId, true, withSubtasks = answer == TickAnswer.ALL) }
    }

    /** Completing offers Undo; opening a task again needs none (tick it). */
    private suspend fun tick(id: Long, done: Boolean, withSubtasks: Boolean = true) {
        val tick = repo.setDone(id, done, withSubtasks)
        if (!done) undo.reopened(id) else if (tick != null) undo.completed(tick)
    }
}
