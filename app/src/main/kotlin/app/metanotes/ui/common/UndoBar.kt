package app.metanotes.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.Undo
import app.metanotes.data.Undoable
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class UndoBarViewModel @Inject constructor(val undo: Undo) : ViewModel()

/**
 * "Note deleted · Undo", "Task completed · Undo"…: the standard bar at the bottom. The offer and its time belong to
 * [Undo], so every screen that shows this bar shows the same one, and changing screens doesn't end it.
 */
@Composable
fun UndoBar(modifier: Modifier = Modifier, vm: UndoBarViewModel = hiltViewModel()) {
    val offer by vm.undo.offer.collectAsStateWithLifecycle()
    val host = remember { SnackbarHostState() }
    val text = offer?.let { undoText(it) }
    val action = stringResource(R.string.undo)
    LaunchedEffect(offer) {
        // [Undo] keeps the time: when the offer ends or a newer one comes, this is cancelled and the bar goes.
        val o = offer ?: return@LaunchedEffect
        if (host.showSnackbar(text.orEmpty(), action, duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) vm.undo.undo(o)
    }
    SnackbarHost(host, modifier)
}

/** A screen without a place of its own for the bar: it lies over the bottom, above the keyboard. */
@Composable
fun WithUndoBar(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()
        UndoBar(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding())
    }
}

@Composable
private fun undoText(o: Undoable): String = when (o) {
    is Undoable.NotesDeleted -> pluralStringResource(R.plurals.notes_deleted, o.notes.size, o.notes.size)
    is Undoable.TasksDeleted -> pluralStringResource(R.plurals.tasks_deleted, o.ids.size, o.ids.size)
    is Undoable.TaskDone -> {
        val next = o.tick.movedTo
        if (next != null) stringResource(R.string.task_done_next, dayText(next))
        else pluralStringResource(R.plurals.tasks_completed, o.tick.tasks.size, o.tick.tasks.size)
    }
}

/** "Mon 4 Jan", with the year when it is another one. */
private fun dayText(d: LocalDate): String =
    d.format(DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "EEE d MMM" else "EEE d MMM yyyy", Locale.getDefault()))
