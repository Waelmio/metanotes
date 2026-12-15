package app.metanotes.tasks

import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.db.TaskEntity
import java.time.ZoneId

/**
 * The fields of a task's text that the lists sort, group and filter on, copied into its row. Made again from the
 * text after every change (and when the phone's time zone changes, since due days are the phone's).
 */
data class TaskFields(
    val uid: String,
    val summary: String,
    val description: String,
    val done: Boolean,
    val completedAt: Long?,
    val priority: Int,
    val dueDay: Long?,
    val dueMinute: Int?,
    val dueAt: Long?,
    val tags: String,
    val parentUid: String?,
    val sortOrder: Long?,
    val hideSubtasks: Boolean,
    val repeats: Boolean,
    val hasAlarms: Boolean,
    val createdAt: Long? = null,
) {
    companion object {
        /** Null for text that holds no task. */
        fun of(ics: String, zone: ZoneId = ZoneId.systemDefault()): TaskFields? = VTodo.parse(ics, zone)?.let { of(it, zone) }

        fun of(v: VTodo, zone: ZoneId): TaskFields {
            val due = v.due
            return TaskFields(
                uid = v.uid,
                summary = v.summary,
                description = v.description.orEmpty(),
                done = v.done || v.cancelled,
                completedAt = v.completedAt?.toEpochMilli(),
                priority = v.priority.coerceIn(0, 9),
                dueDay = due?.dayHere(zone)?.toEpochDay(),
                dueMinute = (due as? TaskTime.At)?.timeHere(zone)?.let { it.hour * 60 + it.minute },
                dueAt = (due as? TaskTime.At)?.instant(zone)?.toEpochMilli(),
                tags = v.categories.joinToString("\n"),
                parentUid = v.parentUid,
                sortOrder = v.sortOrder,
                hideSubtasks = v.hideSubtasks,
                repeats = v.rrule != null,
                hasAlarms = v.alarms.any { ringable(it, v) },
                createdAt = v.created?.toEpochMilli(),
            )
        }

        /** An alarm the phone can ring: one that shows or sounds, with a moment it can work out. */
        fun ringable(a: VTodo.Alarm, v: VTodo): Boolean {
            if (!a.action.equals("DISPLAY", true) && !a.action.equals("AUDIO", true)) return false
            return when (val t = a.trigger) {
                null -> false
                is VTodo.Trigger.Absolute -> true
                is VTodo.Trigger.Relative -> if (t.relatedToEnd) v.due != null else (v.start ?: v.due) != null
            }
        }
    }
}

/** The row with [f] copied in. */
fun TaskEntity.with(f: TaskFields): TaskEntity = copy(
    uid = f.uid,
    summary = f.summary,
    description = f.description,
    done = f.done,
    completedAt = f.completedAt,
    priority = f.priority,
    dueDay = f.dueDay,
    dueMinute = f.dueMinute,
    dueAt = f.dueAt,
    tags = f.tags,
    parentUid = f.parentUid,
    sortOrder = f.sortOrder,
    hideSubtasks = f.hideSubtasks,
    repeats = f.repeats,
    hasAlarms = f.hasAlarms,
    createdAt = f.createdAt,
)
