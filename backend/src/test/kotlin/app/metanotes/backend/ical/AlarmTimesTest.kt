package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AlarmTimesTest {
    private val paris = ZoneId.of("Europe/Paris")

    private fun task(due: String?, start: String? = null, vararg alarms: String): VTodo {
        val ics = buildString {
            append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:test\r\nBEGIN:VTODO\r\nUID:a\r\nSUMMARY:T\r\n")
            if (due != null) append(due).append("\r\n")
            if (start != null) append(start).append("\r\n")
            for (a in alarms) append("BEGIN:VALARM\r\nACTION:DISPLAY\r\nDESCRIPTION:T\r\n").append(a).append("\r\nEND:VALARM\r\n")
            append("END:VTODO\r\nEND:VCALENDAR\r\n")
        }
        return VTodo.parse(ics, paris)!!
    }

    private fun at(v: VTodo, i: Int = 0, allDay: LocalTime = LocalTime.of(9, 0)) = AlarmTimes.ringAt(v.alarms[i], v, paris, allDay)

    @Test fun relativeToTheDueTime() {
        val v = task("DUE;TZID=Europe/Paris:20261214T180000", null, "TRIGGER;RELATED=END:-PT30M", "TRIGGER;RELATED=END:PT0S")
        assertEquals(Instant.parse("2026-12-14T16:30:00Z"), at(v, 0))
        assertEquals(Instant.parse("2026-12-14T17:00:00Z"), at(v, 1))
    }

    @Test fun allDayDueUsesTheAllDayTimeOnlyForAtDueTime() {
        val v = task("DUE;VALUE=DATE:20261214", null, "TRIGGER;RELATED=END:PT0S", "TRIGGER;RELATED=END:-PT15H")
        assertEquals(Instant.parse("2026-12-14T07:30:00Z"), at(v, 0, LocalTime.of(8, 30)))
        // "Day before at 9:00": midnight minus 15 hours.
        assertEquals(Instant.parse("2026-12-13T08:00:00Z"), at(v, 1))
    }

    @Test fun relativeToTheStartWithoutRelated() {
        val v = task("DUE:20261220T120000Z", "DTSTART:20261214T080000Z", "TRIGGER:-PT1H")
        assertEquals(Instant.parse("2026-12-14T07:00:00Z"), at(v))
        // No start: the due date stands in.
        val w = task("DUE:20261220T120000Z", null, "TRIGGER:-PT1H")
        assertEquals(Instant.parse("2026-12-20T11:00:00Z"), at(w))
    }

    @Test fun fixedTimeAndNoDate() {
        val v = task(null, null, "TRIGGER;VALUE=DATE-TIME:20261215T070000Z", "TRIGGER;RELATED=END:-PT15M")
        assertEquals(Instant.parse("2026-12-15T07:00:00Z"), at(v, 0))
        assertNull(at(v, 1))
        assertEquals(Duration.ofMinutes(-15), (v.alarms[1].trigger as VTodo.Trigger.Relative).offset)
    }
}
