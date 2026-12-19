package app.metanotes.ui.tasks

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import app.metanotes.ui.theme.MetanotesTheme
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page by date on the phone, on a Saturday 19 December with a few tasks. It is read as a screen reader
 * reads it, so what is found here is also what TalkBack says.
 */
@RunWith(AndroidJUnit4::class)
class DatePageTest {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val phoneLocale = Locale.getDefault()
    private lateinit var screen: ActivityScenario<ComponentActivity>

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

    @Before fun show() {
        Locale.setDefault(Locale.UK)
        automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        screen = ActivityScenario.launch(ComponentActivity::class.java)
        screen.onActivity { a ->
            a.setContent {
                MetanotesTheme {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
                        DatePage(
                            view, { view = it }, filter, { filter = it },
                            RowActions(ui, noEdits, onOpenTask = {}, adding = null, typer = null, typing = null, setAdding = {}),
                            onFoldCompleted = {}, pull = { it() },
                        )
                    }
                }
            }
        }
    }

    @After fun close() {
        screen.close()
        Locale.setDefault(phoneLocale)
    }

    // ---- Reading and tapping the screen ----

    private fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun add(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser) out += n
            for (i in 0 until n.childCount) add(n.getChild(i))
        }
        add(automation.rootInActiveWindow)
        return out
    }

    private fun AccessibilityNodeInfo.says(name: String) = contentDescription?.toString() == name || text?.toString() == name

    private fun find(name: String): AccessibilityNodeInfo? = nodes().firstOrNull { it.says(name) }

    private fun <T : Any> soon(what: String, get: () -> T?): T {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            get()?.let { return it }
            Thread.sleep(100)
        }
        throw AssertionError("$what; the screen says: " + nodes().mapNotNull { it.contentDescription ?: it.text })
    }

    private fun sees(name: String) = soon("No \"$name\"") { find(name) }

    private fun seesNot(name: String) {
        soon("Still \"$name\"") { if (find(name) == null) true else null }
    }

    /** With a finger, in the middle of it, once it stands still (the tabs may be sliding). */
    private fun tap(name: String) {
        var at = Rect()
        soon("\"$name\" doesn't stand still") {
            val before = at
            at = Rect().also { sees(name).getBoundsInScreen(it) }
            if (at == before) true else null.also { Thread.sleep(200) }
        }
        touch(at)
        automation.waitForIdle(400, 5_000)
    }

    private fun touch(at: Rect) {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input tap ${at.centerX()} ${at.centerY()}")).use { it.readBytes() }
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
