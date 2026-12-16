package app.metanotes.tasks

import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A new task on its way between quick add and the task page. Nothing of it is saved until "Add". */
data class TaskDraft(
    /** The task as its text ([ICalEdit] changes it, like a saved one's). */
    val ics: String,
    val listId: Long,
    val subtasks: List<String> = emptyList(),
    /** It got its due date, and the default reminders with it: they aren't added a second time. */
    val dated: Boolean = false,
    /** Quick add's line when the page was opened, the parts of [ics] that came from it, and [ics] at that moment. */
    val line: String = "",
    val lineDate: Boolean = false,
    val lineTags: List<String> = emptyList(),
    val sent: String = "",
) : Serializable

/** What quick add and the task page do with a [TaskDraft] (pure, so tested on the PC). */
object Drafts {
    /**
     * Changes the dates with [change]. The first due date brings the default reminders ([defaults]); without a date
     * the reminders that count from it go too.
     */
    fun changeDates(d: TaskDraft, defaults: (String) -> String, change: (String) -> String): TaskDraft {
        var ics = change(d.ics)
        val v = VTodo.parse(ics) ?: return d
        if (v.due == null) {
            for (a in v.alarms.sortedByDescending { it.index }) {
                val t = a.trigger as? VTodo.Trigger.Relative ?: continue
                if (t.relatedToEnd || v.start == null) ics = ICalEdit.removeAlarm(ics, a.index)
            }
            return d.copy(ics = ics, dated = false)
        }
        if (!d.dated && v.alarms.isEmpty()) ics = defaults(ics)
        return d.copy(ics = ics, dated = true)
    }

    /**
     * The whole task from quick add: what [held] has from the page, and over it what the [line] says. [priority] is
     * quick add's button.
     */
    fun of(
        held: TaskDraft?, line: String, parsed: QuickAddParser.Result, due: TaskTime?, priority: Int, listId: Long,
        now: Instant, today: LocalDate, zone: ZoneId, defaults: (String) -> String,
    ): TaskDraft {
        val start = held ?: TaskDraft(ICalEdit.newTask("", now), listId)
        val has = VTodo.parse(start.ics)?.categories.orEmpty()
        val added = parsed.tags.filter { t -> has.none { it.equals(t, true) } }
        var ics = ICalEdit.priority(ICalEdit.summary(start.ics, parsed.title), priority)
        if (added.isNotEmpty()) ics = ICalEdit.categories(ics, has + added)
        val d = changeDates(start.copy(ics = ics, listId = listId), defaults) { old ->
            if (due == null) old
            else ICalEdit.due(ICalEdit.rrule(old, null), due).let { x -> parsed.repeat?.let { Repeats.set(x, it, today, zone) } ?: x }
        }
        return d.copy(line = line, lineDate = due != null, lineTags = added, sent = d.ics)
    }

    /**
     * Back in quick add: its line, and what is kept beside it. The line stays as it was typed while the page left
     * what it says alone; otherwise it is the title only, and the date and tags are kept beside it.
     */
    fun back(d: TaskDraft): Pair<String, TaskDraft> {
        val a = VTodo.parse(d.sent)
        val b = VTodo.parse(d.ics) ?: return d.line to d
        if (a == null || a.summary != b.summary || a.due != b.due || a.rrule != b.rrule || a.categories != b.categories)
            return b.summary to d.copy(line = "", lineDate = false, lineTags = emptyList(), sent = "")
        var ics = d.ics
        if (d.lineDate) ics = ICalEdit.rrule(ICalEdit.due(ics, null), null)
        if (d.lineTags.isNotEmpty()) ics = ICalEdit.categories(ics, b.categories - d.lineTags.toSet())
        return d.line to d.copy(ics = ics)
    }

    /** Whether it has something quick add has no button for: notes, reminders, a start date or subtasks. */
    fun hasMore(d: TaskDraft): Boolean {
        val v = VTodo.parse(d.ics) ?: return false
        return d.subtasks.isNotEmpty() || !v.description.isNullOrBlank() || v.start != null || v.alarms.isNotEmpty()
    }
}

/** The one new task being written, shared by quick add and the task page. */
@Singleton
class TaskDrafts @Inject constructor() {
    private val state = MutableStateFlow<TaskDraft?>(null)
    val draft: StateFlow<TaskDraft?> = state.asStateFlow()
    private var touched = false

    fun set(d: TaskDraft?) {
        touched = true
        state.value = d
    }

    fun change(f: (TaskDraft) -> TaskDraft) = state.update { it?.let(f) }

    /** What a screen had kept, after Android closed the app in the background. */
    fun restore(d: TaskDraft?) {
        if (!touched && d != null) set(d)
    }
}
