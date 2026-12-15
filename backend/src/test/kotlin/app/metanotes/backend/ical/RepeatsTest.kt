package app.metanotes.backend.ical

import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Each rule the repeat sheet can write: written to a task, then ticked time after time. */
class RepeatsTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val newYork = ZoneId.of("America/New_York")
    private val today = day("2026-12-14") // a Monday

    private fun day(s: String) = LocalDate.parse(s)

    private fun task(due: TaskTime? = null, start: TaskTime? = null): String {
        var t = ICalEdit.newTask("Bins", Instant.parse("2026-12-01T08:00:00Z"), "u1")
        if (due != null) t = ICalEdit.due(t, due)
        if (start != null) t = ICalEdit.start(t, start)
        return t
    }

    private fun utc(s: String, zone: ZoneId): TaskTime =
        TaskTime.At(LocalDateTime.ofInstant(LocalDateTime.parse(s).atZone(zone).toInstant(), java.time.ZoneOffset.UTC), TaskTime.Zone.Utc)

    /** Ticks like the app does; null when the task closes. */
    private fun tick(ics: String, zone: ZoneId = paris): String? {
        val v = VTodo.parse(ics, zone)!!
        val date = (v.due ?: v.start)!!
        val n = Repeats.next(v.rrule!!, date.dayHere(zone), date.allDay, zone) as? Repeats.Next.Moved ?: return null
        var s = ICalEdit.rrule(ics, n.rrule)
        v.due?.let { s = ICalEdit.due(s, it.plusDays(n.days, zone)) }
        v.start?.let { s = ICalEdit.start(s, it.plusDays(n.days, zone)) }
        return s
    }

    private fun rrule(ics: String) = VTodo.parse(ics, paris)!!.rrule

    /** The due dates from setting [r] on a task due on [due], ticked [times] times or until it closes. */
    private fun dates(r: Repeats.Rule, due: String, times: Int = 20): List<String> {
        var t: String? = Repeats.set(task(TaskTime.Day(day(due))), r, today, paris)
        val out = ArrayList<String>()
        while (t != null && out.size <= times) {
            out += VTodo.parse(t, paris)!!.due!!.date.toString()
            t = tick(t)
        }
        // What the sheet showed beforehand is what happens.
        val first = LocalDate.parse(out.first())
        assertEquals(out.drop(1).map(LocalDate::parse), Repeats.after(r, first, times))
        return out
    }

    @Test fun everyKindMovesOn() {
        assertEquals(listOf("2026-12-14", "2026-12-15", "2026-12-16"), dates(Repeats.Rule("DAILY"), "2026-12-14", 2))
        assertEquals(listOf("2026-12-14", "2026-12-17", "2026-12-20"), dates(Repeats.Rule("DAILY", 3), "2026-12-14", 2))
        assertEquals(listOf("2026-12-14", "2026-12-28", "2027-01-11"), dates(Repeats.Rule("WEEKLY", 2, days = listOf(MONDAY)), "2026-12-14", 2))
        assertEquals(listOf("2026-12-14", "2027-01-14", "2027-02-14"), dates(Repeats.Rule("MONTHLY"), "2026-12-14", 2))
        assertEquals(listOf("2026-12-14", "2027-03-14"), dates(Repeats.Rule("MONTHLY", 3), "2026-12-14", 1))
        assertEquals(listOf("2026-12-14", "2027-12-14", "2028-12-14"), dates(Repeats.Rule("YEARLY"), "2026-12-14", 2))
        assertEquals(listOf("2026-12-14", "2028-12-14"), dates(Repeats.Rule("YEARLY", 2), "2026-12-14", 1))
    }

    @Test fun weekdays() {
        val r = Repeats.Rule("WEEKLY", days = listOf(MONDAY, WEDNESDAY, FRIDAY))
        assertEquals(listOf("2026-12-14", "2026-12-16", "2026-12-18", "2026-12-21"), dates(r, "2026-12-14", 3))
        // Due on a Tuesday: moved to the next chosen day first.
        assertEquals(listOf("2026-12-16", "2026-12-18"), dates(r, "2026-12-15", 1))
        // Every second week: the rest of this week, then two weeks on.
        assertEquals(listOf("2026-12-14", "2026-12-16", "2026-12-18", "2026-12-28"), dates(r.copy(interval = 2), "2026-12-14", 3))
        // A week that starts on Sunday (another app's rule): Sunday comes before Monday in it.
        val us = r.copy(interval = 2, days = listOf(MONDAY, SUNDAY), weekStart = SUNDAY)
        assertEquals(listOf("2026-12-13", "2026-12-14", "2026-12-27"), dates(us, "2026-12-13", 2))
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,SU;WKST=SU", rrule(Repeats.set(task(TaskTime.Day(day("2026-12-13"))), us, today, paris)))
    }

    /** Step by step, but always the date the series should have: short months get their last day, and the day comes back. */
    @Test fun shortMonths() {
        val end = listOf("2027-01-31", "2027-02-28", "2027-03-31", "2027-04-30", "2027-05-31")
        assertEquals(end, dates(Repeats.Rule("MONTHLY"), "2027-01-31", 4))
        assertEquals(listOf("2027-01-30", "2027-02-28", "2027-03-30", "2027-04-30"), dates(Repeats.Rule("MONTHLY"), "2027-01-30", 3))
        assertEquals(listOf("2028-01-29", "2028-02-29", "2028-03-29"), dates(Repeats.Rule("MONTHLY"), "2028-01-29", 2))
        assertEquals(listOf("2027-01-31", "2027-04-30", "2027-07-31"), dates(Repeats.Rule("MONTHLY", 3), "2027-01-31", 2))
        assertEquals(listOf("2028-02-29", "2029-02-28", "2030-02-28", "2031-02-28", "2032-02-29"), dates(Repeats.Rule("YEARLY"), "2028-02-29", 4))
        // Compared with the series worked out from its first date each time.
        var t = Repeats.set(task(TaskTime.Day(day("2027-01-31"))), Repeats.Rule("MONTHLY"), today, paris)
        for (i in 1L..30L) {
            t = tick(t)!!
            assertEquals(day("2027-01-31").plusMonths(i), VTodo.parse(t, paris)!!.due!!.date)
        }
        assertEquals("FREQ=MONTHLY;BYMONTHDAY=-1", rrule(t))
    }

    @Test fun anotherAppsMonthlyRuleGetsItsDayWhenAMonthIsTooShort() {
        var t = ICalEdit.rrule(task(TaskTime.Day(day("2026-12-31"))), "FREQ=MONTHLY;COUNT=4")
        t = tick(t)!!
        assertEquals("FREQ=MONTHLY;COUNT=3", rrule(t))
        t = tick(t)!!
        assertEquals("2027-02-28", VTodo.parse(t, paris)!!.due!!.date.toString())
        assertEquals("FREQ=MONTHLY;COUNT=2;BYMONTHDAY=-1", rrule(t))
        t = tick(t)!!
        assertEquals("2027-03-31", VTodo.parse(t, paris)!!.due!!.date.toString())
        assertNull(tick(t))
        val leap = tick(ICalEdit.rrule(task(TaskTime.Day(day("2028-02-29"))), "FREQ=YEARLY"))!!
        assertEquals("FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=-1", rrule(leap))
    }

    @Test fun rulesThatNameTheDay() {
        fun next(rule: String, from: String) = (Repeats.next(rule, day(from)) as Repeats.Next.Moved).let { day(from).plusDays(it.days).toString() to it.rrule }
        // As Nextcloud Tasks writes them. Put off from the 15th to the 17th: back to the 15th.
        assertEquals("2027-01-15" to "FREQ=MONTHLY;BYMONTHDAY=15", next("FREQ=MONTHLY;BYMONTHDAY=15", "2026-12-17"))
        assertEquals("2027-06-15" to "FREQ=YEARLY;BYMONTH=6;BYMONTHDAY=15", next("FREQ=YEARLY;BYMONTH=6;BYMONTHDAY=15", "2026-06-15"))
        assertEquals("Every month on day 15", Repeats.describe("FREQ=MONTHLY;BYMONTHDAY=15"))
        assertEquals("Every month on the last day", Repeats.describe("FREQ=MONTHLY;BYMONTHDAY=-1"))
        assertEquals("Every year on 15 June", Repeats.describe("FREQ=YEARLY;BYMONTH=6;BYMONTHDAY=15"))
        assertEquals("Every year on the last day of February", Repeats.describe("FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=-1"))
        val last = Repeats.parse("FREQ=MONTHLY;BYMONTHDAY=-1")!!
        assertTrue(Repeats.fits(last, day("2027-02-28")))
        assertFalse(Repeats.fits(last, day("2027-01-15")))
        for (complex in listOf(
            "FREQ=MONTHLY;BYDAY=2TU", "FREQ=MONTHLY;BYMONTHDAY=1,15", "FREQ=MONTHLY;BYMONTHDAY=-2", "FREQ=YEARLY;BYMONTHDAY=3", "FREQ=HOURLY",
            "FREQ=WEEKLY;BYDAY=MO;BYSETPOS=1", "FREQ=DAILY;INTERVAL=0", "FREQ=DAILY;COUNT=x", "FREQ=DAILY;UNTIL=soon", "FREQ=DAILY\nFREQ=WEEKLY", "RUBBISH",
        )) assertNull(Repeats.parse(complex), complex)
    }

    @Test fun lastTimeOfACountedSeries() {
        assertEquals(listOf("2026-12-14", "2026-12-21", "2026-12-28"), dates(Repeats.Rule("WEEKLY", count = 3, days = listOf(MONDAY)), "2026-12-14"))
        assertEquals(listOf("2026-12-14"), dates(Repeats.Rule("DAILY", count = 1), "2026-12-14"))
        val t = Repeats.set(task(TaskTime.Day(today)), Repeats.Rule("DAILY", count = 2), today, paris)
        assertEquals("Every day, 2 times left", Repeats.describe(rrule(t)!!))
        assertEquals("Every day, last time", Repeats.describe(rrule(tick(t)!!)!!))
        assertNull(tick(tick(t)!!))
    }

    /** The last day counts, in every form and zone. */
    @Test fun until() {
        assertEquals(listOf("2026-12-14", "2026-12-15", "2026-12-16"), dates(Repeats.Rule("DAILY", until = day("2026-12-16")), "2026-12-14"))
        assertEquals("FREQ=DAILY;UNTIL=20261216", rrule(Repeats.set(task(TaskTime.Day(today)), Repeats.Rule("DAILY", until = day("2026-12-16")), today, paris)))
        for ((zone, written) in listOf(paris to "20261216T225959Z", newYork to "20261217T045959Z")) for (clock in listOf("00:30:00", "23:45:00")) {
            val r = Repeats.Rule("DAILY", until = day("2026-12-16"))
            val t = Repeats.set(task(utc("2026-12-14T$clock", zone)), r, today, zone)
            val rule = VTodo.parse(t, zone)!!.rrule!!
            assertEquals("FREQ=DAILY;UNTIL=$written", rule)
            assertEquals(r, Repeats.parse(rule, allDay = false, zone))
            val second = tick(tick(t, zone)!!, zone)!!
            val due = VTodo.parse(second, zone)!!.due!!
            assertEquals(day("2026-12-16"), due.dayHere(zone))
            assertEquals(LocalTime.parse(clock), due.timeHere(zone))
            // The standard compares the moments: the last one isn't after UNTIL, the next would be.
            val end = TaskTime.parseUtc(written)!!
            assertFalse(due.instant(zone) > end)
            assertTrue(due.plusDays(1, zone).instant(zone) > end)
            assertNull(tick(second, zone))
        }
        val floating = TaskTime.At(LocalDateTime.parse("2026-12-14T18:00:00"), TaskTime.Zone.Floating)
        assertEquals("FREQ=DAILY;UNTIL=20261216T235959", rrule(Repeats.set(task(floating), Repeats.Rule("DAILY", until = day("2026-12-16")), today, paris)))
        // Whole days with a moment in UTC, as other apps write it: midnight there, or midnight here.
        for (u in listOf("20261231T000000Z", "20261230T230000Z", "20261231T235959Z", "20261231")) {
            assertEquals(day("2026-12-31"), Repeats.parse("FREQ=DAILY;UNTIL=$u", allDay = true, paris)!!.until, u)
        }
    }

    @Test fun theClockTimeStaysWhenSummerTimeBegins() {
        // 27 March 18:00 in Paris is 17:00 UTC; on 28 March it is 16:00 UTC.
        val t = tick(Repeats.set(task(utc("2027-03-27T18:00:00", paris)), Repeats.Rule("DAILY"), today, paris))!!
        assertTrue(t.contains("DUE:20270328T160000Z"), t)
        assertEquals(LocalTime.of(18, 0), VTodo.parse(t, paris)!!.due!!.timeHere(paris))
        // Near midnight the day here counts, not the day in UTC.
        val night = Repeats.set(task(utc("2026-12-14T00:30:00", paris)), Repeats.Rule("WEEKLY", days = listOf(MONDAY)), today, paris)
        assertTrue(night.contains("DUE:20261213T233000Z"), night)
        assertEquals(day("2026-12-21"), VTodo.parse(tick(night)!!, paris)!!.due!!.dayHere(paris))
    }

    @Test fun aRepeatNeedsADate() {
        // None: due today, or on the next chosen day.
        assertEquals(TaskTime.Day(today), VTodo.parse(Repeats.set(task(), Repeats.Rule("DAILY"), today, paris), paris)!!.due)
        val wed = Repeats.set(task(), Repeats.Rule("WEEKLY", days = listOf(WEDNESDAY)), today, paris)
        assertEquals(TaskTime.Day(day("2026-12-16")), VTodo.parse(wed, paris)!!.due)
        assertNull(VTodo.parse(wed, paris)!!.start)
        // Only a start date: that is the one that repeats and moves.
        val start = VTodo.parse(Repeats.set(task(start = TaskTime.Day(today)), Repeats.Rule("WEEKLY", days = listOf(WEDNESDAY)), today, paris), paris)!!
        assertEquals(TaskTime.Day(day("2026-12-16")), start.start)
        assertNull(start.due)
        // Both dates removed: the repeat goes too. One of them left: it stays.
        val both = Repeats.set(task(TaskTime.Day(day("2026-12-20")), TaskTime.Day(today)), Repeats.Rule("DAILY"), today, paris)
        val noDue = Repeats.dateChanged(ICalEdit.due(both, null), paris)
        assertEquals("FREQ=DAILY", rrule(noDue))
        assertNull(rrule(Repeats.dateChanged(ICalEdit.start(noDue, null), paris)))
        // "Does not repeat" leaves the dates.
        val off = Repeats.set(both, null, today, paris)
        assertNull(rrule(off))
        assertNotNull(VTodo.parse(off, paris)!!.due)
    }

    @Test fun untilFollowsTheFormOfTheDate() {
        val r = Repeats.Rule("DAILY", until = day("2026-12-20"))
        val whole = Repeats.set(task(TaskTime.Day(today)), r, today, paris)
        val timed = Repeats.dateChanged(ICalEdit.due(whole, utc("2026-12-14T18:00:00", paris)), paris)
        assertEquals("FREQ=DAILY;UNTIL=20261220T225959Z", rrule(timed))
        assertEquals(whole, Repeats.dateChanged(ICalEdit.due(timed, TaskTime.Day(today)), paris))
        // Another app's rule keeps every other part.
        val other = ICalEdit.rrule(timed, "FREQ=MONTHLY;BYDAY=2TU;UNTIL=20261220T225959Z;WKST=SU")
        assertEquals("FREQ=MONTHLY;BYDAY=2TU;UNTIL=20261220;WKST=SU", rrule(Repeats.dateChanged(ICalEdit.due(other, TaskTime.Day(today)), paris)))
    }

    /** Only the rule's line (and the date's, when it moves) changes. */
    @Test fun touchesOnlyItsOwnLines() {
        val before = task(TaskTime.Day(today)).replace("END:VTODO", "X-OTHER:kept\r\nBEGIN:VALARM\r\nACTION:DISPLAY\r\nTRIGGER;RELATED=END:-PT15M\r\nEND:VALARM\r\nEND:VTODO")
        val after = Repeats.set(before, Repeats.Rule("WEEKLY", 2, 5, days = listOf(MONDAY, FRIDAY)), today, paris)
        assertEquals(before, after.replace("RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR;COUNT=5\r\n", ""))
        assertEquals(before, Repeats.set(after, null, today, paris))
    }
}
