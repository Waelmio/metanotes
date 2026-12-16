package app.metanotes.ui.tasks

import android.text.format.DateFormat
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.selected
import app.metanotes.R
import app.metanotes.data.TaskOrder
import app.metanotes.data.TaskView
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.ui.common.FillAndScroll
import app.metanotes.ui.common.PullToSync
import app.metanotes.ui.common.UndoBar
import app.metanotes.ui.home.keepsSideSwipes
import app.metanotes.ui.theme.LocalExtraColors
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Colour of a list's dot: the server's colour, or grey. */
fun listColor(l: TaskListEntity?): Color =
    l?.color?.removePrefix("#")?.take(6)?.toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Color(0xFF7A7885)

/** The list's name as the chips show it. */
@Composable
fun listName(l: TaskListEntity): String = l.keptFrom?.let { stringResource(R.string.kept_from, it) } ?: l.name

/** The Tasks home: header with the view switch, then the Lists view or the By date view (mockup TasksA / TasksB). */
@Composable
fun TasksHomeScreen(
    onOpenTask: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onManageLists: () -> Unit = {},
    vm: TasksViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val showCompleted by vm.showCompleted.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    var quickAdd by rememberSaveable { mutableStateOf<Long?>(null) }
    if (!ui.loaded) return
    if (!ui.tasksOn) {
        TasksOff(server = ui.server, onTurnOn = { vm.turnOn() })
        return
    }
    val byDate = ui.view == TaskView.BY_DATE
    Scaffold(
        snackbarHost = { UndoBar() },
        floatingActionButton = {
            if (byDate && ui.defaultList != null) {
                FloatingActionButton(
                    onClick = { quickAdd = ui.defaultList?.id },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(56.dp),
                ) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.new_task), Modifier.size(28.dp)) }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Header(
                title = if (byDate) stringResource(R.string.all_lists) else ui.shown?.let { listName(it) } ?: stringResource(R.string.tasks_title),
                view = ui.view,
                onView = vm::setView,
                onSearch = onOpenSearch,
                showCompleted = showCompleted,
                onToggleCompleted = { vm.showCompleted.value = !showCompleted },
                onSyncNow = if (ui.server) ({ vm.syncNow() }) else null,
                onSettings = onOpenSettings,
                onManageLists = onManageLists,
                order = ui.order,
                onOrder = vm::setOrder,
            )
            when {
                ui.lists.isEmpty() && ui.someHidden -> AllHidden(onManageLists)
                ui.lists.isEmpty() -> NoLists(server = ui.server, syncing = sync.running, onSyncNow = { vm.syncNow() })
                byDate -> ByDateView(ui, filter, vm, onOpenTask)
                else -> ListsView(ui, showCompleted, vm, onOpenTask, onAdd = { quickAdd = it }, onManageLists = onManageLists)
            }
        }
    }
    quickAdd?.let { listId ->
        QuickAddSheet(
            ui = ui,
            startList = listId,
            vm = vm,
            onOpenTask = { quickAdd = null; onOpenTask(it) },
            onDismiss = { quickAdd = null },
        )
    }
}

@Composable
private fun Header(
    title: String,
    view: TaskView,
    onView: (TaskView) -> Unit,
    onSearch: () -> Unit,
    showCompleted: Boolean,
    onToggleCompleted: () -> Unit,
    onSyncNow: (() -> Unit)?,
    onSettings: () -> Unit,
    onManageLists: () -> Unit,
    order: TaskOrder,
    onOrder: (TaskOrder) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        val switchLabel = stringResource(R.string.task_view)
        Row(
            Modifier.padding(end = 2.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(10.dp))
                .semantics { contentDescription = switchLabel },
        ) {
            listOf(TaskView.LISTS to R.string.task_view_lists, TaskView.BY_DATE to R.string.task_view_by_date).forEachIndexed { i, (v, label) ->
                val on = v == view
                if (i > 0) Box(Modifier.width(1.dp).height(32.dp).background(c.outlineVariant))
                Text(
                    stringResource(label),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (on) c.primary else c.onSurface,
                    modifier = Modifier.background(if (on) c.primaryContainer else Color.Transparent)
                        .clickable(role = Role.Tab) { onView(v) }.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }
        IconButton(onClick = onSearch) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.task_options)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (view == TaskView.LISTS) {
                    for ((o, label) in listOf(TaskOrder.DUE to R.string.order_due, TaskOrder.MINE to R.string.order_mine)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(label), fontWeight = if (o == order) FontWeight.Bold else null) },
                            trailingIcon = { if (o == order) Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(20.dp), tint = c.primary) },
                            onClick = { menu = false; onOrder(o) },
                            modifier = Modifier.semantics { selected = o == order },
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    DropdownMenuItem(
                        text = { Text(stringResource(if (showCompleted) R.string.hide_completed else R.string.show_completed)) },
                        onClick = { menu = false; onToggleCompleted() },
                    )
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.manage_lists)) }, onClick = { menu = false; onManageLists() })
                if (onSyncNow != null) DropdownMenuItem(text = { Text(stringResource(R.string.sync_now)) }, onClick = { menu = false; onSyncNow() })
                DropdownMenuItem(text = { Text(stringResource(R.string.settings)) }, onClick = { menu = false; onSettings() })
            }
        }
    }
}

// ---- Lists view ----

@Composable
private fun ListsView(
    ui: TasksUi,
    showCompleted: Boolean,
    vm: TasksViewModel,
    onOpenTask: (Long) -> Unit,
    onAdd: (Long) -> Unit,
    onManageLists: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shown = ui.shown ?: return
    val mine = ui.order == TaskOrder.MINE
    val view = remember(ui.rows, shown.id, mine) { TaskViews.listView(ui.rows, shown.id, if (mine) MyOrder.order else TaskViews.order) }
    val now = vm.now()
    val use24h = DateFormat.is24HourFormat(LocalContext.current)
    val words = dueWords()
    Column(Modifier.fillMaxSize()) {
        val chips = rememberLazyListState()
        // The order shown while a list is dragged and until it is saved; otherwise the saved one.
        val saved = ui.lists.map { it.id }
        var order by remember { mutableStateOf(saved) }
        var moving by remember { mutableStateOf(false) }
        if (!moving && order != saved) order = saved
        val byId = ui.lists.associateBy { it.id }
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current
        val reorder = rememberReorderableLazyListState(chips) { from, to ->
            val i = order.indexOf(from.key)
            val j = order.indexOf(to.key)
            if (i >= 0 && j >= 0) order = order.toMutableList().apply { add(j, removeAt(i)) }
        }
        LazyRow(Modifier.keepsSideSwipes(chips), state = chips, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(order.mapNotNull { byId[it] }, key = { it.id }) { l ->
                // Hold a list, then drag it to its place. Lists kept from the server always come last.
                ReorderableItem(reorder, key = l.id, enabled = l.keptFrom == null) { dragging ->
                    Surface(
                        color = if (dragging) c.surfaceVariant else c.background,
                        shape = RoundedCornerShape(17.dp),
                        shadowElevation = if (dragging) 6.dp else 0.dp,
                        modifier = Modifier.longPressDraggableHandle(
                            enabled = l.keptFrom == null && ui.lists.size > 1,
                            onDragStarted = { moving = true; haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragStopped = {
                                val wanted = order
                                scope.launch {
                                    vm.reorderLists(wanted)?.join()
                                    withTimeoutOrNull(300) { vm.ui.first { u -> u.lists.map { it.id } == wanted } }
                                    moving = false
                                }
                            },
                        ),
                    ) { ListChip(l, l.id == shown.id) { vm.showList(l.id) } }
                }
            }
            item(key = "manage") { ManageChip(onManageLists) }
        }
        PullToSync(enabled = ui.server, Modifier.weight(1f)) {
            if (view.open.isEmpty() && !showCompleted) {
                FillAndScroll {
                    AllDone(
                        title = stringResource(R.string.all_done_in, listName(shown)),
                        text = if (shown.writable) stringResource(R.string.all_done_text) else null,
                        completed = view.completed.size,
                        onShowCompleted = { vm.showCompleted.value = true },
                    )
                }
            } else {
                val drag = rememberTaskDrag(view.open, shown.id, vm::place)
                LazyColumn(Modifier.fillMaxSize(), state = drag.listState, contentPadding = PaddingValues(vertical = 4.dp)) {
                    if (mine && shown.writable && view.open.size > 1) item(key = "hint") {
                        Text(stringResource(R.string.order_hint), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                    }
                    items(drag.shown, key = { it.row.id }) { item ->
                        ReorderableItem(drag.reorder, key = item.row.id, enabled = mine) { dragging ->
                            // The swipe lies around the drag: once a held task moves, its drag has the finger.
                            SwipeableTask(item.row.done, enabled = shown.writable && !dragging, onAction = { vm.swiped(item.row, it) }) {
                                Surface(
                                    color = if (dragging) c.surfaceVariant else c.background,
                                    shadowElevation = if (dragging) 6.dp else 0.dp,
                                    modifier = if (mine && shown.writable && !item.row.done) with(drag) { dragged(item) } else Modifier,
                                ) {
                                    TaskLine(item, null, ui.today, now, use24h, words, shown.writable, onToggle = { vm.setDone(item.row.id, !item.row.done) }, onOpen = { onOpenTask(item.row.id) }, onChevron = { vm.toggleSubtasks(item.row) })
                                }
                            }
                        }
                    }
                    if (view.completed.isNotEmpty()) {
                        item(key = "completed") {
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.showCompleted.value = !showCompleted }.padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(painterResource(if (showCompleted) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right), null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                                Text(stringResource(R.string.completed_count, view.completed.size), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        if (showCompleted) items(view.completed, key = { "done-${it.row.id}" }) { item ->
                            SwipeableTask(done = true, enabled = shown.writable, onAction = { vm.swiped(item.row, it) }) {
                                Surface(color = c.background) {
                                    TaskLine(item, null, ui.today, now, use24h, words, shown.writable, onToggle = { vm.setDone(item.row.id, false) }, onOpen = { onOpenTask(item.row.id) }, onChevron = {})
                                }
                            }
                        }
                    }
                }
            }
        }
        AddBar(shown) { onAdd(shown.id) }
    }
}

@Composable
private fun ListChip(l: TaskListEntity, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Row(
        Modifier.height(34.dp).clip(shape)
            .then(if (selected) Modifier.background(c.primaryContainer) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(role = Role.Tab, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).background(listColor(l), CircleShape))
        Text(listName(l), fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = if (selected) c.primary else c.onSurface, maxLines = 1)
        val tag = when {
            !l.writable -> stringResource(R.string.list_read_only)
            l.href == null && l.keptFrom != null -> stringResource(R.string.list_on_this_phone)
            else -> null
        }
        if (tag != null) Text(tag, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant)
    }
}

@Composable
private fun ManageChip(onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Row(
        Modifier.height(34.dp).clip(shape).border(1.dp, c.outlineVariant, shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(R.drawable.ic_tune), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
        Text(stringResource(R.string.manage_chip), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.onSurfaceVariant)
    }
}

@Composable
private fun AddBar(list: TaskListEntity, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).fillMaxWidth().height(56.dp).clip(RoundedCornerShape(28.dp)).background(c.surfaceVariant)
            .clickable(enabled = list.writable, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (list.writable) {
            Icon(painterResource(R.drawable.ic_add), null, tint = c.primary)
            Text(stringResource(R.string.add_task_to, listName(list)), fontSize = 16.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
        } else {
            Icon(painterResource(R.drawable.ic_lock), null, tint = c.onSurfaceVariant)
            Text(stringResource(R.string.list_read_only_add), fontSize = 16.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

// ---- By date view ----

@Composable
private fun ByDateView(ui: TasksUi, filter: DateFilter, vm: TasksViewModel, onOpenTask: (Long) -> Unit) {
    val c = MaterialTheme.colorScheme
    val sections = remember(ui.rows, ui.today, filter) { TaskViews.byDate(ui.rows, ui.today, filter) }
    val tags = remember(ui.rows) { TaskViews.topTags(ui.rows) }
    Column(Modifier.fillMaxSize()) {
        val chips = rememberLazyListState()
        LazyRow(Modifier.keepsSideSwipes(chips), state = chips, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(stringResource(R.string.filter_high_priority), filter.highOnly) { vm.toggleHigh() } }
            items(tags) { t -> FilterChip("#$t", filter.tags.any { it.equals(t, true) }) { vm.toggleTag(t) } }
        }
        PullToSync(enabled = ui.server, Modifier.weight(1f)) {
            if (sections.isEmpty()) {
                FillAndScroll {
                    if (filter != DateFilter()) {
                        Text(stringResource(R.string.nothing_matches), color = c.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                    } else {
                        AllDone(stringResource(R.string.all_done), stringResource(if (ui.someHidden) R.string.all_done_by_date_hidden else R.string.all_done_by_date_text), 0) {}
                    }
                }
                return@PullToSync
            }
            DateList(ui, sections, vm, onOpenTask)
        }
    }
}

@Composable
private fun DateList(ui: TasksUi, sections: List<DateSection>, vm: TasksViewModel, onOpenTask: (Long) -> Unit) {
    val c = MaterialTheme.colorScheme
    val lists = remember(ui.lists) { ui.lists.associateBy { it.id } }
    val now = vm.now()
    val use24h = DateFormat.is24HourFormat(LocalContext.current)
    val words = dueWords()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        for (s in sections) {
            item(key = "h-${s.group}") {
                val label = when (s.group) {
                    DateGroup.OVERDUE -> stringResource(R.string.group_overdue, s.items.size)
                    DateGroup.TODAY -> DueText.todayHeading(ui.today, words)
                    DateGroup.TOMORROW -> stringResource(R.string.group_tomorrow)
                    DateGroup.LATER -> stringResource(R.string.group_later)
                    DateGroup.NO_DATE -> stringResource(R.string.group_no_date)
                }
                Text(
                    label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = if (s.group == DateGroup.OVERDUE) LocalExtraColors.current.attention else c.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 2.dp),
                )
            }
            items(s.items, key = { it.row.id }) { item ->
                val list = lists[item.row.listId]
                val writable = list?.writable != false
                SwipeableTask(item.row.done, enabled = writable, onAction = { vm.swiped(item.row, it) }) {
                    Surface(color = c.background) {
                        TaskLine(item, list, ui.today, now, use24h, words, writable, onToggle = { vm.setDone(item.row.id, true) }, onOpen = { onOpenTask(item.row.id) }, onChevron = {}, dateGroup = s.group)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChip(label: String, on: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Text(
        label,
        fontSize = 14.sp,
        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
        color = if (on) c.primary else c.onSurface,
        modifier = Modifier.height(34.dp).clip(shape)
            .then(if (on) Modifier.background(c.primaryContainer) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(role = Role.Checkbox, onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

// ---- One task ----

@Composable
fun dueWords() = DueWords(stringResource(R.string.today), stringResource(R.string.tomorrow), stringResource(R.string.yesterday))

/**
 * One task row: done circle in its priority's colour, title, and a line with due, bell, subtasks count and tags.
 * With [list] (By date) the line starts with the list's dot and name, and the due shows only its time when the
 * group already says the day.
 */
@Composable
fun TaskLine(
    item: TaskItem,
    list: TaskListEntity?,
    today: LocalDate,
    now: Long,
    use24h: Boolean,
    words: DueWords,
    writable: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onChevron: () -> Unit,
    dateGroup: DateGroup? = null,
) {
    val c = MaterialTheme.colorScheme
    val extra = LocalExtraColors.current
    val r = item.row
    val sub = item.depth > 0
    Row(Modifier.fillMaxWidth().padding(start = (6 + 32 * item.depth.coerceAtMost(2)).dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        DoneCircle(r.done, r.priority, writable, onToggle)
        Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 6.dp)) {
            Text(
                r.summary.ifBlank { stringResource(R.string.untitled) },
                fontSize = if (sub) 15.sp else 16.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 21.sp,
                color = if (r.done) c.onSurfaceVariant else c.onSurface,
                textDecoration = if (r.done) TextDecoration.LineThrough else null,
            )
            val late = DueText.late(r, today, now)
            val dueText = r.dueDay?.let { d ->
                if (dateGroup == DateGroup.TODAY || dateGroup == DateGroup.TOMORROW) r.dueMinute?.let { DueText.time(it, use24h) }
                else DueText.label(d, r.dueMinute, today, use24h, words)
            }
            val tags = TaskViews.tagsOf(r)
            if (list != null || dueText != null || r.hasAlarms || item.subsTotal > 0 || tags.isNotEmpty() || r.inConflict || r.repeats || item.doneParent != null) {
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (list != null) {
                        Box(Modifier.size(8.dp).background(listColor(list), CircleShape))
                        Text(listName(list), fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1)
                    }
                    if (dueText != null) {
                        Text(dueText, fontSize = 13.sp, fontWeight = if (late) FontWeight.Bold else FontWeight.SemiBold, color = if (late) extra.attention else c.onSurfaceVariant)
                    }
                    if (r.hasAlarms) Icon(painterResource(R.drawable.ic_bell), stringResource(R.string.has_reminder), Modifier.size(15.dp), tint = c.onSurfaceVariant)
                    if (item.subsTotal > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_subtask), null, Modifier.size(15.dp), tint = c.onSurfaceVariant)
                            Text(stringResource(R.string.subtasks_count, item.subsDone, item.subsTotal), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 3.dp))
                        }
                    }
                    item.doneParent?.let { p ->
                        Text(stringResource(R.string.from_done_task, p.ifBlank { stringResource(R.string.untitled) }), fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    }
                    if (tags.isNotEmpty()) Text(tags.joinToString(" ") { "#$it" }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (r.inConflict) Icon(painterResource(R.drawable.ic_warning), stringResource(R.string.conflict_mark), Modifier.size(15.dp), tint = extra.attention)
                }
            }
        }
        if (item.subsTotal > 0 && list == null && !r.done) {
            IconButton(onClick = onChevron, enabled = writable) {
                Icon(
                    painterResource(if (r.hideSubtasks) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up),
                    stringResource(R.string.show_hide_subtasks),
                    tint = c.onSurfaceVariant,
                )
            }
        }
    }
}

/** The round tick box: filled with a check when done, otherwise a ring in the priority's colour (choice 13). */
@Composable
fun DoneCircle(isDone: Boolean, priority: Int, enabled: Boolean, onToggle: () -> Unit, size: Int = 22) {
    val c = MaterialTheme.colorScheme
    val extra = LocalExtraColors.current
    val label = stringResource(if (isDone) R.string.mark_not_done else R.string.mark_done)
    val ring = when (TaskViews.band(priority)) {
        TaskViews.Band.HIGH -> extra.attention
        TaskViews.Band.MEDIUM -> c.primary
        else -> c.onSurfaceVariant
    }
    val fill = when (TaskViews.band(priority)) {
        TaskViews.Band.HIGH -> extra.attention.copy(alpha = 0.14f)
        TaskViews.Band.MEDIUM -> c.primary.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val check = c.onPrimary
    val done = c.primary
    Box(
        Modifier.size(44.dp).clickable(enabled = enabled, role = Role.Checkbox, onClickLabel = label, onClick = onToggle).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size.dp)) {
            val rad = this.size.minDimension / 2
            if (isDone) {
                drawCircle(done, rad)
                val p = Path().apply {
                    moveTo(this@Canvas.size.width * 0.30f, this@Canvas.size.height * 0.51f)
                    lineTo(this@Canvas.size.width * 0.43f, this@Canvas.size.height * 0.65f)
                    lineTo(this@Canvas.size.width * 0.71f, this@Canvas.size.height * 0.37f)
                }
                drawPath(p, check, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
            } else {
                drawCircle(fill, rad)
                drawCircle(ring, rad - 1.dp.toPx(), center = Offset(this.size.width / 2, this.size.height / 2), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

// ---- Empty states ----

@Composable
private fun AllDone(title: String, text: String?, completed: Int, onShowCompleted: () -> Unit) {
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
        if (completed > 0) {
            OutlinedButton(onClick = onShowCompleted, modifier = Modifier.padding(top = 20.dp)) {
                Text(stringResource(R.string.show_n_completed, completed), fontWeight = FontWeight.SemiBold)
            }
        }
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
