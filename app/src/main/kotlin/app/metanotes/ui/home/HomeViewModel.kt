package app.metanotes.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.AppSettings
import app.metanotes.data.HomeLayout
import app.metanotes.data.NotesRepository
import app.metanotes.data.PendingDelete
import app.metanotes.data.UndoDelete
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NoteSummary
import app.metanotes.di.ApplicationScope
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.SyncIssueKind
import app.metanotes.sync.NetworkMonitor
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncScheduler
import app.metanotes.sync.WifiRule
import app.metanotes.data.TasksRepository
import app.metanotes.sync.SyncStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Which notes the home shows. */
sealed interface NoteFilter {
    data object All : NoteFilter
    data object Favourites : NoteFilter
    data object NoFolder : NoteFilter
    /** The phone's versions kept after conflicts (the conflict screen settles them; settled ones stay until deleted). */
    data object ConflictCopies : NoteFilter
    /** A folder and its sub-folders. */
    data class Folder(val path: String) : NoteFilter
}

/** The banner under the search bar. */
sealed interface HomeBanner {
    /** No network: [waiting] changes are kept on the phone until it is back (or, with [wifiOnly], until there is Wi-Fi). */
    data class Offline(val waiting: Int, val wifiOnly: Boolean = false) : HomeBanner
    /** "Only on Wi-Fi" is on and the phone isn't on Wi-Fi: [waiting] changes are kept until it is. Not a problem. */
    data class WaitsForWifi(val waiting: Int) : HomeBanner
    /** [count] sync problems need you (a conflict to review, the login to renew…): opens Sync status. */
    data class Attention(val count: Int) : HomeBanner
}

/** A note card: the row from the database plus its preview. */
data class NoteCard(val summary: NoteSummary, val preview: NotePreview)

/** A titled group of cards ("Favourites", "Recent"); a null title shows no header. */
data class NoteSection(val title: Section?, val cards: List<NoteCard>)

enum class Section { FAVOURITES, RECENT }

data class HomeState(
    val loaded: Boolean = false,
    val totalNotes: Int = 0,
    val sections: List<NoteSection> = emptyList(),
    val folders: List<String> = emptyList(),
    /** Notes per folder, sub-folders included. */
    val folderCounts: Map<String, Int> = emptyMap(),
    val favouriteCount: Int = 0,
    val noFolderCount: Int = 0,
    val conflictCopyCount: Int = 0,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repo: NotesRepository,
    private val settings: AppSettings,
    private val undoDelete: UndoDelete,
    private val notesSync: NotesSync,
    private val scheduler: SyncScheduler,
    network: NetworkMonitor,
    private val wifi: WifiRule,
    tasks: TasksRepository,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    val sync: StateFlow<SyncStatus> = notesSync.status

    val waitsForWifi: StateFlow<Boolean> = wifi.waiting

    /** Runs a sync now (it outlives this screen). */
    fun syncNow() = scheduler.syncNow()

    val account: StateFlow<AccountEntity?> = repo.currentAccount.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** What the banner under the search bar says, for a server account (local notes have none). */
    val banner: StateFlow<HomeBanner?> = account.flatMapLatest { a ->
        if (a == null || a.type == AccountType.LOCAL) flowOf(null)
        else combine(
            network.online,
            repo.waiting(a.id),
            repo.issues(a.id),
            if (a.tasksOn) tasks.waiting(a.id) else flowOf(emptyList()),
            combine(wifi.wifiOnly, wifi.waiting, ::Pair),
        ) { online, waitingNotes, issues, waitingTasks, (wifiOnly, waitsForWifi) ->
            val waiting = waitingNotes.size + waitingTasks.size
            // Problems only you can settle (the others are retried by themselves).
            val attention = issues.count {
                when (it.kind) {
                    SyncIssueKind.FILE_LOCKED -> false
                    SyncIssueKind.REFUSED -> it.noteState == NoteState.CONFLICT_COPY
                    else -> true
                }
            }
            when {
                !online -> HomeBanner.Offline(waiting, wifiOnly)
                attention > 0 -> HomeBanner.Attention(attention)
                // Only when something waits: on mobile data all day, it would always be there.
                waitsForWifi && waiting > 0 -> HomeBanner.WaitsForWifi(waiting)
                else -> null
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _filter = MutableStateFlow<NoteFilter>(NoteFilter.All)
    val filter: StateFlow<NoteFilter> = _filter

    val layout: StateFlow<HomeLayout> = settings.homeLayout.stateIn(viewModelScope, SharingStarted.Eagerly, HomeLayout.GRID)

    val pendingDelete: StateFlow<PendingDelete?> = undoDelete.pending

    private val cards = account.filterNotNull().flatMapLatest { repo.summaries(it.id) }
        .map { list -> list.map { NoteCard(it, NotePreview.of(it.preview)) } }
        .flowOn(Dispatchers.Default)

    private val folders = account.filterNotNull().flatMapLatest { repo.folders(it.id) }

    val state: StateFlow<HomeState> = combine(cards, folders, _filter) { everything, folderList, f ->
        val (copies, all) = everything.partition { it.summary.state == NoteState.CONFLICT_COPY }
        val shown = if (f == NoteFilter.ConflictCopies) copies else all.filter { c ->
            val s = c.summary
            when (f) {
                NoteFilter.All, NoteFilter.ConflictCopies -> true
                NoteFilter.Favourites -> s.favourite
                NoteFilter.NoFolder -> s.folder.isEmpty()
                is NoteFilter.Folder -> s.folder == f.path || s.folder.startsWith(f.path + "/")
            }
        }
        val sections = if (f == NoteFilter.All) {
            val (fav, rest) = shown.partition { it.summary.favourite }
            listOfNotNull(
                fav.takeIf { it.isNotEmpty() }?.let { NoteSection(Section.FAVOURITES, it) },
                rest.takeIf { it.isNotEmpty() }?.let { NoteSection(if (fav.isEmpty()) null else Section.RECENT, it) },
            )
        } else {
            listOfNotNull(shown.takeIf { it.isNotEmpty() }?.let { NoteSection(null, it) })
        }
        val counts = HashMap<String, Int>()
        for (c in all) {
            val parts = c.summary.folder.split('/')
            if (c.summary.folder.isNotEmpty()) for (i in 1..parts.size) counts.merge(parts.take(i).joinToString("/"), 1, Int::plus)
        }
        HomeState(
            loaded = true,
            totalNotes = all.size,
            sections = sections,
            folders = folderList,
            folderCounts = counts,
            favouriteCount = all.count { it.summary.favourite },
            noFolderCount = all.count { it.summary.folder.isEmpty() },
            conflictCopyCount = copies.size,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, HomeState())

    fun setFilter(f: NoteFilter) {
        _filter.value = f
    }

    fun toggleLayout() = viewModelScope.launch {
        settings.setHomeLayout(if (layout.value == HomeLayout.GRID) HomeLayout.LIST else HomeLayout.GRID)
    }

    /** Makes an empty note in the folder being shown, then opens it. */
    fun newNote(open: (Long) -> Unit) = viewModelScope.launch {
        val acc = account.value ?: return@launch
        val folder = (filter.value as? NoteFilter.Folder)?.path ?: ""
        val id = repo.createNote(acc.id, folder, "")
        if (filter.value == NoteFilter.Favourites) repo.setFavourite(id, true)
        open(id)
    }

    // ---- delete with Undo ----

    /** The Undo bar is being shown for [p]: from now on it is this screen's to finish. */
    fun takePendingDelete(): PendingDelete? = undoDelete.take()

    fun undo(p: PendingDelete) = appScope.launch {
        repo.undoDelete(p.noteId, p.previous)
        undoDelete.release(p.noteId)
    }

    fun finishDeletes(p: PendingDelete) = appScope.launch {
        undoDelete.release(p.noteId)
        repo.finishDeletes()
    }

    // ---- folders ----

    fun createFolder(path: String) = viewModelScope.launch {
        val acc = account.value ?: return@launch
        repo.createFolder(acc.id, path)?.let { _filter.value = NoteFilter.Folder(it) }
    }

    fun renameFolder(from: String, to: String) = viewModelScope.launch {
        val acc = account.value ?: return@launch
        if (repo.renameFolder(acc.id, from, to)) {
            val f = _filter.value
            if (f is NoteFilter.Folder && (f.path == from || f.path.startsWith("$from/"))) {
                _filter.value = NoteFilter.Folder(NotesRepository.normalizeFolder(to) + f.path.substring(from.length))
            }
        }
    }

    fun deleteFolder(path: String, deleteNotes: Boolean) = viewModelScope.launch {
        val acc = account.value ?: return@launch
        repo.deleteFolder(acc.id, path, deleteNotes)
        val f = _filter.value
        if (f is NoteFilter.Folder && (f.path == path || f.path.startsWith("$path/"))) _filter.value = NoteFilter.All
    }
}
