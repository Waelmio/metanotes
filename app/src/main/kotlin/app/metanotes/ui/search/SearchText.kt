package app.metanotes.ui.search

import app.metanotes.editor.core.NoteTitle
import java.text.Normalizer

/** A piece of text with the parts that match the search marked. */
data class Highlighted(val text: String, val marks: List<IntRange>)

/**
 * The search's text work, kept apart from the screens so it can be tested on the PC: what to ask the search
 * index for, and which words to highlight in the results.
 *
 * Words match by their start ("lent" finds "lentils"), whatever their case and accents ("cafe" finds "Café").
 * The database's search index (SQLite FTS4 with the unicode61 tokenizer) splits text into words the same way:
 * letters and digits, anything else separates them.
 */
object SearchText {
    /** The words of a query, lower case, without accents. Empty when there is nothing to search for. */
    fun terms(query: String): List<String> =
        words(query).map { (s, e) -> fold(query.substring(s, e)) }.filter { it.isNotEmpty() }.distinct()

    /**
     * The query for the search index: every word must start a word of the note (`lentil* soup*`). The words hold
     * only letters and digits, so they can't be read as search operators.
     */
    fun indexQuery(terms: List<String>): String = terms.joinToString(" ") { "$it*" }

    /** Marks the words of [text] that start with one of [terms] (only the matching start of each word). */
    fun highlight(text: String, terms: List<String>): Highlighted {
        if (terms.isEmpty()) return Highlighted(text, emptyList())
        val marks = ArrayList<IntRange>()
        for ((s, e) in words(text)) {
            val (folded, origin) = foldWithOrigin(text, s, e)
            val term = terms.filter { folded.startsWith(it) }.maxByOrNull { it.length } ?: continue
            // The end of the matching start, back in the original text (folding can change lengths).
            val end = if (term.length >= folded.length) e else origin[term.length]
            marks.add(s until end)
        }
        return Highlighted(text, marks)
    }

    /** Whether every term starts some word of [text]. */
    fun matchesAll(text: String, terms: List<String>): Boolean {
        if (terms.isEmpty()) return false
        val folded = words(text).map { (s, e) -> fold(text.substring(s, e)) }
        return terms.all { t -> folded.any { it.startsWith(t) } }
    }

    /**
     * The line of the note to show under its title, as plain text (Markdown symbols left out), with the
     * matches marked: the line after the title with the most of the searched words (the first among equals),
     * cut around the first match with "…" when it is long.
     * Without a match below the title (only the title matched), the first lines of the note are shown.
     */
    fun snippet(content: String, terms: List<String>, maxLength: Int = 110): Highlighted {
        val lines = content.split("\r\n", "\n", "\r")
        var titleSkipped = false
        var fallback: String? = null
        var best: Highlighted? = null
        var bestScore = 0
        for (raw in lines) {
            if (!titleSkipped) {
                if (raw.isNotBlank() && !NoteTitle.isFenceOrRule(raw)) titleSkipped = true
                continue
            }
            if (raw.isBlank() || NoteTitle.isFenceOrRule(raw)) continue
            val line = plainLine(raw)
            if (line.isEmpty()) continue
            if (fallback == null) fallback = line
            val h = highlight(line, terms)
            if (h.marks.isEmpty()) continue
            // The line with the most of the searched words wins; the first one among equals.
            val score = terms.count { t -> h.marks.any { r -> fold(line.substring(r.first, r.last + 1)).startsWith(t) } }
            if (score > bestScore) {
                best = h
                bestScore = score
                if (score == terms.size) break
            }
        }
        best?.let { return cut(it, maxLength) }
        val first = fallback ?: return Highlighted("", emptyList())
        val joined = if (first.length >= maxLength) first else lines.asSequence()
            .dropWhile { it.isBlank() || NoteTitle.isFenceOrRule(it) }.drop(1)
            .filter { it.isNotBlank() && !NoteTitle.isFenceOrRule(it) }
            .map(::plainLine).filter { it.isNotEmpty() }
            .take(3).joinToString(" · ")
        return cut(Highlighted(joined, emptyList()), maxLength)
    }

    /** A note line without its Markdown: list marks, checkboxes, heading marks, table bars, styles, link addresses. */
    private fun plainLine(raw: String): String =
        if (raw.trimStart().startsWith("|")) raw.split('|').map { NoteTitle.plain(it) }.filter { it.isNotEmpty() }.joinToString(" · ")
        else NoteTitle.plain(raw)

    /** Shortens a long line around its first mark, with "…" where text was left out. */
    private fun cut(h: Highlighted, maxLength: Int): Highlighted {
        val t = h.text
        if (t.length <= maxLength) return h
        val first = h.marks.firstOrNull()?.first ?: 0
        // Some words before the match, so it reads in context; start at a word boundary.
        var start = (first - maxLength / 3).coerceAtLeast(0)
        if (start > 0) {
            val space = t.indexOf(' ', start)
            start = if (space in start until first) space + 1 else start
        }
        var end = (start + maxLength).coerceAtMost(t.length)
        if (end < t.length) {
            val space = t.lastIndexOf(' ', end)
            if (space > first) end = space
        }
        // Don't split a surrogate pair (emoji) at either end.
        if (start > 0 && Character.isLowSurrogate(t[start])) start++
        if (end < t.length && end > 0 && Character.isHighSurrogate(t[end - 1])) end--
        val before = if (start > 0) "…" else ""
        val after = if (end < t.length) "…" else ""
        val shift = before.length - start
        val marks = h.marks.filter { it.first >= start && it.last < end }.map { (it.first + shift)..(it.last + shift) }
        return Highlighted(before + t.substring(start, end) + after, marks)
    }

    /** Start and end of each word: runs of letters and digits (combining accents belong to their letter). */
    private fun words(text: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        var start = -1
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val inWord = Character.isLetterOrDigit(cp) || (start >= 0 && isMark(cp))
            if (inWord && start < 0) start = i
            if (!inWord && start >= 0) {
                out.add(start to i)
                start = -1
            }
            i += Character.charCount(cp)
        }
        if (start >= 0) out.add(start to text.length)
        return out
    }

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    /** Lower case, accents removed ("Crème" → "creme"). */
    fun fold(s: String): String = foldWithOrigin(s, 0, s.length).first

    /** Folds text[start, end); for each folded character, where it came from in [text] (plus one past the end). */
    private fun foldWithOrigin(text: String, start: Int, end: Int): Pair<String, IntArray> {
        val sb = StringBuilder()
        val origin = ArrayList<Int>()
        var i = start
        while (i < end) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            val decomposed = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFD)
            var j = 0
            while (j < decomposed.length) {
                val c = decomposed.codePointAt(j)
                if (!isMark(c)) {
                    val lower = String(Character.toChars(c)).lowercase()
                    sb.append(lower)
                    repeat(lower.length) { origin.add(i) }
                }
                j += Character.charCount(c)
            }
            i += n
        }
        origin.add(end)
        return sb.toString() to origin.toIntArray()
    }
}
