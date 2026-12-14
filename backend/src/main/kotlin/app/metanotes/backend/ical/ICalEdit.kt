package app.metanotes.backend.ical

import java.time.Instant
import java.util.UUID

/**
 * Changes to a task's text that touch only the lines they are about: every other line (other apps' fields,
 * alarms the app doesn't know, time-zone blocks, the folding and line ends of untouched lines) stays byte for
 * byte. Each function returns the new text; the task is the calendar object's main VTODO.
 *
 * Call [touch] once after a set of changes (LAST-MODIFIED, DTSTAMP, SEQUENCE).
 */
object ICalEdit {
    /** The text of a new task (CRLF line ends). */
    fun newTask(summary: String, now: Instant, uid: String = UUID.randomUUID().toString()): String {
        val t = TaskTime.utc(now)
        return buildString {
            append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:$PRODID\r\nBEGIN:VTODO\r\n")
            append(ICalText.fold("UID:${ICalText.escape(uid)}"))
            append("DTSTAMP:$t\r\nCREATED:$t\r\nLAST-MODIFIED:$t\r\n")
            append(ICalText.fold("SUMMARY:${ICalText.escape(summary)}"))
            append("STATUS:NEEDS-ACTION\r\nEND:VTODO\r\nEND:VCALENDAR\r\n")
        }
    }

    const val PRODID = "-//metanotes//metanotes tasks//EN"

    fun summary(ics: String, s: String) = setLine(ics, "SUMMARY", "", ICalText.escape(s))

    /** Null or blank removes it. */
    fun description(ics: String, s: String?) =
        if (s.isNullOrBlank()) remove(ics, "DESCRIPTION") else setLine(ics, "DESCRIPTION", "", ICalText.escape(s))

    /** Done: STATUS:COMPLETED with the time and 100 %; open again: NEEDS-ACTION, time and percentage removed (as Nextcloud Tasks does). */
    fun done(ics: String, done: Boolean, now: Instant): String = if (done) {
        var t = setLine(ics, "STATUS", "", "COMPLETED")
        t = setLine(t, "COMPLETED", "", TaskTime.utc(now))
        setLine(t, "PERCENT-COMPLETE", "", "100")
    } else {
        var t = setLine(ics, "STATUS", "", "NEEDS-ACTION")
        t = remove(t, "COMPLETED")
        remove(t, "PERCENT-COMPLETE")
    }

    /** 0 removes it. */
    fun priority(ics: String, p: Int) = if (p <= 0) remove(ics, "PRIORITY") else setLine(ics, "PRIORITY", "", p.coerceIn(1, 9).toString())

    fun due(ics: String, t: TaskTime?) = time(ics, "DUE", t)

    fun start(ics: String, t: TaskTime?) = time(ics, "DTSTART", t)

    private fun time(ics: String, name: String, t: TaskTime?): String {
        if (t == null) return remove(ics, name)
        val (params, value) = t.written()
        return setLine(ics, name, params, value)
    }

    /** All CATEGORIES lines become one (or none for an empty list). */
    fun categories(ics: String, tags: List<String>): String {
        val clean = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (clean.isEmpty()) remove(ics, "CATEGORIES") else setLine(ics, "CATEGORIES", "", clean.joinToString(",") { ICalText.escape(it) })
    }

    /** The parent link (RELATED-TO without RELTYPE or with RELTYPE=PARENT); other relations stay. Null removes it. */
    fun parent(ics: String, uid: String?): String {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return ics
        val parentLines = t.ownLines(c).filter { it.name == "RELATED-TO" && (it.params["RELTYPE"]?.equals("PARENT", true) ?: true) }
        var out = removeLines(ics, parentLines)
        if (uid != null) out = insert(out, "RELATED-TO;RELTYPE=PARENT:${ICalText.escape(uid)}")
        return out
    }

    fun hideSubtasks(ics: String, hide: Boolean) = setLine(ics, "X-OC-HIDESUBTASKS", "", if (hide) "1" else "0")

    fun sortOrder(ics: String, order: Long?) = if (order == null) remove(ics, "X-APPLE-SORT-ORDER") else setLine(ics, "X-APPLE-SORT-ORDER", "", order.toString())

    fun rrule(ics: String, rule: String?) = if (rule.isNullOrBlank()) remove(ics, "RRULE") else setLine(ics, "RRULE", "", rule)

    /** Adds a display alarm (after the task's other alarms). */
    fun addAlarm(ics: String, trigger: VTodo.Trigger, description: String): String {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return ics
        val e = t.lineEnd
        val trig = when (trigger) {
            is VTodo.Trigger.Relative -> (if (trigger.relatedToEnd) "TRIGGER;RELATED=END:" else "TRIGGER:") + TaskTime.writeDuration(trigger.offset)
            is VTodo.Trigger.Absolute -> "TRIGGER;VALUE=DATE-TIME:" + TaskTime.utc(trigger.at)
        }
        val block = "BEGIN:VALARM$e" + "ACTION:DISPLAY$e" + ICalText.fold("DESCRIPTION:${ICalText.escape(description.ifBlank { "Reminder" })}", e) +
            ICalText.fold(trig, e) + "END:VALARM$e"
        val at = t.lines[c.end].start
        return ics.substring(0, at) + block + ics.substring(at)
    }

    /** Removes the task's alarm number [index] (as in [VTodo.Alarm.index]). */
    fun removeAlarm(ics: String, index: Int): String {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return ics
        val a = t.children(c).filter { it.name == "VALARM" }.getOrNull(index) ?: return ics
        return ics.substring(0, t.lines[a.begin].start) + ics.substring(t.lines[a.end].end)
    }

    /** LAST-MODIFIED and DTSTAMP to [now]; SEQUENCE up by one when the task has one. */
    fun touch(ics: String, now: Instant): String {
        var t = setLine(ics, "LAST-MODIFIED", "", TaskTime.utc(now))
        t = setLine(t, "DTSTAMP", "", TaskTime.utc(now))
        val seq = ownLines(t).firstOrNull { it.name == "SEQUENCE" }?.value?.trim()?.toIntOrNull()
        if (seq != null) t = setLine(t, "SEQUENCE", "", (seq + 1).toString())
        return t
    }

    /** Gives the task a new UID (for a copy kept phone-only). */
    fun uid(ics: String, uid: String) = setLine(ics, "UID", "", ICalText.escape(uid))

    // ---- The line operations everything above is made of ----

    private fun ownLines(ics: String): List<ICalText.Line> {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return emptyList()
        return t.ownLines(c)
    }

    /**
     * The task's property [name] becomes the single line `NAME<params>:value`, in the place of the first one
     * (others with the same name are removed), or added after the other properties.
     */
    fun setLine(ics: String, name: String, params: String, value: String): String {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return ics
        val same = t.ownLines(c).filter { it.name == name }
        val line = ICalText.fold("$name$params:$value", t.lineEnd)
        if (same.isEmpty()) return insert(ics, t, c, line)
        if (same.size == 1 && t.textOf(same[0]) == line) return ics
        val sb = StringBuilder()
        var pos = 0
        for ((i, l) in same.withIndex()) {
            sb.append(ics, pos, l.start)
            if (i == 0) sb.append(line)
            pos = l.end
        }
        sb.append(ics, pos, ics.length)
        return sb.toString()
    }

    fun remove(ics: String, name: String): String = removeLines(ics, ownLines(ics).filter { it.name == name })

    private fun removeLines(ics: String, lines: List<ICalText.Line>): String {
        if (lines.isEmpty()) return ics
        val sb = StringBuilder()
        var pos = 0
        for (l in lines.sortedBy { it.start }) {
            sb.append(ics, pos, l.start)
            pos = l.end
        }
        return sb.append(ics, pos, ics.length).toString()
    }

    /** Adds a content line (unfolded, no line end) to the task, after its other properties. */
    fun insert(ics: String, line: String): String {
        val t = ICalText(ics)
        val c = t.component("VTODO") ?: return ics
        return insert(ics, t, c, ICalText.fold(line, t.lineEnd))
    }

    /** Properties go before the task's alarms (RFC 5545 lists them first). */
    private fun insert(ics: String, t: ICalText, c: ICalText.Component, folded: String): String {
        val firstChild = t.children(c).minOfOrNull { it.begin } ?: c.end
        val at = t.lines[firstChild].start
        return ics.substring(0, at) + folded + ics.substring(at)
    }

    /**
     * Puts [from]'s lines named [names] in place of [onto]'s (raw, as written in [from], with [onto]'s line ends):
     * how the merge carries one side's field over to the other version.
     */
    fun copyLines(onto: String, from: String, names: Set<String>): String {
        val src = ownLines(from).filter { it.name in names }
        val srcText = ICalText(from)
        val target = ICalText(onto)
        val c = target.component("VTODO") ?: return onto
        val old = target.ownLines(c).filter { it.name in names }
        val newText = src.joinToString("") { withEnds(srcText.textOf(it), target.lineEnd) }
        if (old.isEmpty()) return if (newText.isEmpty()) onto else insert(onto, target, c, newText)
        val sb = StringBuilder()
        var pos = 0
        for ((i, l) in old.withIndex()) {
            sb.append(onto, pos, l.start)
            if (i == 0) sb.append(newText)
            pos = l.end
        }
        return sb.append(onto, pos, onto.length).toString()
    }

    /** Puts [from]'s alarms in place of [onto]'s. */
    fun copyAlarms(onto: String, from: String): String {
        val s = ICalText(from)
        val sc = s.component("VTODO") ?: return onto
        val blocks = s.children(sc).filter { it.name == "VALARM" }.joinToString("") { s.textOf(it) }
        val t = ICalText(onto)
        val c = t.component("VTODO") ?: return onto
        val alarms = t.children(c).filter { it.name == "VALARM" }
        val sb = StringBuilder()
        var pos = 0
        for (a in alarms) {
            sb.append(onto, pos, t.lines[a.begin].start)
            pos = t.lines[a.end].end
        }
        sb.append(onto, pos, onto.length)
        val without = sb.toString()
        val t2 = ICalText(without)
        val c2 = t2.component("VTODO") ?: return onto
        val at = t2.lines[c2.end].start
        return without.substring(0, at) + withEnds(blocks, t.lineEnd) + without.substring(at)
    }

    private fun withEnds(s: String, lineEnd: String) = s.replace("\r\n", "\n").replace("\n", lineEnd)
}
