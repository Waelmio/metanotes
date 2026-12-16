package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * When a task's reminder rings (choice 17). A reminder relative to the due date (`RELATED=END`) or to the start
 * counts from that moment; for an all-day date that moment is the day's start, except a reminder right at the date
 * ("At due time"), which rings at [allDayTime] (Settings → All-day reminder time). A fixed reminder rings at its time.
 */
object AlarmTimes {
    fun ringAt(a: VTodo.Alarm, v: VTodo, phoneZone: ZoneId, allDayTime: LocalTime = LocalTime.of(9, 0)): Instant? =
        when (val t = a.trigger) {
            null -> null
            is VTodo.Trigger.Absolute -> t.at
            is VTodo.Trigger.Relative -> {
                val base = if (t.relatedToEnd) v.due else v.start ?: v.due
                when (base) {
                    null -> null
                    is TaskTime.Day ->
                        if (t.offset.isZero) base.date.atTime(allDayTime).atZone(phoneZone).toInstant()
                        else base.date.atStartOfDay().plus(t.offset).atZone(phoneZone).toInstant()
                    is TaskTime.At ->
                        // Whole days are days on the calendar (RFC 5545): the same time of day, also when the clocks change in between.
                        if (t.offset == Duration.ofDays(t.offset.toDays())) base.instant(phoneZone).atZone(phoneZone).plusDays(t.offset.toDays()).toInstant()
                        else base.instant(phoneZone).plus(t.offset)
                }
            }
        }
}
