package app.metanotes.ui.conflict

import app.metanotes.editor.core.LineDiff

/** One row of a version card on the conflict screen. */
sealed interface ConflictRow {
    /** A line of this version; [changed] when the other version doesn't have it here. */
    data class Line(val text: String, val changed: Boolean) : ConflictRow

    /** Unchanged lines left out ("⋯ 12 unchanged lines"). */
    data class Skipped(val count: Int) : ConflictRow
}

/** Turns the line comparison into the rows one version card shows. Plain functions, tested on the PC. */
object ConflictLines {
    /**
     * The rows of one side: [first] for the first text of the comparison, else the second. Unless [whole],
     * unchanged lines are left out except [context] lines next to each change, which help to see where it is.
     */
    fun rows(parts: List<LineDiff.Part>, first: Boolean, whole: Boolean, context: Int = 1): List<ConflictRow> {
        val anyChange = parts.any { it is LineDiff.Changed }
        val out = ArrayList<ConflictRow>()
        for ((i, p) in parts.withIndex()) when (p) {
            is LineDiff.Changed -> for (l in if (first) p.first else p.second) out += ConflictRow.Line(shown(l), true)
            is LineDiff.Same -> {
                if (whole || !anyChange) {
                    for (l in p.lines) out += ConflictRow.Line(shown(l), false)
                    continue
                }
                val keepStart = if (i > 0) context else 0
                val keepEnd = if (i < parts.size - 1) context else 0
                if (keepStart + keepEnd >= p.lines.size) {
                    for (l in p.lines) out += ConflictRow.Line(shown(l), false)
                    continue
                }
                for (l in p.lines.take(keepStart)) out += ConflictRow.Line(shown(l), false)
                out += ConflictRow.Skipped(p.lines.size - keepStart - keepEnd)
                for (l in p.lines.takeLast(keepEnd)) out += ConflictRow.Line(shown(l), false)
            }
        }
        // A text ending in a line break has an empty last "line": not worth a row of its own.
        val last = out.lastOrNull()
        if (last is ConflictRow.Line && last.text.isEmpty() && !last.changed) out.removeAt(out.lastIndex)
        return out
    }

    private val task = Regex("""^(\s*)[-*+] \[( |x|X)\] ?""")
    private val bullet = Regex("""^(\s*)[-*+] """)

    /**
     * A line as the card shows it: the Markdown as typed, except checkboxes and bullets drawn as ☐ ☑ • (as in
     * the mockup), and a line-ending `\r` left out.
     */
    fun shown(line: String): String {
        val l = line.removeSuffix("\r")
        task.find(l)?.let { m ->
            val box = if (m.groupValues[2] == " ") "☐" else "☑"
            return m.groupValues[1] + box + " " + l.substring(m.range.last + 1)
        }
        bullet.find(l)?.let { m -> return m.groupValues[1] + "• " + l.substring(m.range.last + 1) }
        return l
    }
}
