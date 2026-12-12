package app.metanotes.editor.core

/**
 * The note shown as a vertical stack of blocks (tables option 2). Text blocks hold normal text; each
 * top-level table is its own block. Blocks are in file order and together cover every character.
 */
sealed interface Block {
    val start: Int
    val end: Int
}

data class TextBlock(override val start: Int, override val end: Int) : Block

/**
 * A table block owns the line break just before its first line and the one ending its last line (when there
 * are), plus one blank line on each side (when there is one). So the text boxes around a table show no
 * empty line next to it, and text typed in them can never land directly against a table row: Markdown needs
 * a blank line there, or the text would become part of the table.
 */
data class TableBlock(override val start: Int, override val end: Int, val table: TableRange) : Block

/**
 * Cuts the note into blocks. There is always a text block before, between and after tables (possibly empty),
 * so there is always somewhere to type.
 */
fun splitBlocks(text: String, analysis: Analysis): List<Block> {
    val lines = analysis.lineIndex
    val result = ArrayList<Block>()
    var pos = 0
    for (table in analysis.tables) {
        if (!table.topLevel || table.end <= table.start) continue
        val firstLine = lines.lineOf(table.start)
        val lastLine = lines.lineOf(table.end - 1)
        // Take the preceding line break ("\n", "\r\n" or "\r"), and the blank line before it if there is one.
        var startLine = firstLine
        if (startLine > 0 && isBlankLine(text, lines, startLine - 1) && lines.lineStart(startLine - 1) > pos) startLine--
        var blockStart = lines.lineStart(startLine)
        if (blockStart > 0) blockStart -= breakBefore(text, blockStart)
        if (blockStart < pos) blockStart = pos
        // Take the line break ending the last row, and the blank line after it if there is one.
        var endLine = lastLine
        if (endLine + 1 < lines.lineCount && isBlankLine(text, lines, endLine + 1)) endLine++
        val blockEnd = lines.lineEndWithBreak(endLine)
        result.add(TextBlock(pos, blockStart))
        result.add(TableBlock(blockStart, blockEnd, table))
        pos = blockEnd
    }
    result.add(TextBlock(pos, text.length))
    return result
}

private fun breakBefore(text: String, lineStart: Int): Int =
    if (lineStart >= 2 && text[lineStart - 1] == '\n' && text[lineStart - 2] == '\r') 2 else 1

private fun isBlankLine(text: String, lines: LineIndex, line: Int): Boolean {
    for (i in lines.lineStart(line) until lines.lineEnd(line)) if (text[i] != ' ' && text[i] != '\t') return false
    return true
}

/** Index of the block containing [offset]. An offset on a boundary belongs to the text block that ends there. */
fun List<Block>.indexAt(offset: Int): Int {
    for (i in indices) {
        val b = this[i]
        if (offset < b.end) return i
        if (offset == b.end && b is TextBlock) return i
    }
    return lastIndex
}
