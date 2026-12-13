package app.metanotes.editor.core

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.SourceSpan
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/**
 * Parses a note with commonmark-java and returns style, marker, checkbox and table ranges as source offsets.
 * It only reads the text; it never changes it.
 *
 * [update] re-analyses only the top-level blocks around an edit and keeps the rest of the previous analysis,
 * so the work per keystroke depends on the size of the edit, not of the note. It falls back to a full
 * analysis whenever a partial one could differ (see [update]).
 */
object MarkdownAnalyzer {
    private val parser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
            ),
        )
        .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
        .build()

    fun analyze(text: String): Analysis {
        val t0 = System.nanoTime()
        val lines = LineIndex(text)
        val walker = Walker(text, lines, base = 0)
        walker.walkDocument(parser.parse(text))
        return Analysis(
            text = text,
            styles = walker.styles,
            markers = walker.markers,
            checkboxes = walker.checkboxes,
            tables = walker.tables,
            fences = walker.fences,
            indents = walker.indents,
            lineIndex = lines,
            durationNanos = System.nanoTime() - t0,
            topBlocks = walker.topBlocks,
            hasLinkDefinitions = walker.hasLinkDefinitions,
            breaks = walker.breaks,
            images = walker.images,
        )
    }

    /**
     * The analysis of [newText], which is [previous]'s text with [edit] applied. Only the top-level blocks the
     * edit touches, plus one neighbour on each side, are parsed again. A full analysis is done instead when:
     * the note has link reference definitions (they apply note-wide), the re-parsed part contains `]:`, the
     * re-parsed part ends inside an unclosed code fence or an HTML block (which can run on past it), or the
     * part is more than half the note anyway.
     */
    fun update(previous: Analysis, edit: TextEdit, newText: String): Analysis {
        val t0 = System.nanoTime()
        val tb = previous.topBlocks
        if (previous.hasLinkDefinitions || tb.size < 3) return analyze(newText)
        val oldText = previous.text
        val oldLines = previous.lineIndex
        val e0 = edit.offset
        val e1 = edit.offset + edit.removed.length

        // Top-level blocks touched by the edit, plus one neighbour on each side.
        var first = tb.indexOfFirst { it.end >= e0 }
        if (first == -1) first = tb.lastIndex
        var last = tb.indexOfLast { it.start <= e1 }
        if (last == -1) last = 0
        var lo = (minOf(first, last) - 1).coerceAtLeast(0)
        var hi = (maxOf(first, last) + 1).coerceAtMost(tb.lastIndex)

        // A block parsed on its own can come out differently than in place: a table takes its header row from
        // the paragraph above, and the edited block can merge into the next one and change how that continues.
        // So the part must start at the note start or after a blank line, and end at a safe boundary
        // (endsAtSafeBoundary); it is extended one block at a time until it does.
        var steps = 0
        while (lo > 0 && !followsBlankLine(oldText, oldLines.lineStart(oldLines.lineOf(tb[lo].start)))) {
            if (++steps > 8) return analyze(newText)
            lo--
        }
        val oldStart = minOf(
            if (lo == 0) 0 else oldLines.lineStart(oldLines.lineOf(tb[lo].start)),
            oldLines.lineStart(oldLines.lineOf(e0)),
        )
        val delta = edit.inserted.length - edit.removed.length
        val newStart = oldStart
        var oldEnd: Int
        var newEnd: Int
        var document: Node
        var attempts = 0
        while (true) {
            oldEnd = maxOf(
                if (hi == tb.lastIndex) oldText.length else oldLines.lineEndWithBreak(oldLines.lineOf(maxOf(tb[hi].end - 1, tb[hi].start))),
                oldLines.lineEndWithBreak(oldLines.lineOf(e1)),
            )
            newEnd = oldEnd + delta
            if (newEnd - newStart > newText.length / 2) return analyze(newText)
            val fragment = newText.substring(newStart, newEnd)
            if (fragment.contains("]:")) return analyze(newText)
            document = parser.parse(fragment)
            val lastTop = document.lastChild
            if (lastTop is HtmlBlock || (lastTop is FencedCodeBlock && lastTop.closingFenceLength == null)) {
                return analyze(newText)
            }
            if (endsAtSafeBoundary(newText, newStart, newEnd, lastTop)) break
            if (hi == tb.lastIndex || ++attempts > 8) return analyze(newText)
            hi++
        }
        val newLines = LineIndex(newText)
        val walker = Walker(newText, newLines, base = newStart)
        walker.walkDocument(document)
        if (walker.hasLinkDefinitions) return analyze(newText)

        val lineDelta = newLines.lineCount - oldLines.lineCount
        // Everything ending before the re-parsed part is kept as is; everything after it is shifted.
        fun after(start: Int) = start >= oldEnd

        val styles = ArrayList<StyleRange>(previous.styles.size + 16)
        for (r in previous.styles) if (r.end <= oldStart) styles.add(r)
        styles.addAll(walker.styles)
        for (r in previous.styles) if (after(r.start)) styles.add(StyleRange(r.start + delta, r.end + delta, r.kind))

        val markers = ArrayList<MarkerRange>(previous.markers.size + 16)
        for (m in previous.markers) if (m.end <= oldStart) markers.add(m)
        markers.addAll(walker.markers)
        for (m in previous.markers) if (after(m.start)) markers.add(MarkerRange(m.start + delta, m.end + delta, m.line + lineDelta))

        val checkboxes = ArrayList<CheckboxRange>(previous.checkboxes.size + 4)
        for (c in previous.checkboxes) if (c.end <= oldStart) checkboxes.add(c)
        checkboxes.addAll(walker.checkboxes)
        for (c in previous.checkboxes) {
            if (after(c.start)) checkboxes.add(CheckboxRange(c.start + delta, c.end + delta, c.checked, c.toggleOffset + delta, c.line + lineDelta))
        }

        val tables = ArrayList<TableRange>(previous.tables.size + 1)
        for (t in previous.tables) if (t.end <= oldStart) tables.add(t)
        tables.addAll(walker.tables)
        for (t in previous.tables) if (after(t.start)) tables.add(t.shifted(delta))

        val fences = ArrayList<CodeFenceRange>(previous.fences.size + 2)
        for (f in previous.fences) if (f.end <= oldStart) fences.add(f)
        fences.addAll(walker.fences)
        for (f in previous.fences) if (after(f.start)) fences.add(f.copy(start = f.start + delta, end = f.end + delta, line = f.line + lineDelta))

        val indents = ArrayList<IndentRange>(previous.indents.size + 2)
        for (r in previous.indents) if (r.end <= oldStart) indents.add(r)
        indents.addAll(walker.indents)
        for (r in previous.indents) if (after(r.start)) indents.add(r.copy(start = r.start + delta, end = r.end + delta, line = r.line + lineDelta))

        val breaks = ArrayList<BreakRange>(previous.breaks.size + 1)
        for (b in previous.breaks) if (b.end <= oldStart) breaks.add(b)
        breaks.addAll(walker.breaks)
        for (b in previous.breaks) if (after(b.start)) breaks.add(b.copy(start = b.start + delta, end = b.end + delta, line = b.line + lineDelta))

        val images = ArrayList<ImageRange>(previous.images.size + 1)
        for (b in previous.images) if (b.end <= oldStart) images.add(b)
        images.addAll(walker.images)
        for (b in previous.images) if (after(b.start)) images.add(b.copy(start = b.start + delta, end = b.end + delta, line = b.line + lineDelta))

        val tops = ArrayList<TopBlock>(tb.size + 4)
        for (b in tb) if (b.end <= oldStart) tops.add(b)
        tops.addAll(walker.topBlocks)
        for (b in tb) if (after(b.start)) tops.add(TopBlock(b.start + delta, b.end + delta))

        return Analysis(
            text = newText,
            styles = styles,
            markers = markers,
            checkboxes = checkboxes,
            tables = tables,
            fences = fences,
            indents = indents,
            lineIndex = newLines,
            durationNanos = System.nanoTime() - t0,
            topBlocks = tops,
            hasLinkDefinitions = false,
            changedStart = newStart,
            changedEnd = newEnd,
            breaks = breaks,
            images = images,
        )
    }

    /**
     * True if nothing after [end] can continue what the part [start, end) ends with: the end of the note; a
     * heading, a `---` break or a closed code fence (single, finished blocks); or a blank last line followed by a
     * line that is not indented, unless the part ends with a list (a list item after a blank line can join it).
     */
    private fun endsAtSafeBoundary(text: String, start: Int, end: Int, lastTop: Node?): Boolean {
        if (end >= text.length) return true
        if (lastTop is Heading || lastTop is ThematicBreak || lastTop is FencedCodeBlock) return true
        if (lastTop is ListBlock) return false
        var p = end - 1
        if (p >= start && text[p] == '\n') p--
        if (p >= start && text[p] == '\r') p--
        while (p >= start && (text[p] == ' ' || text[p] == '\t')) p--
        val lastLineBlank = p < start || text[p] == '\n' || text[p] == '\r'
        if (!lastLineBlank) return false
        val next = text[end]
        return next != ' ' && next != '\t'
    }

    /** True if the line before the line starting at [lineStart] is blank (empty or only spaces and tabs). */
    private fun followsBlankLine(text: String, lineStart: Int): Boolean {
        if (lineStart == 0) return true
        var p = lineStart - 1
        if (p >= 0 && text[p] == '\n') p--
        if (p >= 0 && text[p] == '\r') p--
        while (p >= 0 && (text[p] == ' ' || text[p] == '\t')) p--
        return p < 0 || text[p] == '\n' || text[p] == '\r'
    }

    private fun TableRange.shifted(d: Int) = TableRange(
        start + d,
        end + d,
        rows.map { r -> TableRowRange(r.start + d, r.end + d, r.cells.map { TableCellRange(it.start + d, it.end + d) }, r.isDelimiter) },
        topLevel,
    )

    /** Walks a parsed document. [base] is added to every source position (non-zero when parsing a part of the note). */
    private class Walker(private val text: String, private val lines: LineIndex, private val base: Int) {
        val styles = ArrayList<StyleRange>()
        val markers = ArrayList<MarkerRange>()
        val checkboxes = ArrayList<CheckboxRange>()
        val tables = ArrayList<TableRange>()
        val fences = ArrayList<CodeFenceRange>()
        val indents = ArrayList<IndentRange>()
        val breaks = ArrayList<BreakRange>()
        val images = ArrayList<ImageRange>()
        val topBlocks = ArrayList<TopBlock>()
        var hasLinkDefinitions = false

        private fun startOf(span: SourceSpan) = base + span.inputIndex

        private fun endOf(span: SourceSpan) = base + span.inputIndex + span.length

        fun walkDocument(document: Node) {
            var child = document.firstChild
            while (child != null) {
                val spans = child.sourceSpans
                if (spans.isNotEmpty()) topBlocks.add(TopBlock(startOf(spans.first()), endOf(spans.last())))
                visit(child)
                child = child.next
            }
        }

        fun walkChildren(node: Node) {
            var child = node.firstChild
            while (child != null) {
                visit(child)
                child = child.next
            }
        }

        private fun visit(node: Node) {
            val spans = node.sourceSpans
            if (spans.isEmpty()) {
                walkChildren(node)
                return
            }
            val s = startOf(spans.first())
            val e = endOf(spans.last())
            when (node) {
                is Heading -> {
                    heading(node, spans, s, e)
                    walkChildren(node)
                }
                is Emphasis -> {
                    delimited(s, e, node.openingDelimiter.length, StyleKind.ITALIC)
                    walkChildren(node)
                }
                is StrongEmphasis -> {
                    delimited(s, e, node.openingDelimiter.length, StyleKind.BOLD)
                    walkChildren(node)
                }
                is Strikethrough -> {
                    delimited(s, e, node.openingDelimiter.length, StyleKind.STRIKETHROUGH)
                    walkChildren(node)
                }
                is Code -> code(s, e)
                is Link -> {
                    link(node, s, e, "[")
                    walkChildren(node)
                }
                is Image -> {
                    link(node, s, e, "![")
                    walkChildren(node)
                    aloneOnLine(s, e)?.let { line -> images.add(ImageRange(s, e, line, node.destination)) }
                }
                is BlockQuote -> {
                    quote(spans, s, e)
                    walkChildren(node)
                }
                is ListItem -> {
                    listItem(node, s, e)
                    walkChildren(node)
                }
                is FencedCodeBlock -> {
                    style(s, e, StyleKind.CODE_BLOCK)
                    val language = node.info?.trim()?.substringBefore(' ')?.substringBefore('\t').orEmpty()
                    fence(spans.first(), language)
                    if (node.closingFenceLength != null && spans.size > 1) fence(spans.last(), "")
                }
                is IndentedCodeBlock -> style(s, e, StyleKind.CODE_BLOCK)
                is ThematicBreak -> {
                    style(s, e, StyleKind.SYNTAX)
                    // Trailing blanks belong to the divider too; the line break never does.
                    if (e > s) breaks.add(BreakRange(s, lines.lineEnd(lines.lineOf(s)), lines.lineOf(s)))
                }
                is TableBlock -> {
                    table(node, spans, s, e)
                    walkChildren(node) // bold, code, links... inside cells
                }
                is TaskListItemMarker -> Unit // handled by its list item
                is LinkReferenceDefinition -> hasLinkDefinitions = true
                else -> walkChildren(node)
            }
        }

        // ---- helpers ----

        /** The line of [s, e) if nothing but blanks shares it (and it is on one line); else null. */
        private fun aloneOnLine(s: Int, e: Int): Int? {
            if (e <= s || !text.startsWith("![", s) || text[e - 1] != ')') return null
            val line = lines.lineOf(s)
            if (lines.lineOf(e - 1) != line) return null
            val ls = lines.lineStart(line)
            val le = lines.lineEnd(line)
            for (i in ls until s) if (text[i] != ' ' && text[i] != '\t') return null
            for (i in e until le) if (text[i] != ' ' && text[i] != '\t') return null
            return line
        }

        private fun style(start: Int, end: Int, kind: StyleKind) {
            if (end > start) styles.add(StyleRange(start, end, kind))
        }

        private fun style(span: SourceSpan, kind: StyleKind) = style(startOf(span), endOf(span), kind)

        /** Adds a hidden-marker range, split at line breaks so no marker ever contains one. */
        /** A fence line: its characters are a marker, and the whole line (with its line break) a [CodeFenceRange]. */
        private fun fence(span: SourceSpan, language: String) {
            val line = lines.lineOf(startOf(span))
            val lineStart = lines.lineStart(line)
            val contentEnd = lines.lineEnd(line)
            marker(lineStart, contentEnd)
            fences.add(CodeFenceRange(lineStart, lines.lineEndWithBreak(line), line, language))
        }

        private fun marker(start: Int, end: Int) {
            var a = start
            var i = start
            while (i < end) {
                val c = text[i]
                if (c == '\n' || c == '\r') {
                    if (i > a) markers.add(MarkerRange(a, i, lines.lineOf(a)))
                    a = i + 1
                }
                i++
            }
            if (end > a) markers.add(MarkerRange(a, end, lines.lineOf(a)))
        }

        private fun isBlank(c: Char) = c == ' ' || c == '\t'

        // ---- node kinds ----

        private fun heading(node: Heading, spans: List<SourceSpan>, s: Int, e: Int) {
            val kind = StyleKind.heading(node.level)
            var i = s
            while (i < e && text[i] == ' ') i++
            if (i < e && text[i] == '#') {
                // ATX heading: "## Title ##"
                var j = i
                while (j < e && text[j] == '#') j++
                var k = j
                while (k < e && isBlank(text[k])) k++
                marker(i, k)
                // Optional closing sequence: blanks, then #s, then optional blanks, at the end of the line.
                var t = e
                while (t > k && isBlank(text[t - 1])) t--
                var h = t
                while (h > k && text[h - 1] == '#') h--
                if (h < t && (h == k || isBlank(text[h - 1]))) {
                    var w = h
                    while (w > k && isBlank(text[w - 1])) w--
                    marker(w, e)
                }
                style(s, e, kind)
            } else {
                // Setext heading: content lines, then an underline line of = or -.
                for (span in spans.dropLast(1)) style(span, kind)
                if (spans.size > 1) style(spans.last(), StyleKind.SYNTAX)
            }
        }

        private fun delimited(s: Int, e: Int, length: Int, kind: StyleKind) {
            if (length <= 0 || e - s < 2 * length) return
            marker(s, s + length)
            marker(e - length, e)
            style(s, e, kind)
        }

        private fun code(s: Int, e: Int) {
            var n = 0
            while (s + n < e && text[s + n] == '`') n++
            if (n > 0 && e - s >= 2 * n) {
                marker(s, s + n)
                marker(e - n, e)
            }
            style(s, e, StyleKind.INLINE_CODE)
        }

        private fun link(node: Node, s: Int, e: Int, opener: String) {
            if (text[s] == '<' && e - s >= 2) {
                // Autolink: <https://example.com>
                marker(s, s + 1)
                marker(e - 1, e)
                style(s + 1, e - 1, StyleKind.LINK)
                return
            }
            if (!text.startsWith(opener, s)) {
                style(s, e, StyleKind.LINK)
                return
            }
            val textStart = s + opener.length
            val lastSpans = node.lastChild?.sourceSpans.orEmpty()
            val textEnd = if (lastSpans.isNotEmpty()) endOf(lastSpans.last()) else textStart
            var close = textEnd
            while (close < e && text[close] != ']') close++
            marker(s, textStart)
            style(textStart, close, StyleKind.LINK)
            marker(close, e)
        }

        private fun quote(spans: List<SourceSpan>, s: Int, e: Int) {
            style(s, e, StyleKind.QUOTE)
            for (span in spans) {
                var i = startOf(span)
                val limit = endOf(span)
                var spaces = 0
                while (i < limit && text[i] == ' ' && spaces < 3) {
                    i++
                    spaces++
                }
                if (i < limit && text[i] == '>') {
                    var j = i + 1
                    if (j < limit && isBlank(text[j])) j++
                    marker(i, j)
                }
            }
        }

        private fun listItem(node: ListItem, s: Int, e: Int) {
            var i = s
            while (i < e && text[i] == ' ') i++
            val markerStart = i
            if (i < e && (text[i] == '-' || text[i] == '*' || text[i] == '+')) {
                i++
            } else {
                while (i < e && text[i].isDigit()) i++
                if (i < e && (text[i] == '.' || text[i] == ')')) i++
            }
            val markerEnd = i
            // A nested item: note the spaces or tabs just before its marker, so editors can widen them.
            var depth = 0
            var p = node.parent
            while (p != null) {
                if (p is ListItem) depth++
                p = p.parent
            }
            if (depth > 0) {
                var k = markerStart
                while (k > 0 && (text[k - 1] == ' ' || text[k - 1] == '\t')) k--
                if (k < markerStart) indents.add(IndentRange(k, markerStart, depth, lines.lineOf(markerStart)))
            }
            val isTask = node.firstChild is TaskListItemMarker || node.firstChild?.firstChild is TaskListItemMarker
            var added = false
            if (isTask) {
                var j = markerEnd
                while (j < e && isBlank(text[j])) j++
                if (j + 2 < text.length && text[j] == '[' && text[j + 2] == ']') {
                    val toggle = j + 1
                    var end = j + 3
                    if (end < text.length && isBlank(text[end])) end++
                    val checked = text[toggle] == 'x' || text[toggle] == 'X'
                    checkboxes.add(CheckboxRange(markerStart, end, checked, toggle, lines.lineOf(markerStart)))
                    added = true
                }
            }
            if (!added) style(markerStart, markerEnd, StyleKind.LIST_MARKER)
            style(s, e, StyleKind.LIST_ITEM)
        }

        private fun table(node: TableBlock, spans: List<SourceSpan>, s: Int, e: Int) {
            val rows = spans.mapIndexed { index, span ->
                val a = startOf(span)
                val b = endOf(span)
                TableRowRange(a, b, splitCells(a, b), isDelimiter = index == 1)
            }
            tables.add(TableRange(s, e, rows, topLevel = node.parent?.parent == null))
        }

        /**
         * Splits one table line into cell content ranges (trimmed). Escaped pipes (`\|`) do not split. As in
         * commonmark-java (and GFM), a backslash in a table row only escapes a pipe: in `\\|` the pipe is escaped.
         */
        private fun splitCells(a: Int, b: Int): List<TableCellRange> {
            var i = a
            while (i < b && isBlank(text[i])) i++
            if (i < b && text[i] == '|') i++
            val cells = ArrayList<TableCellRange>()
            var cellStart = i
            while (i < b) {
                val c = text[i]
                if (c == '\\' && i + 1 < b && text[i + 1] == '|') {
                    i += 2
                    continue
                }
                if (c == '|') {
                    cells.add(trimmed(cellStart, i))
                    cellStart = i + 1
                }
                i++
            }
            val tail = trimmed(cellStart, b)
            if (tail.end > tail.start || cells.isEmpty()) cells.add(tail)
            return cells
        }

        private fun trimmed(start: Int, end: Int): TableCellRange {
            var a = start
            var b = end
            while (a < b && isBlank(text[a])) a++
            while (b > a && isBlank(text[b - 1])) b--
            if (a == b) {
                // Empty cell: put the insertion point after one leading space, if there is one.
                val p = if (start < end && isBlank(text[start])) start + 1 else start
                return TableCellRange(p, p)
            }
            return TableCellRange(a, b)
        }
    }
}
