package app.metanotes.ui.tasks

import app.metanotes.backend.ical.Repeats
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** A task as a row of a view: how deep it sits under other tasks, and its subtasks' count. */
data class TaskItem(
    val row: TaskRow,
    val depth: Int = 0,
    /** Direct subtasks: done and all. */
    val subsDone: Int = 0,
    val subsTotal: Int = 0,
    /** The done task this open one belongs to: it stands on its own in the views, so it says where it is from. */
    val doneParent: String? = null,
)

/** One list: its open tasks with their subtasks, and the completed ones. */
data class ListView(val open: List<TaskItem>, val completed: List<TaskItem>) {
    /** The number beside its name: what shows with all subtasks closed. */
    val count: Int get() = open.count { it.depth == 0 }
}

data class HomeSection(val list: TaskListEntity, val open: List<TaskItem>, val count: Int)

/** The main screen: every list, then all completed tasks (last done first). */
data class HomeView(val sections: List<HomeSection>, val completed: List<TaskItem>) {
    val all: Int get() = sections.sumOf { it.count }

    /** Only the [picked] lists; all of them when none is. */
    fun only(picked: Set<Long>): HomeView =
        if (sections.none { it.list.id in picked }) this
        else HomeView(sections.filter { it.list.id in picked }, completed.filter { it.row.listId in picked })
}

/** The numbers on top of the main screen. A late task is only counted as late. */
data class Tiles(val late: Int = 0, val today: Int = 0, val doneToday: Int = 0) {
    /** The Today banner's "of" number: what is late, due today and done today, as on the Today page. */
    val todayTotal: Int get() = late + today + doneToday
}

/**
 * A row as it is drawn: a task, or the line that adds a subtask to [addTo]. A task's open subtasks and that line hang
 * under it on a tree of thin lines.
 */
data class TaskSlot(
    val item: TaskItem?,
    val addTo: TaskRow? = null,
    /** The task at the top that this row belongs to. */
    val root: Long,
    /** A subtask, or the line that adds one: a row on the tree under [root]. */
    val inTree: Boolean = false,
    /** On the tree: how far in, 1 to [TaskViews.TREE_LEVELS]. */
    val level: Int = 0,
    /** On the tree: no later row at the same level under the same task, so its branch ends the line it hangs on. */
    val last: Boolean = false,
    /** On the tree: bit k set when the line of level k (0 is the top task's) goes on past this row to a later one. */
    val rails: Int = 0,
    /** Rows hang under this one on the tree: subtasks, or the line that adds one. */
    val opens: Boolean = false,
    /** The second line that adds a subtask, under the one being typed in. */
    val fresh: Boolean = false,
) {
    fun rail(k: Int): Boolean = rails and (1 shl k) != 0

    /** The last row of its tree: nothing goes on past it, and nothing hangs under it. */
    val ends: Boolean get() = inTree && rails == 0 && !opens
}

/** The line that adds subtasks to [root] is being typed in; [uid]: the subtask it writes, once it has a letter. */
data class TreeTyping(val root: Long, val uid: String?)

/** [DAY]: any other of the days picked; [LATER] and [NO_DATE] are only on the tab with all tasks. */
enum class DateGroup { OVERDUE, TODAY, TOMORROW, DAY, LATER, NO_DATE }

/** [day]: the one day the section is about; null for the groups that mix days. */
data class DateSection(val group: DateGroup, val items: List<TaskItem>, val day: LocalDate? = null) {
    /** The number beside its name: its tasks, without the subtasks under them. */
    val count: Int get() = items.count { it.depth == 0 }
}

/** The chips of the page by date: high priority, tags (all chosen ones must be on the task), and lists (none: every list). */
data class DateFilter(val highOnly: Boolean = false, val tags: Set<String> = emptySet(), val lists: Set<Long> = emptySet()) {
    fun tapList(id: Long) = copy(lists = if (id in lists) lists - id else lists + id)

    fun tapTag(tag: String) = copy(tags = if (tags.any { it.equals(tag, true) }) tags.filterNot { it.equals(tag, true) }.toSet() else tags + tag)
}

/** Builds the two views of the Tasks home from the rows (pure, so tested on the PC). */
object TaskViews {
    /** Priority bands (choice 13): 1–4 high, 5 medium, 6–9 low, 0 none. */
    enum class Band { HIGH, MEDIUM, LOW, NONE }

    fun band(priority: Int): Band = when (priority) {
        in 1..4 -> Band.HIGH
        5 -> Band.MEDIUM
        in 6..9 -> Band.LOW
        else -> Band.NONE
    }

    /**
     * Open tasks' order (choice 12): by due (earliest first, so late ones lead; a time before the same day's
     * all-day; no date last), then priority, then the manual order other apps set, then the title.
     */
    val order: Comparator<TaskRow> = compareBy<TaskRow>(
        { it.dueDay == null },
        { it.dueDay },
        { it.dueMinute ?: (24 * 60) },
        { band(it.priority).ordinal },
        { it.sortOrder == null },
        { it.sortOrder },
        { it.summary.lowercase() },
    ).thenBy { it.id }

    /** Done tasks: most recently done first. */
    private val doneOrder: Comparator<TaskRow> = compareByDescending<TaskRow> { it.completedAt ?: Long.MIN_VALUE }.thenByDescending { it.modified }

    /** Subtasks of each task (by UID) in the rows given, without loops. */
    private fun children(rows: List<TaskRow>): Map<String, List<TaskRow>> {
        val uids = rows.map { it.uid }.toSet()
        return rows.filter { it.parentUid != null && it.parentUid != it.uid && it.parentUid in uids }.groupBy { it.parentUid!! }
    }

    private fun topLevel(rows: List<TaskRow>): List<TaskRow> {
        val byUid = rows.associateBy { it.uid }
        return rows.filter { r ->
            // A task whose parent is missing (or a loop of parents) shows at the top.
            var p = r.parentUid?.let { byUid[it] }
            val seen = mutableSetOf(r.uid)
            while (p != null && seen.add(p.uid)) p = p.parentUid?.let { byUid[it] }
            r.parentUid == null || r.parentUid !in byUid || p != null
        }
    }

    /**
     * Open subtasks left under a done task ("Only this task"), with that task. They would be hidden under
     * "Completed", so the views show them like tasks of their own. The ones below another open task stay there.
     */
    private fun leftOpen(top: List<TaskRow>, kids: Map<String, List<TaskRow>>): Map<TaskRow, TaskRow> {
        val out = LinkedHashMap<TaskRow, TaskRow>()
        val seen = HashSet<Long>()
        val queue = ArrayDeque(top.filter { it.done })
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            if (!seen.add(p.id)) continue
            for (k in kids[p.uid].orEmpty()) if (k.done) queue += k else out[k] = p
        }
        return out
    }

    private fun item(r: TaskRow, depth: Int, kids: Map<String, List<TaskRow>>, parent: TaskRow? = null): TaskItem {
        val k = kids[r.uid].orEmpty()
        return TaskItem(r, depth, k.count { it.done }, k.size, parent?.summary)
    }

    /** Adds [r] to [out], and under it its subtasks unless they are closed: open ones in [order], then the done ones. */
    private fun nest(r: TaskRow, depth: Int, kids: Map<String, List<TaskRow>>, left: Map<TaskRow, TaskRow>, order: Comparator<TaskRow>, seen: HashSet<Long>, out: MutableList<TaskItem>) {
        if (!seen.add(r.id)) return
        out += item(r, depth, kids, left[r].takeIf { depth == 0 })
        if (r.hideSubtasks) return
        val k = kids[r.uid].orEmpty()
        for (c in k.filter { !it.done }.sortedWith(order) + k.filter { it.done }.sortedWith(doneOrder)) nest(c, depth + 1, kids, left, order, seen, out)
    }

    /** One list, open tasks and their subtasks in [order] (by due date, or [MyOrder.order]). */
    fun listView(rows: List<TaskRow>, listId: Long, order: Comparator<TaskRow> = this.order): ListView {
        val inList = rows.filter { it.listId == listId }
        val kids = children(inList)
        val top = topLevel(inList)
        val left = leftOpen(top, kids)
        val open = ArrayList<TaskItem>()
        val seen = HashSet<Long>()
        for (r in (top.filter { !it.done } + left.keys).sortedWith(order)) nest(r, 0, kids, left, order, seen, open)
        val completed = top.filter { it.done }.sortedWith(doneOrder).map { item(it, 0, kids) }
        return ListView(open, completed)
    }

    /** The main screen. [lists] in their order. */
    fun homeView(rows: List<TaskRow>, lists: List<TaskListEntity>, order: Comparator<TaskRow> = this.order): HomeView {
        val byList = rows.groupBy { it.listId }
        val views = lists.map { l -> l to listView(byList[l.id].orEmpty(), l.id, order) }
        return HomeView(
            views.map { (l, v) -> HomeSection(l, v.open, v.count) },
            views.flatMap { it.second.completed }.sortedWith { a, b -> doneOrder.compare(a.row, b.row) },
        )
    }

    /**
     * Late, due today, and done today (top-level tasks, and subtasks with a date of their own: the ones the views by
     * date show). Late and today together are the red number on the Tasks tab.
     */
    fun tiles(rows: List<TaskRow>, today: LocalDate, now: Long, zone: ZoneId = ZoneId.systemDefault()): Tiles {
        val t = today.toEpochDay()
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val late = rows.count { DueText.late(it, today, now) }
        val uids = rows.map { it.listId to it.uid }.toSet()
        return Tiles(
            late = late,
            today = rows.count { !it.done && it.dueDay != null && it.dueDay <= t }.minus(late).coerceAtLeast(0),
            doneToday = rows.count { r ->
                r.done && (r.completedAt ?: 0) >= from && (r.dueDay != null || r.parentUid == null || (r.listId to r.parentUid) !in uids)
            },
        )
    }

    /** The Today page: the late tasks first, then the ones due today. */
    fun todayPage(sections: List<DateSection>): List<DateSection> =
        sections.filter { it.group == DateGroup.OVERDUE || it.group == DateGroup.TODAY }

    /** "Completed" under a [range] of days: of [done], the ones due on those days, and with [today] among them the ones completed today. */
    fun doneIn(done: List<TaskItem>, range: DayRange, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<TaskItem> {
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        return done.filter { i -> i.row.dueDay?.let { LocalDate.ofEpochDay(it) in range } == true || (today in range && (i.row.completedAt ?: 0) >= from) }
    }

    /** Of [done], the ones completed on [today]; with [lateOnly], only those that were late (the Overdue page). */
    fun doneOn(done: List<TaskItem>, today: LocalDate, lateOnly: Boolean, zone: ZoneId = ZoneId.systemDefault()): List<TaskItem> {
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val t = today.toEpochDay()
        return done.filter { i -> (i.row.completedAt ?: 0) >= from && (!lateOnly || i.row.dueDay.let { it != null && it < t }) }
    }

    /** How far in a subtask can be drawn: deeper ones stand at the last level. */
    const val TREE_LEVELS = 3

    /**
     * The rows to draw for [items]; [canAdd]: whether a subtask can be added to the task (a list that can be changed).
     * While [typing], the subtask being written shows only in its line, and a second line that adds one is under it.
     */
    fun slots(items: List<TaskItem>, typing: TreeTyping? = null, canAdd: (TaskRow) -> Boolean): List<TaskSlot> {
        val out = ArrayList<TaskSlot>()
        var i = 0
        while (i < items.size) {
            val top = items[i++]
            val here = typing?.takeIf { it.root == top.row.id }
            val start = i
            while (i < items.size && items[i].depth > top.depth) i++
            val subs = (start until i).map { items[it] }.filter { here?.uid == null || it.row.uid != here.uid }
            val add = canAdd(top.row) && (subs.isNotEmpty() || here != null)
            val fresh = add && here?.uid != null
            out += TaskSlot(top, root = top.row.id, opens = subs.isNotEmpty() || add)
            if (!add && subs.isEmpty()) continue
            val levels = subs.map { (it.depth - top.depth).coerceIn(1, TREE_LEVELS) } + listOfNotNull(1.takeIf { add }, 1.takeIf { fresh })
            // From the end: whether a row of each level comes later, before one that is less far in ends that level.
            val later = BooleanArray(TREE_LEVELS + 1)
            val tree = arrayOfNulls<TaskSlot>(levels.size)
            for (j in levels.indices.reversed()) {
                val l = levels[j]
                var rails = 0
                for (k in 0 until l - 1) if (later[k + 1]) rails = rails or (1 shl k)
                if (later[l]) rails = rails or (1 shl (l - 1))
                val item = subs.getOrNull(j)
                tree[j] = TaskSlot(item, if (item == null) top.row else null, top.row.id, inTree = true, level = l, last = !later[l], rails = rails, opens = (levels.getOrNull(j + 1) ?: 0) > l, fresh = j > subs.size)
                later[l] = true
                for (m in l + 1..TREE_LEVELS) later[m] = false
            }
            tree.forEach { out += it!! }
        }
        return out
    }

    /**
     * Every open task by due date (choice 34): top-level tasks, subtasks left open under a done task, and subtasks
     * that have a due date of their own. Under each one its subtasks, unless they are closed; so a subtask with a
     * date can show twice, under its task and at its own date.
     */
    fun byDate(rows: List<TaskRow>, today: LocalDate, now: Long, filter: DateFilter = DateFilter()): List<DateSection> {
        val t = today.toEpochDay()
        return dated(rows, filter) { r ->
            val d = r.dueDay
            when {
                DueText.late(r, today, now) -> Place(DateGroup.OVERDUE)
                d == null -> Place(DateGroup.NO_DATE)
                // A day that has passed is late, unless the phone's time zone has changed since.
                d <= t -> Place(DateGroup.TODAY, today)
                d == t + 1 -> Place(DateGroup.TOMORROW, today.plusDays(1))
                else -> Place(DateGroup.LATER)
            }
        }
    }

    /**
     * The open tasks due in [range], day by day. With today among the days, all late tasks come first, as on the Today
     * page; otherwise every task stands at its own day.
     */
    fun inRange(rows: List<TaskRow>, today: LocalDate, now: Long, range: DayRange, filter: DateFilter = DateFilter()): List<DateSection> {
        val withToday = today in range
        return dated(rows, filter) { r ->
            if (withToday && DueText.late(r, today, now)) return@dated Place(DateGroup.OVERDUE)
            val due = LocalDate.ofEpochDay(r.dueDay ?: return@dated null)
            val day = if (withToday && due < today) today else due
            when {
                day !in range -> null
                day == today -> Place(DateGroup.TODAY, day)
                day == today.plusDays(1) -> Place(DateGroup.TOMORROW, day)
                else -> Place(DateGroup.DAY, day)
            }
        }
    }

    /** The open tasks due on each day, for the calendar's dots. */
    fun perDay(rows: List<TaskRow>, today: LocalDate, now: Long, filter: DateFilter = DateFilter()): Map<LocalDate, DayCount> =
        rows.filter { !it.done && it.dueDay != null && matches(it, filter) }.groupBy { LocalDate.ofEpochDay(it.dueDay!!) }
            .mapValues { (_, due) -> DayCount(due.size, due.count { DueText.late(it, today, now) }) }

    private fun matches(r: TaskRow, filter: DateFilter): Boolean =
        (filter.lists.isEmpty() || r.listId in filter.lists) && (!filter.highOnly || band(r.priority) == Band.HIGH) &&
            filter.tags.all { tag -> tagsOf(r).any { it.equals(tag, ignoreCase = true) } }

    private data class Place(val group: DateGroup, val day: LocalDate? = null)

    /** The sections of the page by date; [place]: the one a task goes to, null: not shown. */
    private fun dated(rows: List<TaskRow>, filter: DateFilter, place: (TaskRow) -> Place?): List<DateSection> {
        val kids = rows.groupBy { it.listId }.values.flatMap { children(it).entries }.associate { it.key to it.value }
        val topRows = rows.groupBy { it.listId }.values.flatMap { topLevel(it) }
        val left = leftOpen(topRows, kids)
        val tops = (topRows + left.keys).map { it.id }.toSet()
        val shown = HashMap<Place, MutableList<TaskRow>>()
        for (r in rows) if (!r.done && (r.id in tops || r.dueDay != null) && matches(r, filter)) place(r)?.let { shown.getOrPut(it) { ArrayList() } += r }
        // The groups in their order, and the days in theirs.
        return shown.entries.sortedWith(compareBy({ it.key.group }, { it.key.day })).map { (p, list) ->
            DateSection(p.group, list.sortedWith(order).flatMap { r ->
                val out = ArrayList<TaskItem>()
                nest(r, 0, kids, left, order, HashSet(), out)
                out
            }, p.day)
        }
    }

    fun tagsOf(r: TaskRow): List<String> = r.tags.split('\n').filter { it.isNotBlank() }

    /** The tags most used on open tasks, for By date's chips (up to [n]). */
    fun topTags(rows: List<TaskRow>, n: Int = 3): List<String> =
        rows.filter { !it.done }.flatMap(::tagsOf)
            .groupBy { it.lowercase() }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<String>>> { it.value.size }.thenBy { it.key })
            .take(n).map { it.value.first() }

    /** Every tag in use: the ones on open tasks first, most used first. */
    fun allTags(rows: List<TaskRow>): List<String> {
        val open = topTags(rows, Int.MAX_VALUE)
        val known = open.map { it.lowercase() }.toSet()
        return open + topTags(rows.filter { it.done }.map { it.copy(done = false) }, Int.MAX_VALUE).filter { it.lowercase() !in known }
    }

    /** The default list: the one chosen, else the first that can take tasks (lists kept from the server last); never a hidden one. [lists] sorted. */
    fun defaultList(lists: List<TaskListEntity>, chosen: Long?): TaskListEntity? = defaultOf(lists.filter { !it.hidden }, chosen)

    private fun defaultOf(lists: List<TaskListEntity>, chosen: Long?): TaskListEntity? =
        lists.firstOrNull { it.id == chosen && it.writable } ?: lists.firstOrNull { it.writable && it.keptFrom == null } ?: lists.firstOrNull { it.writable }

    /** [all] lists after the [shown] ones were put in a new order: the hidden ones keep their places. */
    fun reorderShown(all: List<Long>, shown: List<Long>): List<Long> {
        val next = shown.filter { it in all }.iterator()
        return all.map { if (it in shown && next.hasNext()) next.next() else it }
    }

    /** The lists in the order of the chips: the server's order, then name; lists kept on this phone last. */
    fun sortLists(lists: List<TaskListEntity>): List<TaskListEntity> =
        lists.sortedWith(compareBy<TaskListEntity>({ it.keptFrom != null }, { it.serverOrder ?: Int.MAX_VALUE }, { it.name.lowercase() }, { it.id }))
}

/** Words for due dates, from the app's strings. */
data class DueWords(val today: String = "Today", val tomorrow: String = "Tomorrow", val yesterday: String = "Yesterday")

/** Due dates as the rows show them: "Today 18:00", "Tomorrow", "Fri", "12 Dec", "3 Jan 2027"; [label]'s full: "Friday", "12 December". */
object DueText {
    fun label(
        dueDay: Long, dueMinute: Int?, today: LocalDate, use24h: Boolean, words: DueWords = DueWords(), locale: Locale = Locale.getDefault(),
        full: Boolean = false,
    ): String {
        val month = if (full) "MMMM" else "MMM"
        val d = LocalDate.ofEpochDay(dueDay)
        val diff = dueDay - today.toEpochDay()
        val day = when {
            diff == 0L -> words.today
            diff == 1L -> words.tomorrow
            diff == -1L -> words.yesterday
            diff in 2..6 -> d.dayOfWeek.getDisplayName(if (full) TextStyle.FULL else TextStyle.SHORT, locale)
            d.year == today.year -> d.format(DateTimeFormatter.ofPattern("d $month", locale))
            else -> d.format(DateTimeFormatter.ofPattern("d $month yyyy", locale))
        }
        return if (dueMinute == null) day else "$day ${time(dueMinute, use24h, locale)}"
    }

    /**
     * A repeat in full words with its first date: "Every Monday 18:00", "Every 2 weeks · 24 December". For weekdays
     * the date is left out when it is simply the next one.
     */
    fun repeat(r: Repeats.Rule, dueDay: Long, dueMinute: Int?, today: LocalDate, use24h: Boolean, words: DueWords = DueWords(), locale: Locale = Locale.getDefault()): String {
        val unit = when (r.freq) { "DAILY" -> "day"; "WEEKLY" -> "week"; "MONTHLY" -> "month"; else -> "year" }
        val days = r.days.joinToString(", ") { it.getDisplayName(TextStyle.FULL, locale) }
        val every = when {
            r.days.isEmpty() -> if (r.interval == 1) "Every $unit" else "Every ${r.interval} ${unit}s"
            r.interval > 1 -> "Every ${r.interval} weeks on $days"
            r.days == DayOfWeek.entries.take(5) -> "Every weekday"
            else -> "Every $days"
        }
        if (r.days.isNotEmpty() && dueDay - today.toEpochDay() in 1..6) return if (dueMinute == null) every else "$every ${time(dueMinute, use24h, locale)}"
        return every + " · " + label(dueDay, dueMinute, today, use24h, words, locale, full = true)
    }

    fun time(minute: Int, use24h: Boolean, locale: Locale = Locale.getDefault()): String =
        LocalTime.of(minute / 60, minute % 60).format(DateTimeFormatter.ofPattern(if (use24h) "H:mm" else "h:mm a", locale))

    /** Late: past its due time, or its due day has passed (an all-day task is late from the next day). */
    fun late(r: TaskRow, today: LocalDate, now: Long): Boolean = late(r.done, r.dueDay, r.dueAt, today, now)

    fun late(done: Boolean, dueDay: Long?, dueAt: Long?, today: LocalDate, now: Long): Boolean {
        if (done) return false
        if (dueAt != null) return dueAt < now
        val d = dueDay ?: return false
        return d < today.toEpochDay()
    }
}
