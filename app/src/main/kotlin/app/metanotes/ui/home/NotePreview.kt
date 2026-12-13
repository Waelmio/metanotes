package app.metanotes.ui.home

import app.metanotes.editor.core.NoteTitle

/** One line of a note card's preview. */
data class PreviewLine(val kind: Kind, val text: String) {
    enum class Kind { TEXT, HEADING, BULLET, TODO, DONE }
}

/** What a card shows under the title: the note's next lines, plainly, and its checklist progress. */
data class NotePreview(val lines: List<PreviewLine>, val done: Int, val total: Int) {
    /** The preview lines joined into one text, for the list view. */
    val joined: String get() = lines.joinToString("  ") { it.text }

    companion object {
        private val task = Regex("""^\s*(?:[-*+]|\d+[.)])\s+\[([ xX])]\s+""")
        private val bullet = Regex("""^\s*(?:[-*+]|\d+[.)])\s+""")
        private val heading = Regex("""^\s{0,3}#{1,6}\s+""")
        private val tableRule = Regex("""^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$""")

        /** [content] is the note's start (the lists read about 600 characters); [maxLines] limits the result. */
        fun of(content: String, maxLines: Int = 8): NotePreview {
            val out = ArrayList<PreviewLine>()
            var done = 0
            var total = 0
            var titleSkipped = false
            var inFence = false
            for (raw in content.split("\r\n", "\n", "\r")) {
                val fence = raw.trimStart().let { it.startsWith("```") || it.startsWith("~~~") }
                if (!titleSkipped) {
                    if (raw.isNotBlank() && !NoteTitle.isFenceOrRule(raw)) titleSkipped = true
                    continue
                }
                if (fence) {
                    inFence = !inFence
                    continue
                }
                if (raw.isBlank() || NoteTitle.isFenceOrRule(raw) || tableRule.matches(raw) && raw.contains('-')) continue
                val m = task.find(raw)
                val line = when {
                    inFence -> PreviewLine(PreviewLine.Kind.TEXT, raw.trim())
                    m != null -> {
                        total++
                        val isDone = m.groupValues[1] != " "
                        if (isDone) done++
                        PreviewLine(if (isDone) PreviewLine.Kind.DONE else PreviewLine.Kind.TODO, NoteTitle.plain(raw))
                    }
                    heading.containsMatchIn(raw) -> PreviewLine(PreviewLine.Kind.HEADING, NoteTitle.plain(raw))
                    bullet.containsMatchIn(raw) -> PreviewLine(PreviewLine.Kind.BULLET, NoteTitle.plain(raw))
                    raw.trimStart().startsWith("|") ->
                        PreviewLine(PreviewLine.Kind.TEXT, raw.split('|').map { NoteTitle.plain(it) }.filter { it.isNotEmpty() }.joinToString(" · "))
                    else -> PreviewLine(PreviewLine.Kind.TEXT, NoteTitle.plain(raw))
                }
                if (line.text.isNotEmpty() && out.size < maxLines) out.add(line)
            }
            return NotePreview(out, done, total)
        }
    }
}
