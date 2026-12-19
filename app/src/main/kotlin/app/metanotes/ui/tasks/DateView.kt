package app.metanotes.ui.tasks

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/** The tabs of the page by date, in their order. */
enum class DateTab { ALL, TODAY, OVERDUE, DAYS }

/** The days from [from] to [to], both included. */
data class DayRange(val from: LocalDate, val to: LocalDate) {
    init { require(from <= to) }

    val single: Boolean get() = from == to
    val days: Int get() = (to.toEpochDay() - from.toEpochDay()).toInt() + 1
    operator fun contains(d: LocalDate) = d in from..to

    companion object {
        /** "This week": today and the six days after it. */
        fun week(today: LocalDate) = DayRange(today, today.plusDays(6))

        /** The first of the seven days that [d] stands among in the strip: weeks are counted from [today]. */
        fun stripOf(d: LocalDate, today: LocalDate): LocalDate =
            today.plusDays(Math.floorDiv(d.toEpochDay() - today.toEpochDay(), 7L) * 7)
    }
}

/**
 * What the page by date shows: a tab, and the days picked in the last one. [picked] null is "This week", which moves
 * on with the day.
 */
data class DateView(val tab: DateTab, val picked: DayRange? = null) {
    fun range(today: LocalDate): DayRange = picked ?: DayRange.week(today)

    /** A tab was tapped; the last one again goes back to "This week". */
    fun tapTab(t: DateTab): DateView = if (t == DateTab.DAYS && tab == DateTab.DAYS) copy(picked = null) else copy(tab = t)

    /**
     * A day was tapped: after a single day, all from the one to the other; otherwise a new start with that day. The
     * picked day itself again: back to "This week".
     */
    fun tapDay(day: LocalDate, today: LocalDate): DateView {
        val one = picked?.takeIf { it.single }?.from
        val next = when (one) {
            null -> DayRange(day, day)
            day -> null
            else -> DayRange(minOf(one, day), maxOf(one, day))
        }
        return copy(picked = next.takeIf { it != DayRange.week(today) })
    }

    /** The due date of a task added here: today on "Today", the day when a single one is picked. */
    fun newTaskDay(today: LocalDate): LocalDate? = when (tab) {
        DateTab.TODAY -> today
        DateTab.DAYS -> picked?.takeIf { it.single }?.from
        else -> null
    }

    companion object {
        val Saver: Saver<DateView, Any> = listSaver(
            save = { listOfNotNull(it.tab.ordinal.toLong(), it.picked?.from?.toEpochDay(), it.picked?.to?.toEpochDay()) },
            restore = { s ->
                DateView(DateTab.entries[s[0].toInt()], if (s.size == 3) DayRange(LocalDate.ofEpochDay(s[1]), LocalDate.ofEpochDay(s[2])) else null)
            },
        )
    }
}

/** Open tasks due on one day, for the dots in the calendar; [late]: how many of them are late. */
data class DayCount(val all: Int, val late: Int)

/** The names of days, ranges and months on the page by date, in the phone's language. */
object DayNames {
    /** A day so far away that its year has to be said ("1 Jan" in December is simply the next one). */
    private fun far(d: LocalDate, today: LocalDate) = d.year != today.year && abs(ChronoUnit.DAYS.between(today, d)) > 180

    private fun LocalDate.text(pattern: String, locale: Locale) = format(DateTimeFormatter.ofPattern(pattern, locale))

    /** For the tab: "Tue 22" (a day of this month), "Fri 1 Jan", "22–25 Dec", "24 Dec–2 Jan". */
    fun range(r: DayRange, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        if (r.single) return if (monthOf(r.to) == monthOf(today)) r.to.text("EEE d", locale) else day(r.to, today, locale)
        val farEnd = far(r.to, today)
        val start = when {
            monthOf(r.from) == monthOf(r.to) -> "d"
            r.from.year != r.to.year && (farEnd || far(r.from, today)) -> "d MMM yyyy"
            else -> "d MMM"
        }
        return r.from.text(start, locale) + "–" + r.to.text(if (farEnd) "d MMM yyyy" else "d MMM", locale)
    }

    /** "Tue 22 Dec", with the year when the day is far away. */
    fun day(d: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String =
        d.text(if (far(d, today)) "EEE d MMM yyyy" else "EEE d MMM", locale)

    /** A heading over a day's tasks: "Today · Sat 19 Dec", "Tomorrow · Sun 20 Dec", "Tue 22 Dec". */
    fun heading(d: LocalDate, today: LocalDate, words: DueWords = DueWords(), locale: Locale = Locale.getDefault()): String {
        val name = day(d, today, locale)
        return when (d) {
            today -> "${words.today} · $name"
            today.plusDays(1) -> "${words.tomorrow} · $name"
            else -> name
        }
    }

    /** For screen readers: "Today, Saturday 19 December", "Tuesday 22 December". */
    fun spoken(d: LocalDate, today: LocalDate, words: DueWords = DueWords(), locale: Locale = Locale.getDefault()): String {
        val name = d.text(if (d.year == today.year) "EEEE d MMMM" else "EEEE d MMMM yyyy", locale)
        return if (d == today) "${words.today}, $name" else name
    }

    /** Over the strip that starts at [first]: "December", "Dec – Jan 2027", "January 2027". */
    fun strip(first: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        val last = first.plusDays(6)
        val year = if (last.year == today.year) "" else " yyyy"
        return if (first.month == last.month) last.text("LLLL$year", locale) else first.text("LLL", locale) + " – " + last.text("LLL$year", locale)
    }

    /** Over the month: "December 2026". */
    fun month(first: LocalDate, locale: Locale = Locale.getDefault()): String = first.text("LLLL yyyy", locale)

    /** "Sat", over a day of the strip. */
    fun short(d: LocalDate, locale: Locale = Locale.getDefault()): String = d.dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, locale)

    private fun monthOf(d: LocalDate) = java.time.YearMonth.from(d)
}
