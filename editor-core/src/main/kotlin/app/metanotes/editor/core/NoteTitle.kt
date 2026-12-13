package app.metanotes.editor.core

/**
 * A note's title is its first line (like the Nextcloud Notes web app): the first line that has text, with the
 * Markdown symbols at its start and inside it taken away. The note's text itself is never changed.
 */
object NoteTitle {
    /** Longest title kept; a longer first line is cut at a word boundary when there is one. */
    const val MAX_LENGTH = 100

    private val prefix = Regex("""^\s{0,3}(#{1,6}\s+|>\s*|[-*+]\s+\[[ xX]]\s+|\d+[.)]\s+\[[ xX]]\s+|[-*+]\s+|\d+[.)]\s+)+""")
    private val closingHashes = Regex("""\s+#+\s*$""")
    private val link = Regex("""!?\[([^\]]*)]\([^)]*\)""")
    private val emphasis = Regex("""(\*\*|__|~~|\*|_|`)""")

    /** The title for a note with this [content]; empty if the note has no text at all. */
    fun of(content: String): String {
        var line = ""
        var start = 0
        while (start <= content.length) {
            var end = start
            while (end < content.length && content[end] != '\n' && content[end] != '\r') end++
            val candidate = content.substring(start, end)
            if (candidate.replace("\uFEFF", "").isNotBlank() && !isFenceOrRule(candidate)) {
                line = candidate
                break
            }
            if (end >= content.length) break
            start = if (content[end] == '\r' && end + 1 < content.length && content[end + 1] == '\n') end + 2 else end + 1
        }
        var t = plain(line)
        if (t.length > MAX_LENGTH) {
            val cut = t.lastIndexOf(' ', MAX_LENGTH)
            t = (if (cut > MAX_LENGTH / 2) t.substring(0, cut) else t.substring(0, MAX_LENGTH)).trimEnd()
        }
        return t
    }

    /** One line without its Markdown symbols: heading, list, task and quote marks, emphasis, link targets. */
    fun plain(line: String): String {
        var t = line.replace("\uFEFF", "").replace(prefix, "").replace(closingHashes, "")
        t = t.replace(link) { it.groupValues[1] }.replace(emphasis, "")
        return t.replace('\t', ' ').trim().replace(Regex(" {2,}"), " ")
    }

    /** True for a code fence line (```) or a rule (---), which are never the title. */
    fun isFenceOrRule(line: String): Boolean {
        val s = line.trim()
        return s.startsWith("```") || s.startsWith("~~~") || s.matches(Regex("""([-*_])(\s*\1){2,}"""))
    }
}
