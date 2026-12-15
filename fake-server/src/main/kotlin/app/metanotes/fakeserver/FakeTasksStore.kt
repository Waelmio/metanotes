package app.metanotes.fakeserver

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/** A calendar on the fake server. [components] says what it takes: "VTODO", "VEVENT" or both. */
class FakeTaskList(
    val id: String,
    var name: String,
    var color: String,
    var order: Int,
    var components: Set<String>,
    var readOnly: Boolean = false,
    /** For a calendar shared with the user: the owner's user id and display name (Nextcloud's owner properties). */
    var owner: String? = null,
    var ownerName: String? = null,
) {
    /** File name → calendar object. */
    internal val objects = sortedMapOf<String, FakeCalObject>()
    /** Goes up by one on every change; the sync token is `http://sabre.io/ns/sync/<n>`. */
    internal var token = 1
    /** (token, file name) of each change, oldest first: what `sync-collection` reports. */
    internal val changes = ArrayList<Pair<Int, String>>()

    val takesTasks: Boolean get() = "VTODO" in components
    val syncToken: String get() = "http://sabre.io/ns/sync/$token"
}

class FakeCalObject(val name: String, val ics: String) {
    /** Like Nextcloud (sabre/dav): the MD5 of the text. */
    val etag: String = FakeNotesStore.md5(ics)
    val uid: String? get() = FakeIcs.value(ics, "UID")
    val isTask: Boolean get() = ics.contains("BEGIN:VTODO")
}

/**
 * The fake Nextcloud's calendars and tasks: CalDAV objects kept as text exactly as the app sent them, with ETags
 * and sync tokens like Nextcloud's. Thread-safe (the server answers on several threads).
 */
class FakeTasksStore(private val zone: ZoneId = ZoneId.systemDefault(), private val today: () -> LocalDate = { LocalDate.now(zone) }) {
    private val lists = LinkedHashMap<String, FakeTaskList>()

    /** Every sync token is refused (as if the server forgot them): the app must read the full list. */
    @Volatile var tokensExpired = false

    sealed interface PutOutcome {
        data class Stored(val etag: String, val created: Boolean) : PutOutcome
        data object PreconditionFailed : PutOutcome
        data class Forbidden(val why: String) : PutOutcome
        data class Bad(val why: String) : PutOutcome
        data object NoList : PutOutcome
    }

    @Synchronized fun lists(): List<FakeTaskList> = lists.values.toList()
    @Synchronized fun list(id: String): FakeTaskList? = lists[id]
    @Synchronized fun objects(listId: String): List<FakeCalObject> = lists[listId]?.objects?.values?.toList() ?: emptyList()
    @Synchronized fun get(listId: String, name: String): FakeCalObject? = lists[listId]?.objects?.get(name)

    @Synchronized fun addList(id: String, name: String, color: String, components: Set<String> = setOf("VTODO"), readOnly: Boolean = false): FakeTaskList {
        val l = FakeTaskList(id, name, color, lists.size, components, readOnly)
        lists[id] = l
        return l
    }

    @Synchronized fun removeList(id: String) {
        lists.remove(id)
    }

    /** Lists deleted through CalDAV, kept like Nextcloud's trash bin (shown on the control page). */
    val trash = ArrayList<FakeTaskList>()

    sealed interface ListOutcome {
        data object Done : ListOutcome
        data object Exists : ListOutcome
        data object NotFound : ListOutcome
        data object Forbidden : ListOutcome
    }

    /** MKCALENDAR: a new list at [id] (its address), refused when the address is taken. */
    @Synchronized fun createList(id: String, name: String, color: String?, order: Int?, components: Set<String>): ListOutcome {
        if (lists.containsKey(id) || id == "inbox-schedule" || id == "trashbin") return ListOutcome.Exists
        val l = FakeTaskList(id, name, color ?: "#0082C9", order ?: lists.size, components)
        lists[id] = l
        return ListOutcome.Done
    }

    /** PROPPATCH: name, colour and order; a shared list is the owner's to change. */
    @Synchronized fun updateList(id: String, name: String?, color: String?, order: Int?): ListOutcome {
        val l = lists[id] ?: return ListOutcome.NotFound
        if (l.owner != null && (name != null || color != null)) return ListOutcome.Forbidden
        if (name != null) l.name = name
        if (color != null) l.color = color
        if (order != null) l.order = order
        l.token++
        return ListOutcome.Done
    }

    /** DELETE of a whole list: into the trash, like Nextcloud. Someone else's shared list can't be deleted here. */
    @Synchronized fun deleteList(id: String): ListOutcome {
        val l = lists[id] ?: return ListOutcome.NotFound
        if (l.owner != null) return ListOutcome.Forbidden
        lists.remove(id)
        trash += l
        return ListOutcome.Done
    }

    @Synchronized fun setReadOnly(id: String, readOnly: Boolean) {
        lists[id]?.readOnly = readOnly
    }

    @Synchronized fun rename(id: String, name: String) {
        val l = lists[id] ?: return
        l.name = name
        l.token++
    }

    /** What the app's PUT does: `If-None-Match: *` ([mustBeNew]) or `If-Match` ([ifMatch], unquoted). */
    @Synchronized fun put(listId: String, name: String, ics: String, ifMatch: String?, mustBeNew: Boolean): PutOutcome {
        val l = lists[listId] ?: return PutOutcome.NoList
        val old = l.objects[name]
        if (mustBeNew && old != null) return PutOutcome.PreconditionFailed
        if (ifMatch != null && (old == null || old.etag != ifMatch)) return PutOutcome.PreconditionFailed
        if (l.readOnly) return PutOutcome.Forbidden("need-privileges")
        if (!ics.contains("BEGIN:VCALENDAR")) return PutOutcome.Bad("Not an iCalendar object")
        val obj = FakeCalObject(name, ics)
        val uid = obj.uid ?: return PutOutcome.Bad("Calendar object has no UID")
        if (obj.isTask && !l.takesTasks) return PutOutcome.Forbidden("supported-calendar-component")
        if (l.objects.values.any { it.name != name && it.uid == uid }) return PutOutcome.Forbidden("no-uid-conflict")
        l.objects[name] = obj
        changed(l, name)
        return PutOutcome.Stored(obj.etag, created = old == null)
    }

    /** Changes a task from the control page (as another app would): the text is replaced as given. */
    @Synchronized fun replace(listId: String, name: String, ics: String) {
        val l = lists[listId] ?: return
        l.objects[name] = FakeCalObject(name, ics.replace("\r\n", "\n").replace("\n", "\r\n"))
        changed(l, name)
    }

    sealed interface DeleteOutcome {
        data object Deleted : DeleteOutcome
        data object NotFound : DeleteOutcome
        data object PreconditionFailed : DeleteOutcome
        data object Forbidden : DeleteOutcome
    }

    @Synchronized fun delete(listId: String, name: String, ifMatch: String?): DeleteOutcome {
        val l = lists[listId] ?: return DeleteOutcome.NotFound
        val old = l.objects[name] ?: return DeleteOutcome.NotFound
        if (ifMatch != null && old.etag != ifMatch) return DeleteOutcome.PreconditionFailed
        if (l.readOnly) return DeleteOutcome.Forbidden
        l.objects.remove(name)
        changed(l, name)
        return DeleteOutcome.Deleted
    }

    /**
     * What changed after [token] in [listId]: (file names changed or added, file names removed, new token), or null
     * when the token is not one this server knows (or [tokensExpired]).
     */
    @Synchronized fun changesSince(listId: String, token: String): Triple<List<String>, List<String>, String>? {
        val l = lists[listId] ?: return null
        if (token.isEmpty()) return Triple(l.objects.keys.toList(), emptyList(), l.syncToken)
        if (tokensExpired) return null
        val n = token.removePrefix("http://sabre.io/ns/sync/").toIntOrNull() ?: return null
        if (n > l.token || n < 1) return null
        val names = l.changes.filter { it.first > n }.map { it.second }.distinct()
        return Triple(names.filter { it in l.objects }, names.filter { it !in l.objects }, l.syncToken)
    }

    private fun changed(l: FakeTaskList, name: String) {
        l.token++
        l.changes += l.token to name
    }

    // ---- Control page helpers (simple line edits, like another app would make) ----

    @Synchronized fun setSummary(listId: String, name: String, summary: String) = edit(listId, name) { FakeIcs.set(it, "SUMMARY", FakeIcs.escape(summary)) }

    @Synchronized fun setDone(listId: String, name: String, done: Boolean) = edit(listId, name) { ics ->
        var t = ics
        if (done) {
            t = FakeIcs.set(t, "STATUS", "COMPLETED")
            t = FakeIcs.set(t, "COMPLETED", utc(Instant.now()))
            t = FakeIcs.set(t, "PERCENT-COMPLETE", "100")
        } else {
            t = FakeIcs.set(t, "STATUS", "NEEDS-ACTION")
            t = FakeIcs.remove(t, "COMPLETED")
            t = FakeIcs.remove(t, "PERCENT-COMPLETE")
        }
        t
    }

    /** [due] like `2026-12-14 18:00` (the PC's zone), `2026-12-14` (all day) or empty (no due date). */
    @Synchronized fun setDue(listId: String, name: String, due: String) = edit(listId, name) { ics ->
        val d = due.trim()
        when {
            d.isEmpty() -> FakeIcs.remove(ics, "DUE")
            d.length == 10 -> FakeIcs.set(FakeIcs.remove(ics, "DUE"), "DUE;VALUE=DATE", d.replace("-", ""))
            else -> {
                val local = java.time.LocalDateTime.parse(d.replace(' ', 'T'))
                FakeIcs.set(FakeIcs.remove(ics, "DUE"), "DUE", utc(local.atZone(zone).toInstant()))
            }
        }
    }

    @Synchronized fun addTask(listId: String, summary: String): String? {
        val l = lists[listId] ?: return null
        val uid = UUID.randomUUID().toString()
        val name = "$uid.ics"
        l.objects[name] = FakeCalObject(name, FakeIcs.calendar(FakeIcs.todo(uid, "SUMMARY:${FakeIcs.escape(summary)}")))
        changed(l, name)
        return name
    }

    private fun edit(listId: String, name: String, f: (String) -> String) {
        val l = lists[listId] ?: return
        val old = l.objects[name] ?: return
        var t = f(old.ics)
        t = FakeIcs.set(t, "LAST-MODIFIED", utc(Instant.now()))
        t = FakeIcs.set(t, "DTSTAMP", utc(Instant.now()))
        l.objects[name] = FakeCalObject(name, t)
        changed(l, name)
    }

    @Synchronized fun clear() {
        lists.clear()
        trash.clear()
    }

    /** The mockup's lists and tasks, with dates around [today], plus fields from other apps that must stay. */
    @Synchronized fun seed() {
        lists.clear()
        val day = today()
        fun at(d: LocalDate, h: Int, m: Int = 0) = utc(ZonedDateTime.of(d, LocalTime.of(h, m), zone).toInstant())
        fun date(d: LocalDate) = d.format(DateTimeFormatter.BASIC_ISO_DATE)
        val friday = day.with(TemporalAdjusters.next(DayOfWeek.FRIDAY))
        val sunday = day.with(TemporalAdjusters.next(DayOfWeek.SUNDAY))
        val created = "20261203T090000Z"

        addList("inbox", "Inbox", "#7A7885")
        addList("home", "Home", "#2F5BEA")
        addList("work", "Work", "#C2410C")
        addList("groceries", "Groceries", "#2E7D32")
        addList("personal", "Personal", "#0082C9", setOf("VEVENT"))
        addList("shared", "Club (shared, read-only)", "#8E44AD", setOf("VTODO"), readOnly = true).apply { owner = "sam"; ownerName = "Sam" }

        fun put(list: String, uid: String, vararg lines: String, extra: String = "") {
            val l = lists.getValue(list)
            val name = "$uid.ics"
            l.objects[name] = FakeCalObject(name, FakeIcs.calendar(FakeIcs.todo(uid, "CREATED:$created", *lines), extra))
            changed(l, name)
        }
        // Home: the mockup's list. The bike task carries fields from other apps (location, URL, an attachment link,
        // an unknown property with a parameter, a long folded description) and a time zone of its own.
        val zid = zone.id
        put(
            "home", "bike-brake",
            "SUMMARY:Fix the bike brake",
            "DESCRIPTION:Front brake squeaks when wet. Shop said pads are cheap\\, maybe 15 € a pair. Look at the cable too\\; it might be stretched after the winter.",
            "PRIORITY:1",
            "DUE;TZID=$zid:${date(day)}T180000",
            "CATEGORIES:bike,errands",
            "LOCATION:Garage",
            "URL:https://example.org/brake-guide",
            "ATTACH;FMTTYPE=application/pdf:https://example.org/manual.pdf",
            "X-SOMEAPP-COLOUR;VALUE=TEXT:teal",
            "X-OC-HIDESUBTASKS:0",
            "BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:Fix the bike brake", "TRIGGER;RELATED=END:-PT30M", "END:VALARM",
            extra = FakeIcs.vtimezone(zid),
        )
        put("home", "brake-pads", "SUMMARY:Buy brake pads", "RELATED-TO;RELTYPE=PARENT:bike-brake", "STATUS:COMPLETED", "COMPLETED:20261210T120000Z", "PERCENT-COMPLETE:100")
        put("home", "brake-video", "SUMMARY:Watch a how-to video", "RELATED-TO:bike-brake")
        put("home", "brake-cable", "SUMMARY:Adjust the cable", "RELATED-TO;RELTYPE=PARENT:bike-brake")
        put("home", "electricity", "SUMMARY:Pay the electricity bill", "PRIORITY:5", "DUE;VALUE=DATE:${date(day.plusDays(1))}",
            "BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:Pay the electricity bill", "TRIGGER;RELATED=END:-PT15H", "END:VALARM")
        put("home", "weekend-trip", "SUMMARY:Plan the weekend trip", "DUE:${at(friday, 20)}", "X-OC-HIDESUBTASKS:1")
        for ((i, s) in listOf("Book the train", "Find a place to stay", "Check the weather", "Pack the bags").withIndex()) {
            put("home", "trip-$i", "SUMMARY:$s", "RELATED-TO;RELTYPE=PARENT:weekend-trip")
        }
        put("home", "grandma", "SUMMARY:Call grandma", "DUE:${at(sunday, 11)}",
            "BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:Call grandma", "TRIGGER;VALUE=DATE-TIME:${at(sunday, 10, 30)}", "END:VALARM")
        put("home", "kettle", "SUMMARY:Descale the kettle", "RRULE:FREQ=MONTHLY;INTERVAL=1", "DTSTART;VALUE=DATE:${date(day.minusDays(20))}", "DUE;VALUE=DATE:${date(day.plusDays(10))}")
        for ((i, s) in listOf("Water the plants", "Take out the recycling", "Fix the shelf", "Sort the photos", "Clean the windows").withIndex()) {
            put("home", "done-$i", "SUMMARY:$s", "STATUS:COMPLETED", "COMPLETED:2026120${i + 1}T100000Z", "PERCENT-COMPLETE:100")
        }
        // Inbox, Work, Groceries.
        put("inbox", "library", "SUMMARY:Return library books", "CATEGORIES:errands")
        put("work", "passport", "SUMMARY:Renew passport photo", "DUE;VALUE=DATE:${date(day.minusDays(2))}")
        put("work", "slides", "SUMMARY:Send the slides to Ana", "PRIORITY:5", "DUE:${at(day, 15, 30)}")
        put("groceries", "oat-milk", "SUMMARY:Oat milk and coffee beans", "DUE;VALUE=DATE:${date(day)}")
        put("groceries", "lentils", "SUMMARY:Buy red lentils", "DUE;VALUE=DATE:${date(day)}", "CATEGORIES:errands")
        // An event in the events-only calendar (not a task: the app must leave it alone).
        lists.getValue("personal").let { l ->
            l.objects["dentist.ics"] = FakeCalObject("dentist.ics", FakeIcs.calendar(
                "BEGIN:VEVENT\r\nUID:dentist\r\nDTSTAMP:$created\r\nDTSTART:${at(day.plusDays(3), 9)}\r\nDTEND:${at(day.plusDays(3), 10)}\r\nSUMMARY:Dentist\r\nEND:VEVENT\r\n"))
            changed(l, "dentist.ics")
        }
        put("shared", "club-chairs", "SUMMARY:Bring the folding chairs", "DUE;VALUE=DATE:${date(day.plusDays(5))}")
    }

    companion object {
        private val UTC_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        fun utc(i: Instant): String = UTC_FORMAT.format(i)
    }
}

/** Just enough iCalendar text handling for the fake server (the app has its own, fuller code). */
object FakeIcs {
    fun calendar(component: String, extra: String = ""): String =
        "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Fake Nextcloud//Tasks seed//EN\r\n$extra$component" + "END:VCALENDAR\r\n"

    fun todo(uid: String, vararg lines: String): String = buildString {
        append("BEGIN:VTODO\r\nUID:").append(uid).append("\r\nDTSTAMP:20261203T090000Z\r\n")
        for (l in lines) append(fold(l)).append("\r\n")
        append("END:VTODO\r\n")
    }

    /** A small VTIMEZONE for [zoneId] with its current offset (enough for a test: the app reads the zone's name). */
    fun vtimezone(zoneId: String): String {
        val offset = ZoneId.of(zoneId).rules.getOffset(Instant.now()).totalSeconds
        val sign = if (offset < 0) "-" else "+"
        val a = kotlin.math.abs(offset)
        val off = "%s%02d%02d".format(sign, a / 3600, (a % 3600) / 60)
        return "BEGIN:VTIMEZONE\r\nTZID:$zoneId\r\nBEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:$off\r\nTZOFFSETTO:$off\r\nEND:STANDARD\r\nEND:VTIMEZONE\r\n"
    }

    fun escape(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")

    /** Folds a line at 75 octets, as RFC 5545 asks. */
    fun fold(line: String): String {
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size <= 75) return line
        val out = StringBuilder()
        var count = 0
        for (ch in line) {
            val n = ch.toString().toByteArray(Charsets.UTF_8).size
            // 75 octets per line, the leading space of a continuation line included.
            if (count + n > 75) {
                out.append("\r\n ")
                count = 1
            }
            out.append(ch)
            count += n
        }
        return out.toString()
    }

    private fun unfolded(ics: String) = ics.replace("\r\n ", "").replace("\r\n\t", "").replace("\n ", "")

    /** The first property [name]'s value in the task (or the calendar), unfolded and not unescaped. */
    fun value(ics: String, name: String): String? = unfolded(ics).lineSequence()
        .map { it.trimEnd('\r') }
        .firstOrNull { it.startsWith("$name:") || it.startsWith("$name;") }
        ?.substringAfter(':')

    /** Replaces (or adds before END:VTODO) the task's own property [nameAndParams] (its first part is the name). */
    fun set(ics: String, nameAndParams: String, value: String): String {
        val name = nameAndParams.substringBefore(';')
        val lines = unfolded(ics).split("\r\n").toMutableList()
        val start = lines.indexOf("BEGIN:VTODO")
        var depth = 0
        for (i in start + 1 until lines.size) {
            val l = lines[i]
            if (l.startsWith("BEGIN:")) depth++
            if (l.startsWith("END:")) {
                if (depth == 0) {
                    lines.add(i, fold("$nameAndParams:$value"))
                    return lines.joinToString("\r\n")
                }
                depth--
            }
            if (depth == 0 && (l.startsWith("$name:") || l.startsWith("$name;"))) {
                lines[i] = fold("$nameAndParams:$value")
                return lines.joinToString("\r\n")
            }
        }
        return ics
    }

    fun remove(ics: String, name: String): String {
        val lines = unfolded(ics).split("\r\n").toMutableList()
        val start = lines.indexOf("BEGIN:VTODO")
        var depth = 0
        var i = start + 1
        while (i < lines.size) {
            val l = lines[i]
            if (l.startsWith("BEGIN:")) depth++
            if (l.startsWith("END:")) { if (depth == 0) break; depth-- }
            if (depth == 0 && (l.startsWith("$name:") || l.startsWith("$name;"))) lines.removeAt(i) else i++
        }
        return lines.joinToString("\r\n")
    }
}
