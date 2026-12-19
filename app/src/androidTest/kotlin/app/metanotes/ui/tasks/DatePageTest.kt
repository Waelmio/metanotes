package app.metanotes.ui.tasks

import android.graphics.Rect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import app.metanotes.ui.ScreenTest
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The page by date on the phone, on a Saturday 19 December with a few tasks. */
@RunWith(AndroidJUnit4::class)
class DatePageTest : ScreenTest() {
    private val today = LocalDate.of(2026, 12, 19)
    private val now = today.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var nextId = 1L
    private fun dec(d: Int) = LocalDate.of(2026, 12, d)

    private fun row(name: String, due: LocalDate?, list: Long = 1, priority: Int = 0) = TaskRow(
        id = nextId++, listId = list, uid = name, summary = name, done = false, completedAt = null, priority = priority,
        dueDay = due?.toEpochDay(), dueMinute = null, dueAt = null, tags = "", parentUid = null, sortOrder = null, hideSubtasks = false,
        repeats = false, hasAlarms = false, state = TaskState.SYNCED, inConflict = false, modified = 0, hasNotes = false,
    )

    private val ui = TasksUi(
        lists = listOf(TaskListEntity(id = 1, accountId = 1, name = "Home"), TaskListEntity(id = 2, accountId = 1, name = "Work")),
        rows = listOf(
            row("Passport", dec(14), list = 2), row("Report", today, list = 2, priority = 1), row("Bill", today),
            row("Service", dec(22)), row("Milk", dec(24)), row("Party", LocalDate.of(2027, 1, 2)), row("Someday", null),
        ),
        today = today, now = now, loaded = true,
    )

    private var view by mutableStateOf(DateView(DateTab.DAYS))
    private var filter by mutableStateOf(DateFilter())

    private val noEdits = object : TaskEdits {
        override fun setDone(id: Long, done: Boolean) = Unit
        override fun swiped(row: TaskRow, action: SwipeAction) = Unit
        override fun toggleSubtasks(row: TaskRow) = Unit
    }

    @Before fun showThePage() = show {
        DatePage(
            view, { view = it }, filter, { filter = it },
            RowActions(ui, noEdits, onOpenTask = {}, adding = null, typer = null, typing = null, setAdding = {}),
            onFoldCompleted = {}, pull = { it() },
        )
    }

    /** The days of December that say they are picked. */
    private fun picked() = nodes().filter { it.isChecked && " December, " in it.contentDescription.orEmpty() }.map { it.contentDescription.toString().substringBeforeLast(",") }

    // ---- The tests ----

    @Test fun twoTapsPickARangeAndTheTabSaysWhich() {
        sees("This week")
        assertEquals(7, picked().size)
        sees("Overdue, 1 open task")
        sees("Today · Sat 19 Dec, 2 open tasks")

        tap("Tuesday 22 December, 1 open task")
        sees("Tue 22")
        sees("Tue 22 Dec, 1 open task")
        sees("Service")
        seesNot("Passport")
        assertEquals(listOf("Tuesday 22 December"), picked())

        tap("Friday 25 December, no tasks")
        sees("22–25 Dec")
        sees("Thu 24 Dec, 1 open task")
        sees("Milk")
        assertEquals(listOf("Tuesday 22 December", "Wednesday 23 December", "Thursday 24 December", "Friday 25 December"), picked())

        // The next tap starts again, and a day before the first one works as well.
        tap("Thursday 24 December, 1 open task")
        sees("Thu 24")
        seesNot("Service")
        tap("Monday 21 December, no tasks")
        sees("21–24 Dec")
        sees("Service")

        // Back to the week.
        tap("This week")
        sees("Tap a day, or two for a range")
        sees("Passport")
        assertNull(view.picked)
    }

    @Test fun theMonthPicksAcrossTheYearAndTheArrowsPickNothing() {
        tap("Next week")
        sees("Dec – Jan 2027")
        assertNull("the arrow only looks", view.picked)
        sees("Passport")
        tap("This week")
        sees("December")

        tap("Show the month")
        sees("December 2026")
        tap("Thursday 24 December, 1 open task")
        tap("Next month")
        sees("January 2027")
        tap("Saturday 2 January 2027, 1 open task")
        sees("24 Dec–2 Jan")
        assertEquals(DayRange(dec(24), LocalDate.of(2027, 1, 2)), view.picked)

        // The strip comes back where the picked days are.
        tap("Show the week")
        assertTrue(sees("Thursday 24 December, 1 open task").isChecked)
        // Looked for only now: on a small phone (GitHub's is 320 x 640) the month leaves no room for both.
        sees("Milk")
        sees("Party")
        // Another tab and back keeps them; the tab once more is the way back to the week.
        tap("Today, 3 open tasks")
        seesNot("Milk")
        tap("24 Dec–2 Jan")
        sees("Milk")
        tap("24 Dec–2 Jan")
        sees("Passport")
        assertNull(view.picked)
    }

    @Test fun theNumbersFollowTheChipsAndA0IsLeftOut() {
        sees("Today, 3 open tasks")
        sees("Overdue, 1 open task")
        // The word and its number are one text, so they can't stand at different heights.
        assertNotNull(nodes().firstOrNull { it.text?.matches(Regex("Today · Sat 19 Dec\\s+2")) == true })
        tap("Home")
        sees("Today, 1 open task")
        sees("Overdue")
        seesNot("Passport")
        tap("Work")
        sees("Today, 3 open tasks")
        tap("High priority")
        sees("Today, 1 open task")
        sees("Tuesday 22 December, no tasks")
        sees("Report")
        seesNot("Bill")
    }

    @Test fun eachTabShowsItsTasks() {
        tap("Today, 3 open tasks")
        for (t in listOf("Passport", "Report", "Bill")) sees(t)
        seesNot("Service")
        seesNot("Show the month")
        assertTrue(sees("Today, 3 open tasks").isSelected)
        tap("Overdue, 1 open task")
        sees("Passport")
        seesNot("Report")
        assertEquals(listOf("Overdue, 1 open task"), nodes().filter { it.isSelected }.map { it.contentDescription.toString() })
        tap("All")
        sees("Later, 3 open tasks")
        tap("Work")
        sees("Passport")
        seesNot("Bill")
    }

    @Test fun quickTapsOnTheTabsAllCount() {
        val (week, late, due) = listOf("This week", "Overdue, 1 open task", "Today, 3 open tasks").map { name -> Rect().also { sees(name).getBoundsInScreen(it) } }
        repeat(5) {
            for (t in listOf(late, week, late, due)) touch(t)
            soon("The last tap got lost") { if (view.tab == DateTab.TODAY) true else null }
            touch(week)
        }
    }

    private fun CharSequence?.orEmpty(): CharSequence = this ?: ""
}
