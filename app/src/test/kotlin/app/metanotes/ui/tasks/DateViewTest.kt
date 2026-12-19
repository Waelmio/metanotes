package app.metanotes.ui.tasks

import androidx.compose.runtime.saveable.SaverScope
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The page by date: picking days, the names of what is picked, the numbers, and what each tab shows. */
class DateViewTest {
    /** A Saturday. */
    private val today = LocalDate.of(2026, 12, 19)
    private val now = today.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val en = Locale.UK
    private var nextId = 1L

    private fun dec(d: Int) = LocalDate.of(2026, 12, d)
    private fun jan(d: Int) = LocalDate.of(2027, 1, d)
    private fun days(from: LocalDate, to: LocalDate) = DayRange(from, to)

    private fun row(name: String, due: LocalDate? = null, minute: Int? = null, list: Long = 1, priority: Int = 0, done: Boolean = false, completedAt: Long? = null, parent: String? = null) = TaskRow(
        id = nextId++, listId = list, uid = name, summary = name, done = done, completedAt = completedAt, priority = priority,
        dueDay = due?.toEpochDay(), dueMinute = minute, dueAt = minute?.let { due!!.atStartOfDay().plusMinutes(it.toLong()).toInstant(ZoneOffset.UTC).toEpochMilli() },
        tags = "", parentUid = parent, sortOrder = null, hideSubtasks = false, repeats = false, hasAlarms = false, state = TaskState.SYNCED,
        inConflict = false, modified = 0, hasNotes = false,
    )

    /** The tasks of the drawing, and one without a date. */
    private val rows = listOf(
        row("Passport", dec(14), list = 2), row("Brake", dec(18), priority = 1),
        row("Report", dec(19), minute = 14 * 60, list = 2), row("Bill", dec(19), minute = 18 * 60), row("Lentils", dec(19), list = 3),
        row("Grandma", dec(20)), row("Service", dec(22)), row("Milk", dec(24), list = 3), row("Slides", dec(28), list = 2, priority = 1),
        row("Someday"),
    )

    // ---- Picking ----

    @Test fun oneTapPicksTheDayTheSecondTheRangeTheThirdStartsAgain() {
        val week = DateView(DateTab.DAYS)
        assertEquals(days(dec(19), dec(25)), week.range(today))
        val one = week.tapDay(dec(22), today)
        assertEquals(days(dec(22), dec(22)), one.picked)
        val range = one.tapDay(dec(25), today)
        assertEquals(days(dec(22), dec(25)), range.picked)
        assertEquals(4, range.picked!!.days)
        assertEquals("a tap inside the range starts again too", days(dec(23), dec(23)), range.tapDay(dec(23), today).picked)
    }

    @Test fun theSecondDayMayComeBeforeTheFirstAndInAnotherWeekOrMonth() {
        val v = DateView(DateTab.DAYS).tapDay(jan(2), today).tapDay(dec(24), today)
        assertEquals(days(dec(24), jan(2)), v.picked)
        assertEquals(10, v.picked!!.days)
        assertEquals(days(dec(3), dec(19)), DateView(DateTab.DAYS).tapDay(dec(19), today).tapDay(dec(3), today).picked)
    }

    @Test fun theWaysBackToThisWeek() {
        val one = DateView(DateTab.DAYS).tapDay(dec(22), today)
        assertNull("the picked day again", one.tapDay(dec(22), today).picked)
        assertNull("the tab again", one.tapTab(DateTab.DAYS).picked)
        assertNull("the same seven days picked by hand", DateView(DateTab.DAYS).tapDay(dec(19), today).tapDay(dec(25), today).picked)
        assertEquals("another tab and back keeps the days", one, one.tapTab(DateTab.TODAY).tapTab(DateTab.DAYS))
    }

    @Test fun thisWeekMovesOnAtMidnightAPickedDayStays() {
        val week = DateView(DateTab.DAYS)
        assertEquals(days(dec(20), dec(26)), week.range(dec(20)))
        assertEquals(days(dec(22), dec(22)), week.tapDay(dec(22), today).range(dec(20)))
    }

    @Test fun theStripCountsItsWeeksFromToday() {
        assertEquals(dec(19), DayRange.stripOf(dec(19), today))
        assertEquals(dec(19), DayRange.stripOf(dec(25), today))
        assertEquals(dec(26), DayRange.stripOf(jan(1), today))
        assertEquals(dec(12), DayRange.stripOf(dec(18), today))
    }

    @Test fun theViewIsRemembered() {
        for (v in listOf(DateView(DateTab.ALL), DateView(DateTab.DAYS, days(dec(24), jan(2))))) {
            val saved = with(DateView.Saver) { SaverScope { true }.save(v) }!!
            assertEquals(v, DateView.Saver.restore(saved))
        }
    }

    @Test fun aNewTaskGetsTheDayShown() {
        assertEquals(today, DateView(DateTab.TODAY).newTaskDay(today))
        assertEquals(dec(22), DateView(DateTab.DAYS, days(dec(22), dec(22))).newTaskDay(today))
        val others = listOf(
            DateView(DateTab.DAYS), DateView(DateTab.DAYS, days(dec(22), dec(25))), DateView(DateTab.ALL), DateView(DateTab.OVERDUE),
            DateView(DateTab.ALL, days(dec(22), dec(22))),
        )
        for (v in others) assertNull("$v", v.newTaskDay(today))
    }

    // ---- Names ----

    @Test fun theTabSaysWhatIsPicked() {
        fun name(from: LocalDate, to: LocalDate = from) = DayNames.range(days(from, to), today, en)
        assertEquals("Tue 22", name(dec(22)))
        assertEquals("Fri 1 Jan", name(jan(1)))
        assertEquals("22–25 Dec", name(dec(22), dec(25)))
        assertEquals("4–8 Jan", name(jan(4), jan(8)))
        assertEquals("24 Dec–2 Jan", name(dec(24), jan(2)))
        assertEquals("30 Nov–2 Dec", name(LocalDate.of(2026, 11, 30), dec(2)))
        // So far away that the year has to be said.
        assertEquals("Wed 22 Dec 2027", name(LocalDate.of(2027, 12, 22)))
        assertEquals("Thu 25 Dec 2025", name(LocalDate.of(2025, 12, 25)))
        assertEquals("30 Oct–2 Nov 2027", name(LocalDate.of(2027, 10, 30), LocalDate.of(2027, 11, 2)))
        assertEquals("24 Dec 2026–2 Nov 2027", name(dec(24), LocalDate.of(2027, 11, 2)))
        // In the phone's language.
        assertEquals("22–25 déc.", DayNames.range(days(dec(22), dec(25)), today, Locale.FRANCE))
    }

    @Test fun headingsAndMonths() {
        assertEquals(
            listOf("Today · Sat 19 Dec", "Tomorrow · Sun 20 Dec", "Tue 22 Dec", "Fri 1 Jan"),
            listOf(dec(19), dec(20), dec(22), jan(1)).map { DayNames.heading(it, today, locale = en) },
        )
        assertEquals("Today, Saturday 19 December", DayNames.spoken(today, today, locale = en))
        assertEquals("Friday 1 January 2027", DayNames.spoken(jan(1), today, locale = en))
        assertEquals("December", DayNames.strip(dec(19), today, en))
        assertEquals("Dec – Jan 2027", DayNames.strip(dec(26), today, en))
        assertEquals("January 2027", DayNames.strip(jan(2), today, en))
        assertEquals("December 2026", DayNames.month(dec(1), en))
    }

    // ---- What the tabs show ----

    private fun shown(range: DayRange, filter: DateFilter = DateFilter(), of: List<TaskRow> = rows) =
        TaskViews.inRange(of, today, now, range, filter).map { s -> s.group to s.items.filter { it.depth == 0 }.map { it.row.summary } }

    @Test fun thisWeekStartsWithTheLateTasksThenGoesDayByDay() {
        assertEquals(
            listOf(
                DateGroup.OVERDUE to listOf("Passport", "Brake"), DateGroup.TODAY to listOf("Report", "Bill", "Lentils"),
                DateGroup.TOMORROW to listOf("Grandma"), DateGroup.DAY to listOf("Service"), DateGroup.DAY to listOf("Milk"),
            ),
            shown(DayRange.week(today)),
        )
        assertEquals(listOf(null, dec(19), dec(20), dec(22), dec(24)), TaskViews.inRange(rows, today, now, DayRange.week(today)).map { it.day })
    }

    @Test fun otherDaysShowOnlyTheirOwnTasks() {
        assertEquals(listOf(DateGroup.DAY to listOf("Service")), shown(days(dec(22), dec(22))))
        assertEquals(listOf(DateGroup.TOMORROW to listOf("Grandma")), shown(days(dec(20), dec(20))))
        assertEquals(listOf(DateGroup.DAY to listOf("Milk"), DateGroup.DAY to listOf("Slides")), shown(days(dec(24), jan(2))))
        assertEquals("days that have passed: each task at its day", listOf(DateGroup.DAY to listOf("Passport"), DateGroup.DAY to listOf("Brake")), shown(days(dec(12), dec(18))))
        assertEquals(emptyList<Any>(), shown(days(dec(21), dec(21))))
    }

    @Test fun withTodayAmongTheDaysAllLateTasksComeFirst() {
        // Today alone: the same as the Today tab.
        assertEquals(TaskViews.todayPage(TaskViews.byDate(rows, today, now)), TaskViews.inRange(rows, today, now, days(today, today)))
        // From a day that has passed: not shown twice, and the one from before the range is there too.
        assertEquals(listOf(DateGroup.OVERDUE to listOf("Passport", "Brake"), DateGroup.TODAY to listOf("Report", "Bill", "Lentils")), shown(days(dec(17), today)))
        // A time today that has passed is late.
        val times = listOf(row("Early", today, minute = 8 * 60), row("Evening", today, minute = 20 * 60))
        assertEquals(listOf(DateGroup.OVERDUE to listOf("Early"), DateGroup.TODAY to listOf("Evening")), shown(DayRange.week(today), of = times))
    }

    @Test fun theDaysStayInOrderAcrossTheYear() {
        val r = listOf(row("B", jan(2)), row("A", dec(30)), row("C", jan(1)))
        assertEquals(listOf(dec(30), jan(1), jan(2)), TaskViews.inRange(r, today, now, days(dec(24), jan(5))).map { it.day })
    }

    @Test fun tasksWithoutADateAreUnderAllOnly() {
        assertEquals(listOf("Someday"), TaskViews.byDate(rows, today, now).last().items.map { it.row.summary })
        assertEquals(false, shown(days(dec(1), jan(30))).any { "Someday" in it.second })
    }

    @Test fun theNumbersFollowTheChips() {
        fun numbers(f: DateFilter): Pair<Int, Int> {
            val s = TaskViews.todayPage(TaskViews.byDate(rows, today, now, f))
            return s.sumOf { it.count } to s.filter { it.group == DateGroup.OVERDUE }.sumOf { it.count }
        }
        assertEquals(5 to 2, numbers(DateFilter()))
        assertEquals("as on the banners", numbers(DateFilter()), TaskViews.tiles(rows, today, now, ZoneOffset.UTC).let { it.late + it.today to it.late })
        assertEquals(2 to 1, numbers(DateFilter(lists = setOf(1))))
        assertEquals(3 to 1, numbers(DateFilter(lists = setOf(1, 3))))
        assertEquals(1 to 1, numbers(DateFilter(highOnly = true)))
        assertEquals(0 to 0, numbers(DateFilter(highOnly = true, lists = setOf(2))))
    }

    @Test fun subtasksAreNotInTheNumbers() {
        val r = listOf(row("Trip", today), row("Hotel", parent = "Trip"), row("Train", dec(20), parent = "Trip"))
        val s = TaskViews.inRange(r, today, now, DayRange.week(today))
        // The subtask with a date of its own stands under its task and at its day.
        assertEquals(listOf(1, 1), s.map { it.count })
        assertEquals(listOf(3, 1), s.map { it.items.size })
    }

    @Test fun theDotsCountTheTasksOfEachDay() {
        val d = TaskViews.perDay(rows + row("Early", today, minute = 8 * 60) + row("Done", dec(22), done = true), today, now)
        assertEquals(DayCount(1, 1), d[dec(14)])
        assertEquals(DayCount(4, 1), d[today])
        assertEquals(DayCount(1, 0), d[dec(22)])
        assertNull(d[dec(21)])
        assertEquals(setOf(dec(18), dec(28)), TaskViews.perDay(rows, today, now, DateFilter(highOnly = true)).keys)
    }

    @Test fun completedUnderARange() {
        val r = listOf(
            row("Late, done today", dec(18), done = true, completedAt = now), row("No date, done today", done = true, completedAt = now),
            row("Due on the 22nd", dec(22), done = true, completedAt = now - 5 * 86_400_000), row("Long ago", dec(1), done = true, completedAt = now - 9 * 86_400_000),
        )
        val done = TaskViews.homeView(r, listOf(TaskListEntity(id = 1, accountId = 1, name = "Home"))).completed
        fun names(range: DayRange) = TaskViews.doneIn(done, range, today, ZoneOffset.UTC).map { it.row.summary }.toSet()
        assertEquals(setOf("Late, done today", "No date, done today", "Due on the 22nd"), names(DayRange.week(today)))
        assertEquals(setOf("Due on the 22nd"), names(days(dec(22), dec(22))))
        assertEquals(emptySet<String>(), names(days(dec(24), jan(2))))
    }

    @Test fun theChipsGoOnAndOff() {
        val f = DateFilter().tapList(2).tapList(3).tapTag("Home")
        assertEquals(DateFilter(lists = setOf(2, 3), tags = setOf("Home")), f)
        assertEquals(DateFilter(lists = setOf(3)), f.tapList(2).tapTag("home"))
    }
}
