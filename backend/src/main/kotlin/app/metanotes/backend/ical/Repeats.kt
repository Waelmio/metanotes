package app.metanotes.backend.ical

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Repeating tasks: the rule (RFC 5545 RRULE) in words, what ticking does, and setting one on the task's page.
 *
 * Ticking a task with a simple rule moves it to its next date instead of closing it. Simple = FREQ DAILY / WEEKLY /
 * MONTHLY / YEARLY with INTERVAL, COUNT and UNTIL, and the days: BYDAY without numbers for WEEKLY, one BYMONTHDAY
 * for MONTHLY, one BYMONTH with or without one BYMONTHDAY for YEARLY. Anything else is "not simple": kept as it is,
 * and ticking closes the task.
 *
 * Short months: a task on the 31st goes to the 28th of February and back to the 31st of March. For that the rule
 * has to name the day, as the moved date no longer tells it: the last day as BYMONTHDAY=-1 (which every app reads
 * the same), the 29th and 30th by number. A rule without it (the standard then skips the month) gets it here the
 * first time a month is too short.
 */
object Repeats {
    /** BYMONTHDAY=-1. */
    const val LAST_DAY = -1

    data class Rule(
        val freq: String,
        val interval: Int = 1,
        val count: Int? = null,
        /** The last day it can fall on. */
        val until: LocalDate? = null,
        /** For WEEKLY: the days, Monday first. Empty = the day of the task's date. */
        val days: List<DayOfWeek> = emptyList(),
        /** For MONTHLY and YEARLY: the day of the month, or [LAST_DAY]. Null = the day of the task's date. */
        val monthDay: Int? = null,
        /** For YEARLY: the month. Null = the month of the task's date. */
        val month: Int? = null,
        /** WKST: matters for every 2nd, 3rd… week on several days. */
        val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    )

    /**
     * The rule if it is simple enough, else null. [allDay]: the task's date has no time; [zone]: the phone's, to
     * read the day of an UNTIL given in UTC.
     */
    fun parse(rrule: String, allDay: Boolean = true, zone: ZoneId = ZoneId.systemDefault()): Rule? {
        if ('\n' in rrule) return null // several rules
        val parts = LinkedHashMap<String, String>()
        for (p in rrule.split(';').filter { it.isNotBlank() }) {
            val (k, v) = p.split('=', limit = 2).takeIf { it.size == 2 } ?: return null
            if (parts.put(k.trim().uppercase(), v.trim().uppercase()) != null) return null
        }
        val freq = parts["FREQ"] ?: return null
        val known = setOf("FREQ", "INTERVAL", "COUNT", "UNTIL", "WKST") + when (freq) {
            "DAILY" -> emptySet()
            "WEEKLY" -> setOf("BYDAY")
            "MONTHLY" -> setOf("BYMONTHDAY")
            "YEARLY" -> setOf("BYMONTH", "BYMONTHDAY")
            else -> return null
        }
        if (parts.keys.any { it !in known }) return null
        fun number(name: String, range: IntRange): Int? = parts[name]?.toIntOrNull()?.takeIf { it in range }
        for ((name, range) in listOf("INTERVAL" to 1..Int.MAX_VALUE, "COUNT" to 1..Int.MAX_VALUE, "BYMONTH" to 1..12)) {
            if (name in parts && number(name, range) == null) return null
        }
        val monthDay = parts["BYMONTHDAY"]?.let { v -> v.toIntOrNull()?.takeIf { it in 1..31 || it == LAST_DAY } ?: return null }
        // Without a month this means that day of every month.
        if (freq == "YEARLY" && monthDay != null && "BYMONTH" !in parts) return null
        return Rule(
            freq = freq,
            interval = number("INTERVAL", 1..Int.MAX_VALUE) ?: 1,
            count = number("COUNT", 1..Int.MAX_VALUE),
            until = parts["UNTIL"]?.let { untilDay(it, allDay, zone) ?: return null },
            days = parts["BYDAY"]?.split(',')?.map { d -> DAYS[d.trim()] ?: return null }?.distinct()?.sorted() ?: emptyList(),
            monthDay = monthDay,
            month = number("BYMONTH", 1..12),
            weekStart = parts["WKST"]?.let { DAYS[it] ?: return null } ?: DayOfWeek.MONDAY,
        )
    }

    /** The day of an UNTIL: as written, or for a moment in UTC the day it is here. */
    private fun untilDay(u: String, allDay: Boolean, zone: ZoneId): LocalDate? = runCatching {
        val written = LocalDate.parse(u.take(8), TaskTime.DATE)
        // For whole days some apps write the day as the start or end of that day in UTC.
        val asWritten = !u.endsWith("Z") || (allDay && (u.endsWith("T000000Z") || u.endsWith("T235959Z")))
        if (asWritten) written else TaskTime.parseUtc(u)!!.atZone(zone).toLocalDate()
    }.getOrNull()

    /**
     * The rule as text for a task with the date [date]. UNTIL has the form of the date, as the standard asks: a day
     * for a whole day; else the end of that day here, in UTC (or without a zone when the date has none).
     */
    fun write(r: Rule, date: TaskTime, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        append("FREQ=").append(r.freq)
        if (r.interval > 1) append(";INTERVAL=").append(r.interval)
        if (r.days.isNotEmpty()) append(";BYDAY=").append(r.days.sorted().joinToString(",") { d -> DAYS.entries.first { it.value == d }.key })
        if (r.weekStart != DayOfWeek.MONDAY) append(";WKST=").append(DAYS.entries.first { it.value == r.weekStart }.key)
        if (r.month != null) append(";BYMONTH=").append(r.month)
        if (r.monthDay != null) append(";BYMONTHDAY=").append(r.monthDay)
        if (r.count != null) append(";COUNT=").append(r.count)
        else if (r.until != null) append(";UNTIL=").append(writeUntil(r.until, date, zone))
    }

    private fun writeUntil(day: LocalDate, date: TaskTime, zone: ZoneId): String = when {
        date is TaskTime.At && date.zone == TaskTime.Zone.Floating -> day.format(TaskTime.DATE) + "T235959"
        date is TaskTime.At -> TaskTime.utc(day.atTime(LocalTime.of(23, 59, 59)).atZone(zone).toInstant())
        else -> day.format(TaskTime.DATE)
    }

    /** What happens when the task is ticked. */
    sealed interface Next {
        /** Move the dates by [days] days; [rrule] is the rule to write (COUNT one less), or the same. */
        data class Moved(val days: Long, val rrule: String) : Next
        /** The series ends (last time, or past UNTIL): close the task. */
        data object Ended : Next
        /** Not a rule this app can move: close the task (the rule stays in the text). */
        data object NotSimple : Next
    }

    /** The next date after [from] (the task's due date, else its start; as a day on this phone). */
    fun next(rrule: String, from: LocalDate, allDay: Boolean = true, zone: ZoneId = ZoneId.systemDefault()): Next {
        val r = parse(rrule, allDay, zone) ?: return Next.NotSimple
        if (r.count != null && r.count <= 1) return Next.Ended
        val next = next(r, from)
        if (r.until != null && next.isAfter(r.until)) return Next.Ended
        var newRule = rrule
        if (r.count != null) newRule = newRule.replace(Regex("COUNT=\\s*\\d+", RegexOption.IGNORE_CASE), "COUNT=${r.count - 1}")
        val named = named(r, from)
        if (named != r && next.dayOfMonth != from.dayOfMonth) {
            if (named.month != r.month) newRule += ";BYMONTH=${named.month}"
            newRule += ";BYMONTHDAY=${named.monthDay}"
        }
        return Next.Moved(ChronoUnit.DAYS.between(from, next), newRule)
    }

    private fun next(r: Rule, from: LocalDate): LocalDate = when (r.freq) {
        "DAILY" -> from.plusDays(r.interval.toLong())
        "WEEKLY" -> nextWeekly(r, from)
        "MONTHLY" -> {
            val here = YearMonth.from(from)
            val day = r.monthDay ?: from.dayOfMonth
            day(here, day).takeIf { it > from } ?: day(here.plusMonths(r.interval.toLong()), day)
        }
        else -> {
            val month = r.month ?: from.monthValue
            val day = r.monthDay ?: from.dayOfMonth
            day(YearMonth.of(from.year, month), day).takeIf { it > from } ?: day(YearMonth.of(from.year + r.interval, month), day)
        }
    }

    /** Day [day] of the month, or its last day when it is shorter. */
    private fun day(m: YearMonth, day: Int): LocalDate = if (day == LAST_DAY) m.atEndOfMonth() else m.atDay(minOf(day, m.lengthOfMonth()))

    private fun nextWeekly(r: Rule, from: LocalDate): LocalDate {
        if (r.days.isEmpty()) return from.plusWeeks(r.interval.toLong())
        fun place(d: DayOfWeek) = (d.value - r.weekStart.value + 7) % 7
        val days = r.days.sortedBy(::place)
        val week = from.minusDays(place(from.dayOfWeek).toLong())
        // A later day in the same week, else the first day of the week [interval] weeks on.
        val later = days.firstOrNull { place(it) > place(from.dayOfWeek) }
        return if (later != null) week.plusDays(place(later).toLong()) else week.plusWeeks(r.interval.toLong()).plusDays(place(days.first()).toLong())
    }

    /** [r] with the day named when [date] is one that not every month (or year) has; else as it is. */
    private fun named(r: Rule, date: LocalDate): Rule {
        val day = date.dayOfMonth
        return when {
            r.monthDay != null -> r
            r.freq == "MONTHLY" && day > 28 -> r.copy(monthDay = if (day == 31) LAST_DAY else day)
            r.freq == "YEARLY" && r.month == null && date.month == Month.FEBRUARY && day == 29 -> r.copy(month = 2, monthDay = LAST_DAY)
            else -> r
        }
    }

    /** Whether [date] is the day the rule names ("on the last day", "on 15 June"); true when it names none. */
    fun fits(r: Rule, date: LocalDate): Boolean =
        (r.month == null || r.month == date.monthValue) && (r.monthDay == null || day(YearMonth.from(date), r.monthDay) == date)

    /** The task's first date with the rule [r]: [date] (null: none yet, then [today]), or for chosen weekdays the next of them. */
    fun firstDay(r: Rule, date: LocalDate?, today: LocalDate): LocalDate {
        val d = date ?: today
        if (r.freq != "WEEKLY" || r.days.isEmpty()) return d
        return (0L..6L).map(d::plusDays).first { it.dayOfWeek in r.days }
    }

    /** The dates after [first], at most [most]. */
    fun after(r: Rule, first: LocalDate, most: Int): List<LocalDate> {
        val rule = named(r, first)
        val out = ArrayList<LocalDate>()
        var d = first
        while (out.size < minOf(most, (r.count ?: Int.MAX_VALUE) - 1)) {
            d = next(rule, d)
            if (r.until != null && d > r.until) break
            out += d
        }
        return out
    }

    /**
     * The task [ics] with the rule [r] (null: it no longer repeats). A repeat needs a date: without one the task
     * becomes due on [firstDay]; with one that isn't a chosen weekday, its date moves to the next that is.
     */
    fun set(ics: String, r: Rule?, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        if (r == null) return ICalEdit.rrule(ics, null)
        val v = VTodo.parse(ics, zone) ?: return ics
        val date = v.due ?: v.start
        val old = date?.dayHere(zone)
        val first = firstDay(r, old, today)
        val time = if (date == null) TaskTime.Day(first) else date.plusDays(ChronoUnit.DAYS.between(old, first), zone)
        var s = ics
        if (time != date) s = if (v.due == null && v.start != null) ICalEdit.start(s, time) else ICalEdit.due(s, time)
        return ICalEdit.rrule(s, write(named(r, first), time, zone))
    }

    /**
     * To call after a task's due or start date was changed: without any date the repeat goes too (it can't be
     * worked out); and an UNTIL gets the form of the new date (a day, or a moment). Everything else stays.
     */
    fun dateChanged(ics: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val v = VTodo.parse(ics, zone) ?: return ics
        val rule = v.rrule ?: return ics
        val date = v.due ?: v.start ?: return ICalEdit.rrule(ics, null)
        val until = UNTIL.find(rule) ?: return ics
        val old = until.groupValues[1].uppercase()
        if ((old.length == 8) == date.allDay) return ics
        val day = untilDay(old, date.allDay, zone) ?: return ics
        return ICalEdit.rrule(ics, rule.replaceRange(until.groups[1]!!.range, writeUntil(day, date, zone)))
    }

    private val UNTIL = Regex("UNTIL=([0-9TZ]+)", RegexOption.IGNORE_CASE)

    /** The rule in words, for the task's page: "Every week on Mon, Wed", "Every 2 months", "Every day, 3 times left". */
    fun describe(rrule: String, allDay: Boolean = true, zone: ZoneId = ZoneId.systemDefault()): String =
        parse(rrule, allDay, zone)?.let(::describe) ?: "Repeats (a rule set in another app)"

    fun describe(r: Rule): String {
        val unit = when (r.freq) { "DAILY" -> "day"; "WEEKLY" -> "week"; "MONTHLY" -> "month"; else -> "year" }
        val every = if (r.interval == 1) "Every $unit" else "Every ${r.interval} ${unit}s"
        val month = r.month?.let { Month.of(it) }
        val on = when {
            r.days.isNotEmpty() -> " on " + r.days.joinToString(", ") { it.name.take(1) + it.name.substring(1, 3).lowercase() }
            month != null && r.monthDay == LAST_DAY -> " on the last day of " + name(month)
            month != null && r.monthDay != null -> " on ${r.monthDay} ${name(month)}"
            month != null -> " in " + name(month)
            r.monthDay == LAST_DAY -> " on the last day"
            r.monthDay != null -> " on day ${r.monthDay}"
            else -> ""
        }
        val end = when {
            r.count != null -> if (r.count == 1) ", last time" else ", ${r.count} times left"
            r.until != null -> ", until " + r.until.format(DAY)
            else -> ""
        }
        return every + on + end
    }

    private fun name(m: Month) = m.name.take(1) + m.name.drop(1).lowercase()

    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    private val DAYS = linkedMapOf(
        "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY,
        "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY,
    )
}
