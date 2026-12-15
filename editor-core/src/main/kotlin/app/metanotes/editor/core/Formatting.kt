package app.metanotes.editor.core

import java.util.EnumSet

/** The formatting bar's and panel's buttons. Each one is a small change to the note's raw text. */
enum class FormatCommand {
    BOLD, ITALIC, STRIKETHROUGH, CODE, LINK,

    /** The bar's Heading button: no heading → H1 → H2 → H3 → no heading. */
    HEADING,
    HEADING1, HEADING2, HEADING3,
    BULLET_LIST, NUMBERED_LIST, CHECKLIST, QUOTE,
    INDENT, OUTDENT,
    DIVIDER, TABLE;

    /** Works inside a table cell (the others change whole lines, which would break the table). */
    val worksInTableCell: Boolean get() = this == BOLD || this == ITALIC || this == STRIKETHROUGH || this == CODE || this == LINK
}

/** What a command does: one change to the text (one undo step) and where the selection goes afterwards. */
data class FormatResult(val edit: TextEdit, val selectionStart: Int, val selectionEnd: Int)

/**
 * The formatting commands. Each takes the note's analysis and the selection ([start] to [end], equal for a plain
 * cursor; offsets in the raw text) and returns the smallest change that does the job, or null when the command
 * does not apply there. Only the Markdown symbols involved are added, removed or swapped; every other character
 * is kept, so undoing the change gives back the identical text.
 *
 * - Bold, italic, strikethrough, code: on a selection, the symbols go around it (or come off when it is already
 *   inside that style). On a plain cursor inside a word, the word is used; inside a styled range, the style is
 *   removed; elsewhere an empty pair is put in with the cursor between. Several lines: each line separately.
 * - Link: `[text]()` with the cursor in the brackets for the address; a selected address becomes `[](address)`;
 *   inside a link, the link is removed and its text kept.
 * - Headings, lists, checklist, quote: line by line. If every line already has it, it comes off; otherwise it is
 *   added where missing (a bullet becomes a numbered item or a checklist item by swapping its symbols).
 * - Indent / Outdent: list items only, with their sub-items.
 * - Divider and Table: a new block after the cursor's line, with the blank lines Markdown needs around it.
 */
object Formatting {
    fun apply(analysis: Analysis, command: FormatCommand, start: Int, end: Int): FormatResult? {
        val s = minOf(start, end).coerceIn(0, analysis.text.length)
        val e = maxOf(start, end).coerceIn(0, analysis.text.length)
        if (!command.worksInTableCell && (inTable(analysis, s) || inTable(analysis, e))) return null
        return when (command) {
            FormatCommand.BOLD, FormatCommand.ITALIC, FormatCommand.STRIKETHROUGH, FormatCommand.CODE ->
                inline(analysis, command, s, e)
            FormatCommand.LINK -> link(analysis, s, e)
            FormatCommand.HEADING -> heading(analysis, s, e, 0)
            FormatCommand.HEADING1 -> heading(analysis, s, e, 1)
            FormatCommand.HEADING2 -> heading(analysis, s, e, 2)
            FormatCommand.HEADING3 -> heading(analysis, s, e, 3)
            FormatCommand.BULLET_LIST -> list(analysis, s, e, LineKind.BULLET)
            FormatCommand.NUMBERED_LIST -> list(analysis, s, e, LineKind.NUMBERED)
            FormatCommand.CHECKLIST -> list(analysis, s, e, LineKind.TASK)
            FormatCommand.QUOTE -> quote(analysis, s, e)
            FormatCommand.INDENT -> indent(analysis, s, e, out = false)
            FormatCommand.OUTDENT -> indent(analysis, s, e, out = true)
            FormatCommand.DIVIDER -> insertBlock(analysis, s, e, table = false)
            FormatCommand.TABLE -> insertBlock(analysis, s, e, table = true)
        }
    }

    /**
     * Puts a picture, `![](target)`, on a line of its own with an empty line (or the note's start or end) above and
     * below it, so it is a paragraph of its own and other Markdown apps show it apart from the text around it. It
     * goes on the cursor's line if that line is empty, else after it; existing empty lines are used, not doubled.
     * The cursor ends on the empty line after the picture. Null inside a table.
     */
    fun insertImage(analysis: Analysis, start: Int, end: Int, target: String): FormatResult? {
        val s = minOf(start, end).coerceIn(0, analysis.text.length)
        val e = maxOf(start, end).coerceIn(0, analysis.text.length)
        if (inTable(analysis, s) || inTable(analysis, e)) return null
        val t = analysis.text
        val lines = analysis.lineIndex
        var line = lines.lineOf(e)
        if (e > s && line > lines.lineOf(s) && e == lines.lineStart(line)) line--
        val le = lines.lineEnd(line)
        val lb = lineBreakOf(t)
        fun blank(l: Int) = isBlank(t, lines.lineStart(l), lines.lineEnd(l))
        val before = when {
            !blank(line) -> lb + lb
            line == 0 || blank(line - 1) -> ""
            else -> lb
        }
        val hasNext = line + 1 < lines.lineCount
        val after = when {
            !hasNext -> lb + lb
            blank(line + 1) -> ""
            else -> lb
        }
        val block = "![]($target)"
        val ops = Ops(t)
        ops.insert(le, before + block + after, opening = false)
        val pictureEnd = le + before.length + block.length
        val cursor = when {
            !hasNext -> pictureEnd + after.length
            after.isEmpty() -> pictureEnd + (lines.lineEndWithBreak(line) - le)
            else -> pictureEnd + lb.length
        }
        return ops.result(cursor, cursor)
    }

    /**
     * The styles at the cursor, or that the whole selection has: the commands whose button is lit. A button is lit
     * when pressing it would take its style off; [FormatCommand.HEADING] is lit in any heading. One quick pass over
     * the analysis (nothing is analysed again), as it runs after every keystroke and cursor move.
     */
    fun active(a: Analysis, start: Int, end: Int): Set<FormatCommand> {
        val t = a.text
        val s = minOf(start, end).coerceIn(0, t.length)
        val e = maxOf(start, end).coerceIn(0, t.length)
        val out = EnumSet.noneOf(FormatCommand::class.java)
        val from = a.lineIndex.lineStart(a.lineIndex.lineOf(s))
        val to = a.lineIndex.lineEnd(a.lineIndex.lineOf(e))
        val near = a.styles.filter { it.start <= to && it.end >= from }

        // Bold, italic, strikethrough, code.
        val parts = if (s == e) null else segments(a, s, e)
        val cursor = if (s == e) container(a, s)?.let { s.coerceIn(it.first, it.last) } else null
        for (command in inlineCommands) {
            val ranges = near.filter { it.kind == styleKind(command) && it.end - it.start >= 2 * delimiterLength(t, it) }
            if (ranges.isEmpty()) continue
            val on = if (parts != null) parts.isNotEmpty() && parts.all { p -> ranges.any { it.start <= p.first && p.last <= it.end } }
            else cursor != null && ranges.any { it.start < cursor && cursor < it.end }
            if (on) out.add(command)
        }
        if (cursor != null) out.addAll(emptyPair(a, cursor).keys)
        if (linkAt(a, s, e) != null) out.add(FormatCommand.LINK)

        // Whole lines. Symbols inside a code block are just text.
        val lines = targets(a, s, e)
        val code = near.filter { it.kind == StyleKind.CODE_BLOCK }
        if (lines.isEmpty() || lines.any { p -> code.any { it.start <= p.lineEnd && it.end > p.lineStart } }) return out
        when (lines.first().kind().takeIf { k -> lines.all { it.kind() == k } }) {
            LineKind.BULLET -> out.add(FormatCommand.BULLET_LIST)
            LineKind.NUMBERED -> out.add(FormatCommand.NUMBERED_LIST)
            LineKind.TASK -> out.add(FormatCommand.CHECKLIST)
            else -> Unit
        }
        val underlined = underlinedHeadings(a, near)
        fun level(p: LinePrefix) = underlined[a.lineIndex.lineOf(p.lineStart)] ?: p.headingLevel
        if (lines.all { level(it) > 0 }) {
            out.add(FormatCommand.HEADING)
            val first = level(lines.first())
            if (first <= 3 && lines.all { level(it) == first }) {
                out.add(listOf(FormatCommand.HEADING1, FormatCommand.HEADING2, FormatCommand.HEADING3)[first - 1])
            }
        }
        if (lines.all { it.quoted }) out.add(FormatCommand.QUOTE)
        return out
    }

    private val inlineCommands = listOf(FormatCommand.BOLD, FormatCommand.ITALIC, FormatCommand.STRIKETHROUGH, FormatCommand.CODE)

    /** The lines that are a heading because of a line of `===` or `---` under them, with their level (1 or 2). */
    private fun underlinedHeadings(a: Analysis, styles: List<StyleRange>): Map<Int, Int> = buildMap {
        for (r in styles) {
            if (r.kind > StyleKind.HEADING2) continue
            val line = a.lineIndex.lineOf(r.start)
            if (prefixOf(a, line).headingLevel == 0) put(line, r.kind.ordinal + 1)
        }
    }

    /**
     * The empty pair of symbols around [p] (`**‸**`, as the Bold button puts in before you type), with the length of
     * each side. The analysis knows no style there, as there is no text in it yet.
     */
    private fun emptyPair(a: Analysis, p: Int): Map<FormatCommand, Int> {
        val t = a.text
        val c = t.getOrNull(p) ?: return emptyMap()
        if (p == 0 || t[p - 1] != c || (c != '*' && c != '~' && c != '`')) return emptyMap()
        var before = 0
        while (p - before > 0 && t[p - before - 1] == c) before++
        var after = 0
        while (p + after < t.length && t[p + after] == c) after++
        // Inside the symbols of a style that does have text.
        if (before != after || a.styles.any { it.start < p && p < it.end && inlineCommands.any { k -> styleKind(k) == it.kind } }) return emptyMap()
        return when {
            c == '`' -> mapOf(FormatCommand.CODE to before)
            c == '~' -> if (before == 2) mapOf(FormatCommand.STRIKETHROUGH to 2) else emptyMap()
            before == 1 -> mapOf(FormatCommand.ITALIC to 1)
            before == 2 -> mapOf(FormatCommand.BOLD to 2)
            before == 3 -> mapOf(FormatCommand.BOLD to 2, FormatCommand.ITALIC to 1)
            else -> emptyMap()
        }
    }

    /** Applies [command] to [text] (analysed from scratch). For tests and simple callers. */
    fun apply(text: String, command: FormatCommand, start: Int, end: Int = start): FormatResult? =
        apply(MarkdownAnalyzer.analyze(text), command, start, end)

    // ---- inline styles ----

    private fun styleKind(command: FormatCommand) = when (command) {
        FormatCommand.BOLD -> StyleKind.BOLD
        FormatCommand.ITALIC -> StyleKind.ITALIC
        FormatCommand.STRIKETHROUGH -> StyleKind.STRIKETHROUGH
        else -> StyleKind.INLINE_CODE
    }

    private fun inline(a: Analysis, command: FormatCommand, s: Int, e: Int): FormatResult? {
        val t = a.text
        val kind = styleKind(command)
        val ranges = a.styles.filter { it.kind == kind && it.end - it.start >= 2 * delimiterLength(t, it) }
        val ops = Ops(t)
        val removed = HashSet<StyleRange>()
        fun unwrap(r: StyleRange) {
            if (!removed.add(r)) return
            val n = delimiterLength(t, r)
            ops.replace(r.start, r.start + n, "")
            ops.replace(r.end - n, r.end, "")
        }

        if (s == e) {
            val box = container(a, s) ?: return null
            val p = s.coerceIn(box.first, box.last)
            val inside = ranges.firstOrNull { it.start < p && p < it.end }
            if (inside != null) {
                unwrap(inside)
                val q = ops.map(p)
                return ops.result(q, q)
            }
            emptyPair(a, p)[command]?.let { n ->
                ops.replace(p - n, p, "")
                ops.replace(p, p + n, "")
                return ops.result(p - n, p - n)
            }
            val (ws, we) = wordAt(t, p, box.first, box.last)
            if (we > ws) {
                val (open, close) = delimiters(command, t, ws, we)
                ops.insert(ws, open, opening = true)
                ops.insert(we, close, opening = false)
                val q = ops.map(p)
                return ops.result(q, q)
            }
            val (open, close) = delimiters(command, t, p, p)
            ops.insert(p, open + close, opening = false)
            return ops.result(p + open.length, p + open.length)
        }

        val segments = segments(a, s, e)
        if (segments.isEmpty()) return null
        val containing = segments.map { seg -> ranges.firstOrNull { it.start <= seg.first && seg.last <= it.end } }
        if (containing.all { it != null }) {
            containing.forEach { unwrap(it!!) }
            return ops.result(ops.map(s), ops.map(e))
        }
        var first = -1
        var last = -1
        for (seg in segments) {
            var x = seg.first
            var y = seg.last
            // A style only partly inside the selection grows the selection to cover it, so it merges into the new one.
            var grew = true
            while (grew) {
                grew = false
                for (r in ranges) {
                    if (r.start < y && r.end > x && (r.start < x || r.end > y)) {
                        x = minOf(x, r.start)
                        y = maxOf(y, r.end)
                        grew = true
                    }
                }
            }
            if (ops.overlaps(x, y)) continue // already covered by a neighbouring line's change
            for (r in ranges) if (r.start >= x && r.end <= y) unwrap(r)
            val (open, close) = delimiters(command, t, x, y)
            ops.insert(x, open, opening = true)
            ops.insert(y, close, opening = false)
            if (first < 0) first = x
            last = y
        }
        if (first < 0) return null
        return ops.result(ops.map(first), ops.map(last))
    }

    /** Length of the symbols on each side of a styled range (`**`, `*`, `~~`, or a run of backticks). */
    private fun delimiterLength(t: String, r: StyleRange): Int = when (r.kind) {
        StyleKind.BOLD -> 2
        StyleKind.ITALIC -> 1
        StyleKind.STRIKETHROUGH -> if (r.start + 1 < t.length && t[r.start + 1] == '~') 2 else 1
        else -> {
            var n = 0
            while (r.start + n < r.end && t[r.start + n] == '`') n++
            n
        }
    }

    private fun delimiters(command: FormatCommand, t: String, x: Int, y: Int): Pair<String, String> = when (command) {
        FormatCommand.BOLD -> "**" to "**"
        FormatCommand.ITALIC -> "*" to "*"
        FormatCommand.STRIKETHROUGH -> "~~" to "~~"
        else -> {
            // Code: one more backtick than the longest run inside, so backticks in the text don't end it early.
            var longest = 0
            var run = 0
            for (i in x until y) {
                if (t[i] == '`') {
                    run++
                    longest = maxOf(longest, run)
                } else {
                    run = 0
                }
            }
            val d = "`".repeat(longest + 1)
            d to d
        }
    }

    /**
     * The parts of the selection to style: on each line, the part after the line's symbols (`- [ ] `, `# `, `> `),
     * or each table cell's part; with blanks at either end left out.
     */
    private fun segments(a: Analysis, s: Int, e: Int): List<IntRange> {
        val t = a.text
        val lines = a.lineIndex
        val l0 = lines.lineOf(s)
        var l1 = lines.lineOf(e)
        if (l1 > l0 && e == lines.lineStart(l1)) l1--
        val out = ArrayList<IntRange>()
        for (l in l0..l1) {
            val ls = lines.lineStart(l)
            val le = lines.lineEnd(l)
            val row = tableRow(a, ls, le)
            val boxes = when {
                row == null -> listOf(LinePrefix.parse(t, ls, le).contentStart to le)
                row.isDelimiter -> emptyList()
                else -> row.cells.map { it.start to it.end }
            }
            for ((bs, be) in boxes) {
                var x = maxOf(s, bs)
                var y = minOf(e, be)
                while (x < y && t[x].isWhitespace()) x++
                while (y > x && t[y - 1].isWhitespace()) y--
                if (y > x) out.add(x..y) // first = start, last = end (exclusive end kept in `last`)
            }
        }
        return out
    }

    /** Where a plain cursor's word may be: the table cell around it, or its line after the line's symbols. */
    private fun container(a: Analysis, p: Int): IntRange? {
        val lines = a.lineIndex
        val l = lines.lineOf(p)
        val ls = lines.lineStart(l)
        val le = lines.lineEnd(l)
        val row = tableRow(a, ls, le)
        if (row != null) {
            if (row.isDelimiter) return null
            val cell = row.cells.firstOrNull { p >= it.start && p <= it.end } ?: return null
            return cell.start..cell.end
        }
        return LinePrefix.parse(a.text, ls, le).contentStart..le
    }

    /** The word around [p] (letters, digits, `_`, and an apostrophe between letters), within [lo, hi]. */
    private fun wordAt(t: String, p: Int, lo: Int, hi: Int): Pair<Int, Int> {
        fun isWord(i: Int): Boolean {
            val c = t[i]
            if (c.isLetterOrDigit() || c == '_') return true
            return (c == '\'' || c == '’') && i > lo && i + 1 < hi && t[i - 1].isLetterOrDigit() && t[i + 1].isLetterOrDigit()
        }
        var ws = p
        while (ws > lo && isWord(ws - 1)) ws--
        var we = p
        while (we < hi && isWord(we)) we++
        return ws to we
    }

    // ---- links ----

    private class LinkAt(val start: Int, val end: Int, val open: MarkerRange, val close: MarkerRange)

    /** The link around the cursor or the whole selection, or null. */
    private fun linkAt(a: Analysis, s: Int, e: Int): LinkAt? =
        links(a, s, e).firstOrNull { if (s == e) it.start < s && s < it.end else it.start <= s && e <= it.end }

    /** The links on the lines from [s] to [e] (and the lines a link there goes on over). */
    private fun links(a: Analysis, s: Int, e: Int): List<LinkAt> {
        val t = a.text
        val lines = a.lineIndex
        var first = lines.lineOf(s)
        var last = lines.lineOf(e)
        val from = lines.lineStart(first)
        val to = lines.lineEnd(last)
        val texts = a.styles.filter { it.kind == StyleKind.LINK && it.start <= to && it.end >= from }
        for (r in texts) {
            first = minOf(first, lines.lineOf(r.start))
            last = maxOf(last, lines.lineOf(r.end))
        }
        val markers = a.markers.filter { it.line in first..last }
        val byEnd = HashMap<Int, MarkerRange>()
        val byStart = HashMap<Int, MarkerRange>()
        for (m in markers) {
            byEnd[m.end] = m
            byStart[m.start] = m
        }
        val out = ArrayList<LinkAt>()
        fun add(open: MarkerRange?, close: MarkerRange?) {
            if (open == null || close == null) return
            val o = t.substring(open.start, open.end)
            val c = t.substring(close.start, close.end)
            val ok = (o == "[" && c.startsWith("](")) || (o == "<" && c == ">")
            if (ok && out.none { it.start == open.start }) out.add(LinkAt(open.start, close.end, open, close))
        }
        for (r in texts) add(byEnd[r.start], byStart[r.end])
        // A link with no text has no LINK style: "[" right before "](address)".
        for (m in markers) if (t.regionMatches(m.start, "[", 0, 1) && m.end == m.start + 1) add(m, byStart[m.end])
        return out
    }

    private fun link(a: Analysis, s: Int, e: Int): FormatResult? {
        val t = a.text
        val ops = Ops(t)
        val existing = linkAt(a, s, e)
        if (existing != null) {
            ops.replace(existing.open.start, existing.open.end, "")
            ops.replace(existing.close.start, existing.close.end, "")
            return ops.result(ops.map(s), ops.map(e))
        }
        if (s == e) {
            val box = container(a, s) ?: return null
            val p = s.coerceIn(box.first, box.last)
            val (ws, we) = wordAt(t, p, box.first, box.last)
            if (we > ws) {
                ops.insert(ws, "[", opening = true)
                ops.insert(we, "]()", opening = false)
                return ops.result(we + 3, we + 3)
            }
            ops.insert(p, "[]()", opening = false)
            return ops.result(p + 1, p + 1)
        }
        val seg = segments(a, s, e).singleOrNull() ?: return null
        val x = seg.first
        val y = seg.last
        if (isAddress(t.substring(x, y))) {
            ops.insert(x, "[](", opening = false)
            ops.insert(y, ")", opening = false)
            return ops.result(x + 1, x + 1)
        }
        ops.insert(x, "[", opening = true)
        ops.insert(y, "]()", opening = false)
        return ops.result(y + 3, y + 3)
    }

    private val addressPattern = Regex("""^(https?://|www\.|mailto:)\S+$""", RegexOption.IGNORE_CASE)

    private fun isAddress(s: String) = addressPattern.matches(s)

    // ---- whole lines ----

    private enum class LineKind { NONE, BULLET, NUMBERED, TASK }

    private fun LinePrefix.kind(): LineKind = when {
        hasTask -> LineKind.TASK
        list == ListMarker.BULLET -> LineKind.BULLET
        list == ListMarker.ORDERED -> LineKind.NUMBERED
        else -> LineKind.NONE
    }

    /** The lines the selection touches (a selection ending at a line's very start leaves that line out), minus table rows. */
    private fun selectedLines(a: Analysis, s: Int, e: Int): List<Int> {
        val lines = a.lineIndex
        val l0 = lines.lineOf(s)
        var l1 = lines.lineOf(e)
        if (l1 > l0 && e == lines.lineStart(l1)) l1--
        return (l0..l1).filter { tableRow(a, lines.lineStart(it), lines.lineEnd(it)) == null }
    }

    private fun prefixOf(a: Analysis, line: Int) = LinePrefix.parse(a.text, a.lineIndex.lineStart(line), a.lineIndex.lineEnd(line))

    /** The lines a line command changes: blank lines are left alone, unless the cursor is on one blank line. */
    private fun targets(a: Analysis, s: Int, e: Int): List<LinePrefix> {
        val lines = selectedLines(a, s, e)
        if (lines.isEmpty()) return emptyList()
        val prefixes = lines.map { prefixOf(a, it) }
        val filled = prefixes.filter { !it.blank }
        return if (filled.isEmpty() && prefixes.size == 1) prefixes else filled
    }

    private fun heading(a: Analysis, s: Int, e: Int, level: Int): FormatResult? {
        val lines = targets(a, s, e)
        if (lines.isEmpty()) return null
        val from = lines.first().lineStart
        val to = lines.last().lineEnd
        val underlined = underlinedHeadings(a, a.styles.filter { it.start <= to && it.end >= from })
        fun lineOf(p: LinePrefix) = a.lineIndex.lineOf(p.lineStart)
        val current = underlined[lineOf(lines.first())] ?: lines.first().headingLevel
        val target = when {
            level == 0 -> if (current in 0..2) current + 1 else 0
            current == level -> 0
            else -> level
        }
        val ops = Ops(a.text)
        val underlines = HashSet<Int>()
        for (p in lines) {
            val level = underlined[lineOf(p)]
            if (level != null && level != target) underlineBelow(a, lineOf(p))?.let { u ->
                if (underlines.add(u)) ops.replace(a.lineIndex.lineEnd(u - 1), a.lineIndex.lineEnd(u), "")
            }
            when {
                (level ?: p.headingLevel) == target -> Unit
                target == 0 -> if (level == null) ops.replace(p.headingStart, p.headingEnd, "")
                p.headingLevel > 0 -> ops.replace(p.headingStart, p.headingStart + p.headingLevel, "#".repeat(target))
                else -> ops.insert(p.headingStart, "#".repeat(target) + " ", opening = true)
            }
        }
        return ops.result(ops.map(s), ops.map(e))
    }

    /** The line of `===` or `---` that makes [line] a heading. */
    private fun underlineBelow(a: Analysis, line: Int): Int? {
        for (l in line + 1 until a.lineIndex.lineCount) {
            val from = a.lineIndex.lineStart(l)
            val to = a.lineIndex.lineEnd(l)
            val onLine = a.styles.filter { it.start in from..to && it.end <= to }
            if (onLine.any { it.kind == StyleKind.SYNTAX }) return l
            if (onLine.none { it.kind <= StyleKind.HEADING2 }) return null
        }
        return null
    }

    private fun list(a: Analysis, s: Int, e: Int, kind: LineKind): FormatResult? {
        val lines = targets(a, s, e)
        if (lines.isEmpty()) return null
        val t = a.text
        val ops = Ops(t)
        if (lines.all { it.kind() == kind }) {
            // Every line already has it: take the list symbols (and the checkbox) off.
            for (p in lines) ops.replace(p.markerStart, p.itemEnd, "")
            return ops.result(ops.map(s), ops.map(e))
        }
        // Numbers carry on from a numbered item just above, at the same indentation.
        var number = 1
        val first = lines.first()
        val firstLine = a.lineIndex.lineOf(first.lineStart)
        if (firstLine > 0) {
            val above = prefixOf(a, firstLine - 1)
            if (above.list == ListMarker.ORDERED && above.indentColumns == first.indentColumns) number = above.number + 1
        }
        for (p in lines) {
            if (p.kind() == kind) {
                if (p.list == ListMarker.ORDERED) number = p.number + 1
                continue
            }
            val gap = if (p.list != null && p.listEnd == p.markerEnd) " " else "" // "-" at the very end of a line
            when (kind) {
                LineKind.BULLET -> {
                    if (p.list == null) ops.insert(p.markerStart, "- ", opening = true)
                    if (p.list == ListMarker.ORDERED) ops.replace(p.markerStart, p.markerEnd, "-")
                    if (p.hasTask) ops.replace(p.taskStart, p.taskEnd, "")
                }
                LineKind.NUMBERED -> {
                    if (p.list == null) ops.insert(p.markerStart, "$number. ", opening = true)
                    if (p.list == ListMarker.BULLET) ops.replace(p.markerStart, p.markerEnd, "$number.")
                    if (p.hasTask) ops.replace(p.taskStart, p.taskEnd, "")
                    number = if (p.list == ListMarker.ORDERED) p.number + 1 else number + 1
                }
                LineKind.TASK -> {
                    if (p.list == null) ops.insert(p.markerStart, "- [ ] ", opening = true)
                    else ops.insert(p.listEnd, "$gap[ ] ", opening = true)
                }
                LineKind.NONE -> Unit
            }
        }
        return ops.result(ops.map(s), ops.map(e))
    }

    private fun quote(a: Analysis, s: Int, e: Int): FormatResult? {
        val lines = selectedLines(a, s, e)
        if (lines.isEmpty()) return null
        val prefixes = lines.map { prefixOf(a, it) }
        val filled = prefixes.filter { !it.blankText }
        val ops = Ops(a.text)
        if (filled.ifEmpty { prefixes }.all { it.quoted }) {
            for (p in prefixes) if (p.quoted) ops.replace(p.quoteStart, p.firstQuoteEnd, "")
            return ops.result(ops.map(s), ops.map(e))
        }
        val firstFilled = prefixes.indexOfFirst { !it.blankText }
        val lastFilled = prefixes.indexOfLast { !it.blankText }
        prefixes.forEachIndexed { i, p ->
            when {
                p.quoted -> Unit
                // A blank line between quoted lines gets a bare ">", so the quote stays in one piece.
                p.blankText -> if (i in firstFilled..lastFilled || filled.isEmpty()) {
                    ops.insert(p.lineStart, if (filled.isEmpty()) "> " else ">", opening = true)
                }
                else -> ops.insert(p.lineStart, "> ", opening = true)
            }
        }
        return ops.result(ops.map(s), ops.map(e))
    }

    /**
     * Indent: the list item becomes a sub-item of the item above it (moved right by that item's symbol width,
     * 2 for `- `, 3 for `1. `). Outdent: it moves to its parent's level. Sub-items move with it. Lines that are
     * not list items, and an item with no item above it at its level, are left alone.
     */
    private fun indent(a: Analysis, s: Int, e: Int, out: Boolean): FormatResult? {
        val lines = selectedLines(a, s, e)
        val firstIndex = lines.indexOfFirst { prefixOf(a, it).list != null }
        if (firstIndex < 0) return null
        val firstLine = lines[firstIndex]
        val f = prefixOf(a, firstLine)
        val fi = f.indentColumns

        fun startsParagraph(line: Int): Boolean = line == 0 || prefixOf(a, line - 1).blankText
        var delta = -1
        var l = firstLine - 1
        while (l >= 0) {
            val p = prefixOf(a, l)
            if (p.blankText || tableRow(a, p.lineStart, p.lineEnd) != null) {
                if (tableRow(a, p.lineStart, p.lineEnd) != null) break
                l--
                continue
            }
            val c = p.indentColumns
            if (p.list != null) {
                if (!out && c == fi) { delta = p.listEnd - p.markerStart + (if (p.listEnd == p.markerEnd) 1 else 0); break }
                if (!out && c < fi) break // the first sub-item: nothing above it to go under
                if (out && c < fi) { delta = fi - c; break }
            } else if (c <= fi && startsParagraph(l)) {
                break
            }
            l--
        }
        if (out && delta < 0) delta = fi // no parent found: all the way to the left
        if (delta <= 0) return null

        // The lines to move: the selected ones from the first item on, then the sub-items below the last one.
        val move = ArrayList<Int>(lines.subList(firstIndex, lines.size))
        val base = move.map { prefixOf(a, it) }.filter { !it.blankText }.minOf { it.indentColumns }
        var k = lines.last() + 1
        val count = a.lineIndex.lineCount
        while (k < count) {
            val p = prefixOf(a, k)
            if (p.blankText) {
                var j = k + 1
                while (j < count && prefixOf(a, j).blankText) j++
                if (j < count && prefixOf(a, j).indentColumns > base && tableRow(a, a.lineIndex.lineStart(j), a.lineIndex.lineEnd(j)) == null) {
                    k = j
                    continue
                }
                break
            }
            if (p.indentColumns <= base || tableRow(a, p.lineStart, p.lineEnd) != null) break
            move.add(k)
            k++
        }

        val t = a.text
        val ops = Ops(t)
        for (line in move) {
            val p = prefixOf(a, line)
            if (p.blankText) continue
            if (!out) {
                ops.insert(p.indentStart, " ".repeat(delta), opening = true)
            } else {
                var i = p.indentStart
                var cols = 0
                while (i < p.indentEnd && cols < delta) {
                    cols = if (t[i] == '\t') (cols / 4 + 1) * 4 else cols + 1
                    i++
                }
                if (i > p.indentStart) ops.replace(p.indentStart, i, "")
            }
        }
        return ops.result(ops.map(s), ops.map(e))
    }

    // ---- new blocks ----

    private fun insertBlock(a: Analysis, s: Int, e: Int, table: Boolean): FormatResult? {
        val t = a.text
        val lines = a.lineIndex
        var line = lines.lineOf(e)
        if (e > s && line > lines.lineOf(s) && e == lines.lineStart(line)) line--
        val ls = lines.lineStart(line)
        val le = lines.lineEnd(line)
        val lb = lineBreakOf(t)
        val blank = isBlank(t, ls, le)
        val before = when {
            !blank -> lb + lb
            line > 0 && !isBlank(t, lines.lineStart(line - 1), lines.lineEnd(line - 1)) -> lb
            else -> ""
        }
        val hasNext = line + 1 < lines.lineCount
        val nextBlank = hasNext && isBlank(t, lines.lineStart(line + 1), lines.lineEnd(line + 1))
        val after = if (!hasNext || !nextBlank) lb else ""
        val block = if (table) "|  |  |$lb|---|---|$lb|  |  |" else "---"
        val ops = Ops(t)
        ops.insert(le, before + block + after, opening = false)
        val cursor = if (table) {
            le + before.length + 2 // in the first header cell
        } else {
            // At the start of the line after the divider.
            le + before.length + block.length + (if (after.isNotEmpty()) after.length else lines.lineEndWithBreak(line) - le)
        }
        return ops.result(cursor, cursor)
    }

    // ---- helpers ----

    private fun inTable(a: Analysis, p: Int): Boolean {
        val l = a.lineIndex.lineOf(p)
        return tableRow(a, a.lineIndex.lineStart(l), a.lineIndex.lineEnd(l)) != null
    }

    /** The table row on the line [ls, le], or null. */
    private fun tableRow(a: Analysis, ls: Int, le: Int): TableRowRange? {
        for (table in a.tables) {
            if (table.end < ls || table.start > le) continue
            for (row in table.rows) if (row.start in ls..le) return row
        }
        return null
    }

    private fun isBlank(t: String, start: Int, end: Int): Boolean {
        for (i in start until end) if (t[i] != ' ' && t[i] != '\t') return false
        return true
    }

    /** The note's own line break (the first one it uses), "\n" if it has none. */
    fun lineBreakOf(t: String): String {
        val i = t.indexOfFirst { it == '\n' || it == '\r' }
        return when {
            i < 0 -> "\n"
            t[i] == '\r' && i + 1 < t.length && t[i + 1] == '\n' -> "\r\n"
            else -> t[i].toString()
        }
    }
}

internal enum class ListMarker { BULLET, ORDERED }

/**
 * The Markdown symbols at the start of one line, in order: quote (`> `), indentation, list marker (`- `, `1. `),
 * checkbox (`[ ] `) and heading (`## `). Offsets are into the whole text; a part that is missing has equal
 * start and end, at the place where it would go.
 */
internal class LinePrefix(
    val lineStart: Int,
    val lineEnd: Int,
    val quoteStart: Int,
    /** End of the first `>` and the one space after it. */
    val firstQuoteEnd: Int,
    val indentStart: Int,
    val indentEnd: Int,
    val indentColumns: Int,
    val list: ListMarker?,
    val markerStart: Int,
    val markerEnd: Int,
    /** After the list marker and the space after it. */
    val listEnd: Int,
    val number: Int,
    val taskStart: Int,
    val taskEnd: Int,
    val headingStart: Int,
    val headingEnd: Int,
    val headingLevel: Int,
    val contentStart: Int,
    /** Nothing but blanks on the line. */
    val blank: Boolean,
) {
    val quoted: Boolean get() = firstQuoteEnd > quoteStart
    val hasTask: Boolean get() = taskEnd > taskStart

    /** End of the list symbols, checkbox included. */
    val itemEnd: Int get() = if (hasTask) taskEnd else listEnd

    /** No text after the line's symbols (a bare `>` counts as blank text). */
    val blankText: Boolean get() = blank

    companion object {
        private fun isBlank(c: Char) = c == ' ' || c == '\t'

        fun parse(t: String, ls: Int, le: Int): LinePrefix {
            var i = ls
            var quoteStart = ls
            var firstQuoteEnd = ls
            var j = ls
            while (j < le && t[j] == ' ' && j - ls < 3) j++
            if (j < le && t[j] == '>') {
                quoteStart = j
                i = j
                var first = true
                while (true) {
                    i++ // the '>'
                    if (i < le && isBlank(t[i])) i++
                    if (first) firstQuoteEnd = i
                    first = false
                    var k = i
                    while (k < le && t[k] == ' ') k++
                    if (k < le && t[k] == '>') i = k else break
                }
            }
            val indentStart = i
            var cols = 0
            while (i < le && isBlank(t[i])) {
                cols = if (t[i] == '\t') (cols / 4 + 1) * 4 else cols + 1
                i++
            }
            val indentEnd = i
            var list: ListMarker? = null
            var markerEnd = i
            var number = 0
            fun endsMarker(at: Int) = at == le || isBlank(t[at])
            if (i < le && (t[i] == '-' || t[i] == '*' || t[i] == '+') && endsMarker(i + 1)) {
                list = ListMarker.BULLET
                markerEnd = i + 1
            } else {
                var d = i
                while (d < le && t[d].isDigit() && d - i < 9) d++
                if (d > i && d < le && (t[d] == '.' || t[d] == ')') && endsMarker(d + 1)) {
                    list = ListMarker.ORDERED
                    number = t.substring(i, d).toInt()
                    markerEnd = d + 1
                }
            }
            var listEnd = markerEnd
            if (list != null) {
                i = markerEnd
                if (i < le && isBlank(t[i])) i++
                listEnd = i
            }
            var taskStart = i
            var taskEnd = i
            if (list != null && i + 3 <= le && t[i] == '[' && (t[i + 1] == ' ' || t[i + 1] == 'x' || t[i + 1] == 'X') &&
                t[i + 2] == ']' && endsMarker(i + 3)
            ) {
                taskStart = i
                taskEnd = if (i + 3 < le) i + 4 else i + 3
                i = taskEnd
            }
            val headingStart = i
            var h = i
            while (h < le && t[h] == '#') h++
            var headingEnd = i
            var level = 0
            if (h > i && h - i <= 6 && endsMarker(h)) {
                level = h - i
                var k = h
                while (k < le && isBlank(t[k])) k++
                headingEnd = k
                i = k
            }
            var blank = true
            for (x in ls until le) if (!isBlank(t[x])) { blank = false; break }
            // A line holding only quote symbols has no text either.
            if (!blank && list == null && level == 0 && i == le) blank = true
            return LinePrefix(
                ls, le, quoteStart, firstQuoteEnd, indentStart, indentEnd, cols, list, indentEnd, markerEnd, listEnd,
                number, taskStart, taskEnd, headingStart, headingEnd, level, i, blank,
            )
        }
    }
}

/**
 * Several small changes to [source], gathered and turned into one [TextEdit] (one undo step) covering them all.
 * [map] says where an offset of the old text ends up.
 */
private class Ops(private val source: String) {
    private class Op(val start: Int, val end: Int, val text: String, val opening: Boolean)

    private val ops = ArrayList<Op>()

    /** Inserts [text] at [at]. An offset right at [at] ends up after it when [opening], before it otherwise. */
    fun insert(at: Int, text: String, opening: Boolean) {
        ops.add(Op(at, at, text, opening))
    }

    fun replace(start: Int, end: Int, text: String) {
        if (end == start && text.isEmpty()) return
        ops.add(Op(start, end, text, false))
    }

    fun overlaps(start: Int, end: Int): Boolean = ops.any { it.end > start && it.start < end }

    private fun sorted(): List<Op> = ops.sortedWith(compareBy<Op> { it.start }.thenBy { if (it.end == it.start) 0 else 1 })

    fun map(p: Int): Int {
        var delta = 0
        for (op in sorted()) {
            if (p < op.start) break
            if (op.end == op.start) {
                if (p > op.start || op.opening) delta += op.text.length else break
            } else {
                if (p >= op.end) {
                    delta += op.text.length - (op.end - op.start)
                } else if (p > op.start) {
                    return op.start + delta + minOf(p - op.start, op.text.length)
                } else {
                    break
                }
            }
        }
        return p + delta
    }

    fun result(selectionStart: Int, selectionEnd: Int): FormatResult? {
        if (ops.isEmpty()) return null
        val list = sorted()
        for (i in 1 until list.size) require(list[i].start >= list[i - 1].end) { "Formatting changes overlap" }
        val from = list.first().start
        val to = list.maxOf { it.end }
        val sb = StringBuilder()
        var pos = from
        for (op in list) {
            sb.append(source, pos, op.start)
            sb.append(op.text)
            pos = op.end
        }
        sb.append(source, pos, to)
        val edit = TextEdit.between(source.substring(from, to), sb.toString()) ?: return null
        return FormatResult(edit.copy(offset = from + edit.offset), selectionStart, selectionEnd)
    }
}
