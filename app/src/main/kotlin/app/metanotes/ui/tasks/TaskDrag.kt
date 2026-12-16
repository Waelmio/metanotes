package app.metanotes.ui.tasks

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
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

/**
 * Dragging on the main screen. In "My order" a task moves among the tasks of its level in its list, and its subtasks
 * go with it. A list is held by its name: all lists close while it moves, and open again as they were.
 */
@Stable
class HomeDrag internal constructor(
    val listState: LazyListState,
    private val scope: CoroutineScope,
    private val home: () -> HomeView,
    private val place: (List<TaskRow>, Long) -> Job,
    private val reorderLists: (List<Long>) -> Job?,
) {
    internal var reorderState: ReorderableLazyListState? = null
    val reorder: ReorderableLazyListState get() = reorderState!!

    /** The dragged task's level in the order on screen; null when the lists show their own order. */
    private var ids by mutableStateOf<List<Long>?>(null)

    /** True from the hold to the drop: that level's subtasks are out of the way. */
    private var holding by mutableStateOf(false)

    /** The lists in the order on screen, until that order is saved. */
    private var listIds by mutableStateOf<List<Long>?>(null)

    /** A list is being moved: only the names show. */
    var movingLists by mutableStateOf(false)
        private set

    private fun openWith(id: Long): List<TaskItem> = home().sections.firstOrNull { s -> s.open.any { it.row.id == id } }?.open.orEmpty()

    val sections: List<HomeSection>
        get() {
            val all = home().sections
            val order = listIds ?: return all
            val byId = all.associateBy { it.list.id }
            return order.mapNotNull { byId[it] } + all.filter { it.list.id !in order }
        }

    fun shown(s: HomeSection): List<TaskItem> {
        val level = ids ?: return s.open
        return if (s.open.any { it.row.id in level }) MyOrder.arranged(s.open, level, collapsed = holding) else s.open
    }

    /** Only the tasks of the dragged one's level make room for it. */
    fun canMove(id: Long): Boolean = ids.let { it == null || id in it }

    val movingTask: Boolean get() = holding

    internal fun over(from: Any, to: Any) {
        if (from is Long) {
            ids?.let { ids = it.moved(from, to) }
            return
        }
        val lists = listIds ?: return
        val keys = lists.associateBy { listKey(it) }
        listIds = lists.moved(keys[from] ?: return, keys[to] ?: return)
    }

    private fun List<Long>.moved(from: Any, to: Any): List<Long> {
        val i = indexOf(from)
        val j = indexOf(to) // -1: not a task of this level
        return if (i >= 0 && j >= 0) toMutableList().apply { add(j, removeAt(i)) } else this
    }

    private fun start(id: Long) {
        ids = MyOrder.level(openWith(id), id).map { it.row.id }
        holding = true
    }

    private fun drop(id: Long) {
        holding = false
        val wanted = ids ?: return
        val rows = MyOrder.level(openWith(id), id).associate { it.row.id to it.row }
        if (id !in rows || rows.keys.toList() == wanted) { ids = null; return }
        scope.launch {
            place(wanted.mapNotNull { rows[it] }, id).join()
            // The dropped order stays on screen until the list itself has it (no jump back).
            withTimeoutOrNull(1500) { snapshotFlow { MyOrder.level(openWith(id), id).map { it.row.id } }.first { it == wanted } }
            if (!holding) ids = null
        }
    }

    private fun step(id: Long, by: Int): Boolean {
        val level = MyOrder.level(openWith(id), id).map { it.row }
        val i = level.indexOfFirst { it.id == id }
        if (i < 0 || i + by !in level.indices) return false
        place(level.toMutableList().apply { add(i + by, removeAt(i)) }, id)
        return true
    }

    private fun startList() {
        listIds = home().sections.map { it.list.id }
        movingLists = true
    }

    private fun dropList() {
        movingLists = false
        val wanted = listIds ?: return
        if (wanted == home().sections.map { it.list.id }) { listIds = null; return }
        scope.launch {
            reorderLists(wanted)?.join()
            withTimeoutOrNull(1500) { snapshotFlow { home().sections.map { it.list.id } }.first { it == wanted } }
            if (!movingLists) listIds = null
        }
    }

    private fun stepList(id: Long, by: Int): Boolean {
        val all = home().sections
        val order = all.map { it.list.id }
        val i = order.indexOf(id)
        // Lists kept from the server always come last.
        if (i < 0 || i + by !in all.indices || all[i + by].list.keptFrom != null) return false
        reorderLists(order.toMutableList().apply { add(i + by, removeAt(i)) })
        return true
    }

    /** Hold, then drag; for screen readers "Move up" and "Move down", which each row adds to its own actions. */
    @Composable
    fun ReorderableCollectionItemScope.dragged(item: TaskItem): Modifier {
        val id = item.row.id
        return Modifier.longPressDraggableHandle(onDragStarted = { start(id) }, onDragStopped = { drop(id) })
    }

    @Composable
    fun ReorderableCollectionItemScope.draggedList(): Modifier {
        val haptics = LocalHapticFeedback.current
        return Modifier.longPressDraggableHandle(
            onDragStarted = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); startList() },
            onDragStopped = { dropList() },
        )
    }

    @Composable
    fun moveActions(id: Long): List<CustomAccessibilityAction> = actions { step(id, it) }

    @Composable
    fun moveListActions(id: Long): List<CustomAccessibilityAction> = actions { stepList(id, it) }

    @Composable
    private fun actions(step: (Int) -> Boolean): List<CustomAccessibilityAction> =
        listOf(CustomAccessibilityAction(stringResource(R.string.move_up)) { step(-1) }, CustomAccessibilityAction(stringResource(R.string.move_down)) { step(1) })
}

/** The key of a list's name in the main screen's list; a task's key is its id, a number. */
fun listKey(id: Long): String = "list-$id"

@Composable
fun rememberHomeDrag(listState: LazyListState, home: HomeView, place: (List<TaskRow>, Long) -> Job, reorderLists: (List<Long>) -> Job?): HomeDrag {
    val scope = rememberCoroutineScope()
    val current = rememberUpdatedState(home)
    val drag = remember(listState) { HomeDrag(listState, scope, { current.value }, place, reorderLists) }
    drag.reorderState = rememberReorderableLazyListState(listState) { from, to -> drag.over(from.key, to.key) }
    return drag
}
