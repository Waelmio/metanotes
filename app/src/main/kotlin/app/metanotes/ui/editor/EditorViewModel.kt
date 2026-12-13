package app.metanotes.ui.editor

import app.metanotes.data.AppSettings
import app.metanotes.data.MarkdownSymbols
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.metanotes.data.EditBase
import app.metanotes.data.NotesRepository
import app.metanotes.data.PendingDelete
import app.metanotes.data.UndoDelete
import app.metanotes.data.db.NoteEntity
import app.metanotes.data.db.NoteState
import app.metanotes.di.ApplicationScope
import app.metanotes.editor.ui.EditorState
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = EditorViewModel.Factory::class)
class EditorViewModel @AssistedInject constructor(
    @Assisted val noteId: Long,
    private val repo: NotesRepository,
    private val undoDelete: UndoDelete,
    private val settings: AppSettings,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(noteId: Long): EditorViewModel
    }

    /** The note's row (folder, favourite…), kept current. The text in it may be behind what is typed. */
    val note: StateFlow<NoteEntity?> = repo.observeNote(noteId).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val folders: StateFlow<List<String>> = note.filterNotNull()
        .flatMapLatest { repo.folders(it.accountId) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The conflicts of this note still waiting for a choice (their conflict copies), newest first. */
    val openConflicts: StateFlow<List<Long>> = repo.openConflicts(noteId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** For a conflict copy: true while its conflict still waits for a choice. */
    val copyOpen: StateFlow<Boolean> = note
        .flatMapLatest { n -> n?.conflictOf?.let { owner -> repo.openConflicts(owner).map { noteId in it } } ?: flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** The text the database had when the editor last read or wrote it. */
    private var shownText = ""

    /**
     * The server version the editor's text grew from (its ETag and text). Kept while the editor is in step with
     * the database; if sync puts a newer server version in while you type, the save uses this one as the base,
     * so the server's change meets yours as a conflict instead of being replaced.
     */
    private var base: EditBase? = null

    private val saver = NoteSaver(viewModelScope) { text ->
        val expected = shownText
        shownText = text
        try {
            repo.saveContent(noteId, text, expected, base)
        } catch (e: Throwable) {
            shownText = expected
            throw e
        }
    }
    val saveStatus: StateFlow<SaveStatus> = saver.status

    /** The editor, once the note is read. Null while loading; [missing] if the note no longer exists. */
    var editor by mutableStateOf<EditorState?>(null)
        private set
    var missing by mutableStateOf(false)
        private set
    /** True for a note with no text yet when opened: the editor then takes the focus. */
    var startsEmpty = false
        private set

    init {
        viewModelScope.launch {
            val n = repo.note(noteId)
            if (n == null) {
                missing = true
                return@launch
            }
            startsEmpty = n.content.isEmpty() && !n.readOnly
            shownText = n.content
            base = baseOf(n)
            val symbols = settings.markdownSymbols.first()
            editor = EditorState(n.content).also {
                it.onTextChanged = saver::changed
                it.readOnly = n.readOnly
                // Settings, "Markdown symbols: Always": every note opens in Full text mode.
                if (symbols == MarkdownSymbols.ALWAYS) it.fullText = true
            }
            note.filterNotNull().collect(::followDatabase)
        }
    }

    private fun baseOf(n: NoteEntity): EditBase? =
        if (n.remoteId == null) null else EditBase(n.etag, n.baseContent ?: n.content)

    /**
     * The note's row changed. While its text is the one the editor last read or wrote, the editor is in step:
     * the base follows the row (a send that went through moves it on). If sync replaced the text (a newer
     * server version, or the server's side of a conflict) and nothing typed is waiting to be saved, the editor
     * takes it in place (the cursor stays). If you are typing, it is left alone: your text is saved on the
     * base it grew from, and sending it settles the rest (both versions kept if both changed). A note becoming
     * read-only on the server is followed too.
     */
    private fun followDatabase(n: NoteEntity) {
        val e = editor ?: return
        e.readOnly = n.readOnly
        if (n.content == shownText) {
            base = baseOf(n)
            return
        }
        if (e.text != shownText || saveStatus.value != SaveStatus.SAVED) return
        if (n.serverError) return
        e.replaceText(n.content)
        shownText = n.content
        base = baseOf(n)
    }

    fun setFavourite(value: Boolean) = appScope.launch { repo.setFavourite(noteId, value) }

    fun moveTo(folder: String) = appScope.launch { repo.moveToFolder(noteId, folder) }

    /** The app goes to the background: write the text now (it may be stopped without warning after this). */
    fun saveNow() {
        saver.saveNow(appScope)
    }

    /** Leaving the note: write it, and drop it if it was left empty. */
    fun leave() {
        val save = saver.saveNow(appScope)
        appScope.launch {
            save.join()
            repo.discardEmpty(noteId)
        }
    }

    /** Deletes the note; the notes list then offers Undo. */
    fun delete(then: () -> Unit) {
        val save = saver.saveNow(appScope)
        viewModelScope.launch {
            save.join()
            val before = repo.delete(noteId)
            if (before != null && editor?.text?.isNotBlank() == true) undoDelete.offer(PendingDelete(noteId, before))
            else repo.finishDeletes()
            then()
        }
    }

    override fun onCleared() {
        saver.saveNow(appScope)
    }
}
