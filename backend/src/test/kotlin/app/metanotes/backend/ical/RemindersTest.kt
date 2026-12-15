package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class RemindersTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val nine = LocalTime.of(9, 0)

    private fun task(due: String?, vararg triggers: String, done: Boolean = false): VTodo {
        val ics = buildString {
            append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:test\r\nBEGIN:VTODO\r\nUID:a\r\nSUMMARY:T\r\n")
            if (done) append("STATUS:COMPLETED\r\n")
            if (due != null) append(due).append("\r\n")
            for (t in triggers) append("BEGIN:VALARM\r\nACTION:DISPLAY\r\nDESCRIPTION:T\r\n").append(t).append("\r\nEND:VALARM\r\n")
            append("END:VTODO\r\nEND:VCALENDAR\r\n")
        }
        return VTodo.parse(ics, paris)!!
    }

    private fun ms(s: String) = Instant.parse(s).toEpochMilli()

    @Test fun presetsAreRelativeToTheDueDate() {
        val timed = TaskTime.At(java.time.LocalDateTime.of(2026, 12, 14, 18, 0), TaskTime.Zone.Named("Europe/Paris", paris))
        assertEquals(Duration.ZERO, Reminders.trigger(Reminders.Preset.AT_DUE, timed, paris, nine).offset)
        assertEquals(Duration.ofMinutes(-15), Reminders.trigger(Reminders.Preset.MINUTES_15, timed, paris, nine).offset)
        assertEquals(Duration.ofHours(-1), Reminders.trigger(Reminders.Preset.HOUR_1, timed, paris, nine).offset)
        // 18:00 on the 14th → 9:00 on the 13th: 33 hours before.
        assertEquals(Duration.ofHours(-33), Reminders.trigger(Reminders.Preset.DAY_BEFORE, timed, paris, nine).offset)
        val allDay = TaskTime.Day(java.time.LocalDate.of(2026, 12, 14))
        assertEquals(Duration.ofHours(-15), Reminders.trigger(Reminders.Preset.DAY_BEFORE, allDay, paris, nine).offset)
        // Written and read back, the trigger lands where the sheet said.
        val ics = ICalEdit.addAlarm(ICalEdit.due(ICalEdit.newTask("T", Instant.EPOCH, "u"), timed), Reminders.trigger(Reminders.Preset.DAY_BEFORE, timed, paris, nine), "T")
        val v = VTodo.parse(ics, paris)!!
        assertEquals(Instant.parse("2026-12-13T08:00:00Z"), AlarmTimes.ringAt(v.alarms.single(), v, paris))
    }

    @Test fun planRingsWhatCameDueAndSetsTheNext() {
        val a = task("DUE:20261214T170000Z", "TRIGGER;RELATED=END:-PT30M", "TRIGGER;RELATED=END:PT0S")
        val items = listOf(Reminders.Item(1, a, handledUntil = 0, snoozedUntil = null))
        // Before both: nothing rings, next is 16:30.
        assertEquals(Reminders.Plan(emptyList(), emptyList(), ms("2026-12-14T16:30:00Z")), Reminders.plan(items, ms("2026-12-14T16:00:00Z"), paris, nine))
        // At 16:30: rings, next is 17:00.
        assertEquals(Reminders.Plan(listOf(1L), emptyList(), ms("2026-12-14T17:00:00Z")), Reminders.plan(items, ms("2026-12-14T16:30:00Z"), paris, nine))
        // Handled up to 16:30: only 17:00 is left.
        // Two weeks late: passed over, but not when its list was hidden meanwhile; then once, not per reminder.
        val late = ms("2026-12-28T12:00:00Z")
        assertEquals(Reminders.Plan(emptyList(), listOf(1L), null), Reminders.plan(items, late, paris, nine))
        assertEquals(Reminders.Plan(listOf(1L), emptyList(), null), Reminders.plan(items.map { it.copy(anyAge = true) }, late, paris, nine))
        val handled = listOf(Reminders.Item(1, a, handledUntil = ms("2026-12-14T16:30:00Z"), snoozedUntil = null))
        assertEquals(Reminders.Plan(emptyList(), emptyList(), ms("2026-12-14T17:00:00Z")), Reminders.plan(handled, ms("2026-12-14T16:45:00Z"), paris, nine))
    }

    @Test fun missedForMoreThanADayIsQuietAndDoneTasksNeverRing() {
        val a = task("DUE:20261210T170000Z", "TRIGGER;RELATED=END:PT0S")
        val done = task("DUE:20261214T170000Z", "TRIGGER;RELATED=END:PT0S", done = true)
        val p = Reminders.plan(listOf(Reminders.Item(1, a, 0, null), Reminders.Item(2, done, 0, null)), ms("2026-12-14T17:00:00Z"), paris, nine)
        assertEquals(Reminders.Plan(emptyList(), listOf(1L), null), p)
    }

    @Test fun snoozeRingsOnceMore() {
        val a = task("DUE:20261214T170000Z", "TRIGGER;RELATED=END:PT0S")
        val snoozed = listOf(Reminders.Item(1, a, handledUntil = ms("2026-12-14T17:00:00Z"), snoozedUntil = ms("2026-12-14T17:15:00Z")))
        assertEquals(Reminders.Plan(emptyList(), emptyList(), ms("2026-12-14T17:15:00Z")), Reminders.plan(snoozed, ms("2026-12-14T17:05:00Z"), paris, nine))
        assertEquals(listOf(1L), Reminders.plan(snoozed, ms("2026-12-14T17:15:00Z"), paris, nine).ring)
    }

    @Test fun allDayAtDueTimeUsesTheSetting() {
        val a = task("DUE;VALUE=DATE:20261215", "TRIGGER;RELATED=END:PT0S")
        val p = Reminders.plan(listOf(Reminders.Item(1, a, 0, null)), ms("2026-12-14T12:00:00Z"), paris, LocalTime.of(7, 30))
        assertEquals(ms("2026-12-15T06:30:00Z"), p.next)
    }
}
