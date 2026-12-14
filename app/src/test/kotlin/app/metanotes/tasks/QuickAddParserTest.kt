package app.metanotes.tasks

import app.metanotes.tasks.QuickAddParser.Kind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickAddParserTest {
    // Monday 14 December 2026, 10:00.
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private fun p(s: String, ignoreDate: Boolean = false) = QuickAddParser.parse(s, now, ignoreDate)
    private fun day(m: Int, d: Int, y: Int = 2026) = LocalDate.of(y, m, d)

    @Test fun mockupSentence() {
        val r = p("Call the bike shop tomorrow 9am #bike")
        assertEquals("Call the bike shop", r.title)
        assertEquals(day(12, 15), r.date)
        assertEquals(LocalTime.of(9, 0), r.time)
        assertEquals(listOf("bike"), r.tags)
        assertEquals(listOf(Kind.DATE, Kind.DATE, Kind.TAG), r.parts.map { it.kind })
        assertEquals("tomorrow", "Call the bike shop tomorrow 9am #bike".substring(r.parts[0].start, r.parts[0].end))
    }

    @Test fun days() {
        assertEquals(day(12, 14), p("Pay rent today").date)
        assertEquals(day(12, 18), p("Pack by friday").date)
        assertEquals("Pack", p("Pack by friday").title)
        assertEquals(day(12, 21), p("Weekly report mon").date) // the same weekday: next week
        assertEquals(day(12, 17), p("Call grandma on Thu").date)
        assertEquals(day(12, 19), p("Clean on sat").date)
        assertNull(p("Fix the chair I sat on").date)
        assertEquals(day(12, 21), p("Plan next week").date)
        assertEquals(day(12, 17), p("Check in 3 days").date)
        assertEquals(day(12, 28), p("Check in 2 weeks").date)
        assertEquals(day(12, 21), p("Check in a week").date)
        assertEquals(day(12, 24), p("Wrap gifts 24 dec").date)
        assertEquals(day(1, 3, 2027), p("Return books jan 3").date) // passed this year: next year
        assertEquals(day(3, 2, 2027), p("Dentist 2/3").date) // day/month
        assertEquals(day(5, 1, 2027), p("Taxes may 1st 2027").date)
        assertNull(p("Buy 12 decorations").date)
        assertNull(p("May I borrow the drill").date)
        assertNull(p("Fix 31/02").date)
    }

    @Test fun times() {
        val a = p("Standup 9:30")
        assertEquals(day(12, 15), a.date) // 9:30 has passed: tomorrow
        assertEquals(LocalTime.of(9, 30), a.time)
        assertEquals(day(12, 14), p("Call at 6pm").date)
        assertEquals(LocalTime.of(18, 0), p("Call at 6pm").time)
        assertEquals("Call", p("Call at 6pm").title)
        assertEquals(LocalTime.of(18, 30), p("Dinner 18:30").time)
        assertEquals(LocalTime.of(21, 0), p("Movie tonight at 9").time)
        assertEquals(LocalTime.of(18, 0), p("Laundry tonight").time)
        assertEquals(LocalTime.of(12, 15), p("Lunch tomorrow 12:15pm").time)
        assertNull(p("Read 3 chapters").time)
        assertNull(p("Score 25:99").time)
    }

    @Test fun tagsAndPriority() {
        val r = p("Buy milk #groceries #Errands #groceries !!!")
        assertEquals("Buy milk", r.title)
        assertEquals(listOf("groceries", "Errands"), r.tags)
        assertEquals(1, r.priority)
        assertEquals(5, p("Book flights !!").priority)
        assertEquals(9, p("Maybe paint ! the fence").priority)
        assertEquals("Wow!", p("Wow!").title)
        assertEquals(0, p("Wow!").priority)
        assertEquals("Issue#4 fix", p("Issue#4 fix").title)
    }

    @Test fun tappingTheDateKeepsTheWords() {
        val r = p("Read 'Tomorrow' by friday", ignoreDate = true)
        assertEquals("Read 'Tomorrow' by friday", r.title)
        assertNull(r.date)
        assertTrue(r.parts.isEmpty())
        // Only a date: that's the title.
        assertEquals("Tomorrow", p("Tomorrow").title)
        assertNull(p("Tomorrow").date)
    }
}
