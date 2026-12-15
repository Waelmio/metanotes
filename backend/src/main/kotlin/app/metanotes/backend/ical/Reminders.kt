package app.metanotes.backend.ical

import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId

/**
 * The reminder sheet's choices (choice 17) and the plan of what rings when (choice 18). Pure, so the PC tests
 * cover the times; the app's scheduler only carries the plan out.
 */
object Reminders {
    enum class Preset { AT_DUE, MINUTES_15, HOUR_1, DAY_BEFORE }

    /** The trigger written for [p]: always relative to the due date, so it moves with it. */
    fun trigger(p: Preset, due: TaskTime, phoneZone: ZoneId, dayBeforeAt: LocalTime): VTodo.Trigger.Relative {
        val offset = when (p) {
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

    /** Alarms the phone rings: shown or sounded, with a time it can work out. Others are kept but not rung. */
    fun ringable(a: VTodo.Alarm, v: VTodo, phoneZone: ZoneId): Boolean =
        (a.action.equals("DISPLAY", true) || a.action.equals("AUDIO", true)) && AlarmTimes.ringAt(a, v, phoneZone) != null

    /** One task as the planner sees it: its reminders are done with up to [handledUntil]; [snoozedUntil] rings once. */
    data class Item(val taskId: Long, val v: VTodo?, val handledUntil: Long, val snoozedUntil: Long?)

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
                    for (a in v.alarms) {
                        if (!a.action.equals("DISPLAY", true) && !a.action.equals("AUDIO", true)) continue
                        val t = AlarmTimes.ringAt(a, v, phoneZone, allDayTime)?.toEpochMilli() ?: continue
                        if (t > it.handledUntil) add(t)
                    }
                    it.snoozedUntil?.let(::add)
                }
            }
            val due = times.filter { t -> t <= now }
            if (due.isNotEmpty()) {
                if (due.max() >= now - maxLate.toMillis()) ring += it.taskId else quiet += it.taskId
            }
            times.filter { t -> t > now }.minOrNull()?.let { t -> if (next == null || t < next!!) next = t }
        }
        return Plan(ring, quiet, next)
    }
}
