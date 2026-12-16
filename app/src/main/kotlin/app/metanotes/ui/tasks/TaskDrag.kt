package app.metanotes.ui.tasks

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import app.metanotes.R
import app.metanotes.data.db.TaskRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableLazyListState
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Dragging tasks in "My order": a task moves among the tasks of its level, and its subtasks go with it. */
@Stable
class TaskDrag internal constructor(
    val listState: LazyListState,
    private val scope: CoroutineScope,
    private val open: () -> List<TaskItem>,
    private val place: (List<TaskRow>, Long) -> Job,
) {
    internal var reorderState: ReorderableLazyListState? = null
    val reorder: ReorderableLazyListState get() = reorderState!!

    /** The dragged task's level in the order on screen; null when the list shows its own order. */
    private var ids by mutableStateOf<List<Long>?>(null)

    /** True from the hold to the drop: that level's subtasks are out of the way. */
    private var holding by mutableStateOf(false)

    val shown: List<TaskItem> get() = ids?.let { MyOrder.arranged(open(), it, collapsed = holding) } ?: open()

    internal fun over(from: Any, to: Any) {
        val now = ids ?: return
        val i = now.indexOf(from)
        val j = now.indexOf(to) // -1: not a task of this level
        if (i >= 0 && j >= 0) ids = now.toMutableList().apply { add(j, removeAt(i)) }
    }

    private fun start(id: Long) {
        ids = MyOrder.level(open(), id).map { it.row.id }
        holding = true
    }

    private fun drop(id: Long) {
        holding = false
        val wanted = ids ?: return
        val rows = MyOrder.level(open(), id).associate { it.row.id to it.row }
        if (id !in rows || rows.keys.toList() == wanted) { ids = null; return }
        scope.launch {
            place(wanted.mapNotNull { rows[it] }, id).join()
            // The dropped order stays on screen until the list itself has it (no jump back).
            withTimeoutOrNull(1500) { snapshotFlow { MyOrder.level(open(), id).map { it.row.id } }.first { it == wanted } }
            if (!holding) ids = null
        }
    }

    private fun step(id: Long, by: Int): Boolean {
        val level = MyOrder.level(open(), id).map { it.row }
        val i = level.indexOfFirst { it.id == id }
        if (i < 0 || i + by !in level.indices) return false
        place(level.toMutableList().apply { add(i + by, removeAt(i)) }, id)
        return true
    }

    /** Hold, then drag; for screen readers "Move up" and "Move down". */
    @Composable
    fun ReorderableCollectionItemScope.dragged(item: TaskItem): Modifier {
        val id = item.row.id
        val up = stringResource(R.string.move_up)
        val down = stringResource(R.string.move_down)
        return Modifier
            .longPressDraggableHandle(onDragStarted = { start(id) }, onDragStopped = { drop(id) })
            .semantics { customActions = listOf(CustomAccessibilityAction(up) { step(id, -1) }, CustomAccessibilityAction(down) { step(id, 1) }) }
    }
}

@Composable
fun rememberTaskDrag(open: List<TaskItem>, listId: Long, place: (List<TaskRow>, Long) -> Job): TaskDrag {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(open)
    // Saved, so coming back from a task shows the list where it was.
    val listState = rememberSaveable(listId, saver = LazyListState.Saver) { LazyListState() }
    val drag = remember(listState) { TaskDrag(listState, scope, { current }, place) }
    drag.reorderState = rememberReorderableLazyListState(drag.listState) { from, to -> drag.over(from.key, to.key) }
    return drag
}
