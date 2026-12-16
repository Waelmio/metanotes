package app.metanotes.tasks

import app.metanotes.tasks.QuickAddSuggest.Kind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickAddSuggestTest {
    // Monday 14 December 2026, 10:00.
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private val tags = listOf("errands", "home", "home office", "Work", "waiting for", "école")

    /** [line] with | for the cursor. */
    private fun s(line: String, at: LocalDateTime = now): List<QuickAddSuggest.Suggestion> {
        val text = line.replace("|", "")
        return QuickAddSuggest.suggest(text, line.indexOf('|'), QuickAddParser.parse(text, at, tags), tags, at)
    }

    private fun words(line: String, at: LocalDateTime = now) = s(line, at).map { it.insert }

    private fun accept(line: String, i: Int = 0): String =
        QuickAddSuggest.accept(line.replace("|", ""), s(line)[i]).let { it.text.substring(0, it.cursor) + "|" + it.text.substring(it.cursor) }

    @Test fun tags() {
        assertEquals(tags.map { "#$it" }, words("Buy milk #|"))
        assertEquals(listOf("#errands"), words("Buy milk #er|"))
        assertEquals(listOf("#errands"), words("Buy milk #ER|"))
        assertEquals(listOf("#Work"), words("Buy milk #w|").take(1))
        assertEquals(listOf("#école"), words("#É|"))
        assertEquals(listOf("#home office"), words("Desk #off|"))
        assertEquals(listOf("#home office"), words("Desk #home|")) // "home" is typed already
        assertEquals(listOf("#home office"), words("Desk #home o|"))
        assertTrue(words("Desk #zzz|").isEmpty())
        assertTrue(words("Issue#4|").isEmpty())
        assertTrue(words("Buy milk #errands now|").isEmpty())
        // Not the ones on the line already.
        assertTrue("#errands" !in words("Buy milk #errands #|"))
    }

    @Test fun days() {
        assertEquals(
            listOf("", "@today", "@tonight", "@tomorrow", "@Wednesday", "@Thursday", "@Friday", "@Saturday", "@Sunday", "@Monday", "@next week", "@every"),
            words("Clean @|"),
        )
        assertEquals(Kind.PICK_DATE, s("Clean @|").first().kind)
        assertEquals(listOf("@Saturday"), words("Clean @sa|"))
        assertEquals(LocalDate.of(2026, 12, 19), s("Clean @Sa|").single().date)
        assertEquals(listOf("@tomorrow"), words("Clean @tom|"))
        assertEquals(listOf("@Tuesday"), words("Clean @tu|")) // tomorrow's name
        assertEquals(listOf("@next week"), words("Clean @ne|"))
        assertEquals(listOf("@next Friday"), words("Clean @next f|"))
        assertEquals(listOf("@Friday", "@February"), words("Clean @by f|"))
        assertTrue("@tonight" !in words("Clean @|", now.withHour(19)))
        for (none in listOf("Meet @An|", "bob@s|", "Clean @saturday|", "Clean @sat |", "Clean @7 |", "Clean @24 dec |", "Clean @Saturday 07h00|", "Clean @sat with|", "Clean @25:9|", "Apples @ |", "Clean saturday|", "Clean @sat and @m|", "Clean| @sat"))
            assertTrue(none, words(none).isEmpty())
    }

    @Test fun repeats() {
        assertEquals(listOf("@every day", "@every week", "@every weekday"), words("Clean @every |").take(3))
        assertEquals(words("Clean @every |"), words("Clean @ev|"))
        assertEquals(listOf("@every Friday"), words("Clean @every f|"))
        assertEquals(listOf("@every Friday 08h00", "@every Friday 08h15"), words("Clean @every fri 8|").take(2))
        assertEquals(listOf("@every other", "@every other week"), words("Clean @every o|") + words("Clean @every other we|").take(1))
        assertEquals(listOf("@every 2 weeks"), words("Clean @every 2 w|"))
        assertEquals(listOf("@every Monday and Tuesday", "@every Monday and Thursday"), words("Clean @every mon and t|"))
        assertEquals(listOf("@every Monday, Tuesday and Friday"), words("Clean @every mon, tue, f|"))
        assertEquals("@every Monday and Friday 09h00", words("Clean @every mon and fri 9|").first())
        assertEquals(listOf("@Wednesday", "@weekly"), words("Clean @we|"))
        assertEquals("Clean @every |", accept("Clean @|", words("Clean @|").indexOf("@every")))
        assertTrue(words("Clean @every friday|").isEmpty())
    }

    @Test fun numbersAndMonths() {
        assertEquals(listOf("@24 December"), words("Clean @24|")) // no such hour
        assertEquals(LocalDate.of(2027, 1, 8), s("Clean @8 j|").first().date)
        assertEquals(listOf("@8 January", "@8 June", "@8 July"), words("Clean @8 j|"))
        assertEquals(listOf("@24 December"), words("Clean @24th d|").filter { "days" !in it })
        assertEquals(listOf("@24 January", "@24 December", "@24 October", "@24 November"), words("Clean @24/1|"))
        assertEquals(listOf("@in 3 days", "@3 January"), words("Clean @3 d|").take(1) + words("Clean @3 ja|"))
        assertEquals(listOf("@in 3 weeks"), words("Clean @in 3 w|"))
        assertEquals(listOf("@December"), words("Clean @d|").filter { it != "@daily" }) // the day follows
        assertEquals(listOf("@December 24"), words("Clean @dec 24|"))
        assertEquals(listOf("@24 December 18h00"), words("Clean @24 dec 18|").take(1))
    }

    /** The example of the request: "sat 08" → "Saturday 08h00". */
    @Test fun dayAndTime() {
        assertEquals(listOf("@Saturday 08h00", "@Saturday 08h15", "@Saturday 08h30", "@Saturday 08h45"), words("Clean @sat 08|"))
        assertEquals(words("Clean @sat 08|"), words("Clean @sat 8|"))
        assertEquals(words("Clean @sat 08|"), words("Clean @satu 08h|"))
        assertEquals(words("Clean @sat 08|"), words("Clean @sat at 8|"))
        assertEquals(listOf("@Saturday 08h00", "@Saturday 08h05"), words("Clean @sat 08h0|"))
        assertEquals(listOf("@Saturday 08h40", "@Saturday 08h45"), words("Clean @sat 08h4|"))
        assertEquals(listOf("@Saturday 08h42"), words("Clean @sat 08h42|"))
        assertTrue(words("Clean @sat 08h6|").isEmpty())
        // Written on the way it was begun.
        assertEquals(listOf("@Saturday 08:40", "@Saturday 08:45"), words("Clean @sat 8:4|"))
        assertEquals(listOf("@Saturday 7pm"), words("Clean @sat 7p|"))
        assertEquals(listOf("@Saturday 7:30am"), words("Clean @sat 7:30 a|"))
        // One digit may be the first of two.
        assertEquals(listOf("01h00") + (10..19).map { "${it}h00" }, words("Clean @1|").filter { "h" in it }.map { it.drop(1) })
        assertEquals(listOf("20h00", "21h00", "22h00", "23h00"), words("Clean @sat 2|").drop(1).map { it.removePrefix("@Saturday ") })
        assertEquals("@Saturday 06h00", words("Clean @sat 0|").first())
        // The evening.
        assertEquals("@tonight 19h00", words("Clean @tonight 7|").first())
        // The time first.
        assertEquals(listOf("@Saturday 08h00"), words("Clean @8h sat|"))
        // Several days fit.
        assertEquals(listOf("@Saturday 08h00", "@Sunday 08h00"), words("Clean @s 8|").filter { it.endsWith("08h00") })
        assertEquals("Clean @Saturday 08h00 |", accept("Clean @sat 08|"))
        val x = s("Clean @sat 08|").first()
        assertEquals(LocalDate.of(2026, 12, 19) to LocalTime.of(8, 0), x.date to x.time)
    }

    /** Each word of the list is suggested from its first letter on, and counts from its short form on. */
    @Test fun everyBeginningOfEveryWord() {
        val w = QuickAddParser.words
        fun check(word: Word, line: String, what: String = line + word.full) {
            for (n in 1..word.full.length) {
                val typed = line + word.full.take(n)
                for (t in listOf(typed, typed.lowercase(), typed.uppercase())) {
                    val found = QuickAddSuggest.suggest("Clean @$t", t.length + 7, QuickAddParser.parse("Clean @$t", now), emptyList(), now).map { it.insert }
                    if (!t.equals(what, true)) assertTrue("@$t suggests $found", found.any { it.equals("@$what", true) || it.startsWith("@$what ", true) })
                    val read = QuickAddParser.parse("Clean @$t", now)
                    if (word.counts(word.full.take(n))) assertEquals("@$t", QuickAddParser.parse("Clean @$what", now).date to "Clean", read.date to read.title)
                    // "mon" is Monday on the way to "monthly", "every week" a week on the way to "weekday".
                    else if (word !in w.adverbs && w.units.none { it.counts(word.full.take(n)) }) assertTrue("@$t is read as ${read.date}", read.date == null)
                }
            }
        }
        for (x in w.weekdays + w.today + w.tonight + w.tomorrow + w.adverbs) check(x, "")
        for (x in w.weekdays) check(x, "${w.next.full} ")
        for (x in w.weekdays) check(x, "${w.every.full} ")
        for (x in w.weekdays) check(x, "${w.every.full} ${w.other.full} ")
        for (x in w.months) check(x, "24 ")
        for (x in w.units) check(x, "in 4 ")
        for (x in w.units) check(x, "${w.every.full} 4 ")
        check(w.weekday, "${w.every.full} ")
        check(w.weekend, "${w.every.full} ")
    }

    /** Every beginning of every time of day: what is read is the first thing suggested, or a later one that begins so. */
    @Test fun everyBeginningOfEveryTime() {
        for (h in 0..23) for (m in 0..59) for (sign in listOf("h", ":")) {
            val full = "%02d%s%02d".format(h, sign, m)
            for (n in 2..5) {
                val typed = full.take(n)
                val r = QuickAddParser.parse("Clean @sat $typed", now)
                val want = LocalTime.of(h, when (n) { 5 -> m; 4 -> m / 10 * 10; else -> 0 })
                assertEquals(typed, want to "Clean", r.time to r.title)
                val found = s("Clean @sat $typed|")
                assertEquals(typed, want, found.first().time)
                assertEquals("@Saturday ${QuickAddParser.timeWords(want, if (n == 2) "h" else sign)}", found.first().insert)
            }
        }
    }

    /** A new language's list has to pass this. */
    @Test fun theListsAreClear() {
        for (w in listOf(QuickAddWords.English)) {
            val days = w.weekdays + w.today + w.tonight + w.tomorrow + w.adverbs + w.months + w.next + w.every
            for (group in listOf(days, w.units + w.weekday + w.weekend + w.weekdays + w.other)) for (a in group) {
                assertEquals(a.full, Regex.fromLiteral(" ").containsMatchIn(a.full), false)
                for (n in 1..a.full.length) a.full.take(n).let { t -> assertTrue("$t is ${a.full} and something else", !a.counts(t) || group.count { it.counts(t) } == 1) }
            }
        }
    }

    @Test fun priorities() {
        assertEquals(listOf("!", "!!", "!!!"), words("Book flights !|"))
        assertEquals(listOf(9, 5, 1), s("Book flights !!|").map { it.priority })
        assertTrue(words("Wow!|").isEmpty())
        assertEquals("Book flights !!! |", accept("Book flights !|", 2))
        assertEquals("Book !! | flights".replace("| ", "|"), accept("Book !| flights", 1))
    }

    @Test fun onlyTheWordIsReplaced() {
        assertEquals("Buy #errands |milk", accept("Buy #er| milk"))
        assertEquals("Buy #errands |milk", accept("Buy #er|rand milk"))
        assertEquals("Clean @Saturday |18:00 #home", accept("Clean @sa| 18:00 #home"))
        assertEquals("Ask #waiting for |", accept("Ask #waiting f|"))
        assertTrue(words("|").isEmpty())
    }

    @Test fun theGreyText() {
        assertEquals("rands", s("Buy #er|").first().rest)
        assertEquals("turday", s("Clean @Sa|").first().rest)
        assertEquals("", s("Clean @|").first { it.kind == Kind.DATE }.rest)
        assertEquals("", s("Desk #off|").first().rest)
    }

    /** Whatever is chosen, the reader then finds exactly that. */
    @Test fun whatIsChosenIsWhatIsRead() {
        for (line in listOf("Clean @|", "Clean @t|", "Clean @next |", "Clean @every |", "Clean @m|", "Clean @24 |", "Clean @i|", "Clean @every mon and |", "Clean @sat 1|", "Clean @7|", "Clean @t 9|", "Clean #|", "Clean #w|", "Clean !|")) for (x in s(line)) {
            if (x.kind == Kind.PICK_DATE || (x.kind == Kind.DATE && x.date == null)) continue
            val r = QuickAddParser.parse(QuickAddSuggest.accept(line.replace("|", ""), x).text, now, tags)
            assertEquals(x.insert, "Clean", r.title)
            when (x.kind) {
                Kind.DATE -> assertEquals(x.insert, x.date to x.time, r.date to r.time)
                Kind.TAG -> assertEquals(listOf(x.insert.drop(1)), r.tags)
                else -> assertEquals(x.priority, r.priority)
            }
        }
    }
}
