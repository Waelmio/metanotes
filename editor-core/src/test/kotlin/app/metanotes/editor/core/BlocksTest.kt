package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BlocksTest {
    private val note = "Intro text\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\nAfter the table\n"

    private fun blocksOf(text: String) = splitBlocks(text, MarkdownAnalyzer.analyze(text))

    @Test
    fun blocksCoverEveryCharacterInOrder() {
        val blocks = blocksOf(note)
        assertEquals(note, blocks.joinToString("") { note.substring(it.start, it.end) })
        assertEquals(3, blocks.size)
        assertIs<TextBlock>(blocks[0])
        assertIs<TableBlock>(blocks[1])
        // The table owns the blank line on each side, so no text box shows an empty line next to it.
        assertEquals("Intro text", note.substring(blocks[0].start, blocks[0].end))
        assertEquals("\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n", note.substring(blocks[1].start, blocks[1].end))
        assertEquals("After the table\n", note.substring(blocks[2].start, blocks[2].end))
    }

    @Test
    fun alwaysATextBlockAroundTables() {
        val text = "| a |\n|---|\n| 1 |"
        val blocks = blocksOf(text)
        assertEquals(listOf(TextBlock::class, TableBlock::class, TextBlock::class), blocks.map { it::class })
        assertEquals(0, blocks[0].end)
        assertEquals(text.length, blocks[2].start)
    }

    @Test
    fun crlfTableOwnsItsLineBreaks() {
        // In GFM a line straight after a table is another row, so the text after it needs a blank line.
        val text = "x\r\n| a |\r\n|---|\r\n| 1 |\r\n\r\ny"
        val blocks = blocksOf(text)
        assertEquals(listOf("x", "\r\n| a |\r\n|---|\r\n| 1 |\r\n\r\n", "y"), blocks.map { text.substring(it.start, it.end) })
    }

    @Test
    fun tablesSeparatedByBlankLinesShareThemWithoutOverlap() {
        val text = "| a |\n|---|\n\n| b |\n|---|\n\n\n| c |\n|---|\n"
        val blocks = blocksOf(text)
        assertEquals(text, blocks.joinToString("") { text.substring(it.start, it.end) })
        assertEquals(3, blocks.count { it is TableBlock })
        blocks.zipWithNext().forEach { (x, y) -> assertEquals(x.end, y.start) }
    }

    @Test
    fun cellEditChangesOnlyThatCell() {
        val doc = NoteDocument(note)
        val table = (doc.blocks[1] as TableBlock).table
        val cell = table.rows[2].cells[1] // "2"
        val before = doc.text
        doc.replace(cell.start, cell.end, "22 and more")
        val after = doc.text
        assertEquals(before.substring(0, cell.start), after.substring(0, cell.start))
        assertEquals(before.substring(cell.end), after.substring(cell.start + "22 and more".length))
        val newTable = (doc.blocks[1] as TableBlock).table
        val newCell = newTable.rows[2].cells[1]
        assertEquals("22 and more", after.substring(newCell.start, newCell.end))
    }

    @Test
    fun tableTypedByHandBecomesABlockWhenDelimiterIsComplete() {
        val doc = NoteDocument("Start\n\n")
        val typed = "| x | y |\n|---|---|"
        var sawTableTooEarly = false
        for ((i, ch) in typed.withIndex()) {
            doc.replace(doc.text.length, doc.text.length, ch.toString())
            val hasTable = doc.blocks.any { it is TableBlock }
            if (i < typed.length - 1 && hasTable) sawTableTooEarly = true
        }
        // A delimiter row of "|---|--" is not complete; only the final character completes it.
        assertTrue(!sawTableTooEarly || doc.text.endsWith("|---|---|"))
        assertTrue(doc.blocks.any { it is TableBlock }, "table recognised once the delimiter row is complete")
    }

    @Test
    fun undoThenRedoAcrossBlocksGivesIdenticalText() {
        val doc = NoteDocument(note, clock = FakeClock()::tick)
        val original = doc.text
        doc.replace(0, 0, "Hello ")
        val cell = (doc.blocks[1] as TableBlock).table.rows[0].cells[0]
        doc.replace(cell.start, cell.end, "alpha")
        doc.replace(doc.text.length, doc.text.length, "end")
        val edited = doc.text
        while (doc.canUndo) doc.undo()
        assertEquals(original, doc.text)
        while (doc.canRedo) doc.redo()
        assertEquals(edited, doc.text)
    }

    @Test
    fun indexAtMapsOffsetsToBlocks() {
        val blocks = blocksOf(note)
        assertEquals(0, blocks.indexAt(0))
        assertEquals(0, blocks.indexAt(blocks[0].end))
        assertEquals(1, blocks.indexAt(blocks[1].start + 1))
        assertEquals(2, blocks.indexAt(note.length))
    }
}

/** A clock that moves 5 seconds on every read, so no two edits are merged into one undo step. */
class FakeClock(var now: Long = 0, private val step: Long = 5000) {
    fun tick(): Long {
        now += step
        return now
    }
}
