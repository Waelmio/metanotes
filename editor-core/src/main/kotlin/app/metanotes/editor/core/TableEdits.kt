package app.metanotes.editor.core

/**
 * The text of one table cell as the grid shows it, and the way back. A Markdown table cell cannot hold a
 * real line break, so a line break is saved as `<br>`; and a `|` would start a new cell, so it is saved as `\|`.
 * [display] shows those as a line break and a `|`. Everything else is shown as it is.
 */
class CellText private constructor(
    val source: String,
    val display: String,
    /** For each offset in [display] (0..length), the matching offset in [source]. */
    private val dispToSrc: IntArray,
    /** For each offset in [source] (0..length), the matching offset in [display]. */
    private val srcToDisp: IntArray,
) {
    fun sourceOffset(displayOffset: Int): Int = dispToSrc[displayOffset.coerceIn(0, display.length)]

    fun displayOffset(sourceOffset: Int): Int = srcToDisp[sourceOffset.coerceIn(0, source.length)]

    /**
     * The smallest change to the source that turns [display] into [newDisplay], at source offsets relative to the
     * cell. Parts of the cell that did not change keep their exact characters (`<BR/>` stays `<BR/>`).
     */
    fun editTo(newDisplay: String): TextEdit? {
        val d = TextEdit.between(display, newDisplay) ?: return null
        val s = sourceOffset(d.offset)
        val e = sourceOffset(d.offset + d.removed.length)
        return TextEdit(s, source.substring(s, e), escape(d.inserted))
    }

    companion object {
        fun of(source: String): CellText {
            val display = StringBuilder(source.length)
            val d2s = ArrayList<Int>(source.length + 1)
            val s2d = IntArray(source.length + 1)
            var i = 0
            while (i < source.length) {
                val unit = when {
                    source.startsWith("\\|", i) -> 2
                    else -> lineBreakTagLength(source, i)
                }
                if (unit > 0) {
                    d2s.add(i)
                    for (k in 0 until unit) s2d[i + k] = display.length
                    display.append(if (unit == 2 && source[i] == '\\') '|' else '\n')
                    i += unit
                } else {
                    d2s.add(i)
                    s2d[i] = display.length
                    display.append(source[i])
                    i++
                }
            }
            d2s.add(source.length)
            s2d[source.length] = display.length
            return CellText(source, display.toString(), d2s.toIntArray(), s2d)
        }

        /** Text typed into a cell, made safe for the table row: line breaks become `<br>`, `|` becomes `\|`. */
        fun escape(typed: String): String {
            if (typed.none { it == '\n' || it == '\r' || it == '|' }) return typed
            val sb = StringBuilder(typed.length + 8)
            var i = 0
            while (i < typed.length) {
                when (val ch = typed[i]) {
                    '\r' -> {
                        sb.append("<br>")
                        if (i + 1 < typed.length && typed[i + 1] == '\n') i++
                    }
                    '\n' -> sb.append("<br>")
                    '|' -> sb.append("\\|")
                    else -> sb.append(ch)
                }
                i++
            }
            return sb.toString()
        }

        /** Length of a `<br>`, `<br/>` or `<br />` tag (any case) starting at [i], or 0. */
        private fun lineBreakTagLength(s: String, i: Int): Int {
            if (i + 3 >= s.length || s[i] != '<' || !s.regionMatches(i + 1, "br", 0, 2, ignoreCase = true)) return 0
            var j = i + 3
            while (j < s.length && s[j] == ' ') j++
            if (j < s.length && s[j] == '/') j++
            return if (j < s.length && s[j] == '>') j + 1 - i else 0
        }
    }
}

enum class ColumnAlign { LEFT, CENTER, RIGHT, NONE }

/**
 * Structural table edits for the grid's Row / Column / Delete actions. Each returns the smallest change to the
 * note's text, or null when the action does not apply. Only the pipes and cells involved change; every other
 * character of the table (spacing, alignment colons, escaped pipes) is kept.
 *
 * Row numbers are indices into [TableRange.rows]: 0 is the header, 1 the `|---|` line, 2 and on the body.
 */
object TableEdits {
    /** Number of columns, from the header row. */
    fun columnCount(table: TableRange): Int = table.rows.firstOrNull()?.cells?.size ?: 0

    fun alignments(text: String, table: TableRange): List<ColumnAlign> {
        val delimiter = table.rows.getOrNull(1) ?: return emptyList()
        return List(columnCount(table)) { col ->
            val cell = delimiter.cells.getOrNull(col) ?: return@List ColumnAlign.NONE
            val t = text.substring(cell.start, cell.end)
            val left = t.startsWith(':')
            val right = t.endsWith(':')
            when {
                left && right -> ColumnAlign.CENTER
                right -> ColumnAlign.RIGHT
                left -> ColumnAlign.LEFT
                else -> ColumnAlign.NONE
            }
        }
    }

    /** Adds an empty row below [row] (below the `|---|` line when [row] is the header). */
    fun addRow(text: String, table: TableRange, row: Int): TextEdit {
        val after = table.rows[row.coerceAtLeast(1)]
        // Always with outer pipes, even in a table written without them (Markdown allows mixing): an empty first
        // or last cell can't be written otherwise.
        val newRow = "|" + "  |".repeat(columnCount(table))
        return TextEdit(after.end, "", lineBreakAfter(text, table.rows[0]) + newRow)
    }

    /** Removes body row [row] with the line break before it. The header and the `|---|` line cannot be removed. */
    fun deleteRow(text: String, table: TableRange, row: Int): TextEdit? {
        if (row < 2 || row >= table.rows.size) return null
        val start = table.rows[row - 1].end
        val end = table.rows[row].end
        return TextEdit(start, text.substring(start, end), "")
    }

    /** Adds an empty column to the right of [col], in every row that has that column. */
    fun addColumn(text: String, table: TableRange, col: Int): TextEdit {
        val inserts = ArrayList<Pair<Int, String>>()
        table.rows.forEachIndexed { index, row ->
            val cell = row.cells.getOrNull(col) ?: return@forEachIndexed
            val content = if (index == 1) "---" else "  "
            val pipe = pipeAfter(text, cell.end, row.end)
            if (pipe >= 0) inserts.add(pipe + 1 to "$content|") else inserts.add(row.end to "|$content|")
        }
        return combine(text, table, inserts, emptyList())
    }

    /**
     * Removes column [col] from every row that has it. Not offered when only one column would be left in a table
     * without outer pipes, because a one-column table needs them.
     */
    fun deleteColumn(text: String, table: TableRange, col: Int): TextEdit? {
        if (!canDeleteColumn(text, table)) return null
        val removals = ArrayList<IntRange>()
        for (row in table.rows) {
            val cell = row.cells.getOrNull(col) ?: continue
            val before = pipeBefore(text, cell.start, row.start)
            val after = pipeAfter(text, cell.end, row.end)
            when {
                after >= 0 -> removals.add((if (before >= 0) before + 1 else row.start) until after + 1)
                before >= 0 -> removals.add(before until row.end)
                else -> continue
            }
        }
        return combine(text, table, emptyList(), removals)
    }

    fun canDeleteColumn(text: String, table: TableRange): Boolean {
        val n = columnCount(table)
        if (n <= 1) return false
        if (n > 2) return true
        return table.rows.all { r ->
            val line = text.substring(r.start, r.end).trim()
            line.startsWith('|') && line.endsWith('|') && !line.endsWith("\\|")
        }
    }

    /**
     * Removes a whole table block. The blank lines it owns go with it; the text before and after stays apart
     * (one blank line between them) and the note keeps its final line break.
     */
    fun deleteTable(text: String, blocks: List<Block>, index: Int): TextEdit? {
        val block = blocks.getOrNull(index) as? TableBlock ?: return null
        val before = blocks.getOrNull(index - 1)?.let { it.end > it.start } ?: false
        val after = blocks.getOrNull(index + 1)?.let { it.end > it.start } ?: false
        val lb = lineBreakAfter(text, block.table.rows[0])
        val replacement = when {
            before && after -> lb + lb
            before && block.end == text.length && endsWithBreak(text, block.end) -> lb
            else -> ""
        }
        return TextEdit(block.start, text.substring(block.start, block.end), replacement)
    }

    // ---- helpers ----

    private fun endsWithBreak(text: String, end: Int) = end > 0 && (text[end - 1] == '\n' || text[end - 1] == '\r')

    /** The line break used after [row] ("\r\n", "\r" or "\n"), "\n" if the row is the last line. */
    private fun lineBreakAfter(text: String, row: TableRowRange): String = when {
        text.startsWith("\r\n", row.end) -> "\r\n"
        text.startsWith("\r", row.end) -> "\r"
        else -> "\n"
    }

    /** The first unescaped `|` at or after [from] (skipping blanks), before [limit]; -1 if the next character is not one. */
    private fun pipeAfter(text: String, from: Int, limit: Int): Int {
        var i = from
        while (i < limit && (text[i] == ' ' || text[i] == '\t')) i++
        return if (i < limit && text[i] == '|') i else -1
    }

    /** The `|` just before [from] (skipping blanks), at or after [limit]; -1 if there is none. */
    private fun pipeBefore(text: String, from: Int, limit: Int): Int {
        var i = from - 1
        while (i >= limit && (text[i] == ' ' || text[i] == '\t')) i--
        return if (i >= limit && text[i] == '|' && !(i > limit && text[i - 1] == '\\')) i else -1
    }

    /** Applies insertions and removals inside the table and returns them as one edit (one undo step). */
    private fun combine(text: String, table: TableRange, inserts: List<Pair<Int, String>>, removals: List<IntRange>): TextEdit {
        val start = table.rows.first().start
        val end = table.rows.last().end
        val sb = StringBuilder()
        var pos = start
        val events = (inserts.map { Triple(it.first, it.first, it.second) } + removals.map { Triple(it.first, it.last + 1, "") })
            .sortedBy { it.first }
        for ((s, e, ins) in events) {
            sb.append(text, pos, s)
            sb.append(ins)
            pos = e
        }
        sb.append(text, pos, end)
        val edit = TextEdit.between(text.substring(start, end), sb.toString())
            ?: return TextEdit(start, "", "")
        return edit.copy(offset = start + edit.offset)
    }
}
