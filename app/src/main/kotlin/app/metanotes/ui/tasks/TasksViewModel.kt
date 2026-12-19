package app.metanotes.ui.tasks

import android.animation.ValueAnimator
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Repeats
import app.metanotes.data.AppSettings
import app.metanotes.data.NotesRepository
import app.metanotes.data.PriorityLook
import app.metanotes.data.QuickAddSuggestions
import app.metanotes.data.TaskListsRepository
import app.metanotes.data.TaskOrder
import app.metanotes.data.TasksRepository
import app.metanotes.data.Undo
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.TaskRow
import app.metanotes.di.ApplicationScope
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncScheduler
import app.metanotes.sync.SyncStatus
import app.metanotes.tasks.Drafts
import app.metanotes.tasks.QuickAddParser
import app.metanotes.tasks.TaskDraft
import app.metanotes.tasks.TaskDrafts
import app.metanotes.tasks.SubtaskTyping
import app.metanotes.tasks.TaskTicks
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Today, checked every minute (the views and the badge move on at midnight). */
fun todayFlow(): Flow<LocalDate> = flow {
    while (true) {
        emit(LocalDate.now())
        delay(60_000)
    }
}.distinctUntilChanged()

/** The moment, again at every full minute: a task due at a time gets late while the screen is open. */
fun minuteFlow(): Flow<Long> = flow {
    while (true) {
        val now = System.currentTimeMillis()
        emit(now)
        delay(60_000 - now % 60_000)
    }
}

/** What the Tasks home shows: [lists] and [rows] without the hidden lists. Each row says whether its subtasks are closed. */
data class TasksUi(
    val account: AccountEntity? = null,
    val lists: List<TaskListEntity> = emptyList(),
    val rows: List<TaskRow> = emptyList(),
    /** Ticked or opened again a moment ago: drawn so, but [rows] still has them as they were (see [placed]). */
    val turning: Set<Long> = emptySet(),
    val defaultList: TaskListEntity? = null,
    val today: LocalDate = LocalDate.now(),
    val now: Long = System.currentTimeMillis(),
    val order: TaskOrder = TaskOrder.DUE,
    val priority: PriorityLook = PriorityLook.LABEL,
    /** The lists that are closed, and whether "Completed" is open: as they were left. */
    val folded: Set<Long> = emptySet(),
    val completedOpen: Boolean = false,
    val loaded: Boolean = false,
    /** Some lists are hidden (Manage lists). */
    val someHidden: Boolean = false,
) {
    val tasksOn: Boolean get() = account?.tasksOn == true
    val server: Boolean get() = account?.type == AccountType.NEXTCLOUD
}

@HiltViewModel
class TasksViewModel @Inject constructor(
    notesRepo: NotesRepository,
    private val repo: TasksRepository,
    private val taskLists: TaskListsRepository,
    private val settings: AppSettings,
    private val scheduler: SyncScheduler,
    private val ticks: TaskTicks,
    private val undo: Undo,
    /** The new task quick add and the task page are writing. */
    val drafts: TaskDrafts,
    notesSync: NotesSync,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    val sync: StateFlow<SyncStatus> = notesSync.status

    /** Subtasks opened or closed a moment ago, not yet written into their task. */
    private val folding = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val foldJobs = HashMap<Long, Job>()

    private data class Folds(val lists: Set<Long>, val completed: Boolean, val tasks: Map<Long, Boolean>)

    private val folds: Flow<Folds> = combine(settings.foldedLists, settings.completedOpen, settings.foldedTasks, folding) { lists, completed, tasks, now ->
        Folds(lists, completed, tasks + now)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<TasksUi> = notesRepo.currentAccount.flatMapLatest { a ->
        if (a == null) flowOf(TasksUi(loaded = true))
        else combine(
            repo.lists(a.id),
            repo.rows(a.id).placed({ if (ValueAnimator.areAnimatorsEnabled()) 620 else 0 }, { if (ValueAnimator.areAnimatorsEnabled()) 250 else 0 }),
            folds,
            minuteFlow(),
            combine(settings.taskOrder, settings.priorityLook, settings.defaultTaskList, ::Triple),
        ) { lists, placed, folds, now, (order, priority, defaultId) ->
            val sorted = TaskViews.sortLists(lists.filter { !it.hidden })
            val hidden = lists.filter { it.hidden }.map { it.id }.toSet()
            TasksUi(
                account = a,
                lists = sorted,
                rows = placed.rows.mapNotNull { r ->
                    if (r.listId in hidden) return@mapNotNull null
                    val closed = folds.tasks[r.id]
                    if (closed == null || closed == r.hideSubtasks) r else r.copy(hideSubtasks = closed)
                },
                turning = placed.turning,
                defaultList = TaskViews.defaultList(sorted, defaultId),
                today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate(),
                now = now,
                order = order,
                priority = priority,
                folded = folds.lists,
                completedOpen = folds.completed,
                loaded = true,
                someHidden = hidden.isNotEmpty(),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TasksUi())

    val quickAddSuggestions: StateFlow<QuickAddSuggestions> =
        settings.quickAddSuggestions.stateIn(viewModelScope, SharingStarted.Eagerly, QuickAddSuggestions.ROW)

    /** By date's filter chips (not remembered, choice 24). */
    val filter = MutableStateFlow(DateFilter())

    fun foldList(id: Long) {
        val u = ui.value
        val account = u.account ?: return
        viewModelScope.launch { settings.foldList(id, id !in u.folded, repo.lists(account.id).first().map { it.id }.toSet()) }
    }

    /** "Collapse all" and "Expand all": the [ids] on screen; lists hidden or filtered out stay as they are. */
    fun foldLists(ids: Set<Long>, fold: Boolean) = viewModelScope.launch {
        val now = settings.foldedLists.first()
        settings.setFoldedLists(if (fold) now + ids else now - ids)
    }

    /** The lists picked in the chips above them; none: all. Not remembered, so that nothing seems to be missing later. */
    val pickedLists = MutableStateFlow<Set<Long>>(emptySet())

    /** A picked list is opened, or only its name would show. */
    fun pickList(id: Long) {
        val on = id !in pickedLists.value
        pickedLists.update { if (on) it + id else it - id }
        if (on && id in ui.value.folded) foldList(id)
    }

    fun toggleCompleted() = viewModelScope.launch { settings.setCompletedOpen(!ui.value.completedOpen) }

    /** The lists shown were dragged into this order. */
    fun reorderLists(shown: List<Long>) = ui.value.account?.let { a ->
        appScope.launch {
            settings.keepDefaultList(ui.value.defaultList?.id)
            val all = TaskViews.sortLists(repo.lists(a.id).first()).map { it.id }
            taskLists.reorder(a.id, TaskViews.reorderShown(all, shown))
        }
    }

    /** The "All" tile: every list, the other chips as they were. */
    fun openAll() = filter.update { it.copy(lists = emptySet()) }

    /** A list's name: its own page, with no other chip on. */
    fun openList(id: Long) {
        filter.value = DateFilter(lists = setOf(id))
    }

    fun pickDateList(id: Long) = filter.update { f -> f.copy(lists = if (id in f.lists) f.lists - id else f.lists + id) }

    fun allDateLists() = openAll()

    fun toggleHigh() = filter.value.let { filter.value = it.copy(highOnly = !it.highOnly) }

    fun toggleTag(tag: String) = filter.value.let { f ->
        filter.value = f.copy(tags = if (f.tags.any { it.equals(tag, true) }) f.tags.filterNot { it.equals(tag, true) }.toSet() else f.tags + tag)
    }

    fun syncNow() = scheduler.syncNow()

    fun turnOn() = ui.value.account?.let { a -> appScope.launch { repo.turnOn(a.id) } }

    // The changes outlive the screen (a tick right before leaving still counts).
    fun setDone(id: Long, done: Boolean) = ticks.setDone(id, done)

    /** A task's row was swiped far enough. Deleting takes its subtasks along, as on the task's page; the bar offers Undo. */
    fun swiped(row: TaskRow, action: SwipeAction) {
        when (action) {
            SwipeAction.TOGGLE_DONE -> setDone(row.id, !row.done)
            SwipeAction.DELETE -> appScope.launch { undo.deleteTask(row.id) }
        }
    }

    fun setOrder(o: TaskOrder) = viewModelScope.launch { settings.setTaskOrder(o) }

    /** A task was dragged to its place in [level] (its level in the new order). */
    fun place(level: List<TaskRow>, moved: Long) = appScope.launch { repo.setPositions(MyOrder.positions(level, moved)) }

    /**
     * Opens or closes a task's subtasks, at once on the screen. It is written into the task (and sent) two seconds
     * later, so opening and closing quickly makes one change; a list that can't be changed keeps it on this phone.
     */
    fun toggleSubtasks(row: TaskRow) {
        val closed = !row.hideSubtasks
        val u = ui.value
        val account = u.account ?: return
        if (u.lists.firstOrNull { it.id == row.listId }?.writable == false) {
            viewModelScope.launch { settings.foldTask(row.id, closed, repo.rows(account.id).first().map { it.id }.toSet()) }
            return
        }
        folding.update { it + (row.id to closed) }
        foldJobs.remove(row.id)?.cancel()
        foldJobs[row.id] = appScope.launch {
            delay(2_000)
            repo.edit(row.id) { ICalEdit.hideSubtasks(it, closed) }
            // The row itself says it now.
            withTimeoutOrNull(1_000) { repo.rows(account.id).first { rows -> rows.none { it.id == row.id && it.hideSubtasks != closed } } }
            folding.update { if (it[row.id] == closed) it - row.id else it }
        }
    }

    private var typer: Pair<Long, SubtaskTyping<String>>? = null

    /** The line that adds subtasks under [parent]; one at a time: another one's line is left. */
    fun typing(parent: TaskRow): SubtaskTyping<String> {
        typer?.let { (id, t) -> if (id == parent.id) return t else t.finish() }
        return repo.typedSubtasks(appScope, parent.listId, parent.uid).also { typer = parent.id to it }
    }

    /**
     * Adds a task from quick add. [time] with [date] is a moment in the phone's zone, written in UTC (choice 15);
     * a date alone is all-day; [repeat] counts from it. Returns the new task's id.
     */
    suspend fun add(listId: Long, title: String, date: LocalDate?, time: LocalTime?, tags: List<String>, priority: Int, repeat: Repeats.Rule?): Long? =
        repo.add(listId, title, taskTime(date, time), tags, priority, repeat = repeat)

    /** Quick add's line, and what the page set before, as one task not saved yet. */
    suspend fun draft(line: String, parsed: QuickAddParser.Result, priority: Int, listId: Long): TaskDraft = Drafts.of(
        drafts.draft.value, line, parsed, taskTime(parsed.date, parsed.time), priority, listId,
        Instant.now(), LocalDate.now(), ZoneId.systemDefault(), repo.reminderDefaults(),
    )

    suspend fun reminderDefaults() = repo.reminderDefaults()

    fun addDraft(d: TaskDraft) = appScope.launch { repo.addDraft(d.listId, d.ics, d.subtasks) }
}
