package app.metanotes.tasks

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * Reads the quick add line: a due day and time, #tags and ! priorities, in English words (choice 14).
 * What is recognised is left out of the title and reported as [Part]s so the sheet can mark it.
 */
object QuickAddParser {
    enum class Kind { DATE, TAG, PRIORITY }

    /** A recognised piece of the typed text: [start] inclusive, [end] exclusive. */
    data class Part(val start: Int, val end: Int, val kind: Kind)

    data class Result(
        val title: String,
        val date: LocalDate?,
        val time: LocalTime?,
        val tags: List<String>,
        /** 0 none, 1 high, 5 medium, 9 low (what the app writes, choice 13). */
        val priority: Int,
        val parts: List<Part>,
    )

    private const val B = """(?<![\p{L}\p{N}#/:.!])"""
    private const val E = """(?![\p{L}\p{N}]|[:/]\d)"""
    private const val PRE = """(?:(?:on|by|due)\s+)?"""
    private const val MONTHS =
        "january|february|march|april|may|june|july|august|september|october|november|december|" +
            "jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec"
    private const val WEEKDAYS =
        "monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues|tue|wed|thurs|thur|thu|fri"

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    private val relative = rx("""$B$PRE(today|tonight|tomorrow)$E""")
    private val nextWeek = rx("""$B${PRE}next\s+week$E""")
    private val inDays = rx("""${B}in\s+(\d{1,3}|an?)\s+(days?|weeks?)$E""")
    private val weekday = rx("""$B(?:(?:on|by|due|next|this)\s+)?($WEEKDAYS)$E""")
    // "sat" and "sun" are ordinary words too: only with a word before them ("on sat", "next sun").
    private val weekendShort = rx("""$B(?:on|by|due|next|this)\s+(sat|sun)$E""")
    private val dayMonth = rx("""$B$PRE(\d{1,2})(?:st|nd|rd|th)?\s+($MONTHS)(?:\s+(\d{4}))?$E""")
    private val monthDay = rx("""$B$PRE($MONTHS)\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?$E""")
    private val slashDate = rx("""$B$PRE(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?$E""")

    private val amPm = rx("""$B(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s?(am|pm)$E""")
    private val clock = rx("""$B(?:at\s+)?(\d{1,2}):(\d{2})$E""")
    private val atHour = rx("""${B}at\s+(\d{1,2})$E""")

    private val tag = Regex("""(?<!\S)#([\p{L}\p{N}_-]+)""")
    private val bangs = Regex("""(?<!\S)(!{1,3})(?!\S)""")

    /**
     * [ignoreDate]: the person tapped the marked date to say "that's part of the title"; days and times
     * are then not recognised at all.
     */
    fun parse(text: String, now: LocalDateTime, ignoreDate: Boolean = false): Result {
        val parts = mutableListOf<Part>()
        fun free(r: IntRange) = parts.none { r.first < it.end && it.start <= r.last }
        fun firstFree(re: Regex) = re.findAll(text).firstOrNull { free(it.range) }
        fun take(m: MatchResult, kind: Kind) { parts += Part(m.range.first, m.range.last + 1, kind) }

        val today = now.toLocalDate()
        var date: LocalDate? = null
        var time: LocalTime? = null
        var tonight = false

        if (!ignoreDate) {
            for (re in listOf(relative, nextWeek, inDays, dayMonth, monthDay, slashDate, weekday, weekendShort)) {
                val m = firstFree(re) ?: continue
                val d = dayOf(re, m, today) ?: continue
                date = d
                tonight = re === relative && m.groupValues[1].equals("tonight", ignoreCase = true)
                take(m, Kind.DATE)
                break
            }
            for (re in listOf(amPm, clock, atHour)) {
                val m = firstFree(re) ?: continue
                var t = timeOf(re, m) ?: continue
                if (tonight && re === atHour && t.hour in 1..11) t = t.plusHours(12)
                time = t
                take(m, Kind.DATE)
                break
            }
            if (tonight && time == null) time = LocalTime.of(18, 0)
            // A time alone: today, or tomorrow if that time has passed.
            if (date == null && time != null) date = if (time.isAfter(now.toLocalTime())) today else today.plusDays(1)
        }

        val tags = mutableListOf<String>()
        for (m in tag.findAll(text)) {
            if (!free(m.range)) continue
            val t = m.groupValues[1]
            if (tags.none { it.equals(t, ignoreCase = true) }) tags += t
            take(m, Kind.TAG)
        }
        var priority = 0
        bangs.findAll(text).firstOrNull { free(it.range) }?.let {
            priority = when (it.value.length) { 1 -> 9; 2 -> 5; else -> 1 }
            take(it, Kind.PRIORITY)
        }

        parts.sortBy { it.start }
        val title = buildString {
            var at = 0
            for (p in parts) { append(text, at, p.start); append(' '); at = p.end }
            append(text, at, text.length)
        }.replace(Regex("""\s+"""), " ").trim()

        // Nothing but a date or a tag: it was meant as the title.
        if (title.isEmpty()) return Result(text.trim(), null, null, emptyList(), 0, emptyList())
        return Result(title, date, time, tags, priority, parts)
    }

    private fun dayOf(re: Regex, m: MatchResult, today: LocalDate): LocalDate? {
        val g = m.groupValues
        return when (re) {
            relative -> if (g[1].equals("tomorrow", true)) today.plusDays(1) else today
            nextWeek -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
            inDays -> {
                val n = g[1].toIntOrNull() ?: 1
                if (g[2].startsWith("w", true)) today.plusWeeks(n.toLong()) else today.plusDays(n.toLong())
            }
            weekday, weekendShort -> today.with(TemporalAdjusters.next(weekdayOf(g[1]) ?: return null))
            dayMonth -> dateOf(today, g[1].toInt(), monthOf(g[2]), g[3])
            monthDay -> dateOf(today, g[2].toInt(), monthOf(g[1]), g[3])
            slashDate -> dateOf(today, g[1].toInt(), g[2].toInt(), g[3])
            else -> null
        }
    }

    /** Day and month, and a year if typed; without a year, the next time that day comes (today included). */
    private fun dateOf(today: LocalDate, day: Int, month: Int, year: String): LocalDate? {
        val y = when {
            year.isEmpty() -> null
            year.length == 2 -> 2000 + year.toInt()
            else -> year.toInt()
        }
        fun at(yy: Int) = runCatching { LocalDate.of(yy, month, day) }.getOrNull()
        if (y != null) return at(y)
        val d = at(today.year) ?: at(today.year + 1) ?: return null
        return if (d.isBefore(today)) at(today.year + 1) ?: at(today.year + 4) else d
    }

    private fun timeOf(re: Regex, m: MatchResult): LocalTime? {
        val g = m.groupValues
        val h = g[1].toInt()
        val min = g.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toInt() ?: 0
        if (min > 59) return null
        return when (re) {
            amPm -> {
                if (h !in 1..12) return null
                val pm = g[3].equals("pm", true)
                LocalTime.of(h % 12 + if (pm) 12 else 0, min)
            }
            else -> if (h in 0..23) LocalTime.of(h, min) else null
        }
    }

    private fun weekdayOf(s: String): DayOfWeek? = when (s.lowercase().take(3)) {
        "mon" -> DayOfWeek.MONDAY
        "tue" -> DayOfWeek.TUESDAY
        "wed" -> DayOfWeek.WEDNESDAY
        "thu" -> DayOfWeek.THURSDAY
        "fri" -> DayOfWeek.FRIDAY
        "sat" -> DayOfWeek.SATURDAY
        "sun" -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun monthOf(s: String): Int =
        listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
            .indexOf(s.lowercase().take(3)) + 1
}
