package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TableEditsTest {
    private val note = "Intro\n\n| Fruit | Colour |\n|---|:---:|\n| Apple | red |\n| Pear `a\\|b` | green<br>light |\n\nAfter\n"

    private fun table(text: String): TableRange = MarkdownAnalyzer.analyze(text).tables.single()

    private fun cells(text: String): List<List<String>> = table(text).rows.filterIndexed { i, _ -> i != 1 }
        .map { r -> r.cells.map { CellText.of(text.substring(it.start, it.end)).display } }

    private fun TextEdit?.on(text: String): String = this!!.applyTo(text)

    // ---- cell text ----

    @Test
    fun cellDisplayShowsLineBreaksAndPipes() {
        val c = CellText.of("green<br>light \\| x<BR />y")
        assertEquals("green\nlight | x\ny", c.display)
        assertEquals(5, c.sourceOffset(5))
        assertEquals(9, c.sourceOffset(6)) // after the <br>
        assertEquals(6, c.displayOffset(9))
    }

    @Test
    fun typingInACellChangesOnlyWhatWasTyped() {
        val c = CellText.of("a<BR/>b")
        assertEquals(TextEdit(7, "", "<br>c"), c.editTo("a\nb\nc"))
        assertEquals(TextEdit(0, "a", "x\\|"), c.editTo("x|\nb"))
        assertEquals(TextEdit(1, "<BR/>", ""), c.editTo("ab"))
        assertNull(c.editTo("a\nb"))
    }

    @Test
    fun escapeTurnsLineBreaksIntoBrAndPipesIntoEscapes() {
        assertEquals("a<br>b<br>c\\|d", CellText.escape("a\r\nb\nc|d"))
    }

    @Test
    fun aBackslashBeforeAPipeEscapesItEvenAfterAnotherBackslash() {
        // commonmark-java: in a table row a backslash only escapes a pipe, so `\\|` is a backslash and an escaped pipe.
        assertEquals(listOf(listOf("a\\|b", "c")), cells("| a\\\\|b | c |\n|---|---|\n").take(1))
        assertEquals(listOf(listOf("a\\b", "c")), cells("| a\\b | c |\n|---|---|\n").take(1))
    }

    @Test
    fun inlineStylesInsideCellsAreFound() {
        val a = MarkdownAnalyzer.analyze("| **b** | `c` |\n|---|---|\n| _i_ | x |\n")
        assertEquals(listOf("**b**"), a.styleTexts(StyleKind.BOLD))
        assertEquals(listOf("`c`"), a.styleTexts(StyleKind.INLINE_CODE))
        assertEquals(listOf("_i_"), a.styleTexts(StyleKind.ITALIC))
        assertTrue("**" in a.markerTexts())
    }

    @Test
    fun typedTextKeepsTheTableShape() {
        val doc = NoteDocument(note)
        val cell = (doc.blocks[1] as TableBlock).table.rows[2].cells[1] // "red"
        val ct = CellText.of(doc.text.substring(cell.start, cell.end))
        val e = ct.editTo("red | dark\nish")!!
        doc.apply(TextEdit(cell.start + e.offset, e.removed, e.inserted))
        assertEquals(listOf("Fruit", "Colour"), cells(doc.text)[0])
        assertEquals(listOf("Apple", "red | dark\nish"), cells(doc.text)[1])
    }

    // ---- rows and columns ----

    @Test
    fun addRowBelowHeaderGoesBelowTheDelimiter() {
        val out = TableEdits.addRow(note, table(note), 0).on(note)
        assertEquals(listOf(listOf("Fruit", "Colour"), listOf("", ""), listOf("Apple", "red")), cells(out).take(3))
        assertTrue(out.startsWith("Intro\n\n| Fruit | Colour |\n|---|:---:|\n|  |  |\n| Apple"))
    }

    @Test
    fun addRowAtTheEndAndWithoutOuterPipes() {
        val t = "a | b\n--|--\n1 | 2"
        val out = TableEdits.addRow(t, table(t), 2).on(t)
        assertEquals("a | b\n--|--\n1 | 2\n|  |  |", out)
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2"), listOf("", "")), cells(out))
    }

    @Test
    fun deleteRowRemovesOnlyThatLine() {
        val out = TableEdits.deleteRow(note, table(note), 2).on(note)
        assertEquals(note.replace("| Apple | red |\n", ""), out)
        assertNull(TableEdits.deleteRow(note, table(note), 0))
        assertNull(TableEdits.deleteRow(note, table(note), 1))
    }

    @Test
    fun addColumnInEveryRowKeepsEverythingElse() {
        val out = TableEdits.addColumn(note, table(note), 0).on(note)
        assertEquals(
            listOf(listOf("Fruit", "", "Colour"), listOf("Apple", "", "red"), listOf("Pear `a|b`", "", "green\nlight")),
            cells(out),
        )
        assertTrue("|---|---|:---:|" in out)
        val last = TableEdits.addColumn(note, table(note), 1).on(note)
        assertEquals(listOf("Fruit", "Colour", ""), cells(last)[0])
    }

    @Test
    fun addColumnWithoutOuterPipes() {
        val t = "a | b\n--|--\n1 | 2\n"
        val out = TableEdits.addColumn(t, table(t), 1).on(t)
        assertEquals(listOf(listOf("a", "b", ""), listOf("1", "2", "")), cells(out))
    }

    @Test
    fun deleteColumnFirstMiddleAndLast() {
        val t = "| a | b | c |\n|---|:-:|--:|\n| 1 | 2 | 3 |\n"
        assertEquals("| b | c |\n|:-:|--:|\n| 2 | 3 |\n", TableEdits.deleteColumn(t, table(t), 0).on(t))
        assertEquals("| a | c |\n|---|--:|\n| 1 | 3 |\n", TableEdits.deleteColumn(t, table(t), 1).on(t))
        assertEquals("| a | b |\n|---|:-:|\n| 1 | 2 |\n", TableEdits.deleteColumn(t, table(t), 2).on(t))
        val bare = "a | b | c\n--|--|--\n1 | 2 | 3\n"
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), cells(TableEdits.deleteColumn(bare, table(bare), 2).on(bare)))
    }

    @Test
    fun aOneColumnTableNeedsOuterPipes() {
        val bare = "a | b\n--|--\n1 | 2\n"
        assertFalse(TableEdits.canDeleteColumn(bare, table(bare)))
        val piped = "| a | b |\n|--|--|\n| 1 | 2 |\n"
        assertEquals("| b |\n|--|\n| 2 |\n", TableEdits.deleteColumn(piped, table(piped), 0).on(piped))
        val one = "| a |\n|--|\n"
        assertFalse(TableEdits.canDeleteColumn(one, table(one)))
    }

    @Test
    fun alignmentsComeFromTheDelimiterRow() {
        val t = "| a | b | c | d |\n|---|:--|:-:|--:|\n"
        assertEquals(listOf(ColumnAlign.NONE, ColumnAlign.LEFT, ColumnAlign.CENTER, ColumnAlign.RIGHT), TableEdits.alignments(t, table(t)))
    }

    @Test
    fun deleteTableKeepsTheTextAroundApart() {
        val blocks = splitBlocks(note, MarkdownAnalyzer.analyze(note))
        assertEquals("Intro\n\nAfter\n", TableEdits.deleteTable(note, blocks, 1).on(note))
        val atEnd = "Intro\n\n| a |\n|---|\n"
        assertEquals("Intro\n", TableEdits.deleteTable(atEnd, splitBlocks(atEnd, MarkdownAnalyzer.analyze(atEnd)), 1).on(atEnd))
        val atStart = "| a |\n|---|\n\nAfter"
        assertEquals("After", TableEdits.deleteTable(atStart, splitBlocks(atStart, MarkdownAnalyzer.analyze(atStart)), 1).on(atStart))
    }

    @Test
    fun everyActionIsOneUndoStepBackToTheOriginal() {
        val doc = NoteDocument(note, clock = FakeClock()::tick)
        fun t() = (doc.blocks[1] as TableBlock).table
        doc.apply(TableEdits.addRow(doc.text, t(), 3), mergeable = false)
        doc.apply(TableEdits.addColumn(doc.text, t(), 1), mergeable = false)
        doc.apply(TableEdits.deleteColumn(doc.text, t(), 0)!!, mergeable = false)
        doc.apply(TableEdits.deleteRow(doc.text, t(), 2)!!, mergeable = false)
        repeat(4) { doc.undo() }
        assertEquals(note, doc.text)
    }
}
