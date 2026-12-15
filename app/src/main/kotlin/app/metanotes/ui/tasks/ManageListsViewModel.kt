package app.metanotes.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.AppSettings
import app.metanotes.data.ListChange
import app.metanotes.data.NotesRepository
import app.metanotes.data.TaskListsRepository
import app.metanotes.data.TasksRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.TaskListCount
import app.metanotes.data.db.TaskListEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What Manage lists shows. */
data class ManageListsUi(
    val account: AccountEntity? = null,
    val lists: List<TaskListEntity> = emptyList(),
    val counts: Map<Long, TaskListCount> = emptyMap(),
    val defaultId: Long? = null,
    val loaded: Boolean = false,
) {
    val server: Boolean get() = account?.type == AccountType.NEXTCLOUD

    /** The server's host for the line under the title ("cloud.example.org"). */
    val host: String? get() = account?.serverUrl?.substringAfter("://")?.substringBefore('/')
}

@HiltViewModel
class ManageListsViewModel @Inject constructor(
    notesRepo: NotesRepository,
    tasks: TasksRepository,
    private val repo: TaskListsRepository,
    private val settings: AppSettings,
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val ui: StateFlow<ManageListsUi> = notesRepo.currentAccount.flatMapLatest { a ->
        if (a == null) flowOf(ManageListsUi(loaded = true))
        else combine(tasks.lists(a.id), repo.counts(a.id), settings.defaultTaskList) { lists, counts, defaultId ->
            val sorted = TaskViews.sortLists(lists)
            val default = TaskViews.defaultList(sorted, defaultId)?.id
            ManageListsUi(a, sorted, counts.associateBy { it.listId }, default, loaded = true)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ManageListsUi())

    /** A change is on its way to the server (the page shows a thin progress bar and waits). */
    val busy = MutableStateFlow(false)

    /** "N calendars on your server hold only events" (null until known, or offline). */
    val eventOnly = MutableStateFlow<Int?>(null)

    private val _results = MutableSharedFlow<ListChange>(extraBufferCapacity = 4)

    /** Outcomes the page reports (offline, refused, failed). */
    val results: SharedFlow<ListChange> = _results

    init {
        viewModelScope.launch { eventOnly.value = repo.eventOnlyCalendars() }
    }

    private fun run(block: suspend () -> ListChange) = viewModelScope.launch {
        if (busy.value) return@launch
        busy.value = true
        try {
            val r = block()
            if (r != ListChange.Done) _results.emit(r)
        } finally {
            busy.value = false
        }
    }

    fun create(name: String, color: String) = ui.value.account?.let { a -> run { repo.create(a.id, name, color) } }

    fun rename(l: TaskListEntity, name: String) = run { repo.rename(l, name) }

    fun recolor(l: TaskListEntity, color: String) = run { repo.recolor(l, color) }

    fun delete(l: TaskListEntity) = run { repo.delete(l) }

    /** The default list always shows, as new tasks go there: a hidden list made the default is shown again. */
    fun makeDefault(l: TaskListEntity) = viewModelScope.launch {
        if (l.hidden) repo.setHidden(l, false)
        settings.setDefaultTaskList(l.id)
    }

    /** Shows or hides a list, on this phone only. The default list stays shown (the page says why). */
    fun setShown(l: TaskListEntity, shown: Boolean) = viewModelScope.launch {
        if (shown || l.id != ui.value.defaultId) repo.setHidden(l, !shown)
    }

    /** After a drag: the new order, first to last. */
    fun reorder(ids: List<Long>) = ui.value.account?.let { a ->
        // With no default chosen the first list is the default: moving lists must not change it.
        val shownDefault = ui.value.defaultId
        run {
            if (shownDefault != null && settings.defaultTaskList.first() != shownDefault) settings.setDefaultTaskList(shownDefault)
            repo.reorder(a.id, ids)
        }
    }

    suspend fun unsentIn(l: TaskListEntity): Int = repo.unsentIn(l.id)
}
