package app.metanotes.ui.conflict

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.ConflictChoice
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.di.ApplicationScope
import app.metanotes.editor.core.LineDiff
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** What the conflict screen shows. */
data class ConflictState(
    val loaded: Boolean = false,
    /** The conflict copy: the phone's version. Null if it no longer exists. */
    val copy: NoteEntity? = null,
    /** The note the copy belongs to (the server's version); null if it was deleted. */
    val note: NoteEntity? = null,
    /** The copy still waits for a choice. */
    val open: Boolean = false,
    /** Server's text first, phone's second. */
    val parts: List<LineDiff.Part> = emptyList(),
) {
    val readOnly: Boolean get() = note?.readOnly == true
    /** The note has phone changes made after the conflict: it is no longer simply the server's version. */
    val noteChangedSince: Boolean get() = note != null && note.state != NoteState.SYNCED
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ConflictViewModel.Factory::class)
class ConflictViewModel @AssistedInject constructor(
    @Assisted val copyId: Long,
    private val repo: NotesRepository,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(copyId: Long): ConflictViewModel
    }

    private val copy = repo.observeNote(copyId)

    val state: StateFlow<ConflictState> = copy.flatMapLatest { c ->
        val owner = c?.conflictOf
        if (c == null || c.state != NoteState.CONFLICT_COPY) flowOf(ConflictState(loaded = true, copy = c))
        else if (owner == null) flowOf(ConflictState(loaded = true, copy = c, open = true))
        else combine(repo.observeNote(owner), repo.openConflicts(owner)) { n, open ->
            val note = n?.takeIf { it.state != NoteState.DELETED }
            ConflictState(
                loaded = true,
                copy = c,
                note = note,
                open = copyId in open || note == null,
                parts = if (note == null) emptyList() else LineDiff.compare(note.content, c.content),
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ConflictState())

    /** True while a choice is being saved (the buttons wait). */
    val busy = MutableStateFlow(false)

    /** Saves the choice, then calls [then] with the note to open (null: just go back). */
    fun choose(choice: ConflictChoice, then: (Long?) -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            // In the app's scope: the choice is saved even if the screen goes away meanwhile.
            val open = appScope.async { repo.resolveConflict(copyId, choice) }.await()
            busy.value = false
            then(open)
        }
    }
}
