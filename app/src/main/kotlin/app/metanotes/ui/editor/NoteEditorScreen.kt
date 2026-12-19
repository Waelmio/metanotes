package app.metanotes.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.db.NoteState
import app.metanotes.editor.ui.EditorColors
import app.metanotes.editor.ui.EditorSettings
import app.metanotes.editor.ui.EditorTools
import app.metanotes.editor.ui.MarkdownEditor
import app.metanotes.ui.common.FolderPickerDialog
import app.metanotes.ui.common.MenuAction
import app.metanotes.ui.common.MenuIcon
import app.metanotes.ui.common.folderLabel
import app.metanotes.ui.theme.LocalExtraColors

/** One note: top bar (folder, saved, favourite, ⋮) and the editor. The first line is drawn as the title. */
@Composable
fun NoteEditorScreen(
    noteId: Long,
    onBack: () -> Unit,
    /** Opens another note (the note a conflict copy belongs to). */
    onOpenNote: (Long) -> Unit = {},
    /** Opens the conflict screen for a conflict copy. */
    onReview: (Long) -> Unit = {},
    /** Opens a picture of the note full screen (its link as written). */
    onOpenPicture: (String) -> Unit = {},
    vm: EditorViewModel = hiltViewModel<EditorViewModel, EditorViewModel.Factory>(key = "note-$noteId") { it.create(noteId) },
) {
    val note by vm.note.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val status by vm.saveStatus.collectAsStateWithLifecycle()
    val openConflicts by vm.openConflicts.collectAsStateWithLifecycle()
    val copyOpen by vm.copyOpen.collectAsStateWithLifecycle()
    val editor = vm.editor
    val leave = {
        vm.leave()
        onBack()
    }
    BackHandler(onBack = leave)
    // The keyboard belongs to the editor: close it when the editor goes, or it stays over the notes list.
    val view = LocalView.current
    DisposableEffect(view) {
        onDispose {
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }
    // Android may stop the app without warning once it is in the background, so write the note as soon as the
    // screen starts to leave (pause comes before stop, so less can be lost).
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.saveNow() }

    vm.onOpenPicture = onOpenPicture
    var picking by rememberSaveable { mutableStateOf(false) }
    var addingImage by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(vm) { vm.notices.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val settings = remember(scheme) {
        EditorSettings(colors = EditorColors.from(scheme), sideMargin = 22.dp, titleFirstLine = true)
    }

    Surface(Modifier.fillMaxSize(), color = scheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = leave) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                val n = note
                if (n != null) {
                    Row(
                        Modifier
                            .height(32.dp)
                            .widthIn(max = 180.dp)
                            .background(scheme.surfaceContainer, RoundedCornerShape(16.dp))
                            .clickable(enabled = !n.readOnly) { picking = true }
                            .padding(start = 12.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(folderLabel(n.folder), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (!n.readOnly) Icon(painterResource(R.drawable.ic_chevron_down), stringResource(R.string.move_to_folder), Modifier.padding(start = 2.dp).size(18.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                // A note with checkboxes shows "2 of 6 done" where "Saved" would be (as in the mockup);
                // "Saving…" and "Not saved" still show while they apply.
                val progress = editor?.checklistProgress
                Text(
                    when {
                        status == SaveStatus.SAVED && progress != null && progress.total > 0 ->
                            stringResource(R.string.checklist_progress, progress.done, progress.total)
                        else -> stringResource(
                            when (status) {
                                SaveStatus.SAVED -> R.string.saved
                                SaveStatus.PENDING -> R.string.saving
                                SaveStatus.FAILED -> R.string.save_failed
                            },
                        )
                    },
                    fontSize = 12.sp,
                    color = if (status == SaveStatus.FAILED) scheme.error else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 2.dp),
                )
                if (n != null) {
                    IconButton(onClick = { vm.setFavourite(!n.favourite) }) {
                        Icon(
                            painterResource(if (n.favourite) R.drawable.ic_star_filled else R.drawable.ic_star),
                            stringResource(if (n.favourite) R.string.unfavourite else R.string.favourite),
                            tint = if (n.favourite) scheme.primary else scheme.onSurface,
                        )
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val fullText = editor?.fullText == true
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.full_text_mode)) },
                            leadingIcon = { MenuIcon(R.drawable.ic_symbols) },
                            trailingIcon = { Checkbox(checked = fullText, onCheckedChange = null) },
                            modifier = Modifier.semantics {
                                role = Role.Checkbox
                                toggleableState = ToggleableState(fullText)
                            },
                            onClick = {
                                menu = false
                                editor?.toggleFullText()
                            },
                        )
                        if (note?.readOnly != true) MenuAction(R.drawable.ic_delete, stringResource(R.string.delete_note), danger = true) {
                            menu = false
                            vm.delete(onBack)
                        }
                    }
                }
            }
            note?.let { ServerNotice(it.readOnly, it.serverError, it.serverMessage) }
            note?.let { n ->
                val original = n.conflictOf
                when {
                    n.state == NoteState.CONFLICT_COPY && copyOpen ->
                        ConflictNotice(stringResource(R.string.conflict_copy_note), stringResource(R.string.conflict_review)) { onReview(n.id) }
                    n.state == NoteState.CONFLICT_COPY && original != null ->
                        ConflictNotice(stringResource(R.string.conflict_copy_resolved), stringResource(R.string.conflict_open_note)) { onOpenNote(original) }
                    n.state == NoteState.CONFLICT_COPY ->
                        ConflictNotice(stringResource(R.string.conflict_copy_note), stringResource(R.string.conflict_review)) { onReview(n.id) }
                    openConflicts.isNotEmpty() ->
                        ConflictNotice(stringResource(R.string.conflict_note_has_copy), stringResource(R.string.conflict_review)) { onReview(openConflicts.first()) }
                }
            }
            when {
                vm.missing -> Text(
                    stringResource(R.string.note_missing),
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                editor != null -> {
                    if (vm.addingPicture) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 6.dp)) {
                        MarkdownEditor(editor, Modifier.fillMaxWidth(), settings, images = vm.pictures)
                    }
                    // Row / Column bar in a table, formatting bar while typing, formatting panel in the keyboard's place
                    // (with its Image button, unless the note is read-only).
                    EditorTools(editor, settings = settings, onInsertImage = if (note?.readOnly == true) null else ({ addingImage = true }))
                    LaunchedEffect(editor) { if (vm.startsEmpty) editor.focus() }
                }
            }
        }
    }
    AddImage(vm, addingImage) { addingImage = false }
    val n = note
    if (picking && n != null) {
        FolderPickerDialog(
            current = n.folder,
            folders = folders,
            onPick = {
                vm.moveTo(it)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * Both sides changed the note: the note took the server's version and the phone's is kept as a conflict copy.
 * The button opens the conflict screen (or, on a settled copy, the note it belongs to).
 */
@Composable
private fun ConflictNotice(text: String, action: String, onAction: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .background(LocalExtraColors.current.attentionSoft, RoundedCornerShape(12.dp))
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = c.onSurface, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
        TextButton(onClick = onAction) { Text(action) }
    }
}

/** Why a note can't be changed here: read-only on the server, or the server can't read it. */
@Composable
private fun ServerNotice(readOnly: Boolean, serverError: Boolean, message: String?) {
    if (!readOnly && !serverError) return
    val c = MaterialTheme.colorScheme
    Text(
        if (serverError) stringResource(R.string.server_error_note, message.orEmpty()) else stringResource(R.string.read_only_note),
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = if (serverError) c.onErrorContainer else c.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .background(if (serverError) c.errorContainer else c.surfaceContainer, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}
