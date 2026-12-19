package app.metanotes.ui.tasks

import java.time.DayOfWeek
import app.metanotes.backend.ical.Repeats
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskViewsTest {
    private val today = LocalDate.of(2026, 12, 14)
    private val t = today.toEpochDay()
    private val zone = java.time.ZoneOffset.UTC
    private val now = today.atTime(12, 0).toInstant(zone).toEpochMilli()
    private var nextId = 1L

    private fun row(
        summary: String, list: Long = 1, uid: String = summary, parent: String? = null, done: Boolean = false, due: Long? = null,
        minute: Int? = null, dueAt: Long? = null, priority: Int = 0, tags: String = "", hide: Boolean = false, completedAt: Long? = null, order: Long? = null,
    ) = TaskRow(
        id = nextId++, listId = list, uid = uid, summary = summary, done = done, completedAt = completedAt, priority = priority,
        dueDay = due, dueMinute = minute, dueAt = dueAt ?: minute?.let { LocalDate.ofEpochDay(due!!).atStartOfDay().plusMinutes(it.toLong()).toInstant(zone).toEpochMilli() }, tags = tags, parentUid = parent, sortOrder = order, hideSubtasks = hide,
        repeats = false, hasAlarms = false, state = TaskState.SYNCED, inConflict = false, modified = 0, hasNotes = false,
    )

    @Test fun listViewOrdersAndNestsLikeTheMockup() {
        val rows = listOf(
            row("Descale the kettle"),
            row("Return library books", tags = "errands"),
            row("Call grandma", due = t + 6),
            row("Plan the weekend trip", due = t + 4, hide = true),
            row("Book the hotel", parent = "Plan the weekend trip"),
            row("Pay the electricity bill", due = t + 1, priority = 5),
            row("Fix the bike brake", due = t, minute = 18 * 60, priority = 1),
            row("Buy brake pads", parent = "Fix the bike brake", done = true, completedAt = 5),
            row("Watch a how-to video", parent = "Fix the bike brake"),
            row("Adjust the cable", parent = "Fix the bike brake"),
            row("Old done", done = true, completedAt = 1),
            row("Newer done", done = true, completedAt = 9),
            row("Other list", list = 2),
            row("Orphan", parent = "missing"),
        )
        val v = TaskViews.listView(rows, 1)
        assertEquals(
            listOf(
                "Fix the bike brake", "Adjust the cable", "Watch a how-to video", "Buy brake pads",
                "Pay the electricity bill", "Plan the weekend trip", "Call grandma",
                "Descale the kettle", "Orphan", "Return library books",
            ),
            v.open.map { it.row.summary },
        )
        val bike = v.open.first()
        assertEquals(1 to 3, bike.subsDone to bike.subsTotal)
        assertEquals(1, v.open[1].depth)
        assertEquals(0 to 1, v.open.first { it.row.summary == "Plan the weekend trip" }.let { it.subsDone to it.subsTotal })
        assertEquals(listOf("Newer done", "Old done"), v.completed.map { it.row.summary })
    }

    @Test fun aHiddenListIsNeverTheDefault() {
        fun l(id: Long, hidden: Boolean = false, writable: Boolean = true) =
            app.metanotes.data.db.TaskListEntity(id = id, accountId = 1, name = "L$id", hidden = hidden, writable = writable)
        val lists = listOf(l(1, hidden = true), l(2, writable = false), l(3), l(4))
        assertEquals(3L, TaskViews.defaultList(lists, null)!!.id)
        assertEquals(4L, TaskViews.defaultList(lists, 4)!!.id)
        assertEquals(3L, TaskViews.defaultList(lists, 1)!!.id)
        assertEquals(null, TaskViews.defaultList(listOf(l(1, hidden = true), l(2, writable = false)), null))
    }

    /** "Only this task": its open subtasks don't vanish under "Completed". */
    @Test fun openSubtasksOfADoneTaskStandOnTheirOwn() {
        val rows = listOf(
            row("Trip", done = true),
            row("Hotel", parent = "Trip"),
            row("Compare prices", parent = "Hotel"),
            row("Train", parent = "Trip", done = true),
            row("Seats", parent = "Train", due = t),
            row("Other"),
        )
        val v = TaskViews.listView(rows, 1)
        assertEquals(
            listOf(Triple("Seats", 0, "Train"), Triple("Hotel", 0, "Trip"), Triple("Compare prices", 1, null), Triple("Other", 0, null)),
            v.open.map { Triple(it.row.summary, it.depth, it.doneParent) },
        )
        assertEquals(listOf("Trip"), v.completed.map { it.row.summary })
        val d = TaskViews.byDate(rows, today, now)
        assertEquals(listOf("Seats"), d.first { it.group == DateGroup.TODAY }.items.map { it.row.summary })
        assertEquals(listOf("Hotel", "Compare prices", "Other"), d.first { it.group == DateGroup.NO_DATE }.items.map { it.row.summary })
    }

    @Test fun byDateGroupsAndFilters() {
        val rows = listOf(
            row("Renew passport photo", list = 2, due = t - 2),
            row("Fix the bike brake", due = t, minute = 18 * 60, priority = 1, tags = "bike\nerrands"),
            row("Send the slides", list = 2, due = t, minute = 15 * 60 + 30, priority = 5),
            row("Pay the bill", due = t + 1),
            row("Plan the trip", due = t + 4),
            row("Sub without date", parent = "Plan the trip"),
            row("Sub with date", parent = "Plan the trip", due = t + 2),
            row("Return library books", list = 3, tags = "errands"),
            row("Done", done = true, due = t),
        )
        val s = TaskViews.byDate(rows, today, now)
        assertEquals(listOf(DateGroup.OVERDUE, DateGroup.TODAY, DateGroup.TOMORROW, DateGroup.LATER, DateGroup.NO_DATE), s.map { it.group })
        assertEquals(listOf("Send the slides", "Fix the bike brake"), s[1].items.map { it.row.summary })
        assertEquals(listOf("Sub with date", "Plan the trip"), s[3].items.filter { it.depth == 0 }.map { it.row.summary })
        assertEquals(listOf("Fix the bike brake"), TaskViews.byDate(rows, today, now, DateFilter(highOnly = true)).flatMap { it.items }.map { it.row.summary })
        assertEquals(
            listOf("Fix the bike brake", "Return library books"),
            TaskViews.byDate(rows, today, now, DateFilter(tags = setOf("Errands"))).flatMap { it.items }.map { it.row.summary },
        )
        assertEquals(listOf("errands", "bike"), TaskViews.topTags(rows))
    }

    @Test fun allTagsOpenOnesFirst() {
        val rows = listOf(row("a", tags = "home"), row("b", tags = "bike\nhome"), row("c", tags = "Old\nHome", done = true))
        assertEquals(listOf("home", "bike", "Old"), TaskViews.allTags(rows))
    }

    /** Quick add's button says it in full words; the lists keep the short ones. */
    @Test fun hiddenListsKeepTheirPlacesWhenTheOthersMove() {
        assertEquals(listOf(3L, 9L, 1L, 2L), TaskViews.reorderShown(listOf(1, 9, 2, 3), shown = listOf(3, 1, 2)))
        assertEquals(listOf(2L, 1L), TaskViews.reorderShown(listOf(1, 2), shown = listOf(2, 1)))
        // A list deleted meanwhile, and one that is new.
        assertEquals(listOf(2L, 1L, 5L), TaskViews.reorderShown(listOf(1, 2, 5), shown = listOf(2, 7, 1)))
    }

    @Test fun fullLabels() {
        val en = Locale.UK
        fun full(due: Long, minute: Int? = null) = DueText.label(due, minute, today, true, locale = en, full = true)
        assertEquals("Today 18:00", full(t, 18 * 60))
        assertEquals("Friday", full(t + 4))
        assertEquals("24 December", full(LocalDate.of(2026, 12, 24).toEpochDay()))
        assertEquals("3 January 2027", full(LocalDate.of(2027, 1, 3).toEpochDay()))
        fun repeat(r: Repeats.Rule, due: Long, minute: Int? = null) = DueText.repeat(r, due, minute, today, true, locale = en)
        val monday = Repeats.Rule("WEEKLY", days = listOf(DayOfWeek.MONDAY))
        assertEquals("Every Monday 9:00", repeat(monday, t + 3, 9 * 60))
        assertEquals("Every Monday · Today", repeat(monday, t))
        assertEquals("Every weekday", repeat(Repeats.Rule("WEEKLY", days = DayOfWeek.entries.take(5)), t + 1))
        assertEquals("Every 2 weeks on Monday, Friday", repeat(Repeats.Rule("WEEKLY", 2, days = listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)), t + 1))
        assertEquals("Every 2 weeks · 24 December", repeat(Repeats.Rule("WEEKLY", 2), LocalDate.of(2026, 12, 24).toEpochDay()))
        assertEquals("Every day · Tomorrow 7:00", repeat(Repeats.Rule("DAILY"), t + 1, 7 * 60))
    }

    @Test fun dueLabels() {
        val en = Locale.UK
        assertEquals("Today 18:00", DueText.label(t, 18 * 60, today, true, locale = en))
        assertEquals("Tomorrow", DueText.label(t + 1, null, today, true, locale = en))
        assertEquals("Fri", DueText.label(t + 4, null, today, true, locale = en))
        assertEquals("12 Dec 9:30", DueText.label(t - 2, 9 * 60 + 30, today, true, locale = en))
        assertEquals("1 Jan", DueText.label(LocalDate.of(2026, 1, 1).toEpochDay(), null, today, true, locale = en))
        assertEquals("3 Jan 2027", DueText.label(LocalDate.of(2027, 1, 3).toEpochDay(), null, today, true, locale = en))
        assertEquals("6:00 pm", DueText.label(t, 18 * 60, today, false, locale = en).removePrefix("Today ").lowercase())
        assertTrue(DueText.late(row("a", due = t - 1), today, 0))
        assertFalse(DueText.late(row("a", due = t), today, 0))
    }

    private fun list(id: Long, name: String) = app.metanotes.data.db.TaskListEntity(id = id, accountId = 1, name = name)

    @Test fun byDateShowsOnlyThePickedLists() {
        val rows = listOf(row("Slides", list = 2, due = t), row("Pads", list = 1, due = t), row("Bike", list = 1), row("Mail", list = 3, due = t + 1))
        val shown = { f: DateFilter -> TaskViews.byDate(rows, today, now, f).flatMap { it.items }.map { it.row.summary }.sorted() }
        assertEquals(listOf("Bike", "Mail", "Pads", "Slides"), shown(DateFilter()))
        assertEquals(listOf("Bike", "Pads"), shown(DateFilter(lists = setOf(1))))
        assertEquals(listOf("Mail", "Slides"), shown(DateFilter(lists = setOf(2, 3))))
    }

    @Test fun onlyThePickedLists() {
        val rows = listOf(row("A", list = 1), row("B", list = 2), row("Done", list = 2, done = true), row("Done too", list = 1, done = true))
        val h = TaskViews.homeView(rows, listOf(list(1, "Home"), list(2, "Work"), list(3, "Empty")))
        assertEquals(listOf("Home", "Work", "Empty"), h.only(emptySet()).sections.map { it.list.name })
        val work = h.only(setOf(2, 3))
        assertEquals(listOf("Work", "Empty"), work.sections.map { it.list.name })
        assertEquals(listOf("Done"), work.completed.map { it.row.summary })
        assertEquals("a picked list that is gone doesn't empty the screen", 3, h.only(setOf(9)).sections.size)
    }

    @Test fun theMainScreenHasEveryListAndTheCompletedOnesLast() {
        val rows = listOf(
            row("Bike", list = 1), row("Pads", list = 1, parent = "Bike"), row("Cable", list = 1, parent = "Bike", done = true, completedAt = 9),
            row("Trip", list = 1, done = true, completedAt = 5), row("Hotel", list = 1, parent = "Trip"),
            row("Slides", list = 2), row("Mail", list = 2, done = true, completedAt = 7),
            row("Hidden list", list = 9, done = true, completedAt = 8),
        )
        val h = TaskViews.homeView(rows, listOf(list(2, "Work"), list(1, "Home"), list(3, "Empty")))
        assertEquals(listOf("Work", "Home", "Empty"), h.sections.map { it.list.name })
        // Top-level tasks, and the subtask left open under a done task; not the other subtasks.
        assertEquals(listOf(1, 2, 0), h.sections.map { it.count })
        assertEquals(3, h.all)
        assertEquals(listOf("Bike", "Pads", "Cable", "Hotel"), h.sections[1].open.map { it.row.summary })
        assertEquals(listOf("Mail", "Trip"), h.completed.map { it.row.summary })
    }

    @Test fun aTimeTodayThatHasPassedIsLate() {
        val rows = listOf(
            row("This morning", due = t, minute = 9 * 60), row("Tonight", due = t, minute = 20 * 60), row("All day", due = t),
            row("Yesterday", due = t - 1), row("Done late", due = t - 1, done = true, completedAt = now - 60_000),
            row("Done yesterday", done = true, completedAt = now - 86_400_000), row("Done, no time", done = true),
            row("Tomorrow", due = t + 1), row("No date"),
            row("Sub, done today", parent = "All day", done = true, completedAt = now),
            row("Sub with a date, done today", parent = "All day", due = t, done = true, completedAt = now),
        )
        assertEquals(Tiles(late = 2, today = 2, doneToday = 2), TaskViews.tiles(rows, today, now, zone))
        val d = TaskViews.byDate(rows, today, now).associate { s -> s.group to s.items.filter { it.depth == 0 }.map { it.row.summary } }
        assertEquals(listOf("Yesterday", "This morning"), d[DateGroup.OVERDUE])
        assertEquals(listOf("Tonight", "All day"), d[DateGroup.TODAY])
    }

    @Test fun todayShowsTheLateTasksFirstAndCountsThem() {
        val rows = listOf(
            row("Yesterday", due = t - 1), row("This morning", due = t, minute = 9 * 60), row("All day", due = t),
            row("Tomorrow", due = t + 1), row("No date"),
            row("Done late", due = t - 1, done = true, completedAt = now - 60_000),
            row("Done today", due = t, done = true, completedAt = now - 30_000),
            row("Done yesterday", due = t - 2, done = true, completedAt = now - 86_400_000),
        )
        // The page: "Overdue" first, then today; nothing later.
        val page = TaskViews.todayPage(TaskViews.byDate(rows, today, now))
        assertEquals(listOf(DateGroup.OVERDUE, DateGroup.TODAY), page.map { it.group })
        assertEquals(listOf(listOf("Yesterday", "This morning"), listOf("All day")), page.map { s -> s.items.map { it.row.summary } })
        // Only late tasks: still the page, with only the Overdue section.
        val lateOnly = TaskViews.todayPage(TaskViews.byDate(rows.filter { it.summary == "Yesterday" }, today, now))
        assertEquals(listOf(DateGroup.OVERDUE), lateOnly.map { it.group })
        // Done today at the bottom, the ones that were late included; the Overdue page keeps only those.
        val done = TaskViews.homeView(rows, listOf(list(1, "Home"))).completed
        assertEquals(setOf("Done late", "Done today"), TaskViews.doneOn(done, today, lateOnly = false, zone).map { it.row.summary }.toSet())
        assertEquals(listOf("Done late"), TaskViews.doneOn(done, today, lateOnly = true, zone).map { it.row.summary })
        // The banner: 2 done of 2 late + 1 today + 2 done.
        val tiles = TaskViews.tiles(rows, today, now, zone)
        assertEquals(Tiles(late = 2, today = 1, doneToday = 2), tiles)
        assertEquals(5, tiles.todayTotal)
    }

    @Test fun byDateShowsSubtasksUnderTheirTaskUnlessClosed() {
        val rows = listOf(
            row("Bike", due = t), row("Pads", parent = "Bike"), row("Cable", parent = "Bike", due = t + 1),
            row("Trip", due = t, hide = true), row("Hotel", parent = "Trip"),
        )
        val d = TaskViews.byDate(rows, today, now)
        assertEquals(listOf("Bike" to 0, "Cable" to 1, "Pads" to 1, "Trip" to 0), d[0].items.map { it.row.summary to it.depth })
        // A subtask with a date of its own also stands there.
        assertEquals(listOf("Cable" to 0), d[1].items.map { it.row.summary to it.depth })
    }

    @Test fun subtasksHangOnATreeWithTheLineThatAddsOne() {
        val rows = listOf(row("A", due = t), row("A1", parent = "A"), row("A11", parent = "A1"), row("B", due = t + 1), row("C", due = t + 2, hide = true), row("C1", parent = "C"))
        val open = TaskViews.listView(rows, 1).open
        // Name, then on the tree: level, "." when last, and which lines go on past the row.
        fun text(s: TaskSlot) = (s.item?.row?.summary ?: "+${s.addTo!!.summary}") + (if (s.opens) "v" else "") +
            (if (s.inTree) " ${s.level}${if (s.last) "." else ""}${(0..2).filter { s.rail(it) }.joinToString("")}" else "")
        assertEquals(listOf("Av", "A1v 10", "A11 2.0", "+A 1.", "B", "C"), TaskViews.slots(open) { true }.map(::text))
        assertEquals(listOf("Av", "A1v 1.", "A11 2.", "B", "C"), TaskViews.slots(open) { false }.map(::text))
        // The tree ends at the line that adds one, or without it at the last subtask, however deep that stands.
        fun ends(add: Boolean) = TaskViews.slots(open) { add }.filter { it.ends }.map { it.item?.row?.summary ?: "+" }
        assertEquals(listOf("+"), ends(true))
        assertEquals(listOf("A11"), ends(false))
        assertEquals(setOf(open[0].row.id), TaskViews.slots(open) { true }.take(4).map { it.root }.toSet())
    }

    @Test fun deepTreesKeepTheLinesOfEachLevel() {
        val rows = listOf(
            row("A", due = t), row("A1", parent = "A"), row("A11", parent = "A1"), row("A111", parent = "A11"), row("A1111", parent = "A111"),
            row("A12", parent = "A1"), row("A2", parent = "A"),
        )
        val open = TaskViews.listView(rows, 1).open
        fun text(s: TaskSlot) = (s.item?.row?.summary ?: "+") + if (!s.inTree) "" else " ${s.level}${if (s.last) "." else ""}${(0..2).filter { s.rail(it) }.joinToString("")}"
        // Deeper than three stands at the third level, as if beside the one above it.
        assertEquals(
            listOf("A", "A1 10", "A11 201", "A111 3012", "A1111 3.01", "A12 2.0", "A2 10", "+ 1."),
            TaskViews.slots(open) { true }.map(::text),
        )
    }

    @Test fun theSubtaskBeingTypedShowsInItsLineWithANewLineUnderIt() {
        val rows = listOf(row("A", due = t), row("A1", parent = "A"), row("New", parent = "A"), row("B", due = t + 1))
        val open = TaskViews.listView(rows, 1).open
        val a = open[0].row.id
        val newUid = open.first { it.row.summary == "New" }.row.uid
        fun text(s: TaskSlot) = (s.item?.row?.summary ?: if (s.fresh) "+next" else "+add") + if (s.inTree) " ${s.level}${if (s.last) "." else ""}" else ""
        // Before the first letter: the line alone.
        assertEquals(listOf("A", "A1 1", "New 1", "+add 1.", "B"), TaskViews.slots(open, TreeTyping(a, null)) { true }.map(::text))
        // Then the subtask is in the line, and a second line adds the next one.
        assertEquals(listOf("A", "A1 1", "+add 1", "+next 1.", "B"), TaskViews.slots(open, TreeTyping(a, newUid)) { true }.map(::text))
        // A task whose only subtask is being typed keeps its line.
        val single = TaskViews.listView(listOf(row("C", due = t), row("C1", parent = "C")), 1).open
        assertEquals(listOf("C", "+add 1", "+next 1."), TaskViews.slots(single, TreeTyping(single[0].row.id, single[1].row.uid)) { true }.map(::text))
    }
}
