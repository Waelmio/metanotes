package app.metanotes.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.AppSettings
import app.metanotes.data.NotesRepository
import app.metanotes.data.PriorityLook
import app.metanotes.data.TasksRepository
import app.metanotes.tasks.TaskTicks
import app.metanotes.data.db.TaskListEntity
import app.metanotes.data.db.NoteState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** One note found: title and the line below it with the matches marked, folder and date. */
data class SearchHit(
    val id: Long,
    val title: Highlighted,
    val snippet: Highlighted,
    val folder: String,
    val modified: Long,
    val conflictCopy: Boolean,
    val favourite: Boolean,
    val readOnly: Boolean,
)

/** One task found (mockup Search, "Tasks · N"). */
data class TaskHit(
    val id: Long,
    val title: Highlighted,
    val done: Boolean,
    val priority: Int,
    val dueDay: Long?,
    val dueMinute: Int?,
    val list: TaskListEntity?,
)

/** The tasks found for [query]; [shown] is false while tasks are off. */
data class TaskResults(val query: String = "", val hits: List<TaskHit> = emptyList(), val shown: Boolean = false)

/** The All / Notes / Tasks chips. */
enum class SearchKind { ALL, NOTES, TASKS }

/** What the search page shows. [query] is the text the results are for (the typing may be a bit ahead). */
data class SearchResults(val query: String = "", val hits: List<SearchHit> = emptyList(), val limited: Boolean = false)

/** The folder filter: any folder, no folder, or one folder with its sub-folders. */
sealed interface FolderFilter {
    data object Any : FolderFilter
    data object None : FolderFilter
    data class In(val path: String) : FolderFilter
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repo: NotesRepository,
    private val tasks: TasksRepository,
    private val ticks: TaskTicks,
    settings: AppSettings,
) : ViewModel() {
    val priorityLook: StateFlow<PriorityLook> = settings.priorityLook.stateIn(viewModelScope, SharingStarted.Eagerly, PriorityLook.LABEL)

    val query = MutableStateFlow("")
    val kind = MutableStateFlow(SearchKind.ALL)
    val folder = MutableStateFlow<FolderFilter>(FolderFilter.Any)
    val favouritesOnly = MutableStateFlow(false)

    private val account = repo.currentAccount.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val folders: StateFlow<List<String>> = account.filterNotNull().flatMapLatest { repo.folders(it.id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The found notes, following the typing (a short pause first, so each key press doesn't search). */
    val results: StateFlow<SearchResults> = combine(account.filterNotNull(), query.debounce(120)) { a, q -> a to q }
        .flatMapLatest { (a, q) ->
            val terms = SearchText.terms(q)
            repo.search(a.id, SearchText.indexQuery(terms)).map { rows -> Triple(q, terms, rows) }
        }
        .combine(combine(folder, favouritesOnly) { f, fav -> f to fav }) { (q, terms, rows), (f, fav) ->
            val shown = rows.filter { r ->
                (!fav || r.favourite) && when (f) {
                    FolderFilter.Any -> true
                    FolderFilter.None -> r.folder.isEmpty()
                    is FolderFilter.In -> r.folder == f.path || r.folder.startsWith(f.path + "/")
                }
            }
            // Notes whose title has every word come first; newest first within each group.
            val hits = shown.map { r ->
                SearchHit(
                    id = r.id,
                    title = SearchText.highlight(r.title, terms),
                    snippet = SearchText.snippet(r.content, terms),
                    folder = r.folder,
                    modified = r.modified,
                    conflictCopy = r.state == NoteState.CONFLICT_COPY,
                    favourite = r.favourite,
                    readOnly = r.readOnly,
                ) to SearchText.matchesAll(r.title, terms)
            }.sortedByDescending { it.second }.map { it.first }
            SearchResults(q, hits, rows.size >= NotesRepository.SEARCH_LIMIT)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchResults())

    /** The found tasks, open ones first (as the search index orders them), titles with every word first. */
    val taskResults: StateFlow<TaskResults> = combine(account.filterNotNull(), query.debounce(120)) { a, q -> a to q }
        .flatMapLatest { (a, q) ->
            if (!a.tasksOn) flowOf(TaskResults(q))
            else {
                val terms = SearchText.terms(q)
                combine(tasks.search(a.id, SearchText.indexQuery(terms)), tasks.lists(a.id)) { rows, lists ->
                    val byId = lists.associateBy { it.id }
                    val hits = rows.map { r ->
                        TaskHit(r.id, SearchText.highlight(r.summary, terms), r.done, r.priority, r.dueDay, r.dueMinute, byId[r.listId]) to
                            SearchText.matchesAll(r.summary, terms)
                    }.sortedWith(compareBy<Pair<TaskHit, Boolean>> { it.first.done }.thenByDescending { it.second }).map { it.first }
                    TaskResults(q, hits, shown = true)
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, TaskResults())

    fun setDone(id: Long, done: Boolean) {
        ticks.setDone(id, done)
    }

    fun clear() {
        query.value = ""
    }
}
