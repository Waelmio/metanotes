package app.metanotes.ui.tasks

import androidx.compose.animation.core.animate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.ui.common.FillAndScroll
import app.metanotes.ui.common.PullToSync
import app.metanotes.ui.home.keepsSideSwipes

/**
 * The tasks by date: the tabs All, Today, Overdue and the days picked in the calendar, the chips that filter all of
 * them, and the tasks. The [view] (tab and days) and the [filter] belong to the screen around it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DatePage(
    view: DateView, onView: (DateView) -> Unit,
    filter: DateFilter, onFilter: (DateFilter) -> Unit,
    a: RowActions, onFoldCompleted: () -> Unit,
    pull: @Composable (@Composable () -> Unit) -> Unit = { PullToSync(enabled = a.ui.server, Modifier.fillMaxSize(), content = it) },
) {
    val ui = a.ui
    val c = MaterialTheme.colorScheme
    val today = ui.today
    val all = remember(ui.rows, today, ui.now, filter) { TaskViews.byDate(ui.rows, today, ui.now, filter) }
    val late = all.filter { it.group == DateGroup.OVERDUE }
    val due = TaskViews.todayPage(all)
    val range = view.range(today)
    val sections = when (view.tab) {
        DateTab.ALL -> all
        DateTab.TODAY -> due
        DateTab.OVERDUE -> late
        DateTab.DAYS -> remember(ui.rows, today, ui.now, filter, range) { TaskViews.inRange(ui.rows, today, ui.now, range, filter) }
    }
    val completed = remember(ui.rows, ui.lists, today, view, filter.lists) {
        val done = TaskViews.homeView(ui.rows, ui.lists).completed.filter { filter.lists.isEmpty() || it.row.listId in filter.lists }
        when (view.tab) {
            DateTab.ALL -> done
            DateTab.DAYS -> TaskViews.doneIn(done, range, today)
            else -> TaskViews.doneOn(done, today, lateOnly = view.tab == DateTab.OVERDUE)
        }
    }
    val counts = remember(ui.rows, today, ui.now, filter) { TaskViews.perDay(ui.rows, today, ui.now, filter) }
    val look = rowLook(today, ui.now, ui.priority)
    var shown by rememberSaveable { mutableIntStateOf(COMPLETED_STEP) }
    // Kept while other tabs are shown.
    var calendar by rememberSaveable(stateSaver = CalendarPlace.Saver) { mutableStateOf(CalendarPlace(today)) }
    val chipsState = rememberLazyListState()

    val days = if (view.picked == null) stringResource(R.string.this_week) else DayNames.range(range, today)
    DateTabs(view.tab, due.sumOf { it.count }, late.sumOf { it.count }, days) { t ->
        val again = t == DateTab.DAYS && view.tab == DateTab.DAYS
        calendar = (if (again) calendar.home(today) else calendar).copy(month = false)
        onView(view.tapTab(t))
    }
    val chips = @Composable { DateChips(ui, filter, onFilter, chipsState) }
    val onDays = view.tab == DateTab.DAYS
    if (!onDays) chips()
    key(view.tab) {
        pull {
            val otherChips = filter.copy(lists = emptySet()) != DateFilter()
            if (!onDays && sections.isEmpty() && completed.isEmpty() && !otherChips) {
                FillAndScroll {
                    when (view.tab) {
                        DateTab.ALL -> AllDone(stringResource(R.string.all_done), stringResource(if (ui.someHidden) R.string.all_done_by_date_hidden else R.string.all_done_by_date_text))
                        DateTab.TODAY -> AllDone(stringResource(R.string.nothing_due_today), null)
                        else -> AllDone(stringResource(R.string.nothing_late), null)
                    }
                }
                return@pull
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (onDays) {
                    // The calendar scrolls away with the tasks, so that they have room on a small screen; the chips stay.
                    item(key = "calendar", contentType = "calendar") {
                        DayCalendar(view, range, today, counts, calendar, { calendar = it }, onView)
                    }
                    stickyHeader(key = "chips", contentType = "chips") { Box(Modifier.fillMaxWidth().background(c.background)) { chips() } }
                }
                if (sections.isEmpty()) item(key = "none") {
                    val text = when {
                        otherChips -> stringResource(R.string.nothing_matches)
                        view.tab == DateTab.OVERDUE -> stringResource(R.string.nothing_late)
                        view.tab == DateTab.TODAY -> stringResource(R.string.nothing_due_today)
                        onDays && range.single -> stringResource(R.string.nothing_due_on, DayNames.day(range.from, today))
                        onDays -> stringResource(R.string.nothing_due_these_days)
                        else -> stringResource(R.string.all_done)
                    }
                    Text(text, color = c.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                }
                for (s in sections) section(s, a, look, oneList = filter.lists.size == 1)
                completed(completed, ui.completedOpen, shown, a, look, main = false, onFold = onFoldCompleted, onMore = { shown += COMPLETED_STEP })
            }
        }
    }
}

/** A heading and its tasks, with their subtasks on the tree under them. */
private fun LazyListScope.section(s: DateSection, a: RowActions, look: RowLook, oneList: Boolean) {
    item(key = "h-${s.group}-${s.day}", contentType = "heading") { DateHeading(s, a.ui, look.words) }
    // On a day that has passed the tasks say the day in red, as under "Overdue"; on other days only their time.
    val group = if (s.day != null && s.day < a.ui.today) DateGroup.OVERDUE else s.group
    items(
        TaskViews.slots(s.items, a.typing) { a.lists[it.listId]?.writable != false },
        key = { if (it.inTree) "${it.root}-${it.item?.row?.id ?: if (it.fresh) "next" else "add"}" else it.root },
        contentType = { if (it.inTree) "tree" else "task" },
    ) { slot ->
        val back = MaterialTheme.colorScheme.background
        Box(Modifier.animateItem()) {
            val item = slot.item
            val list = a.lists[slot.addTo?.listId ?: item?.row?.listId]
            if (slot.inTree || item == null) TreeRow(a, look, slot, listStripe(list), back, main = false)
            else TaskRowIn(a, look, item, back, list = list, strip = listStripe(list), opens = slot.opens, label = !oneList, dateGroup = group)
        }
    }
}

@Composable
private fun LazyItemScope.DateHeading(s: DateSection, ui: TasksUi, words: DueWords) {
    val c = MaterialTheme.colorScheme
    val label = s.day?.let { DayNames.heading(it, ui.today, words) } ?: stringResource(
        when (s.group) {
            DateGroup.OVERDUE -> R.string.overdue
            DateGroup.NO_DATE -> R.string.group_no_date
            else -> R.string.group_later
        },
    )
    val color = if (s.group == DateGroup.OVERDUE) c.error else c.onSurfaceVariant
    val spoken = label + ", " + pluralStringResource(R.plurals.open_tasks, s.count, s.count)
    Text(
        withNumber(label, s.count, color, FontWeight.SemiBold), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = color,
        modifier = Modifier.animateItem().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp).semantics { heading(); contentDescription = spoken },
    )
}

/** A name and its number (not a 0) as one text, so that both stand on the same line at any text size. */
private fun withNumber(name: String, number: Int, color: Color, weight: FontWeight): AnnotatedString = buildAnnotatedString {
    append(name)
    if (number > 0) {
        append("\u00A0\u2009")
        withStyle(SpanStyle(color = color, fontWeight = weight)) { append("$number") }
    }
}

// ---- The tabs ----

/**
 * The tabs in one rounded frame. They share the width; when their names need more, the row slides sideways and the
 * tab in use moves into view. [due] and [late] are the numbers on Today and Overdue, [days] the last tab's name.
 */
@Composable
private fun DateTabs(tab: DateTab, due: Int, late: Int, days: String, onTab: (DateTab) -> Unit) {
    val c = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val shape = RoundedCornerShape(22.dp)
    val line = c.outlineVariant
    var start by remember { mutableIntStateOf(0) }
    val before = with(LocalDensity.current) { 30.dp.roundToPx() }
    // A bit of the tab before it stays in view, to show that there is one.
    // Not with animateScrollTo: while that runs, also when there is nothing to slide, the row swallows every tap.
    LaunchedEffect(tab, start, scroll.maxValue) {
        if (scroll.maxValue == Int.MAX_VALUE) return@LaunchedEffect // not measured yet
        val to = (start - before).coerceIn(0, scroll.maxValue)
        if (to != scroll.value) animate(scroll.value.toFloat(), to.toFloat()) { x, _ ->
            if (!scroll.isScrollInProgress) scroll.dispatchRawDelta(x - scroll.value)
        }
    }
    BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(shape).border(1.dp, line, shape)) {
        val full = constraints.maxWidth
        Layout(
            modifier = Modifier.keepsSideSwipes(scroll).horizontalScroll(scroll).selectableGroup(),
            content = {
                for (t in DateTab.entries) {
                    val on = t == tab
                    val number = if (t == DateTab.TODAY) due else if (t == DateTab.OVERDUE) late else 0
                    val name = when (t) {
                        DateTab.ALL -> stringResource(R.string.all_tasks)
                        DateTab.TODAY -> stringResource(R.string.today)
                        DateTab.OVERDUE -> stringResource(R.string.overdue)
                        DateTab.DAYS -> days
                    }
                    val spoken = if (number == 0) name else name + ", " + pluralStringResource(R.plurals.open_tasks, number, number)
                    val numberColor = if (t == DateTab.OVERDUE) c.error else if (on) c.primary else c.onSurfaceVariant
                    Box(
                        Modifier.background(if (on) c.primaryContainer else Color.Transparent)
                            .drawBehind { if (t != DateTab.ALL) drawLine(line, Offset.Zero, Offset(0f, size.height), 1.dp.toPx()) }
                            .then(if (on) Modifier.onPlaced { start = it.positionInParent().x.toInt() } else Modifier)
                            .selectable(on, role = Role.Tab) { onTab(t) }
                            .clearAndSetSemantics { contentDescription = spoken }
                            .heightIn(min = 44.dp).padding(horizontal = 9.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            withNumber(name, number, numberColor, FontWeight.Bold), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = if (on) c.primary else c.onSurface, maxLines = 1, softWrap = false,
                        )
                    }
                }
            },
        ) { tabs, _ ->
            val natural = tabs.map { it.maxIntrinsicWidth(Constraints.Infinity) }
            val height = tabs.maxOf { it.maxIntrinsicHeight(Constraints.Infinity) }
            // What is left over goes to all tabs alike; the odd pixels to the first ones, so that the row is full.
            val spare = (full - natural.sum()).coerceAtLeast(0)
            val placed = tabs.mapIndexed { i, m -> m.measure(Constraints.fixed(natural[i] + spare / tabs.size + (if (i < spare % tabs.size) 1 else 0), height)) }
            layout(placed.sumOf { it.width }, height) {
                var x = 0
                for (p in placed) {
                    p.placeRelative(x, 0)
                    x += p.width
                }
            }
        }
    }
}

// ---- The chips ----

/** One row for all tabs: the lists (several at once), high priority, and the tags used most. */
@Composable
private fun DateChips(ui: TasksUi, filter: DateFilter, onFilter: (DateFilter) -> Unit, state: LazyListState) {
    // A chosen tag stays, also when no open task has it any more: or it could not be switched off.
    val tags = remember(ui.rows, filter.tags) { TaskViews.topTags(ui.rows).let { top -> top + filter.tags.filter { t -> top.none { it.equals(t, true) } } } }
    LazyRow(
        Modifier.keepsSideSwipes(state), state = state,
        contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (ui.lists.size > 1) {
            item(key = "all") { ListChip(stringResource(R.string.all_lists), null, null, filter.lists.isEmpty()) { onFilter(filter.copy(lists = emptySet())) } }
            items(ui.lists, key = { it.id }) { l -> ListChip(listName(l), null, l, l.id in filter.lists) { onFilter(filter.tapList(l.id)) } }
        }
        item(key = "high") { ListChip(stringResource(R.string.filter_high_priority), null, null, filter.highOnly) { onFilter(filter.copy(highOnly = !filter.highOnly)) } }
        items(tags, key = { "#$it" }) { t -> ListChip("#$t", null, null, filter.tags.any { it.equals(t, true) }) { onFilter(filter.tapTag(t)) } }
    }
}
