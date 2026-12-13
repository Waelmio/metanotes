package app.metanotes.ui.conflict

import app.metanotes.editor.core.LineDiff
import app.metanotes.ui.conflict.ConflictRow.Line
import app.metanotes.ui.conflict.ConflictRow.Skipped
import org.junit.Assert.assertEquals
import org.junit.Test

class ConflictLinesTest {
    private val server = "Weekly groceries\n\nFor Saturday.\n- [ ] Oat milk\n- [ ] Eggs (6)\n- [x] Rice"
    private val phone = "Weekly groceries\n\nFor Saturday.\n- [ ] Oat milk\n- [ ] Coffee beans\n- [x] Rice\n- [ ] Basil"

    @Test
    fun changedLinesWithOneLineAround() {
        val parts = LineDiff.compare(server, phone)
        assertEquals(
            listOf(Skipped(3), Line("☐ Oat milk", false), Line("☐ Coffee beans", true), Line("☑ Rice", false), Line("☐ Basil", true)),
            ConflictLines.rows(parts, first = false, whole = false),
        )
        assertEquals(
            listOf(Skipped(3), Line("☐ Oat milk", false), Line("☐ Eggs (6)", true), Line("☑ Rice", false)),
            ConflictLines.rows(parts, first = true, whole = false),
        )
    }

    @Test
    fun wholeNoteShowsEveryLine() {
        val rows = ConflictLines.rows(LineDiff.compare(server, phone), first = false, whole = true)
        assertEquals(7, rows.size)
        assertEquals(Line("Weekly groceries", false), rows.first())
    }

    @Test
    fun sameTextShowsEverything() {
        assertEquals(listOf(Line("a", false), Line("b", false)), ConflictLines.rows(LineDiff.compare("a\nb", "a\nb"), first = true, whole = false))
    }

    @Test
    fun shortRunsBetweenChangesAreNotHidden() {
        val rows = ConflictLines.rows(LineDiff.compare("x\na\nb\ny", "X\na\nb\nY"), first = true, whole = false)
        assertEquals(listOf(Line("x", true), Line("a", false), Line("b", false), Line("y", true)), rows)
    }

    @Test
    fun aFinalLineBreakGivesNoEmptyRow() {
        val rows = ConflictLines.rows(LineDiff.compare("a\nb\n", "a\nc\n"), first = false, whole = false)
        assertEquals(listOf(Line("a", false), Line("c", true)), rows)
    }

    @Test
    fun linesAsShown() {
        assertEquals("☐ milk", ConflictLines.shown("- [ ] milk\r"))
        assertEquals("  ☑ done", ConflictLines.shown("  * [X] done"))
        assertEquals("• item", ConflictLines.shown("+ item"))
        assertEquals("# Heading **bold**", ConflictLines.shown("# Heading **bold**"))
    }
}
