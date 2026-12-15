package app.metanotes.tasks

import app.metanotes.tasks.QuickAddSuggest.Kind
import java.time.LocalDate
import java.time.LocalDateTime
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
            listOf("", "@today", "@tonight", "@tomorrow", "@wednesday", "@thursday", "@friday", "@saturday", "@sunday", "@monday", "@next week", "@every"),
            words("Clean @|"),
        )
        assertEquals(Kind.PICK_DATE, s("Clean @|").first().kind)
        assertEquals(listOf("@saturday"), words("Clean @sa|"))
        assertEquals(LocalDate.of(2026, 12, 19), s("Clean @Sa|").single().date)
        assertEquals(listOf("@tomorrow"), words("Clean @tom|"))
        assertEquals(listOf("@tuesday"), words("Clean @tu|")) // tomorrow's name
        assertEquals(listOf("@next week"), words("Clean @ne|"))
        assertEquals(listOf("@next friday"), words("Clean @next f|"))
        assertTrue("@tonight" !in words("Clean @|", now.withHour(19)))
        for (none in listOf("Meet @An|", "bob@s|", "Clean @saturday|", "Clean @sat |", "Clean @7|", "Clean @15|", "Clean @tonight at 7|", "Apples @ |", "Clean saturday|", "Clean @sat and @m|", "Clean| @sat"))
            assertTrue(none, words(none).isEmpty())
    }

    @Test fun repeats() {
        assertEquals(listOf("@every day", "@every week", "@every weekday"), words("Clean @every |").take(3))
        assertEquals(words("Clean @every |"), words("Clean @ev|"))
        assertEquals(listOf("@every friday"), words("Clean @every f|"))
        assertEquals("Clean @every |", accept("Clean @|", words("Clean @|").indexOf("@every")))
        assertTrue(words("Clean @every friday|").isEmpty())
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
        assertEquals("Clean @saturday |18:00 #home", accept("Clean @sa| 18:00 #home"))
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
        for (line in listOf("Clean @|", "Clean @t|", "Clean @next |", "Clean @every |", "Clean #|", "Clean #w|", "Clean !|")) for (x in s(line)) {
            if (x.kind == Kind.PICK_DATE || x.insert == "@every") continue
            val r = QuickAddParser.parse(QuickAddSuggest.accept(line.replace("|", ""), x).text, now, tags)
            assertEquals(x.insert, "Clean", r.title)
            when (x.kind) {
                Kind.DATE -> assertEquals(x.insert, x.date, r.date)
                Kind.TAG -> assertEquals(listOf(x.insert.drop(1)), r.tags)
                else -> assertEquals(x.priority, r.priority)
            }
        }
    }
}
