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
    private var nextId = 1L

    private fun row(
        summary: String, list: Long = 1, uid: String = summary, parent: String? = null, done: Boolean = false, due: Long? = null,
        minute: Int? = null, priority: Int = 0, tags: String = "", hide: Boolean = false, completedAt: Long? = null, order: Long? = null,
    ) = TaskRow(
        id = nextId++, listId = list, uid = uid, summary = summary, done = done, completedAt = completedAt, priority = priority,
        dueDay = due, dueMinute = minute, dueAt = null, tags = tags, parentUid = parent, sortOrder = order, hideSubtasks = hide,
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
        val d = TaskViews.byDate(rows, today)
        assertEquals(listOf("Seats"), d.first { it.group == DateGroup.TODAY }.items.map { it.row.summary })
        assertEquals(listOf("Hotel", "Other"), d.first { it.group == DateGroup.NO_DATE }.items.map { it.row.summary })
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
        val s = TaskViews.byDate(rows, today)
        assertEquals(listOf(DateGroup.OVERDUE, DateGroup.TODAY, DateGroup.TOMORROW, DateGroup.LATER, DateGroup.NO_DATE), s.map { it.group })
        assertEquals(listOf("Send the slides", "Fix the bike brake"), s[1].items.map { it.row.summary })
        assertEquals(listOf("Sub with date", "Plan the trip"), s[3].items.map { it.row.summary })
        assertEquals(listOf("Fix the bike brake"), TaskViews.byDate(rows, today, DateFilter(highOnly = true)).flatMap { it.items }.map { it.row.summary })
        assertEquals(
            listOf("Fix the bike brake", "Return library books"),
            TaskViews.byDate(rows, today, DateFilter(tags = setOf("Errands"))).flatMap { it.items }.map { it.row.summary },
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
}
