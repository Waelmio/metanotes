package app.metanotes.backend.ical

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Repeating tasks (choice 16 in phase3-choices.md): the rule is shown in words and kept as it is; ticking a task
 * with a simple rule moves it to its next date instead of closing it. Simple = FREQ DAILY / WEEKLY / MONTHLY /
 * YEARLY with INTERVAL, COUNT, UNTIL and, for WEEKLY, BYDAY without numbers. Anything else is "not simple" and
 * the task is closed like Nextcloud Tasks does.
 */
object Repeats {
    data class Rule(
        val freq: String,
        val interval: Int,
        val count: Int?,
        val until: LocalDate?,
        /** For WEEKLY: the days, Monday first. Empty = the day of the task's date. */
        val days: List<DayOfWeek>,
    )

    /** The rule if it is simple enough, else null. */
    fun parse(rrule: String): Rule? {
        val parts = rrule.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().uppercase() to it[1].trim().uppercase() } }.toMap()
        val freq = parts["FREQ"] ?: return null
        if (freq !in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")) return null
        if (parts.keys.any { it !in setOf("FREQ", "INTERVAL", "COUNT", "UNTIL", "BYDAY", "WKST") }) return null
        val days = parts["BYDAY"]?.split(',')?.map { d -> DAYS[d.trim()] ?: return null } ?: emptyList()
        if (days.isNotEmpty() && freq != "WEEKLY") return null
        return Rule(
            freq = freq,
            interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            count = parts["COUNT"]?.toIntOrNull(),
            until = parts["UNTIL"]?.let { u -> runCatching { LocalDate.parse(u.take(8), TaskTime.DATE) }.getOrNull() },
            days = days.sorted(),
        )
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

    /** The next date after [from] (the task's due date, else its start). */
    fun next(rrule: String, from: LocalDate): Next {
        val r = parse(rrule) ?: return Next.NotSimple
        if (r.count != null && r.count <= 1) return Next.Ended
        val next = when (r.freq) {
            "DAILY" -> from.plusDays(r.interval.toLong())
            "MONTHLY" -> from.plusMonths(r.interval.toLong())
            "YEARLY" -> from.plusYears(r.interval.toLong())
            else -> nextWeekly(r, from)
        }
        if (r.until != null && next.isAfter(r.until)) return Next.Ended
        val newRule = if (r.count != null) rrule.replace(Regex("COUNT=\\d+", RegexOption.IGNORE_CASE), "COUNT=${r.count - 1}") else rrule
        return Next.Moved(ChronoUnit.DAYS.between(from, next), newRule)
    }

    private fun nextWeekly(r: Rule, from: LocalDate): LocalDate {
        if (r.days.isEmpty()) return from.plusWeeks(r.interval.toLong())
        // A later day in the same week, else the first day of the week [interval] weeks on.
        r.days.firstOrNull { it > from.dayOfWeek }?.let { return from.plusDays((it.value - from.dayOfWeek.value).toLong()) }
        val monday = from.minusDays((from.dayOfWeek.value - 1).toLong()).plusWeeks(r.interval.toLong())
        return monday.plusDays((r.days.first().value - 1).toLong())
    }

    /** The rule in words, for the task's page: "Every week on Mon, Wed", "Every 2 months", "Every day, 3 more times". */
    fun describe(rrule: String): String {
        val r = parse(rrule) ?: return "Repeats (a rule set in another app)"
        val unit = when (r.freq) { "DAILY" -> "day"; "WEEKLY" -> "week"; "MONTHLY" -> "month"; else -> "year" }
        val every = if (r.interval == 1) "Every $unit" else "Every ${r.interval} ${unit}s"
        val on = if (r.days.isNotEmpty()) " on " + r.days.joinToString(", ") { it.name.take(1) + it.name.substring(1, 3).lowercase() } else ""
        val end = when {
            r.count != null -> if (r.count == 1) ", last time" else ", ${r.count} times left"
            r.until != null -> ", until ${r.until}"
            else -> ""
        }
        return every + on + end
    }

    private val DAYS = mapOf(
        "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY,
        "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY,
    )
}
