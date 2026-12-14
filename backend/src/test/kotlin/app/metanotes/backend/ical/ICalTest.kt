package app.metanotes.backend.ical

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app's own iCalendar reading and line editing. The sample tasks below are written in the style of the
 * apps that share a Nextcloud's task lists (written for these tests, not copied from those apps).
 */
class ICalTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val now = Instant.parse("2026-12-14T10:00:00Z")

    private fun crlf(s: String) = s.trimIndent().replace("\n", "\r\n") + "\r\n"

    /** Nextcloud Tasks style: subtask link without RELTYPE, hidden subtasks, a sort order. */
    private val nextcloudTasks = crlf("""
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:-//Nextcloud Tasks v0.16.1
        BEGIN:VTODO
        UID:6c1e7a4d-0b1e-4bb0-9a3b-2f8c1e5d9a10
        CREATED:20261201T080000
        LAST-MODIFIED:20261210T090000
        DTSTAMP:20261210T090000
        SUMMARY:Plan the weekend trip
        PRIORITY:5
        STATUS:NEEDS-ACTION
        DUE;VALUE=DATE:20261218
        X-OC-HIDESUBTASKS:1
        X-APPLE-SORT-ORDER:705938400
        RELATED-TO:9f2d7e3a-77aa-4c1e-a1b2-c3d4e5f60718
        END:VTODO
        END:VCALENDAR
    """)

    /** Thunderbird style: TZID with a VTIMEZONE, an alarm before the due time, its own X- fields, a long folded description. */
    private val thunderbird = crlf("""
        BEGIN:VCALENDAR
        PRODID:-//Mozilla.org/NONSGML Mozilla Calendar V1.1//EN
        VERSION:2.0
        BEGIN:VTIMEZONE
        TZID:Europe/Paris
        BEGIN:STANDARD
        TZOFFSETFROM:+0200
        TZOFFSETTO:+0100
        TZNAME:CET
        DTSTART:19701025T030000
        RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10
        END:STANDARD
        END:VTIMEZONE
        BEGIN:VTODO
        CREATED:20261203T090000Z
        LAST-MODIFIED:20261203T091500Z
        DTSTAMP:20261203T091500Z
        UID:a3b0c2f4-1111-4c5d-8e9f-0a1b2c3d4e5f
        SUMMARY:Fix the bike brake
        CATEGORIES:bike,errands
        LOCATION:Garage
        DESCRIPTION:Front brake squeaks when wet. Shop said pads are cheap\, maybe 
         15 € a pair. Look at the cable too\; it might be stretched after the win
         ter.
        DUE;TZID=Europe/Paris:20261214T180000
        SEQUENCE:3
        X-MOZ-GENERATION:4
        X-SOMEAPP-COLOUR;VALUE=TEXT:teal
        BEGIN:VALARM
        ACTION:DISPLAY
        TRIGGER;VALUE=DURATION;RELATED=END:-PT30M
        DESCRIPTION:Default Mozilla Description
        END:VALARM
        BEGIN:VALARM
        ACTION:EMAIL
        ATTENDEE:mailto:someone@example.org
        TRIGGER:-PT1H
        DESCRIPTION:Mail me
        SUMMARY:Reminder
        END:VALARM
        END:VTODO
        END:VCALENDAR
    """)

    /** Tasks.org / DAVx5 style: RELTYPE=PARENT, completed, a weekly repeat, start date, URL and attachment. */
    private val tasksOrg = crlf("""
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:+//IDN tasks.org//android-140101//EN
        BEGIN:VTODO
        DTSTAMP:20261210T120000Z
        UID:4815162342
        CREATED:20261201T100000Z
        LAST-MODIFIED:20261210T120000Z
        SUMMARY:Water the plants
        RRULE:FREQ=WEEKLY;BYDAY=MO,TH
        DTSTART;VALUE=DATE:20261214
        DUE;VALUE=DATE:20261214
        RELATED-TO;RELTYPE=PARENT:home-chores
        URL:https://example.org/plants
        ATTACH;FMTTYPE=image/jpeg:https://example.org/ficus.jpg
        STATUS:COMPLETED
        COMPLETED:20261210T120000Z
        PERCENT-COMPLETE:100
        END:VTODO
        END:VCALENDAR
    """)

    /** Apple Reminders style, and only LF line ends (as a CalDAV REPORT answer arrives). */
    private val appleLf = """
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:-//Apple Inc.//iOS 18.2//EN
        CALSCALE:GREGORIAN
        BEGIN:VTODO
        CREATED:20261212T081011Z
        UID:11223344-5566-7788-99AA-BBCCDDEEFF00
        DTSTAMP:20261212T081011Z
        SUMMARY:Buy AA batteries
        DUE:20261215T080000Z
        X-APPLE-SORT-ORDER:12
        BEGIN:VALARM
        UID:A1B2C3
        X-WR-ALARMUID:A1B2C3
        ACTION:DISPLAY
        DESCRIPTION:Reminder
        TRIGGER;VALUE=DATE-TIME:20261215T074500Z
        END:VALARM
        END:VTODO
        END:VCALENDAR
    """.trimIndent() + "\n"

    @Test fun readsWhatEachAppWrites() {
        val nc = VTodo.parse(nextcloudTasks, paris)!!
        assertEquals("Plan the weekend trip", nc.summary)
        assertEquals(5, nc.priority)
        assertEquals(TaskTime.Day(LocalDate.of(2026, 12, 18)), nc.due)
        assertTrue(nc.hideSubtasks)
        assertEquals(705938400L, nc.sortOrder)
        assertEquals("9f2d7e3a-77aa-4c1e-a1b2-c3d4e5f60718", nc.parentUid)
        assertFalse(nc.done)

        val tb = VTodo.parse(thunderbird, paris)!!
        assertEquals("Front brake squeaks when wet. Shop said pads are cheap, maybe 15 € a pair. Look at the cable too; it might be stretched after the winter.", tb.description)
        assertEquals(listOf("bike", "errands"), tb.categories)
        val due = assertIs<TaskTime.At>(tb.due)
        assertEquals(Instant.parse("2026-12-14T17:00:00Z"), due.instant(ZoneId.of("UTC")))
        assertEquals(2, tb.alarms.size)
        assertEquals(VTodo.Trigger.Relative(Duration.ofMinutes(-30), relatedToEnd = true), tb.alarms[0].trigger)
        assertEquals("EMAIL", tb.alarms[1].action)
        assertEquals("Garage", tb.kept.location)
        assertEquals(listOf("X-MOZ-GENERATION", "X-SOMEAPP-COLOUR"), tb.kept.other)
        assertEquals(1, tb.kept.otherAlarms)

        val to = VTodo.parse(tasksOrg, paris)!!
        assertTrue(to.done)
        assertEquals("home-chores", to.parentUid)
        assertEquals("FREQ=WEEKLY;BYDAY=MO,TH", to.rrule)
        assertEquals(1, to.kept.attachments)
        assertEquals("https://example.org/plants", to.kept.url)

        val ap = VTodo.parse(appleLf, paris)!!
        assertEquals(VTodo.Trigger.Absolute(Instant.parse("2026-12-15T07:45:00Z")), ap.alarms.single().trigger)
        assertEquals(TaskTime.At(LocalDateTime.of(2026, 12, 15, 8, 0), TaskTime.Zone.Utc), ap.due)
        assertNull(VTodo.parse("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:x\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"))
    }

    @Test fun anEditChangesOnlyItsOwnLines() {
        for (ics in listOf(nextcloudTasks, thunderbird, tasksOrg, appleLf)) {
            // Setting a field to what it already is changes nothing at all.
            val v = VTodo.parse(ics, paris)!!
            assertEquals(ics, ICalEdit.summary(ics, v.summary))
            // A change: every line that isn't about that field stays exactly as it was (folding and line ends included).
            val changed = ICalEdit.summary(ics, "A new title, with; marks\nand two lines")
            assertEquals("A new title, with; marks\nand two lines", VTodo.parse(changed, paris)!!.summary)
            assertEquals(linesWithout(ics, "SUMMARY"), linesWithout(changed, "SUMMARY"))
            val withDue = ICalEdit.due(ics, TaskTime.Day(LocalDate.of(2027, 1, 2)))
            assertEquals(linesWithout(ics, "DUE"), linesWithout(withDue, "DUE"))
            assertEquals(TaskTime.Day(LocalDate.of(2027, 1, 2)), VTodo.parse(withDue, paris)!!.due)
        }
        // The text's own line ends are kept for new lines too (LF stays LF until sending).
        val lf = ICalEdit.categories(appleLf, listOf("errands", "a,b"))
        assertFalse(lf.contains('\r'))
        assertEquals(listOf("errands", "a,b"), VTodo.parse(lf, paris)!!.categories)
        assertTrue(ICalText.forSending(lf).split("\r\n").none { it.contains('\n') })
    }

    @Test fun doneOpenPriorityParentAndTouch() {
        var t = ICalEdit.done(nextcloudTasks, true, now)
        var v = VTodo.parse(t, paris)!!
        assertTrue(v.done)
        assertEquals(now, v.completedAt)
        assertEquals(100, v.percent)
        t = ICalEdit.done(t, false, now)
        v = VTodo.parse(t, paris)!!
        assertFalse(v.done)
        assertNull(v.completedAt)
        assertNull(v.percent)
        assertEquals("NEEDS-ACTION", v.status)

        t = ICalEdit.priority(t, 1)
        assertEquals(1, VTodo.parse(t, paris)!!.priority)
        t = ICalEdit.priority(t, 0)
        assertFalse(t.contains("PRIORITY"))

        // Parent: replaced by the new one, with RELTYPE=PARENT; other relations would stay.
        t = ICalEdit.parent(t, "new-parent")
        assertEquals("new-parent", VTodo.parse(t, paris)!!.parentUid)
        assertEquals(1, t.split("RELATED-TO").size - 1)
        t = ICalEdit.parent(t, null)
        assertNull(VTodo.parse(t, paris)!!.parentUid)

        // touch: times now, SEQUENCE up only where there is one.
        val tb = ICalEdit.touch(thunderbird, now)
        assertTrue(tb.contains("SEQUENCE:4\r\n"))
        assertTrue(tb.contains("LAST-MODIFIED:20261214T100000Z\r\n"))
        assertFalse(ICalEdit.touch(nextcloudTasks, now).contains("SEQUENCE"))
    }

    @Test fun timesAndZones() {
        // A time in a named zone stays in that zone's form.
        val tz = ICalEdit.due(thunderbird, TaskTime.At(LocalDateTime.of(2026, 12, 15, 9, 0), TaskTime.Zone.Named("Europe/Paris", paris)))
        assertTrue(tz.contains("DUE;TZID=Europe/Paris:20261215T090000\r\n"))
        assertTrue(ICalEdit.due(nextcloudTasks, TaskTime.At(LocalDateTime.of(2026, 12, 15, 8, 0), TaskTime.Zone.Utc)).contains("DUE:20261215T080000Z\r\n"))
        // Names other apps write.
        assertEquals(ZoneId.of("Europe/Berlin"), TaskTime.zoneOf("W. Europe Standard Time"))
        assertEquals(ZoneId.of("Europe/Paris"), TaskTime.zoneOf("/mozilla.org/20050126_1/Europe/Paris"))
        assertEquals(ZoneId.of("America/New_York"), TaskTime.zoneOf("/freeassociation.sourceforge.net/Tzfile/America/New_York"))
        assertNull(TaskTime.zoneOf("Somewhere Odd"))
        // An unknown zone is read in the phone's zone.
        val odd = VTodo.parse(nextcloudTasks.replace("DUE;VALUE=DATE:20261218", "DUE;TZID=Somewhere Odd:20261218T100000"), paris)!!.due as TaskTime.At
        assertEquals(paris, (odd.zone as TaskTime.Zone.Named).zone)
        assertEquals(Duration.ofMinutes(-15), TaskTime.parseDuration("-PT15M"))
        assertEquals(Duration.ofHours(-33), TaskTime.parseDuration("-P1DT9H"))
        assertEquals(Duration.ofDays(14), TaskTime.parseDuration("P2W"))
        assertEquals("-P1DT9H", TaskTime.writeDuration(Duration.ofHours(-33)))
        assertEquals("PT0S", TaskTime.writeDuration(Duration.ZERO))
    }

    @Test fun alarmsAreAddedAndRemovedAlone() {
        var t = ICalEdit.addAlarm(thunderbird, VTodo.Trigger.Relative(Duration.ofMinutes(-15), true), "Fix the bike brake")
        var v = VTodo.parse(t, paris)!!
        assertEquals(3, v.alarms.size)
        assertEquals(VTodo.Trigger.Relative(Duration.ofMinutes(-15), true), v.alarms[2].trigger)
        // Removing the first leaves the email alarm (another app's) exactly as it was.
        t = ICalEdit.removeAlarm(t, 0)
        v = VTodo.parse(t, paris)!!
        assertEquals(listOf("EMAIL", "DISPLAY"), v.alarms.map { it.action })
        assertTrue(t.contains("ATTENDEE:mailto:someone@example.org\r\nTRIGGER:-PT1H\r\n"))
        t = ICalEdit.addAlarm(nextcloudTasks, VTodo.Trigger.Absolute(Instant.parse("2026-12-17T08:00:00Z")), "x")
        assertTrue(t.contains("TRIGGER;VALUE=DATE-TIME:20261217T080000Z\r\n"))
        // A new property goes before the alarms.
        val withPrio = ICalEdit.priority(thunderbird, 3)
        assertTrue(withPrio.indexOf("PRIORITY:3") < withPrio.indexOf("BEGIN:VALARM"))
    }

    @Test fun newTasksAndFolding() {
        val t = ICalEdit.newTask("Buy AA batteries", now, uid = "u-1")
        val v = VTodo.parse(t, paris)!!
        assertEquals("u-1", v.uid)
        assertEquals("Buy AA batteries", v.summary)
        assertEquals("NEEDS-ACTION", v.status)
        assertEquals(now, v.created)
        // Long text with letters of several bytes: every physical line at most 75 octets, read back the same.
        val long = "Ä€😀".repeat(40) + " end"
        val f = ICalEdit.summary(t, long)
        for (line in f.split("\r\n")) assertTrue(line.toByteArray().size <= 75, line)
        assertEquals(long, VTodo.parse(f, paris)!!.summary)
    }

    @Test fun mergeTakesOneSidedChangesAndReportsClashes() {
        val base = nextcloudTasks
        // Phone: new title and a reminder. Server: new due date and done. → all four, no conflict.
        val phone = ICalEdit.addAlarm(ICalEdit.summary(base, "Plan the trip"), VTodo.Trigger.Relative(Duration.ZERO, true), "x")
        val server = ICalEdit.done(ICalEdit.due(base, TaskTime.Day(LocalDate.of(2026, 12, 19))), true, now)
        val m = TaskMerge.merge(base, phone, server)
        val v = VTodo.parse(m.text, paris)!!
        assertEquals("Plan the trip", v.summary)
        assertEquals(TaskTime.Day(LocalDate.of(2026, 12, 19)), v.due)
        assertTrue(v.done)
        assertEquals(1, v.alarms.size)
        assertEquals(listOf(TaskMerge.Field.TITLE, TaskMerge.Field.REMINDERS), m.fromPhone)
        assertTrue(m.conflicts.isEmpty())

        // Both changed the title differently: the server's stays, the field is reported.
        val clash = TaskMerge.merge(base, ICalEdit.summary(base, "Phone title"), ICalEdit.summary(base, "Server title"))
        assertEquals("Server title", VTodo.parse(clash.text, paris)!!.summary)
        assertEquals(listOf(TaskMerge.Field.TITLE), clash.conflicts)
        // "Use mine": the phone's value on top of the server's version.
        assertEquals("Phone title", VTodo.parse(TaskMerge.take(clash.text, ICalEdit.summary(base, "Phone title"), clash.conflicts), paris)!!.summary)

        // Done on both sides, at different times: the same change, no conflict.
        val bothDone = TaskMerge.merge(base, ICalEdit.done(base, true, now), ICalEdit.done(base, true, now.plusSeconds(60)))
        assertTrue(bothDone.conflicts.isEmpty())
        assertTrue(bothDone.sameAsServer)
        // Other apps' fields always come from the server's version.
        val serverWithX = ICalEdit.insert(base, "X-OTHER-APP:kept")
        assertTrue(TaskMerge.merge(base, ICalEdit.priority(base, 1), serverWithX).text.contains("X-OTHER-APP:kept"))
    }

    @Test fun repeats() {
        val mon = LocalDate.of(2026, 12, 14) // a Monday
        assertEquals(DayOfWeek.MONDAY, mon.dayOfWeek)
        assertEquals(Repeats.Next.Moved(3, "FREQ=WEEKLY;BYDAY=MO,TH"), Repeats.next("FREQ=WEEKLY;BYDAY=MO,TH", mon))
        assertEquals(Repeats.Next.Moved(4, "FREQ=WEEKLY;BYDAY=MO,TH"), Repeats.next("FREQ=WEEKLY;BYDAY=MO,TH", mon.plusDays(3)))
        assertEquals(Repeats.Next.Moved(14, "FREQ=WEEKLY;INTERVAL=2"), Repeats.next("FREQ=WEEKLY;INTERVAL=2", mon))
        assertEquals(Repeats.Next.Moved(31, "FREQ=MONTHLY"), Repeats.next("FREQ=MONTHLY", mon))
        assertEquals(Repeats.Next.Moved(1, "FREQ=DAILY;COUNT=2"), Repeats.next("FREQ=DAILY;COUNT=3", mon))
        assertEquals(Repeats.Next.Ended, Repeats.next("FREQ=DAILY;COUNT=1", mon))
        assertEquals(Repeats.Next.Ended, Repeats.next("FREQ=WEEKLY;UNTIL=20261218T000000Z", mon))
        assertEquals(Repeats.Next.NotSimple, Repeats.next("FREQ=MONTHLY;BYDAY=2TU", mon))
        assertEquals(Repeats.Next.NotSimple, Repeats.next("FREQ=HOURLY", mon))
        assertEquals("Every week on Mon, Thu", Repeats.describe("FREQ=WEEKLY;BYDAY=MO,TH"))
        assertEquals("Every 2 months, 3 times left", Repeats.describe("FREQ=MONTHLY;INTERVAL=2;COUNT=3"))
    }

    @Test fun contentLines() {
        val t = ICalText(thunderbird)
        val desc = t.lines.single { it.name == "DESCRIPTION" && it.path.last() == "VTODO" }
        assertTrue(t.textOf(desc).endsWith("ter.\r\n"))
        val (name, params, value) = ICalText.parse("ATTENDEE;CN=\"Doe, Jane\";ROLE=REQ-PARTICIPANT:mailto:jane@example.org")!!
        assertEquals("ATTENDEE", name)
        assertEquals("Doe, Jane", params["CN"])
        assertEquals("mailto:jane@example.org", value)
        assertNotNull(t.component("VTIMEZONE"))
        assertEquals(listOf("a,b", "c"), ICalText.splitList("a\\,b,c"))
    }

    /** The text's lines, without the ones for [name] (a folded line counts as one), to compare everything else. */
    private fun linesWithout(ics: String, name: String): List<String> {
        val t = ICalText(ics)
        return t.lines.filterNot { it.name == name && it.path.lastOrNull() == "VTODO" }.map { t.textOf(it) }
    }
}
