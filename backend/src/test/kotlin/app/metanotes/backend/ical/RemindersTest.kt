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

    @Test fun daysAndWeeksBeforeAreTheSameTimeOfDay() {
        val days = listOf(Reminders.Preset.DAY_1 to 1L, Reminders.Preset.DAYS_3 to 3L, Reminders.Preset.WEEK_1 to 7L, Reminders.Preset.WEEKS_2 to 14L)
        val eight = LocalTime.of(8, 0)
        // Due 1 April 2026 at 18:00: the clocks in Paris change on 29 March, in between.
        val timed = TaskTime.At(java.time.LocalDateTime.of(2026, 4, 1, 18, 0), TaskTime.Zone.Named("Europe/Paris", paris))
        val allDay = TaskTime.Day(java.time.LocalDate.of(2026, 4, 1))
        for ((p, n) in days) {
            fun rings(due: TaskTime): java.time.LocalDateTime {
                val ics = ICalEdit.addAlarm(ICalEdit.due(ICalEdit.newTask("T", Instant.EPOCH, "u"), due), Reminders.trigger(p, due, paris, eight), "T")
                val v = VTodo.parse(ics, paris)!!
                return AlarmTimes.ringAt(v.alarms.single(), v, paris, eight)!!.atZone(paris).toLocalDateTime()
            }
            assertEquals(java.time.LocalDateTime.of(2026, 4, 1, 18, 0).minusDays(n), rings(timed), "$p")
            // A day without a time: at the time for all-day tasks.
            assertEquals(java.time.LocalDateTime.of(2026, 4, 1, 8, 0).minusDays(n), rings(allDay), "$p")
        }
        assertEquals("-P7D", TaskTime.writeDuration(Reminders.trigger(Reminders.Preset.WEEK_1, timed, paris, nine).offset))
    }

    private val eightOClock = LocalTime.of(8, 0)

    /** When the default reminders ring that a task due at [due] gets at 12:00 on 10 December 2026. */
    private fun defaults(due: TaskTime?, vararg presets: Reminders.Preset, edit: (String) -> String = { it }): List<String> {
        val ics = edit(ICalEdit.newTask("T", Instant.EPOCH, "u").let { if (due == null) it else ICalEdit.due(it, due) })
        val v = VTodo.parse(Reminders.addDefaults(ics, presets.toSet(), Instant.parse("2026-12-10T11:00:00Z"), paris, eightOClock), paris)!!
        return v.alarms.map { AlarmTimes.ringAt(it, v, paris, eightOClock)!!.atZone(paris).toLocalDateTime().toString() }
    }

    @Test fun defaultRemindersOfATask() {
        val timed = TaskTime.At(java.time.LocalDateTime.of(2026, 12, 14, 18, 0), TaskTime.Zone.Named("Europe/Paris", paris))
        val allDay = TaskTime.Day(java.time.LocalDate.of(2026, 12, 14))
        assertEquals(listOf("2026-12-14T17:00", "2026-12-11T18:00"), defaults(timed, Reminders.Preset.DAYS_3, Reminders.Preset.HOUR_1))
        // The week before is past: left out. A repeating task keeps it, for its next dates.
        assertEquals(listOf("2026-12-14T18:00"), defaults(timed, Reminders.Preset.AT_DUE, Reminders.Preset.WEEK_1))
        assertEquals(listOf("2026-12-14T18:00", "2026-12-07T18:00"), defaults(timed, Reminders.Preset.AT_DUE, Reminders.Preset.WEEK_1) { ICalEdit.rrule(it, "FREQ=WEEKLY") })
        // All-day: once at the time for all-day tasks, never around midnight.
        assertEquals(listOf("2026-12-14T08:00"), defaults(allDay, Reminders.Preset.AT_DUE, Reminders.Preset.MINUTES_15, Reminders.Preset.HOUR_1))
        assertEquals(listOf("2026-12-13T08:00"), defaults(allDay, Reminders.Preset.DAY_1))
        // Nothing without a due date, without a choice, or beside a reminder that is there already.
        assertEquals(emptyList<String>(), defaults(null, Reminders.Preset.AT_DUE))
        assertEquals(emptyList<String>(), defaults(timed))
        assertEquals(listOf("2026-12-14T17:30"), defaults(timed, Reminders.Preset.AT_DUE) { ICalEdit.addAlarm(it, VTodo.Trigger.Relative(Duration.ofMinutes(-30), true), "T") })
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

    @Test fun theSheetOffersOnlyWhatTheTaskHasNot() {
        val due = "DUE;TZID=Europe/Paris:20261214T180000"
        val all = Reminders.Preset.entries
        assertEquals(all, Reminders.offered(task(due), paris, nine))
        // "1 hour before", once written relative to the due date and once as the same fixed moment (17:00 in Paris).
        val relative = task(due, "TRIGGER;RELATED=END:-PT1H")
        val fixed = task(due, "TRIGGER;VALUE=DATE-TIME:20261214T160000Z")
        assertEquals(all - Reminders.Preset.HOUR_1, Reminders.offered(relative, paris, nine))
        assertEquals(all - Reminders.Preset.HOUR_1, Reminders.offered(fixed, paris, nine))
        // "Day before 9:00" is 33 hours before; "1 day before" is the same time the day before.
        val dayBefore = task(due, "TRIGGER;RELATED=END:-PT33H", "TRIGGER;RELATED=END:-P1D")
        assertEquals(all - Reminders.Preset.DAY_BEFORE - Reminders.Preset.DAY_1, Reminders.offered(dayBefore, paris, nine))
        // A reminder that isn't shown or sounded (an e-mail) doesn't count.
        val mail = VTodo.parse(
            "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:test\r\nBEGIN:VTODO\r\nUID:a\r\nSUMMARY:T\r\n$due\r\n" +
                "BEGIN:VALARM\r\nACTION:EMAIL\r\nTRIGGER;RELATED=END:-PT1H\r\nEND:VALARM\r\nEND:VTODO\r\nEND:VCALENDAR\r\n",
            paris,
        )!!
        assertEquals(all, Reminders.offered(mail, paris, nine))
        // Every choice set: none is offered (the sheet then shows only "Pick a date and time").
        val timed = task(due).due!!
        val full = all.fold(ICalEdit.due(ICalEdit.newTask("T", Instant.EPOCH, "u"), timed)) { ics, p ->
            ICalEdit.addAlarm(ics, Reminders.trigger(p, timed, paris, nine), "T")
        }.let { VTodo.parse(it, paris)!! }
        assertEquals(emptyList<Reminders.Preset>(), Reminders.offered(full, paris, nine))
        // No due date: no ready-made choice.
        assertEquals(emptyList<Reminders.Preset>(), Reminders.offered(task(null), paris, nine))
    }

    @Test fun theDayBeforeIsAtTheAllDayReminderTime() {
        // Settings → All-day reminder time at 8:00: "Day before" rings at 8:00 the day before, from the sheet or as a default.
        val timed = TaskTime.At(java.time.LocalDateTime.of(2026, 12, 14, 18, 0), TaskTime.Zone.Named("Europe/Paris", paris))
        assertEquals(Duration.ofHours(-34), Reminders.trigger(Reminders.Preset.DAY_BEFORE, timed, paris, eightOClock).offset)
        assertEquals(listOf("2026-12-13T08:00"), defaults(timed, Reminders.Preset.DAY_BEFORE))
        // One at 9:00 the day before (set when the setting was 9:00) is another moment: the 8:00 choice stays offered.
        val due = "DUE;TZID=Europe/Paris:20261214T180000"
        assertEquals(true, Reminders.offered(task(due, "TRIGGER;RELATED=END:-PT33H"), paris, eightOClock).contains(Reminders.Preset.DAY_BEFORE))
        assertEquals(false, Reminders.offered(task(due, "TRIGGER;RELATED=END:-PT34H"), paris, eightOClock).contains(Reminders.Preset.DAY_BEFORE))
    }

    @Test fun aReminderAtTheSameMomentIsAlreadyThere() {
        val due = "DUE;TZID=Europe/Paris:20261214T180000"
        val v = task(due, "TRIGGER;RELATED=END:-PT15M")
        assertEquals(true, Reminders.has(v, VTodo.Trigger.Absolute(Instant.parse("2026-12-14T16:45:00Z")), paris, nine))
        assertEquals(true, Reminders.has(v, VTodo.Trigger.Absolute(Instant.parse("2026-12-14T16:45:30Z")), paris, nine))
        assertEquals(false, Reminders.has(v, VTodo.Trigger.Absolute(Instant.parse("2026-12-14T16:46:00Z")), paris, nine))
        assertEquals(false, Reminders.has(v, VTodo.Trigger.Relative(Duration.ofMinutes(-30), relatedToEnd = true), paris, nine))
        // A date without a time: "At due time" rings at the all-day time, so a fixed 9:00 on that day is the same.
        val allDay = task("DUE;VALUE=DATE:20261214", "TRIGGER;RELATED=END:PT0S")
        assertEquals(true, Reminders.has(allDay, VTodo.Trigger.Absolute(Instant.parse("2026-12-14T08:00:00Z")), paris, nine))
        assertEquals(false, Reminders.offered(allDay, paris, nine).contains(Reminders.Preset.AT_DUE))
    }
}
