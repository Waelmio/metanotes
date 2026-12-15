package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * What the app reads from a task's text (one calendar object holding a VTODO). Reading never changes the text;
 * changes go through [ICalEdit]. Null for text that holds no task.
 */
data class VTodo(
    val uid: String,
    val summary: String,
    val description: String?,
    /** NEEDS-ACTION, IN-PROCESS, COMPLETED, CANCELLED, or null. */
    val status: String?,
    val completedAt: Instant?,
    val percent: Int?,
    /** 0 = none, 1 = highest … 9 = lowest. */
    val priority: Int,
    val due: TaskTime?,
    val start: TaskTime?,
    val categories: List<String>,
    /** UID of the task this is a subtask of (RELATED-TO without RELTYPE, or RELTYPE=PARENT). */
    val parentUid: String?,
    /** Nextcloud's manual order (`X-APPLE-SORT-ORDER`). */
    val sortOrder: Long?,
    /** Subtasks hidden under it (`X-OC-HIDESUBTASKS:1`, Nextcloud Tasks). */
    val hideSubtasks: Boolean,
    val rrule: String?,
    val created: Instant?,
    val lastModified: Instant?,
    val alarms: List<Alarm>,
    /** Things other apps wrote that this app doesn't show but keeps (for "Also kept unchanged from other apps: …"). */
    val kept: Kept,
) {
    /** Done: STATUS:COMPLETED, or a COMPLETED time without another status (some apps write only that). */
    val done: Boolean get() = status.equals("COMPLETED", true) || (status == null && completedAt != null) || percent == 100 && status == null
    val cancelled: Boolean get() = status.equals("CANCELLED", true)

    data class Alarm(
        /** Its place among the task's VALARMs (0, 1, …), to remove the right one. */
        val index: Int,
        val action: String,
        val trigger: Trigger?,
    )

    sealed interface Trigger {
        /** [offset] from the due date ([relatedToEnd], `RELATED=END`) or from the start (default). */
        data class Relative(val offset: Duration, val relatedToEnd: Boolean) : Trigger
        data class Absolute(val at: Instant) : Trigger
    }

    data class Kept(
        val location: String?,
        val url: String?,
        val attachments: Int,
        /** Names of other properties the app doesn't show (not counting the ones every task has). */
        val other: List<String>,
        /** Alarms the app can't ring (email, no trigger, …): kept, shown as "other reminders". */
        val otherAlarms: Int,
    )

    companion object {
        /** Properties the app reads, or that every task has: not listed as "kept from other apps". */
        private val KNOWN = setOf(
            "UID", "SUMMARY", "DESCRIPTION", "STATUS", "COMPLETED", "PERCENT-COMPLETE", "PRIORITY", "DUE", "DTSTART", "CATEGORIES",
            "RELATED-TO", "X-APPLE-SORT-ORDER", "X-OC-HIDESUBTASKS", "RRULE", "CREATED", "LAST-MODIFIED", "DTSTAMP", "SEQUENCE",
            "LOCATION", "URL", "ATTACH", "CLASS",
        )

        fun parse(ics: String, phoneZone: ZoneId = ZoneId.systemDefault()): VTodo? = parse(ICalText(ics), phoneZone)

        fun parse(t: ICalText, phoneZone: ZoneId = ZoneId.systemDefault()): VTodo? {
            val c = t.component("VTODO") ?: return null
            val own = t.ownLines(c)
            fun first(name: String) = own.firstOrNull { it.name == name }
            fun text(name: String) = first(name)?.value?.let(ICalText::unescape)
            val uid = text("UID") ?: return null
            val parent = own.firstOrNull { it.name == "RELATED-TO" && (it.params["RELTYPE"]?.equals("PARENT", true) ?: true) }?.value?.trim()
            val alarms = t.children(c).filter { it.name == "VALARM" }.mapIndexed { i, a ->
                val al = t.ownLines(a)
                val trig = al.firstOrNull { it.name == "TRIGGER" }?.let { tr ->
                    if (tr.params["VALUE"].equals("DATE-TIME", true)) TaskTime.parseUtc(tr.value)?.let { Trigger.Absolute(it) }
                    else TaskTime.parseDuration(tr.value)?.let { Trigger.Relative(it, tr.params["RELATED"].equals("END", true)) }
                }
                Alarm(i, al.firstOrNull { it.name == "ACTION" }?.value?.trim()?.uppercase() ?: "", trig)
            }
            return VTodo(
                uid = uid.trim(),
                summary = text("SUMMARY") ?: "",
                description = text("DESCRIPTION"),
                status = first("STATUS")?.value?.trim()?.uppercase(),
                completedAt = first("COMPLETED")?.value?.let(TaskTime::parseUtc),
                percent = first("PERCENT-COMPLETE")?.value?.trim()?.toIntOrNull(),
                priority = first("PRIORITY")?.value?.trim()?.toIntOrNull()?.coerceIn(0, 9) ?: 0,
                due = first("DUE")?.let { TaskTime.parse(it.value, it.params, phoneZone) },
                start = first("DTSTART")?.let { TaskTime.parse(it.value, it.params, phoneZone) },
                categories = own.filter { it.name == "CATEGORIES" }.flatMap { ICalText.splitList(it.value) }.distinct(),
                parentUid = parent?.takeIf { it.isNotEmpty() },
                sortOrder = first("X-APPLE-SORT-ORDER")?.value?.trim()?.toLongOrNull(),
                hideSubtasks = first("X-OC-HIDESUBTASKS")?.value?.trim() == "1",
                // More than one rule (rare) is kept as several lines: not a simple rule.
                rrule = own.filter { it.name == "RRULE" }.joinToString("\n") { it.value.trim() }.ifEmpty { null },
                created = first("CREATED")?.value?.let(TaskTime::parseUtc),
                lastModified = first("LAST-MODIFIED")?.value?.let(TaskTime::parseUtc),
                alarms = alarms,
                kept = Kept(
                    location = text("LOCATION")?.takeIf { it.isNotBlank() },
                    url = first("URL")?.value?.trim()?.takeIf { it.isNotEmpty() },
                    attachments = own.count { it.name == "ATTACH" },
                    other = own.map { it.name }.filter { it !in KNOWN }.distinct(),
                    otherAlarms = alarms.count { it.trigger == null || (it.action != "DISPLAY" && it.action != "AUDIO") },
                ),
            )
        }
    }
}
