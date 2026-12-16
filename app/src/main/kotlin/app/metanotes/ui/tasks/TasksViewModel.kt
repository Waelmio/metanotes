package app.metanotes.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskTime
import app.metanotes.data.AppSettings
import app.metanotes.data.NotesRepository
import app.metanotes.data.PriorityLook
import app.metanotes.data.QuickAddSuggestions
import app.metanotes.data.TaskListsRepository
import app.metanotes.data.TaskOrder
import app.metanotes.data.TaskView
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
import app.metanotes.tasks.TaskTicks
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.launch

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

/** What the Tasks home shows: [lists] and [rows] without the hidden lists. */
data class TasksUi(
    val account: AccountEntity? = null,
    val lists: List<TaskListEntity> = emptyList(),
    val rows: List<TaskRow> = emptyList(),
    val view: TaskView = TaskView.LISTS,
    /** The list the Lists view shows (null: no list yet). */
    val shown: TaskListEntity? = null,
    val defaultList: TaskListEntity? = null,
    val today: LocalDate = LocalDate.now(),
    val now: Long = System.currentTimeMillis(),
    val order: TaskOrder = TaskOrder.DUE,
    val priority: PriorityLook = PriorityLook.LABEL,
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
    notesSync: NotesSync,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    val sync: StateFlow<SyncStatus> = notesSync.status

    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<TasksUi> = notesRepo.currentAccount.flatMapLatest { a ->
        if (a == null) flowOf(TasksUi(loaded = true))
        else combine(
            repo.lists(a.id),
            repo.rows(a.id),
            combine(settings.taskView, settings.shownTaskList, settings.defaultTaskList, ::Triple),
            minuteFlow(),
            combine(settings.taskOrder, settings.priorityLook, ::Pair),
        ) { lists, rows, (view, shownId, defaultId), now, (order, priority) ->
            val sorted = TaskViews.sortLists(lists.filter { !it.hidden })
            val hidden = lists.filter { it.hidden }.map { it.id }.toSet()
            val default = TaskViews.defaultList(sorted, defaultId)
            val shown = sorted.firstOrNull { it.id == shownId } ?: default ?: sorted.firstOrNull()
            TasksUi(a, sorted, if (hidden.isEmpty()) rows else rows.filter { it.listId !in hidden }, view, shown, default, Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate(), now, order, priority, loaded = true, someHidden = hidden.isNotEmpty())
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TasksUi())

    val quickAddSuggestions: StateFlow<QuickAddSuggestions> =
        settings.quickAddSuggestions.stateIn(viewModelScope, SharingStarted.Eagerly, QuickAddSuggestions.ROW)

    /** "Completed · N" opened in the Lists view (not remembered). */
    val showCompleted = MutableStateFlow(false)

    /** By date's filter chips (not remembered, choice 24). */
    val filter = MutableStateFlow(DateFilter())

    fun setView(v: TaskView) = viewModelScope.launch { settings.setTaskView(v) }

    fun showList(id: Long) {
        showCompleted.value = false
        viewModelScope.launch { settings.setShownTaskList(id) }
    }

    /** The lists shown were dragged into this order. */
    fun reorderLists(shown: List<Long>) = ui.value.account?.let { a ->
        appScope.launch {
            settings.keepDefaultList(ui.value.defaultList?.id)
            val all = TaskViews.sortLists(repo.lists(a.id).first()).map { it.id }
            taskLists.reorder(a.id, TaskViews.reorderShown(all, shown))
        }
    }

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

    fun toggleSubtasks(row: TaskRow) = appScope.launch { repo.edit(row.id) { ICalEdit.hideSubtasks(it, !row.hideSubtasks) } }

    /**
     * Adds a task from quick add. [time] with [date] is a moment in the phone's zone, written in UTC (choice 15);
     * a date alone is all-day; [repeat] counts from it. Returns the new task's id.
     */
    suspend fun add(listId: Long, title: String, date: LocalDate?, time: LocalTime?, tags: List<String>, priority: Int, repeat: Repeats.Rule?): Long? =
        repo.add(listId, title, taskTime(date, time), tags, priority, repeat = repeat)
}
