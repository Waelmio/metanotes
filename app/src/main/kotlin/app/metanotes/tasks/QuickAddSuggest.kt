package app.metanotes.tasks

import app.metanotes.backend.ical.Repeats
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * What quick add can finish for you, after @ (dates), # (tags) and ! (priority) only: ordinary words suggest
 * nothing. How it is drawn is the sheet's business.
 */
object QuickAddSuggest {
    enum class Kind { PICK_DATE, DATE, TAG, PRIORITY }

    /** Choosing it replaces the text from [start] to [end] by [insert]. */
    data class Suggestion(
        val kind: Kind,
        val insert: String,
        val start: Int,
        val end: Int,
        /** For [Kind.DATE]: the day it means (a repeat: the first one; null for the bare "@every"). */
        val date: LocalDate? = null,
        /** For [Kind.PRIORITY]: 1, 5 or 9. */
        val priority: Int = 0,
        /** What is missing behind the cursor to finish the word; empty if it isn't simply finished. */
        val rest: String = "",
    )

    /** The line after choosing a suggestion, and where the cursor goes. */
    data class Line(val text: String, val cursor: Int)

    private const val MOST = 8
    private val priorityWord = Regex("""(?<!\S)!{1,3}$""")
    private val tagWord = Regex("""(?<!\S)#([^#@!]*)$""")

    /**
     * The suggestions for the word the [cursor] is in. [parsed]: what the reader found in [text]; [tags]: the tags
     * in use, most used first.
     */
    fun suggest(text: String, cursor: Int, parsed: QuickAddParser.Result, tags: List<String>, now: LocalDateTime): List<Suggestion> {
        if (cursor !in 1..text.length) return emptyList()
        val before = text.substring(0, cursor)
        // The rest of the word the cursor is in is replaced too.
        var end = cursor
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_' || text[end] == '-')) end++

        priorityWord.find(before)?.let { m ->
            while (end < text.length && text[end] == '!') end++
            return listOf(9 to "!", 5 to "!!", 1 to "!!!").map { (p, s) -> Suggestion(Kind.PRIORITY, s, m.range.first, end, priority = p) }
        }
        tagWord.find(before)?.let { m -> return tagsFor(m.groupValues[1], m.range.first, end, parsed, tags) }
        val at = QuickAddParser.sign.findAll(before).lastOrNull()?.range?.first ?: return emptyList()
        // The first date counts: a second @ gets no suggestions.
        if (parsed.datePart.let { it != null && it.start != at }) return emptyList()
        return daysFor(before.substring(at + 1), at, end, now)
    }

    private fun tagsFor(typed: String, start: Int, end: Int, parsed: QuickAddParser.Result, tags: List<String>): List<Suggestion> {
        if (typed.startsWith(' ')) return emptyList()
        // The tags on the line already, except the one being typed.
        val here = parsed.parts.firstOrNull { it.kind == QuickAddParser.Kind.TAG && it.start == start }
        val used = parsed.tags.filterNot { here != null && it.equals(typed, ignoreCase = true) }
        val left = tags.filter { t -> used.none { it.equals(t, true) } && !t.equals(typed, true) }
        val first = left.filter { it.startsWith(typed, ignoreCase = true) }
        // "#off" also finds "home office".
        val inside = if (typed.isEmpty() || ' ' in typed) emptyList() else left.filter { it !in first && it.contains(" $typed", ignoreCase = true) }
        return (first + inside).take(MOST).map { t ->
            Suggestion(Kind.TAG, "#$t", start, end, rest = if (typed.isNotEmpty() && t in first) t.drop(typed.length) else "")
        }
    }

    private fun daysFor(typed: String, start: Int, end: Int, now: LocalDateTime): List<Suggestion> {
        val today = now.toLocalDate()
        fun day(words: String, date: LocalDate?) = Suggestion(Kind.DATE, "@$words", start, end, date, rest = if (typed.isEmpty()) "" else words.drop(typed.length))
        fun name(d: DayOfWeek) = d.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase(Locale.ROOT)
        val weekdays = (1L..7L).map { today.plusDays(it) }
        if (typed.length > 1 && (typed.startsWith("every", ignoreCase = true) || "every".startsWith(typed, ignoreCase = true))) {
            val workday = Repeats.firstDay(Repeats.Rule("WEEKLY", days = DayOfWeek.entries.take(5)), today, today)
            val repeats = listOf("day" to today, "week" to today, "weekday" to workday, "month" to today) +
                weekdays.map { name(it.dayOfWeek) to if (it.dayOfWeek == today.dayOfWeek) today else it } + ("year" to today)
            return repeats.map { (w, d) -> "every $w" to d }
                .filter { (w, _) -> w.startsWith(typed, ignoreCase = true) && w.length > typed.length }.map { (w, d) -> day(w, d) }
        }
        val all = buildList {
            add("today" to today)
            if (now.hour < 18) add("tonight" to today)
            add("tomorrow" to today.plusDays(1))
            for (i in 2L..7L) today.plusDays(i).let { add(name(it.dayOfWeek) to it) }
            // Tomorrow's weekday by name too, for who types it.
            if (typed.isNotEmpty()) today.plusDays(1).let { add(name(it.dayOfWeek) to it) }
            add("next week" to today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)))
            if (typed.startsWith("next ", ignoreCase = true)) for (i in 1L..7L) today.plusDays(i).let { add("next " + name(it.dayOfWeek) to it) }
        }
        val days = all.filter { (words, _) -> words.startsWith(typed, ignoreCase = true) && words.length > typed.length }.map { (w, d) -> day(w, d) }
        if (typed.isNotEmpty()) return days.take(MOST)
        // "@every" goes on with its own suggestions.
        return listOf(Suggestion(Kind.PICK_DATE, "", start, end)) + days + day("every", null)
    }

    /** [s] put into the line, with a space behind it. */
    fun accept(text: String, s: Suggestion): Line {
        val after = text.substring(s.end)
        val line = text.substring(0, s.start) + s.insert + (if (after.startsWith(' ')) "" else " ") + after
        return Line(line, s.start + s.insert.length + 1)
    }
}
