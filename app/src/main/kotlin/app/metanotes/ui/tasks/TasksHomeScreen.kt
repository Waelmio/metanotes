package app.metanotes.ui.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.TaskOrder
import app.metanotes.data.db.TaskListEntity
import app.metanotes.navigation.ScreenMotion
import app.metanotes.tasks.SubtaskTyping
import app.metanotes.ui.common.PullToSync
import app.metanotes.ui.common.UndoBar
import app.metanotes.ui.home.keepsSideSwipes
import app.metanotes.ui.theme.LocalExtraColors
import java.time.LocalDate
import sh.calvin.reorderable.ReorderableItem

/** What the Tasks tab shows: everything, or the page by date, which the numbers on top and the lists' names open. */
private enum class TasksPage { MAIN, DATES }

/** How many completed tasks show at first, and with each "Show more". */
internal const val COMPLETED_STEP = 30

/**
 * The Tasks tab: the day's numbers, then every list with its tasks, then the completed ones. The numbers open the
 * same tasks by date ([DatePage]).
 */
@Composable
fun TasksHomeScreen(
    onOpenTask: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    /** The page of the new task quick add is writing. */
    onNewTaskPage: () -> Unit,
    onManageLists: () -> Unit = {},
    /** Whether this tab is the one shown. */
    active: Boolean = true,
    vm: TasksViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    var quickAdd by rememberSaveable { mutableStateOf<Long?>(null) }
    var quickAddDay by rememberSaveable { mutableStateOf<Long?>(null) }
    // Quick add waits while the new task's page is open.
    var away by rememberSaveable { mutableStateOf(false) }
    KeepDraft(vm.drafts)
    val draft by vm.drafts.draft.collectAsStateWithLifecycle()
    val picked by vm.pickedLists.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(TasksPage.MAIN) }
    var dates by rememberSaveable(stateSaver = DateView.Saver) { mutableStateOf(DateView(DateTab.ALL)) }
    val chips by vm.filter.collectAsStateWithLifecycle()
    // The lists picked on the page by date; none, or only lists that are gone, means all of them.
    val dateFilter = chips.copy(lists = chips.lists intersect ui.lists.map { it.id }.toSet())
    // The task whose "Add a subtask" line is being typed in.
    var adding by rememberSaveable { mutableStateOf<Long?>(null) }
    val mainList = rememberLazyListState()
    if (!ui.loaded) return
    if (!ui.tasksOn) {
        TasksOff(server = ui.server, onTurnOn = { vm.turnOn() })
        return
    }
    fun startQuickAdd(listId: Long?, day: LocalDate? = null) {
        vm.drafts.set(null)
        away = false
        quickAddDay = day?.toEpochDay()
        quickAdd = listId
    }
    /** The page by date starts anew each time: on "This week", with no chip on but the [list] whose name was tapped. */
    fun openDates(tab: DateTab, list: Long? = null) {
        adding = null
        dates = DateView(tab)
        vm.filter.value = DateFilter(lists = setOfNotNull(list))
        page = TasksPage.DATES
    }
    fun closeDates() {
        adding = null
        page = TasksPage.MAIN
    }
    BackHandler(enabled = active && page == TasksPage.DATES) { closeDates() }
    Scaffold(
        snackbarHost = { UndoBar() },
        floatingActionButton = {
            if (ui.defaultList != null && adding == null) {
                FloatingActionButton(
                    // With one list picked, the task is for that one; on the page by date, for the day shown there.
                    onClick = {
                        val onDates = page == TasksPage.DATES
                        val chosen = if (onDates) dateFilter.lists else picked
                        startQuickAdd((ui.lists.singleOrNull { it.id in chosen && it.writable } ?: ui.defaultList)?.id, if (onDates) dates.newTaskDay(ui.today) else null)
                    },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(56.dp),
                ) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.new_task), Modifier.size(28.dp)) }
            }
        },
    ) { padding ->
        // The keyboard covers the bar with the tabs too, so only its part above that bar is left free.
        val keyboard = WindowInsets.ime.exclude(WindowInsets.navigationBars.add(WindowInsets(bottom = 61.dp)))
        AnimatedContent(
            page,
            Modifier.fillMaxSize().padding(padding).then(if (adding != null) Modifier.windowInsetsPadding(keyboard) else Modifier),
            transitionSpec = { if (targetState == TasksPage.MAIN) ScreenMotion.back(this) else ScreenMotion.forward(this) },
            label = "tasks page",
        ) { p ->
            // The line being typed in, and the subtask it writes.
            val typer = adding?.let { id -> ui.rows.firstOrNull { it.id == id } }?.let { vm.typing(it) }
            val typed = typer?.key?.collectAsStateWithLifecycle()?.value
            val rows = RowActions(ui, vm, onOpenTask, adding, typer, adding?.let { TreeTyping(it, typed) }) { adding = it }
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (p == TasksPage.MAIN) {
                    val ids = ui.lists.map { it.id }.toSet().let { all -> (all intersect picked).ifEmpty { all } }
                    Header(
                        onOpenSearch, onSyncNow = if (ui.server) ({ vm.syncNow() }) else null, onOpenSettings, onManageLists, ui.order, vm::setOrder,
                        onCollapse = if (ids.any { it !in ui.folded }) ({ vm.foldLists(ids, true) }) else null,
                        onExpand = if (ids.any { it in ui.folded }) ({ vm.foldLists(ids, false) }) else null,
                    )
                    when {
                        ui.lists.isEmpty() && ui.someHidden -> AllHidden(onManageLists)
                        ui.lists.isEmpty() -> NoLists(server = ui.server, syncing = sync.running, onSyncNow = { vm.syncNow() })
                        else -> MainList(
                            ui, picked, mainList, vm, rows,
                            onOpen = { tab -> openDates(tab) },
                            onOpenList = { id -> openDates(DateTab.ALL, list = id) },
                            onAdd = { id -> startQuickAdd(id) },
                        )
                    }
                } else {
                    PageHeader(stringResource(R.string.by_date), onBack = { closeDates() }, onOpenSearch)
                    DatePage(
                        dates, { adding = null; dates = it }, dateFilter, { adding = null; vm.filter.value = it },
                        rows, onFoldCompleted = { vm.toggleCompleted() },
                    )
                }
            }
        }
    }
    // Back from the page, and the draft is gone: the task was added there.
    val added = away && draft == null
    LaunchedEffect(added) { if (added) startQuickAdd(null) }
    quickAdd?.takeIf { !added }?.let { listId ->
        QuickAddSheet(
            ui = ui,
            startList = listId,
            startDay = quickAddDay,
            vm = vm,
            away = away,
            setAway = { away = it },
            onOpenPage = onNewTaskPage,
            onDismiss = { startQuickAdd(null) },
        )
    }
}

@Composable
private fun Header(
    onSearch: () -> Unit,
    onSyncNow: (() -> Unit)?,
    onSettings: () -> Unit,
    onManageLists: () -> Unit,
    order: TaskOrder,
    onOrder: (TaskOrder) -> Unit,
    /** Closes or opens all lists; null: they already are. */
    onCollapse: (() -> Unit)?,
    onExpand: (() -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.tasks_title), fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f).semantics { heading() })
        IconButton(onClick = onSearch) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.task_options)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for ((o, label) in listOf(TaskOrder.DUE to R.string.order_due, TaskOrder.MINE to R.string.order_mine)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(label), fontWeight = if (o == order) FontWeight.Bold else null) },
                        trailingIcon = { if (o == order) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = c.primary) },
                        onClick = { menu = false; onOrder(o) },
                        modifier = Modifier.semantics { selected = o == order },
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(text = { Text(stringResource(R.string.collapse_all)) }, enabled = onCollapse != null, onClick = { menu = false; onCollapse?.invoke() })
                DropdownMenuItem(text = { Text(stringResource(R.string.expand_all)) }, enabled = onExpand != null, onClick = { menu = false; onExpand?.invoke() })
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(text = { Text(stringResource(R.string.manage_lists)) }, onClick = { menu = false; onManageLists() })
                if (onSyncNow != null) DropdownMenuItem(text = { Text(stringResource(R.string.sync_now)) }, onClick = { menu = false; onSyncNow() })
                DropdownMenuItem(text = { Text(stringResource(R.string.settings)) }, onClick = { menu = false; onSettings() })
            }
        }
    }
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit, onSearch: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        Text(
            title, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
        )
        IconButton(onClick = onSearch) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
    }
}

// ---- Rows, the same in every view ----

/** What the rows of one view share: the data they show and what can be done with them. */
internal class RowActions(
    val ui: TasksUi,
    val vm: TaskEdits,
    val onOpenTask: (Long) -> Unit,
    val adding: Long?,
    val typer: SubtaskTyping<String>?,
    val typing: TreeTyping?,
    val setAdding: (Long?) -> Unit,
) {
    val lists = ui.lists.associateBy { it.id }
    fun writable(item: TaskItem) = lists[item.row.listId]?.writable != false
}

/** One task: its swipes, and the row itself on [color]. */
@Composable
internal fun TaskRowIn(
    a: RowActions,
    look: RowLook,
    item: TaskItem,
    color: Color,
    modifier: Modifier = Modifier,
    /** The list's name on the row, in views that mix lists. */
    list: TaskListEntity? = null,
    /** The task's own strip in its list's colour; subtasks have none. */
    strip: Color? = null,
    /** Subtasks hang under it: the strip goes on down to them, and on the main screen the line from under its box. */
    opens: Boolean = false,
    /** On the main screen, not on a page by date: the tree from under the box, and more room at the row's end. */
    main: Boolean = false,
    /** The list's name on the row: not on a page of that one list. */
    label: Boolean = true,
    dateGroup: DateGroup? = null,
    faded: Boolean = false,
    swipe: Boolean = true,
    /** "Move up" and "Move down" in "My order". */
    moves: List<CustomAccessibilityAction> = emptyList(),
) {
    val writable = a.writable(item)
    val turning = item.row.id in a.ui.turning
    val shown = if (turning) item.copy(row = item.row.copy(done = !item.row.done)) else item
    val done = shown.row.done
    val toggle = { a.vm.setDone(item.row.id, !done) }
    val actions = if (!writable) emptyList() else listOf(
        CustomAccessibilityAction(stringResource(if (done) R.string.swipe_reopen else R.string.state_done)) { toggle(); true },
        CustomAccessibilityAction(stringResource(R.string.delete)) { a.vm.swiped(item.row, SwipeAction.DELETE); true },
    ) + moves
    val stem = if (main && opens) Modifier.boxStem(if (item.depth > 0) 20.dp else 22.dp, LocalExtraColors.current.treeLine) else Modifier
    SwipeableTask(done, enabled = writable && swipe && !turning, onAction = { a.vm.swiped(shown.row, it) }) {
        Box(Modifier.background(color).then(if (strip != null) Modifier.taskStrip(strip, faded, opens) else Modifier).then(modifier)) {
            TaskLine(
                shown, list?.takeIf { label }, look, writable,
                onToggle = { toggle() },
                onOpen = { a.onOpenTask(item.row.id) },
                onFold = { a.vm.toggleSubtasks(item.row) },
                dateGroup = dateGroup,
                faded = faded,
                turning = turning,
                actions = actions,
                modifier = stem,
                edge = if (main) RowEdge.AS_THE_BOX else RowEdge.NARROW,
            )
        }
    }
}

/** A row on the tree under its task: a subtask, or the line that adds one. [color]: the list's. [main]: as in [TaskRowIn]. */
@Composable
internal fun TreeRow(
    a: RowActions, look: RowLook, slot: TaskSlot, color: Color, back: Color, main: Boolean,
    modifier: Modifier = Modifier, swipe: Boolean = true, moves: List<CustomAccessibilityAction> = emptyList(),
) {
    // The tree stays where it is; only the row beside it is swiped.
    val tree = if (main) TreeLook.FROM_BOX else TreeLook.FROM_STRIP
    val branches = if (main) LocalExtraColors.current.treeLine else color
    val end = if (main) RowEdge.AS_THE_BOX.text else 12.dp
    Box(Modifier.fillMaxWidth().background(back).subtaskTree(slot, tree, color, branches).padding(start = tree.indent(slot.level))) {
        val item = slot.item
        if (item != null) {
            TaskRowIn(a, look, item, back, modifier, opens = slot.opens, main = main, swipe = swipe, moves = moves)
        } else if (slot.fresh) {
            // Under the line being typed in: a tap leaves that subtask in the list and goes on with the next.
            AddSubtask(typing = false, typer = null, onStart = { a.typer?.next() }, onStop = {})
        } else if (slot.addTo != null) {
            AddSubtask(
                typing = a.adding == slot.root,
                typer = a.typer,
                onStart = { a.setAdding(slot.root) },
                onStop = { a.setAdding(null) },
                end = end,
            )
        }
    }
}

// ---- The main screen ----

@Composable
private fun MainList(
    ui: TasksUi, picked: Set<Long>, listState: LazyListState, vm: TasksViewModel, a: RowActions,
    onOpen: (DateTab) -> Unit, onOpenList: (Long) -> Unit, onAdd: (Long) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val mine = ui.order == TaskOrder.MINE
    val whole = remember(ui.rows, ui.lists, mine) { TaskViews.homeView(ui.rows, ui.lists, if (mine) MyOrder.order else TaskViews.order) }
    val home = remember(whole, picked) { whole.only(picked) }
    val tiles = remember(ui.rows, ui.today, ui.now) { TaskViews.tiles(ui.rows, ui.today, ui.now) }
    val look = rowLook(ui.today, ui.now, ui.priority)
    val drag = rememberHomeDrag(listState, home, vm::place, vm::reorderLists)
    var shown by rememberSaveable { mutableIntStateOf(COMPLETED_STEP) }
    PullToSync(enabled = ui.server, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)) {
            item(key = "top") { Tiles(tiles, whole.all, onOpen) }
            if (whole.sections.size > 1) item(key = "chips") { ListChips(whole, picked, onAll = { vm.pickedLists.value = emptySet() }, onPick = vm::pickList) }
            if (mine) item(key = "hint") {
                Text(stringResource(R.string.order_hint), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp))
            }
            for (s in drag.sections) {
                val l = s.list
                val folded = l.id in ui.folded || drag.movingLists
                item(key = listKey(l.id), contentType = "list") {
                    ReorderableItem(drag.reorder, key = listKey(l.id), enabled = l.keptFrom == null && !drag.movingTask) { dragging ->
                        val movable = l.keptFrom == null && home.sections.size > 1
                        val moves = if (movable) drag.moveListActions(l.id) else emptyList()
                        ListHeader(
                            s, folded, dragging, moves, if (movable) with(drag) { draggedList() } else Modifier,
                            onOpen = { onOpenList(l.id) },
                            onFold = { vm.foldList(l.id) },
                            onAdd = if (l.writable && !drag.movingLists) ({ onAdd(l.id) }) else null,
                        )
                    }
                }
                if (folded) continue
                val open = drag.shown(s)
                if (open.isEmpty()) {
                    item(key = "empty-${l.id}", contentType = "empty") {
                        CardRow(last = true, Modifier.animateItem()) {
                            Text(stringResource(R.string.all_done), fontSize = 15.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 15.dp, top = 14.dp, bottom = 14.dp))
                        }
                    }
                    continue
                }
                val slots = TaskViews.slots(open, a.typing) { l.writable && !drag.movingTask }
                val movable = mine && l.writable
                itemsIndexed(slots, key = { _, x -> x.item?.row?.id ?: "${if (x.fresh) "next" else "add"}-${x.root}" }, contentType = { _, x -> if (x.item == null) "add" else "task" }) { i, slot ->
                    val item = slot.item
                    val stripe = listStripe(l, c.surfaceContainerLow)
                    if (item == null) {
                        CardRow(last = i == slots.lastIndex, Modifier.animateItem()) { TreeRow(a, look, slot, stripe, c.surfaceContainerLow, main = true) }
                        return@itemsIndexed
                    }
                    ReorderableItem(drag.reorder, key = item.row.id, enabled = movable && drag.canMove(item.row.id)) { dragging ->
                        // The swipe lies around the drag: once a held task moves, its drag has the finger.
                        val held = if (movable && !item.row.done) with(drag) { dragged(item) } else Modifier
                        val steps = if (movable && !item.row.done) drag.moveActions(item.row.id) else emptyList()
                        val back = if (dragging) c.surfaceContainerHigh else c.surfaceContainerLow
                        CardRow(last = i == slots.lastIndex, lifted = dragging) {
                            if (slot.inTree) TreeRow(a, look, slot, stripe, back, main = true, held, swipe = !dragging, moves = steps)
                            else TaskRowIn(a, look, item, back, held, strip = stripe, opens = slot.opens, main = true, swipe = !dragging, moves = steps)
                        }
                    }
                }
            }
            if (!drag.movingLists) completed(home.completed, ui.completedOpen, shown, a, look, main = true, onFold = { vm.toggleCompleted() }, onMore = { shown += COMPLETED_STEP })
        }
    }
}

/** "All", then every list in its order with how many tasks are open: picks the lists shown below, one or several. */
@Composable
private fun ListChips(home: HomeView, picked: Set<Long>, onAll: () -> Unit, onPick: (Long) -> Unit) {
    val state = rememberLazyListState()
    val all = home.sections.none { it.list.id in picked }
    LazyRow(
        Modifier.padding(top = 4.dp).keepsSideSwipes(state), state = state,
        contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all") { ListChip(stringResource(R.string.all_tasks), home.all, null, all, onAll) }
        items(home.sections, key = { it.list.id }) { s -> ListChip(listName(s.list), s.count, s.list, s.list.id in picked) { onPick(s.list.id) } }
    }
}

/** A list in its colour, or without a [list] something else to pick, in the app's. [count]: its open tasks, where they are shown. */
@Composable
internal fun ListChip(name: String, count: Int?, list: TaskListEntity?, on: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val back = if (!on) c.background else if (list == null) c.primaryContainer else listTint(list, 0.20f, 0.34f)
    val edge = if (!on) c.outlineVariant else if (list == null) c.primary else listStripe(list, back)
    val spoken = if (count == null) name else name + ", " + pluralStringResource(R.plurals.open_tasks, count, count)
    Row(
        Modifier.minimumInteractiveComponentSize().heightIn(min = 36.dp).clip(shape).background(back).border(if (on) 1.5.dp else 1.dp, edge, shape)
            .toggleable(on, role = Role.Checkbox) { onClick() }.semantics { contentDescription = spoken }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (list != null) Box(Modifier.size(9.dp).background(listStripe(list, back), CircleShape))
        Text(name, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        if (count != null) Text("$count", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) c.onSurface else c.onSurfaceVariant)
    }
}

/** The day's numbers: today (late tasks included) with what is done of it, then late tasks and all open ones. */
@Composable
private fun Tiles(t: Tiles, all: Int, onOpen: (DateTab) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val total = t.todayTotal
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.primaryContainer)
                .clickable(role = Role.Button) { onOpen(DateTab.TODAY) }.padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.today), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
                    Text(
                        if (total == 0) stringResource(R.string.nothing_due_today) else stringResource(R.string.done_of, t.doneToday, total),
                        fontSize = 24.sp, fontWeight = FontWeight.Bold, color = c.onSurface, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                TileIcon(R.drawable.ic_calendar, 44.dp, c.primary)
            }
            if (total > 0) ProgressLine(t.doneToday, total, 8.dp, Modifier.padding(top = 14.dp), track = c.onSurface.copy(alpha = 0.12f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val late = t.late > 0
            Tile(t.late, stringResource(R.string.overdue), R.drawable.ic_clock, if (late) c.errorContainer else c.surfaceContainer, if (late) c.onErrorContainer else c.onSurface, Modifier.weight(1f)) { onOpen(DateTab.OVERDUE) }
            Tile(all, stringResource(R.string.all_tasks), R.drawable.ic_tasks, c.surfaceContainer, c.onSurface, Modifier.weight(1f)) { onOpen(DateTab.ALL) }
        }
    }
}

@Composable
private fun Tile(number: Int, label: String, icon: Int, back: Color, front: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 82.dp).clip(RoundedCornerShape(16.dp)).background(back).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("$number", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = front)
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = front)
        }
        TileIcon(icon, 38.dp, front)
    }
}

/** A tile's icon on a round patch of its own colour. */
@Composable
private fun TileIcon(icon: Int, size: Dp, color: Color) {
    Box(Modifier.size(size).background(color.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(size * 0.54f), tint = color)
    }
}

/** A list's name on a band of its colour: a tap opens the list's page, the arrow opens and closes the list, holding it moves the list ([moves] for screen readers). */
@Composable
private fun ListHeader(
    s: HomeSection,
    folded: Boolean,
    dragging: Boolean,
    moves: List<CustomAccessibilityAction>,
    modifier: Modifier,
    onOpen: () -> Unit,
    onFold: () -> Unit,
    onAdd: (() -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    val l = s.list
    val name = listName(l)
    val bottom = if (folded) 16.dp else 0.dp
    val shape = RoundedCornerShape(16.dp, 16.dp, bottom, bottom)
    val band = listTint(l, 0.20f, 0.34f)
    val stripe = listStripe(l, band)
    val state = stringResource(if (folded) R.string.folded else R.string.unfolded)
    val count = pluralStringResource(R.plurals.open_tasks, s.count, s.count)
    val viewOnly = stringResource(R.string.list_read_only)
    val spoken = listOfNotNull(name, count, viewOnly.takeIf { !l.writable }).joinToString(", ")
    Row(
        Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp).fillMaxWidth().liftedCard(dragging, shape).background(band)
            .heightIn(min = 52.dp).then(modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 52.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_list_page), onClick = onOpen)
                .semantics(mergeDescendants = true) { contentDescription = spoken; customActions = moves; heading() }
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(10.dp).background(stripe, CircleShape))
            Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text("${s.count}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            if (!l.writable) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(13.dp), tint = c.onSurface)
                    Text(viewOnly, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c.onSurface, maxLines = 1)
                }
            }
        }
        if (onAdd != null) {
            IconButton(onClick = onAdd) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add_task_to, name), Modifier.size(22.dp), tint = c.primary) }
        }
        val fold = stringResource(if (folded) R.string.expand_list else R.string.collapse_list, name)
        Box(
            Modifier.size(width = 48.dp, height = 52.dp).clickable(role = Role.Button, onClick = onFold)
                .semantics { contentDescription = fold; stateDescription = state },
            contentAlignment = Alignment.Center,
        ) { FoldArrow(folded, 20.dp, c.onSurface) }
    }
}

/** A row of a list's card, with round corners at the end. */
@Composable
private fun CardRow(last: Boolean, modifier: Modifier = Modifier, lifted: Boolean = false, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    val bottom = if (last) 16.dp else 0.dp
    val shape = if (lifted) RoundedCornerShape(12.dp) else RoundedCornerShape(bottomStart = bottom, bottomEnd = bottom)
    Box(
        modifier.padding(horizontal = 12.dp).fillMaxWidth().liftedCard(lifted, shape).background(c.surfaceContainerLow)
            .padding(bottom = if (last && !lifted) 4.dp else 0.dp),
    ) { content() }
}

/** "Completed · N" at the end of a view, closed at first, and its rows when open. */
internal fun LazyListScope.completed(items: List<TaskItem>, open: Boolean, shown: Int, a: RowActions, look: RowLook, main: Boolean, onFold: () -> Unit, onMore: () -> Unit) {
    if (items.isEmpty()) return
    item(key = "completed", contentType = "completed") {
        val c = MaterialTheme.colorScheme
        val state = stringResource(if (open) R.string.unfolded else R.string.folded)
        Row(
            Modifier.animateItem().padding(top = 10.dp).fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onFold)
                .semantics { stateDescription = state }.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FoldArrow(!open, 18.dp, c.onSurfaceVariant)
            Text(stringResource(R.string.completed_count, items.size), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant)
        }
    }
    if (!open) return
    items(items.take(shown), key = { "done-${it.row.id}" }, contentType = { "done" }) { item ->
        val list = a.lists[item.row.listId]
        Box(Modifier.animateItem()) { TaskRowIn(a, look, item, MaterialTheme.colorScheme.background, list = list, strip = listStripe(list), main = main, faded = true) }
    }
    if (items.size > shown) item(key = "more") {
        Text(
            stringResource(R.string.show_more), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onMore).padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}

// ---- Empty states ----

@Composable
internal fun AllDone(title: String, text: String?) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val soft = c.primaryContainer
        val strong = c.primary
        val on = c.onPrimary
        Canvas(Modifier.size(150.dp)) {
            val u = size.minDimension / 160f
            drawCircle(soft, 64 * u)
            drawCircle(strong, 40 * u)
            val p = Path().apply { moveTo(62 * u, 81 * u); lineTo(74 * u, 93 * u); lineTo(98 * u, 67 * u) }
            drawPath(p, on, style = Stroke(8 * u, cap = StrokeCap.Round))
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        if (text != null) Text(text, fontSize = 15.sp, color = c.onSurfaceVariant, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun NoLists(server: Boolean, syncing: Boolean, onSyncNow: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(painterResource(R.drawable.ic_tasks), null, Modifier.size(56.dp), tint = c.primary)
        Text(stringResource(R.string.no_lists_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        if (server) {
            Text(stringResource(R.string.no_lists_text), fontSize = 15.sp, color = c.onSurfaceVariant, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            OutlinedButton(onClick = onSyncNow, enabled = !syncing, modifier = Modifier.padding(top = 20.dp)) { Text(stringResource(R.string.sync_now), fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Every list is hidden (possible when none can take tasks, so none is the default). */
@Composable
private fun AllHidden(onManageLists: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(painterResource(R.drawable.ic_tasks), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.all_lists_hidden), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        OutlinedButton(onClick = onManageLists, modifier = Modifier.padding(top = 20.dp)) { Text(stringResource(R.string.manage_lists), fontWeight = FontWeight.SemiBold) }
    }
}

/** Tasks switched off (choice 4): what tasks are, and "Turn on tasks". */
@Composable
private fun TasksOff(server: Boolean, onTurnOn: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(painterResource(R.drawable.ic_tasks), null, Modifier.size(56.dp), tint = c.primary)
        Text(stringResource(R.string.tasks_off_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        Text(
            stringResource(if (server) R.string.tasks_off_text_server else R.string.tasks_off_text_local),
            fontSize = 15.sp, color = c.onSurfaceVariant, lineHeight = 22.sp, modifier = Modifier.padding(top = 8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        androidx.compose.material3.Button(onClick = onTurnOn, modifier = Modifier.padding(top = 20.dp)) { Text(stringResource(R.string.turn_on_tasks), fontWeight = FontWeight.SemiBold) }
        Spacer(Modifier.height(40.dp))
    }
}
