package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The reminder sheet's choices (choice 17) and the plan of what rings when (choice 18). Pure, so the PC tests
 * cover the times; the app's scheduler only carries the plan out.
 */
object Reminders {
    /** In the order the sheet and the settings show them. The names are stored (default reminders): don't rename. */
    enum class Preset { AT_DUE, MINUTES_15, HOUR_1, DAY_BEFORE, DAY_1, DAYS_3, WEEK_1, WEEKS_2 }

    /**
     * The trigger written for [p]: always relative to the due date, so it moves with it. "N days before" is the same
     * time of day as the due time, or [allDayTime] for a date without a time.
     */
    fun trigger(p: Preset, due: TaskTime, phoneZone: ZoneId, dayBeforeAt: LocalTime, allDayTime: LocalTime = dayBeforeAt): VTodo.Trigger.Relative {
        fun days(n: Long) = Duration.ofDays(-n).plusSeconds(if (due is TaskTime.Day) allDayTime.toSecondOfDay().toLong() else 0)
        val offset = when (p) {
            Preset.DAY_1 -> days(1)
            Preset.DAYS_3 -> days(3)
            Preset.WEEK_1 -> days(7)
            Preset.WEEKS_2 -> days(14)
            Preset.AT_DUE -> Duration.ZERO
            Preset.MINUTES_15 -> Duration.ofMinutes(-15)
            Preset.HOUR_1 -> Duration.ofHours(-1)
            Preset.DAY_BEFORE -> when (due) {
                // Midnight of the due day minus 15 hours is 9:00 the day before.
                is TaskTime.Day -> Duration.ofDays(-1).plus(Duration.ofSeconds(dayBeforeAt.toSecondOfDay().toLong()))
                is TaskTime.At -> {
                    val at = due.instant(phoneZone)
                    val target = at.atZone(phoneZone).toLocalDate().minusDays(1).atTime(dayBeforeAt).atZone(phoneZone).toInstant()
                    Duration.between(at, target)
                }
            }
        }
        return VTodo.Trigger.Relative(offset, relatedToEnd = true)
    }

    /**
     * The reminders a task gets by itself when it gets its first due date (Settings → Default reminders): [presets],
     * unless it already has reminders. A task due on a day without a time gets "15 minutes" and "1 hour before" at
     * [allDayTime], not in the middle of the night. Ones whose time is already past at [now] are left out, but a
     * repeating task keeps them for its next dates.
     */
    fun addDefaults(ics: String, presets: Set<Preset>, now: Instant, phoneZone: ZoneId, allDayTime: LocalTime): String {
        val v = VTodo.parse(ics, phoneZone) ?: return ics
        val due = v.due ?: return ics
        if (presets.isEmpty() || v.alarms.isNotEmpty()) return ics
        return presets.sorted()
            .map { p -> if (due is TaskTime.Day && (p == Preset.MINUTES_15 || p == Preset.HOUR_1)) Preset.AT_DUE else p }
            .map { p -> trigger(p, due, phoneZone, LocalTime.of(9, 0), allDayTime) }
            .distinct()
            .filter { t -> v.rrule != null || AlarmTimes.ringAt(VTodo.Alarm(0, "DISPLAY", t), v, phoneZone, allDayTime)?.isAfter(now) == true }
            .fold(ics) { text, t -> ICalEdit.addAlarm(text, t, v.summary) }
    }

    /**
     * Whether [v] already has a reminder that rings when [t] would, to the minute: the same reminder, however it is
     * written (relative to the due date or the start, or at a fixed moment).
     */
    fun has(v: VTodo, t: VTodo.Trigger, phoneZone: ZoneId, allDayTime: LocalTime): Boolean {
        fun minute(a: VTodo.Alarm) = AlarmTimes.ringAt(a, v, phoneZone, allDayTime)?.truncatedTo(ChronoUnit.MINUTES)
        val at = minute(VTodo.Alarm(0, "DISPLAY", t)) ?: return false
        return v.alarms.any { a -> (a.action.equals("DISPLAY", true) || a.action.equals("AUDIO", true)) && minute(a) == at }
    }

    /**
     * The ready-made choices the reminder sheet offers for [v]: none without a due date, and none that [v] already
     * has ([has]). "Day before" is left out for a date without a time: "1 day before" rings then already.
     */
    fun offered(v: VTodo, phoneZone: ZoneId, dayBeforeAt: LocalTime, allDayTime: LocalTime): List<Preset> {
        val due = v.due ?: return emptyList()
        return Preset.entries.filter { p ->
            !(p == Preset.DAY_BEFORE && due is TaskTime.Day) && !has(v, trigger(p, due, phoneZone, dayBeforeAt, allDayTime), phoneZone, allDayTime)
        }
    }

    /** Alarms the phone rings: shown or sounded, with a time it can work out. Others are kept but not rung. */
    fun ringable(a: VTodo.Alarm, v: VTodo, phoneZone: ZoneId): Boolean =
        (a.action.equals("DISPLAY", true) || a.action.equals("AUDIO", true)) && AlarmTimes.ringAt(a, v, phoneZone) != null

    /**
     * One task as the planner sees it: its reminders are done with up to [handledUntil]; [snoozedUntil] rings once.
     * [anyAge]: what it missed rings however long ago (its list was hidden and is shown again).
     */
    data class Item(val taskId: Long, val v: VTodo?, val handledUntil: Long, val snoozedUntil: Long?, val anyAge: Boolean = false)

    /** When [v]'s reminders ring on the phone, past and future ones, in milliseconds. Empty for a done task. */
    fun times(v: VTodo?, phoneZone: ZoneId, allDayTime: LocalTime): List<Long> {
        if (v == null || v.done || v.cancelled) return emptyList()
        return v.alarms.filter { it.action.equals("DISPLAY", true) || it.action.equals("AUDIO", true) }
            .mapNotNull { AlarmTimes.ringAt(it, v, phoneZone, allDayTime)?.toEpochMilli() }
    }

    /**
     * What to do at [now]: [ring] the tasks with a reminder that came due (at most [maxLate] ago, else [quiet]: they
     * are marked done with, not rung), and set the next alarm at [next] (null: none).
     */
    data class Plan(val ring: List<Long>, val quiet: List<Long>, val next: Long?)

    fun plan(items: List<Item>, now: Long, phoneZone: ZoneId, allDayTime: LocalTime, maxLate: Duration = Duration.ofDays(1)): Plan {
        val ring = ArrayList<Long>()
        val quiet = ArrayList<Long>()
        var next: Long? = null
        for (it in items) {
            val times = buildList {
                val v = it.v
                if (v != null && !v.done && !v.cancelled) {
                    addAll(times(v, phoneZone, allDayTime).filter { t -> t > it.handledUntil })
                    it.snoozedUntil?.let(::add)
                }
            }
            val due = times.filter { t -> t <= now }
            if (due.isNotEmpty()) {
                if (it.anyAge || due.max() >= now - maxLate.toMillis()) ring += it.taskId else quiet += it.taskId
            }
            times.filter { t -> t > now }.minOrNull()?.let { t -> if (next == null || t < next!!) next = t }
        }
        return Plan(ring, quiet, next)
    }
}
