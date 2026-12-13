package app.metanotes.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.NotesRepository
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
)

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
class SearchViewModel @Inject constructor(private val repo: NotesRepository) : ViewModel() {
    val query = MutableStateFlow("")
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
                ) to SearchText.matchesAll(r.title, terms)
            }.sortedByDescending { it.second }.map { it.first }
            SearchResults(q, hits, rows.size >= NotesRepository.SEARCH_LIMIT)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchResults())

    fun clear() {
        query.value = ""
    }
}
