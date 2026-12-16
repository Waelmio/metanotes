package app.metanotes.tasks

import app.metanotes.backend.ical.Repeats
import app.metanotes.tasks.QuickAddParser.Kind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickAddParserTest {
    // Monday 14 December 2026, 10:00.
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private fun p(s: String, vararg tags: String, at: LocalDateTime = now) = QuickAddParser.parse(s, at, tags.toList())
    private fun day(m: Int, d: Int, y: Int = 2026) = LocalDate.of(y, m, d)
    private fun time(h: Int, m: Int = 0) = LocalTime.of(h, m)

    private fun check(line: String, title: String, date: LocalDate?, time: LocalTime? = null) {
        val r = p(line)
        assertEquals(line, title, r.title)
        assertEquals(line, date, r.date)
        assertEquals(line, time, r.time)
    }

    @Test fun mockupSentence() {
        val line = "Call the bike shop @tomorrow 9am #bike"
        val r = p(line)
        assertEquals("Call the bike shop", r.title)
        assertEquals(day(12, 15), r.date)
        assertEquals(time(9), r.time)
        assertEquals(listOf("bike"), r.tags)
        assertEquals(listOf(Kind.DATE, Kind.TAG), r.parts.map { it.kind })
        assertEquals("@tomorrow 9am", line.substring(r.parts[0].start, r.parts[0].end))
        assertNull(r.offer)
    }

    @Test fun daysAfterTheSign() {
        check("Pay rent @today", "Pay rent", day(12, 14))
        check("Pack @friday", "Pack", day(12, 18))
        check("Pack @by friday", "Pack", day(12, 18))
        check("Pool party @next friday", "Pool party", day(12, 18))
        check("Weekly report @mon", "Weekly report", day(12, 21)) // the same weekday: next week
        check("Clean the car @sat", "Clean the car", day(12, 19))
        check("Clean the car @Sun.", "Clean the car.", day(12, 20))
        check("@sat clean the car", "clean the car", day(12, 19))
        check("Plan @next week", "Plan", day(12, 21))
        check("Check @in 3 days", "Check", day(12, 17))
        check("Check @3 days", "Check", day(12, 17))
        check("Check @in a week", "Check", day(12, 21))
        check("Wrap gifts @24 dec", "Wrap gifts", day(12, 24))
        check("Return books @jan 3", "Return books", day(1, 3, 2027)) // passed this year: next year
        check("Dentist @2/3", "Dentist", day(3, 2, 2027)) // day/month
        check("Taxes @may 1st 2027", "Taxes", day(5, 1, 2027))
        check("Fix @31/02", "Fix @31/02", null)
        check("Dinner @sat, then home", "Dinner, then home", day(12, 19))
    }

    @Test fun hoursAre24Hour() {
        for (seven in listOf("@7", "@ 7", "@7h", "@at 7", "@7:00", "@7am")) check("Run $seven", "Run", day(12, 15), time(7)) // 7:00 has passed: tomorrow
        for (evening in listOf("@19", "@19h", "@7pm", "@7 pm", "@19:00")) check("Run $evening", "Run", day(12, 14), time(19))
        check("Dinner @18h30", "Dinner", day(12, 14), time(18, 30))
        check("Laundry @tonight", "Laundry", day(12, 14), time(18))
        check("Dinner @tonight at 7", "Dinner", day(12, 14), time(19))
        check("Dinner @7 tonight", "Dinner", day(12, 14), time(19))
        check("Lunch @tomorrow 12:15pm", "Lunch", day(12, 15), time(12, 15))
        check("Train @24", "Train @24", null)
        // On the way to 18h30 and 18:30.
        for (s in listOf("@18h3", "@18h30", "@18:3", "@18:30")) check("Dinner $s", "Dinner", day(12, 14), time(18, 30))
        for (s in listOf("@18h", "@18h0", "@18:", "@18:0")) check("Dinner $s", "Dinner", day(12, 14), time(18))
        check("Dinner @18h7", "Dinner @18h7", null)
        check("Score @25:99", "Score @25:99", null)
    }

    @Test fun dayAndTimeInAnyOrder() {
        check("Lunch @fri at 7", "Lunch", day(12, 18), time(7))
        check("Lunch @sat 7h", "Lunch", day(12, 19), time(7))
        check("Lunch @sat 7", "Lunch", day(12, 19), time(7))
        check("Lunch @7pm fri", "Lunch", day(12, 18), time(19))
        check("Lunch @7 fri", "Lunch", day(12, 18), time(7))
        check("Dentist @24 dec 18:00", "Dentist", day(12, 24), time(18))
        check("Dentist @24 dec 2027 18:00", "Dentist", day(12, 24, 2027), time(18))
        check("Dentist @fri, 18:00", "Dentist", day(12, 18), time(18))
        check("Cook @sat 3 pizzas", "Cook 3 pizzas", day(12, 19)) // a number, not 3:00
    }

    @Test fun otherSignsStayText() {
        for (s in listOf("Meet @Anna", "Mail bob@sunday.com", "Update @Monday.com board", "Apples @2.50 each", "Apples @3€", "Apples @3 €", "Shop @10-12", "Read @Sunday's paper", "Wait @", "Ask @sa"))
            check(s, s, null)
        check("Meet @Anna @sat 10:00", "Meet @Anna", day(12, 19), time(10))
        // The first date counts.
        check("Clean @sat and @mon", "Clean and @mon", day(12, 19))
    }

    /** Titles with a word that looks like a date: without the sign nothing is ever taken out of them. */
    @Test fun withoutTheSignNothingIsTaken() {
        val titles = listOf(
            "Add 2/3 cup sugar", "Wed planner visit", "Check mon capteur", "Look at 3 flats", "Read Friday Black", "Watch The Day After Tomorrow",
            "Ask fri team about logo", "Fix the chair I sat on", "May I borrow the drill", "Buy sun cream", "Look at 10 offers", "Print 1/2 of the photos",
            "Send the March 5 report", "Pack for Sunday market", "Final score 10:15", "Plan A/B test 3/4", "Arrive at 5 stars hotel",
            "Call mum tomorrow 6pm", "Pool party next friday", "Tomorrow",
        )
        for (s in titles) check(s, s, null)
    }

    private fun offer(line: String, date: LocalDate, time: LocalTime?, accepted: String) {
        val o = p(line).offer
        assertNotNull(line, o)
        assertEquals(accepted, o!!.line)
        assertEquals(line, date, o.date)
        assertEquals(line, time, o.time)
        val r = p(o.line)
        assertEquals(line, date, r.date)
        assertEquals(line, time, r.time)
    }

    @Test fun aDateWithoutTheSignIsOffered() {
        offer("Call mum tomorrow 6pm", day(12, 15), time(18), "Call mum @tomorrow 6pm")
        offer("Pool party next friday", day(12, 18), null, "Pool party @next friday")
        offer("Pay rent on friday #home", day(12, 18), null, "Pay rent @friday #home")
        offer("Clean the car sat", day(12, 19), null, "Clean the car @sat")
        offer("Clean the car satu", day(12, 19), null, "Clean the car @satu")
        offer("Clean the car tomor 18:00", day(12, 15), time(18), "Clean the car @tomor 18:00")
        offer("Dentist 24 dec 14:00", day(12, 24), time(14), "Dentist @24 dec 14:00")
        offer("Dinner tomorrow at 7", day(12, 15), time(7), "Dinner @tomorrow at 7")
        offer("Dinner at 7", day(12, 15), time(7), "Dinner @7")
        offer("Movie tonight at 9", day(12, 14), time(21), "Movie @tonight at 9")
        offer("Dentist 2/3", day(3, 2, 2027), null, "Dentist @2/3")
        offer("Meet @Anna tomorrow", day(12, 15), null, "Meet @Anna @tomorrow")
        // A day and a time standing apart are joined where the first one stood.
        offer("Dinner 18:30 with Bo fri", day(12, 18), time(18, 30), "Dinner @fri 18:30 with Bo")
        offer("Dinner fri with Bo at 8", day(12, 18), time(8), "Dinner @fri at 8 with Bo")
        // What is offered is what the line will say.
        offer("Call tomorrow 12 #x", day(12, 15), time(12), "Call @tomorrow 12 #x")
    }

    @Test fun nothingToOffer() {
        for (s in listOf("Buy milk", "Fix the chair I sat on", "Lie in the sun", "Drive 7h", "Read 3 chapters", "Tomorrow", "Mail bob@sunday.com", "Update Monday.com board", "Weekly report", "May I borrow the drill"))
            assertNull(s, p(s).offer)
    }

    private fun repeat(line: String, title: String, date: LocalDate, time: LocalTime?, rule: Repeats.Rule) {
        check(line, title, date, time)
        assertEquals(line, rule, p(line).repeat)
    }

    @Test fun repeats() {
        fun weekly(vararg d: DayOfWeek, interval: Int = 1) = Repeats.Rule("WEEKLY", interval, days = d.toList())
        repeat("Water plants @every monday", "Water plants", day(12, 14), null, weekly(DayOfWeek.MONDAY)) // today is one
        repeat("Water plants @every monday 9:00", "Water plants", day(12, 21), time(9), weekly(DayOfWeek.MONDAY)) // 9:00 has passed
        repeat("Water plants @every monday 18h", "Water plants", day(12, 14), time(18), weekly(DayOfWeek.MONDAY))
        repeat("Gym @every tue and fri 7", "Gym", day(12, 15), time(7), weekly(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY))
        repeat("Gym @every fri, sat & sun", "Gym", day(12, 18), null, weekly(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        repeat("Bins @every other thursday", "Bins", day(12, 17), null, weekly(DayOfWeek.THURSDAY, interval = 2))
        repeat("Stand-up @every weekday 9:30", "Stand-up", day(12, 15), time(9, 30), weekly(*DayOfWeek.entries.take(5).toTypedArray()))
        repeat("Pills @every day", "Pills", day(12, 14), null, Repeats.Rule("DAILY"))
        repeat("Pills @daily at 7", "Pills", day(12, 15), time(7), Repeats.Rule("DAILY"))
        repeat("Pills @every day 3 pills", "Pills 3 pills", day(12, 14), null, Repeats.Rule("DAILY"))
        repeat("Laundry @every 2 weeks 24 dec 18:00", "Laundry", day(12, 24), time(18), Repeats.Rule("WEEKLY", 2))
        repeat("Rent @1 jan every month", "Rent", day(1, 1, 2027), null, Repeats.Rule("MONTHLY"))
        repeat("Birthday @yearly 3 mar", "Birthday", day(3, 3, 2027), null, Repeats.Rule("YEARLY"))
        repeat("Film @every day tonight", "Film", day(12, 14), time(18), Repeats.Rule("DAILY"))
        check("Ask @everyone", "Ask @everyone", null)
        check("Ask @every one", "Ask @every one", null)
        check("Ask @every 0 days", "Ask @every 0 days", null)
        assertNull(p("Ask @monday").repeat)
    }

    @Test fun aRepeatIsOfferedToo() {
        offer("Water plants every monday", day(12, 14), null, "Water plants @every monday")
        offer("Water plants every monday at 18:00", day(12, 14), time(18), "Water plants @every monday at 18:00")
        offer("Call 18:30 with Bo every friday", day(12, 18), time(18, 30), "Call @every friday 18:30 with Bo")
        assertEquals(Repeats.Rule("WEEKLY", days = listOf(DayOfWeek.MONDAY)), p("Water plants every monday").offer!!.repeat)
    }

    @Test fun aPickedDateKeepsTheRepeat() {
        val r = p("Laundry @every 2 weeks")
        val line = QuickAddParser.withDate("Laundry @every 2 weeks", r.datePart, day(12, 24), null, now.toLocalDate(), true, r.repeatWords)
        assertEquals("Laundry @every 2 weeks 24 December ", line)
        assertEquals(day(12, 24), p(line).date)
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
        // Only signs: no title yet.
        assertEquals("", p("@tomorrow #bike").title)
        assertEquals(day(12, 15), p("@tomorrow #bike").date)
    }

    @Test fun knownTags() {
        val r = p("Ask Bo #waiting for now", "waiting for", "waiting", "home")
        assertEquals(listOf("waiting for"), r.tags)
        assertEquals("Ask Bo now", r.title)
        assertEquals(listOf("waiting"), p("Ask Bo #waiting room", "waiting for", "waiting").tags)
        assertEquals(listOf("errands"), p("Buy milk #Errands", "errands").tags)
        assertEquals(listOf("home-office"), p("Desk #home-office", "home").tags)
        assertEquals(listOf("homes"), p("Desk #homes", "home").tags)
        // A tag isn't read as a date.
        assertNull(p("Plan #next friday", "next friday").offer)
    }

    @Test fun theButtonsWriteIntoTheLine() {
        val today = now.toLocalDate()
        fun set(line: String, d: LocalDate, t: LocalTime?, h24: Boolean = true): String {
            val s = QuickAddParser.withDate(line, p(line).datePart, d, t, today, h24)
            assertEquals(s, d, p(s).date)
            assertEquals(s, t, p(s).time)
            return s
        }
        assertEquals("Buy milk @24 December 18h00 ", set("Buy milk", day(12, 24), time(18)))
        assertEquals("Buy milk @14 December ", set("Buy milk ", day(12, 14), null))
        assertEquals("Buy @3 January 00h05 milk", set("Buy @sat milk", day(1, 3, 2027), time(0, 5)))
        assertEquals("Buy milk @14 December 2027 ", set("Buy milk", day(12, 14, 2027), null))
        assertEquals("Buy milk @1 December 2026 ", set("Buy milk", day(12, 1), null))
        assertEquals("Buy milk @24 December 6pm ", set("Buy milk", day(12, 24), time(18), h24 = false))
        assertEquals("Buy milk @24 December 12:30am ", set("Buy milk", day(12, 24), time(0, 30), h24 = false))
        fun without(line: String) = QuickAddParser.withoutDate(line, p(line).datePart)
        assertEquals("Buy milk #shop", without("Buy milk @sat 7h #shop"))
        assertEquals("Buy milk", without("Buy milk @sat"))
        assertEquals("milk", without("@sat milk"))
        assertTrue(without("Buy milk") == "Buy milk")
    }
}
