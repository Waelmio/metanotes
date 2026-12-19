package app.metanotes.ui.home

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.metanotes.R
import app.metanotes.data.NotesRepository
import app.metanotes.data.Undo
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.di.ApplicationScope
import app.metanotes.ui.common.ActionSheet
import app.metanotes.ui.common.FolderPickerDialog
import app.metanotes.ui.common.SheetAction
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What can be done with a note from a list (the notes home, the search results): its long press opens a sheet with
 * these choices. The note is followed while the sheet or the folder choice is open: if sync takes it away, they close.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class NoteActionsViewModel @Inject constructor(
    private val repo: NotesRepository,
    private val undo: Undo,
    @param:ApplicationScope private val appScope: CoroutineScope,
    /** Which note and which step, so turning the phone keeps them. */
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val noteId = saved.getStateFlow<Long?>(NOTE, null)

    /** True while the folder is being chosen, false while the sheet shows. */
    val moving: StateFlow<Boolean> = saved.getStateFlow(MOVING, false)

    val note: StateFlow<NoteEntity?> = noteId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.observeNote(id) }
        .map { n -> n?.takeIf { it.state != NoteState.DELETED } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val folders: StateFlow<List<String>> = note.map { it?.accountId }.distinctUntilChanged()
        .flatMapLatest { a -> if (a == null) flowOf(emptyList()) else repo.folders(a) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun open(id: Long) = show(id, moving = false)

    fun chooseFolder(id: Long) = show(id, moving = true)

    private fun show(id: Long, moving: Boolean) {
        saved[MOVING] = moving
        saved[NOTE] = id
    }

    fun close() {
        saved[NOTE] = null // [moving] stays: the note takes a moment to go, and the sheet would flash after the folder choice
    }

    // These outlive the screen.

    fun setFavourite(id: Long, value: Boolean) = appScope.launch { repo.setFavourite(id, value) }

    fun moveTo(id: Long, folder: String) = appScope.launch { repo.moveToFolder(id, folder) }

    /** The bar at the bottom then offers Undo. */
    fun delete(id: Long) = appScope.launch { undo.deleteNote(id) }

    private companion object {
        const val NOTE = "note"
        const val MOVING = "moving"
    }
}

/** The sheet of a long-pressed note, and the folder choice it leads to. A view only note can only be a favourite. */
@Composable
fun NoteActions(vm: NoteActionsViewModel) {
    val note by vm.note.collectAsStateWithLifecycle()
    val moving by vm.moving.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val n = note ?: return
    if (moving) {
        if (!n.readOnly) FolderPickerDialog(
            current = n.folder,
            folders = folders,
            onPick = {
                vm.moveTo(n.id, it)
                vm.close()
            },
            onDismiss = vm::close,
        )
        return
    }
    ActionSheet(n.title.ifEmpty { stringResource(R.string.untitled) }, onDismiss = vm::close) {
        SheetAction(
            if (n.favourite) R.drawable.ic_star_filled else R.drawable.ic_star,
            stringResource(if (n.favourite) R.string.unfavourite else R.string.favourite),
        ) {
            vm.setFavourite(n.id, !n.favourite)
            vm.close()
        }
        if (n.readOnly) {
            Text(
                if (n.serverError) stringResource(R.string.server_error_note, n.serverMessage.orEmpty()) else stringResource(R.string.read_only_note),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp),
            )
        } else {
            SheetAction(R.drawable.ic_folder, stringResource(R.string.move_to_folder)) { vm.chooseFolder(n.id) }
            SheetAction(R.drawable.ic_delete, stringResource(R.string.delete_note), danger = true) {
                vm.delete(n.id)
                vm.close()
            }
        }
    }
}

/**
 * A note in a list: a tap opens it, a long press opens its sheet. A screen reader says so, and also offers the
 * sheet's choices as the note's own actions.
 */
@Composable
fun Modifier.noteClicks(id: Long, favourite: Boolean, readOnly: Boolean, actions: NoteActionsViewModel, onOpen: () -> Unit): Modifier {
    val star = stringResource(if (favourite) R.string.unfavourite else R.string.favourite)
    val move = stringResource(R.string.move_to_folder)
    val delete = stringResource(R.string.delete_note)
    // In the search results the keyboard is open: left so, it would come back when the sheet closes, over the list and under the Undo bar.
    val keyboard = LocalSoftwareKeyboardController.current
    return this
        .semantics {
            customActions = listOfNotNull(
                CustomAccessibilityAction(star) { actions.setFavourite(id, !favourite); true },
                if (readOnly) null else CustomAccessibilityAction(move) { actions.chooseFolder(id); true },
                if (readOnly) null else CustomAccessibilityAction(delete) { actions.delete(id); true },
            )
        }
        .combinedClickable(onClick = onOpen, onLongClickLabel = stringResource(R.string.show_options), onLongClick = {
            keyboard?.hide()
            actions.open(id)
        })
}
