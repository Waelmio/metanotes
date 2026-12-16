package app.metanotes.tasks

import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.ui.tasks.taskTime
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A new task going from quick add to its page and back. */
class TaskDraftTest {
    private val now = LocalDateTime.of(2026, 12, 16, 10, 0)
    private val today = now.toLocalDate()

    /** The default reminder: 15 minutes before. */
    private val defaults = { ics: String -> ICalEdit.addAlarm(ics, VTodo.Trigger.Relative(Duration.ofMinutes(-15), true), "") }

    private fun of(held: TaskDraft?, line: String, priority: Int? = null, listId: Long = 1): TaskDraft {
        val p = QuickAddParser.parse(line, now)
        return Drafts.of(held, line, p, taskTime(p.date, p.time), priority ?: p.priority, listId, Instant.EPOCH, today, ZoneId.systemDefault(), defaults)
    }

    private val TaskDraft.v get() = VTodo.parse(ics)!!

    @Test fun theLineIsReadIntoTheTask() {
        val d = of(null, "Call mum @tomorrow 6pm #family !!")
        assertEquals("Call mum", d.v.summary)
        assertEquals(listOf("family"), d.v.categories)
        assertEquals(today.plusDays(1), d.v.due!!.dayHere(ZoneId.systemDefault()))
        assertTrue(d.v.priority > 0)
        assertEquals("the default reminder came with the date", 1, d.v.alarms.size)
    }

    @Test fun anEmptyLineOpensToo() = assertEquals("", of(null, "").v.summary)

    @Test fun lookingAtThePageChangesNothing() {
        val line = "Call mum @tomorrow 6pm #family"
        val first = of(null, line)
        val (back, held) = Drafts.back(first)
        assertEquals(line, back)
        // The line alone says the date and the tags again.
        assertNull(held.v.due)
        assertEquals(emptyList<String>(), held.v.categories)
        val again = of(held, back)
        assertEquals(first.v.due, again.v.due)
        assertEquals(first.v.categories, again.v.categories)
        assertEquals("one reminder, not two", 1, again.v.alarms.size)
    }

    @Test fun aRemovedReminderStaysRemoved() {
        val d = of(null, "Call mum @tomorrow").let { it.copy(ics = ICalEdit.removeAlarm(it.ics, 0)) }
        val (line, held) = Drafts.back(d)
        assertEquals(0, of(held, line).v.alarms.size)
    }

    @Test fun whatThePageAddsIsKept() {
        val d = of(null, "Call mum @tomorrow").let { it.copy(ics = ICalEdit.description(it.ics, "Ask about Sunday"), subtasks = listOf("Find the number")) }
        val (line, held) = Drafts.back(d)
        assertEquals("Call mum @tomorrow", line)
        assertTrue(Drafts.hasMore(held))
        val added = of(held, "$line #family")
        assertEquals("Ask about Sunday", added.v.description)
        assertEquals(listOf("Find the number"), added.subtasks)
        assertEquals(listOf("family"), added.v.categories)
    }

    @Test fun aDateChangedOnThePageLeavesTheLine() {
        val friday = TaskTime.Day(LocalDate.of(2026, 12, 18))
        val d = of(null, "Call mum @tomorrow #family")
        val (line, held) = Drafts.back(Drafts.changeDates(d, defaults) { ICalEdit.due(it, friday) })
        assertEquals("Call mum", line)
        assertEquals(friday, held.v.due)
        assertEquals(listOf("family"), held.v.categories)
        assertEquals(friday, of(held, line).v.due)
        // Typed again, the line wins; and it can go to the page and back once more.
        assertEquals(today.plusDays(1), of(held, "$line @tomorrow").v.due!!.dayHere(ZoneId.systemDefault()))
        val (second, kept) = Drafts.back(of(held, line))
        assertEquals("Call mum", second)
        assertEquals(friday, kept.v.due)
    }

    @Test fun withoutItsDateTheReminderGoesToo() {
        val (_, held) = Drafts.back(of(null, "Call mum @tomorrow"))
        val d = of(held, "Call mum")
        assertNull(d.v.due)
        assertEquals(0, d.v.alarms.size)
        assertFalse(Drafts.hasMore(d))
        assertEquals("and comes with the next date", 1, of(d, "Call mum @friday").v.alarms.size)
    }

    @Test fun aRepeatFromTheLine() {
        val d = of(null, "Water plants @every monday")
        assertTrue(d.v.rrule!!.contains("WEEKLY"))
        val (line, held) = Drafts.back(d)
        assertNull(held.v.rrule)
        assertEquals(d.v.rrule, of(held, line).v.rrule)
        assertNull("a plain date doesn't repeat", of(held, "Water plants @friday").v.rrule)
    }

    @Test fun theListAndPriorityFollow() {
        val d = of(of(null, "A", priority = 1, listId = 1), "A", priority = 0, listId = 2)
        assertEquals(2L, d.listId)
        assertEquals(0, d.v.priority)
    }

    @Test fun onlyAScreenAfterARestartBringsADraftBack() {
        val fresh = TaskDrafts()
        val d = of(null, "A")
        fresh.restore(d)
        assertEquals(d, fresh.draft.value)
        fresh.set(null)
        fresh.restore(d)
        assertNull("it was added meanwhile", fresh.draft.value)
    }
}
