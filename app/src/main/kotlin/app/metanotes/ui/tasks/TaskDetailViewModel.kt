package app.metanotes.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskMerge
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.TasksRepository
import app.metanotes.data.Undo
import app.metanotes.data.db.TaskEntity
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.data.db.TaskState
import app.metanotes.di.ApplicationScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import app.metanotes.tasks.with
import app.metanotes.tasks.SubtaskTyping
import app.metanotes.tasks.TaskFields
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A due or start date from the pickers: a day alone is all-day; with a time it is written in UTC (choice 15). */
fun taskTime(date: LocalDate?, time: LocalTime?, zone: ZoneId = ZoneId.systemDefault()): TaskTime? = when {
    date == null -> null
    time == null -> TaskTime.Day(date)
    else -> TaskTime.At(LocalDateTime.ofInstant(date.atTime(time).atZone(zone).toInstant(), ZoneOffset.UTC), TaskTime.Zone.Utc)
}

/** Instead of a task's id: the page shows the new task of quick add ([app.metanotes.tasks.TaskDrafts]). */
const val NEW_TASK = 0L

/** What the task page shows. */
data class TaskDetailUi(
    val loaded: Boolean = false,
    val task: TaskEntity? = null,
    val v: VTodo? = null,
    val list: TaskListEntity? = null,
    val subtasks: List<TaskRow> = emptyList(),
    /** The fields that differ in the phone's kept version (choice 9); empty without a conflict. */
    val conflict: List<TaskMerge.Field> = emptyList(),
    /** A new task, not saved yet, with the lists it can go to. */
    val draft: app.metanotes.tasks.TaskDraft? = null,
    val lists: List<TaskListEntity> = emptyList(),
) {
    val gone: Boolean get() = loaded && (task == null || task.state == TaskState.DELETED)
    val writable: Boolean get() = list?.writable == true
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = TaskDetailViewModel.Factory::class)
class TaskDetailViewModel @AssistedInject constructor(
    @Assisted val taskId: Long,
    private val repo: TasksRepository,
    private val undo: Undo,
    private val settings: app.metanotes.data.AppSettings,
    private val reminders: app.metanotes.tasks.ReminderScheduler,
    private val notifier: app.metanotes.tasks.ReminderNotifier,
    private val ticks: app.metanotes.tasks.TaskTicks,
    val drafts: app.metanotes.tasks.TaskDrafts,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(taskId: Long): TaskDetailViewModel
    }

    val isNew: Boolean get() = taskId == NEW_TASK

    private val draftUi = drafts.draft.filterNotNull().map { d ->
        val list = repo.list(d.listId)
        val f = TaskFields.of(d.ics)
        TaskDetailUi(
            loaded = true,
            task = f?.let { TaskEntity(accountId = list?.accountId ?: 0, listId = d.listId, uid = it.uid, ics = d.ics, summary = "", modified = 0).with(it) },
            v = VTodo.parse(d.ics),
            list = list,
            draft = d,
            lists = list?.let { l -> TaskViews.sortLists(repo.lists(l.accountId).first()).filter { it.writable && !it.hidden } }.orEmpty(),
        )
    }

    private val savedUi = repo.observeTask(taskId).flatMapLatest { t ->
        if (t == null) flowOf(TaskDetailUi(loaded = true))
        else {
            val subs = combine(repo.rows(t.accountId), settings.taskOrder) { rows, o ->
                val order = if (o == app.metanotes.data.TaskOrder.MINE) MyOrder.order else TaskViews.order
                rows.filter { it.listId == t.listId && it.parentUid == t.uid }.sortedWith(compareBy<TaskRow> { it.done }.then(order))
            }
            combine(subs, flowOf(t.listId).map { repo.list(it) }) { s, l ->
                TaskDetailUi(
                    loaded = true,
                    task = t,
                    v = VTodo.parse(t.ics),
                    list = l,
                    subtasks = s,
                    conflict = if (t.conflictIcs != null) repo.conflictFields(t) else emptyList(),
                )
            }
        }
    }

    val ui: StateFlow<TaskDetailUi> = (if (isNew) draftUi else savedUi).flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, TaskDetailUi())

    /** The new task goes to another list, or loses a subtask. */
    fun setDraftList(id: Long) = drafts.change { it.copy(listId = id) }
    fun removeDraftSubtask(index: Int) {
        // The one being typed is the last; leaving it first keeps the places of the others as shown.
        typer?.finish()
        drafts.change { it.copy(subtasks = it.subtasks.filterIndexed { i, _ -> i != index }) }
    }

    /** "Add task" on a new task's page. */
    fun addNew(onDone: () -> Unit) {
        val d = drafts.draft.value ?: return
        if (VTodo.parse(d.ics)?.summary.isNullOrBlank()) return
        drafts.set(null)
        appScope.launch { repo.addDraft(d.listId, d.ics, d.subtasks) }
        onDone()
    }

    // Title and notes are saved after a short pause in typing, and when the page closes.
    private var pending: Pair<String?, String?> = null to null
    private var saveJob: Job? = null

    fun setTitle(s: String) = typed(s, pending.second)
    fun setNotes(s: String) = typed(pending.first, s)

    private fun typed(title: String?, notes: String?) {
        if (isNew) {
            drafts.change { d -> d.copy(ics = withText(d.ics, title, notes)) }
            return
        }
        pending = title to notes
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(600)
            save()
        }
    }

    private suspend fun save() {
        val (title, notes) = pending
        pending = null to null
        if (title == null && notes == null) return
        repo.edit(taskId) { withText(it, title, notes) }
    }

    private fun withText(ics: String, title: String?, notes: String?): String {
        var x = ics
        if (title != null) x = ICalEdit.summary(x, title.trim())
        if (notes != null) x = ICalEdit.description(x, notes.trimEnd().ifEmpty { null })
        return x
    }

    override fun onCleared() {
        if (pending != (null to null)) appScope.launch { save() }
    }

    private fun change(f: (String) -> String) {
        if (isNew) {
            drafts.change { it.copy(ics = f(it.ics)) }
            return
        }
        appScope.launch { repo.edit(taskId, f) }
    }

    /** A due date set for the first time brings the default reminders along. */
    private fun changeDates(f: (String) -> String) {
        if (isNew) {
            viewModelScope.launch {
                val defaults = repo.reminderDefaults()
                drafts.change { app.metanotes.tasks.Drafts.changeDates(it, defaults, f) }
            }
            return
        }
        appScope.launch { repo.editDates(taskId, f) }
    }

    /** Settings → All-day reminder time, minutes after midnight. */
    val allDayMinute: StateFlow<Int> = settings.allDayReminderMinute.stateIn(viewModelScope, SharingStarted.Eagerly, 9 * 60)

    /** A reminder from the sheet (choice 17). One set for a time already past is not rung. */
    fun addReminder(p: app.metanotes.backend.ical.Reminders.Preset) {
        val due = ui.value.v?.due ?: return
        val trigger = app.metanotes.backend.ical.Reminders.trigger(p, due, java.time.ZoneId.systemDefault(), java.time.LocalTime.of(9, 0), allDayMinute.value.let { java.time.LocalTime.of(it / 60, it % 60) })
        addAlarm(trigger)
    }

    fun addReminderAt(at: java.time.Instant) = addAlarm(VTodo.Trigger.Absolute(at))

    private fun addAlarm(trigger: VTodo.Trigger) {
        // A reminder the task already has (the same moment, however written) isn't added twice.
        val v = ui.value.v
        val allDayTime = allDayMinute.value.let { java.time.LocalTime.of(it / 60, it % 60) }
        if (v != null && app.metanotes.backend.ical.Reminders.has(v, trigger, java.time.ZoneId.systemDefault(), allDayTime)) return
        if (isNew) {
            change { ICalEdit.addAlarm(it, trigger, ui.value.task?.summary.orEmpty()) }
            return
        }
        appScope.launch {
            repo.alarmsHandledNow(taskId)
            repo.edit(taskId) { ICalEdit.addAlarm(it, trigger, ui.value.task?.summary.orEmpty()) }
        }
    }

    fun removeReminder(index: Int) = change { ICalEdit.removeAlarm(it, index) }

    /** "Later…": ring once more at [at] (this phone only). */
    fun later(at: Long) = appScope.launch { reminders.snooze(taskId, at) }

    fun canRingExactly(): Boolean = reminders.canRingExactly()

    fun notificationsOn(): Boolean = notifier.enabled()

    fun setDone(done: Boolean) = ticks.setDone(taskId, done)
    fun setSubDone(id: Long, done: Boolean) = ticks.setDone(id, done)
    // Without any date the repeat goes too (the page says so).
    fun setDue(t: TaskTime?) = changeDates { Repeats.dateChanged(ICalEdit.due(it, t)) }
    fun setStart(t: TaskTime?) = change { Repeats.dateChanged(ICalEdit.start(it, t)) }

    /** The repeat sheet's choice; null: it no longer repeats. Sets or moves the due date when the rule needs it. */
    fun setRepeat(r: Repeats.Rule?) = changeDates { Repeats.set(it, r, LocalDate.now()) }
    fun setPriority(p: Int) = change { ICalEdit.priority(it, p) }
    fun setTags(tags: List<String>) = change { ICalEdit.categories(it, tags) }

    private var typer: SubtaskTyping<*>? = null

    /** The line that adds subtasks (see [SubtaskTyping]); null until the task is there. */
    fun typing(): SubtaskTyping<*>? {
        typer?.let { return it }
        val made = if (isNew) SubtaskTyping(appScope, DraftSubtasks()) else ui.value.task?.let { repo.typedSubtasks(appScope, it.listId, it.uid) }
        return made?.also { typer = it }
    }

    /** A new task's subtasks are names in its draft, kept with it; the one typed is the last, by its place. */
    private inner class DraftSubtasks : SubtaskTyping.Ops<Int> {
        override fun key() = drafts.draft.value?.subtasks?.size ?: 0
        override suspend fun add(key: Int, title: String) = drafts.change { it.copy(subtasks = it.subtasks + title) }
        override suspend fun rename(key: Int, title: String) = drafts.change { d ->
            d.copy(subtasks = d.subtasks.mapIndexed { i, s -> if (i == key) title else s })
        }
        override suspend fun remove(key: Int) = drafts.change { d -> d.copy(subtasks = d.subtasks.filterIndexed { i, _ -> i != key }) }
    }

    /** What the Move sheet shows: the task, its subtasks and the lists it can go to. */
    suspend fun moveOffer(): MoveOffer? {
        val t = repo.task(taskId) ?: return null
        val lists = TaskViews.sortLists(repo.lists(t.accountId).first())
        val rows = repo.rows(t.accountId).first()
        val default = TaskViews.defaultList(lists, settings.defaultTaskList.first())
        return MoveOffer(
            title = pending.first ?: t.summary,
            subtasks = repo.subtasksOf(taskId).map { it.summary },
            parentTitle = t.parentUid?.let { p -> rows.firstOrNull { it.listId == t.listId && it.uid == p }?.summary },
            // Lists kept after their removal on the server are only for emptying; hidden ones are left out.
            targets = lists.filter { it.id != t.listId && it.writable && it.keptFrom == null && !it.hidden }
                .map { l -> MoveTarget(l, rows.count { it.listId == l.id && !it.done }, l.id == default?.id) },
            server = lists.any { it.href != null },
        )
    }

    /** Moves the task and its subtasks; typing not saved yet goes first. Finishes even if the page closes. */
    suspend fun move(toListId: Long): app.metanotes.data.MoveResult = appScope.async {
        save()
        repo.move(taskId, toListId)
    }.await()

    suspend fun subtaskCount(): Int = repo.subtaskCount(taskId)

    /** Deletes the task (and its subtasks); the screen gone back to then offers "Undo" (choice 22). */
    fun delete(onDone: () -> Unit) {
        saveJob?.cancel()
        appScope.launch {
            save() // what was just typed is there again after an Undo
            undo.deleteTask(taskId)
        }
        onDone()
    }

    fun useMine() = appScope.launch { repo.useMine(taskId) }
    fun keepThis() = appScope.launch { repo.keepThis(taskId) }
}
