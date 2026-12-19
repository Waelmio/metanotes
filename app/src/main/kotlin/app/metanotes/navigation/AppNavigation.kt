package app.metanotes.navigation

import androidx.compose.runtime.Composable
import app.metanotes.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Row
import app.metanotes.tasks.TickAnswer
import app.metanotes.tasks.TickQuestion
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.getValue
import app.metanotes.ui.common.WithUndoBar
import app.metanotes.ui.home.MainTab
import app.metanotes.ui.home.MainTabs
import app.metanotes.ui.tasks.ManageListsScreen
import app.metanotes.ui.tasks.NEW_TASK
import app.metanotes.ui.tasks.TaskDetailScreen
import app.metanotes.ui.tasks.TasksHomeScreen
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.metanotes.ui.conflict.ConflictScreen
import app.metanotes.ui.editor.NoteEditorScreen
import app.metanotes.ui.editor.PictureViewerScreen
import app.metanotes.ui.home.NotesHomeScreen
import app.metanotes.ui.search.SearchScreen
import app.metanotes.ui.settings.LicencesScreen
import app.metanotes.ui.settings.SettingsScreen
import app.metanotes.ui.syncstatus.SyncStatusScreen
import app.metanotes.ui.login.LoginMode
import app.metanotes.ui.login.LoginScreen
import app.metanotes.ui.setup.SetupScreen
import kotlinx.serialization.Serializable

/** The screens. Each is a key on the back stack; the stack is kept when Android stops and restores the app. */
@Serializable
data object NotesHome : NavKey

/** A note in the editor. The note exists in the database before the editor opens (a new note is made by +). */
@Serializable
data class NoteEditor(val noteId: Long) : NavKey

/** A picture of a note, full screen ([link] as written in the note). */
@Serializable
data class PictureView(val noteId: Long, val link: String) : NavKey

@Serializable
data object Settings : NavKey

/** A task's page. */
@Serializable
data class TaskDetail(val taskId: Long, val later: Boolean = false) : NavKey

/**
 * A task a reminder notification asks to open; [later]: with the "Remind me again" sheet up; [tick]: Done was
 * tapped, so it is ticked, after the question about its open subtasks.
 */
data class OpenTask(val taskId: Long, val later: Boolean, val tick: Boolean = false)

/** The page of a new task, from quick add: nothing is saved until "Add task" there. */
@Serializable
data object NewTask : NavKey

/** Search across the notes (opened from the home's search bar). */
@Serializable
data object SearchPage : NavKey

/** Manage lists (from the Tasks ⋮ menu and the "Manage" chip). */
@Serializable
data object ManageListsPage : NavKey

/** The licence and the open-source libraries (from Settings, About). */
@Serializable
data object Licences : NavKey

/** Sync status, a full page reached from Settings (and from the home's banner). */
@Serializable
data object SyncStatusPage : NavKey

/** The conflict screen for one conflict copy (the phone's version; its note holds the server's). */
@Serializable
data class Conflict(val copyId: Long) : NavKey

/** The first screen while there is no account: "Sync with Nextcloud" or "Use without a server". */
@Serializable
data object SetupStart : NavKey

/** The login: a new Nextcloud account (from no notes, or uploading the notes kept on this phone), or logging in again. */
@Serializable
data class Login(val mode: LoginMode) : NavKey

/**
 * Opens a screen. A screen already on the stack is gone back to rather than opened twice (note → its copy →
 * "Open note" returns to the note), so the stack never holds the same key twice.
 */
internal fun NavBackStack<NavKey>.open(key: NavKey) {
    val at = lastIndexOf(key)
    if (at < 0) add(key) else while (size > at + 1) removeAt(lastIndex)
}

/**
 * Closes [key]'s screen if it is the one on top. Never removes the last entry: Navigation 3 refuses an empty
 * stack ("NavDisplay backstack cannot be empty"), which was seen once in Step 4 when a late callback (Delete
 * finishing after Back) closed a screen that was already gone.
 */
internal fun NavBackStack<NavKey>.close(key: NavKey) {
    if (size > 1 && lastOrNull() == key) removeAt(lastIndex)
}

/** Back from whatever is on top, never emptying the stack. */
internal fun NavBackStack<NavKey>.back() {
    if (size > 1) removeAt(lastIndex)
}

/** Puts [key] in place of [current] (the conflict screen hands over to the note's editor). */
internal fun NavBackStack<NavKey>.replace(current: NavKey, key: NavKey) {
    close(current)
    open(key)
}

@Composable
fun AppNavigation(
    openTask: OpenTask? = null,
    onTaskOpened: () -> Unit = {},
    openTasksTab: Boolean = false,
    onTasksTabOpened: () -> Unit = {},
    root: RootViewModel = hiltViewModel(),
) {
    val state by root.state.collectAsStateWithLifecycle()
    when (val s = state) {
        RootState.Loading -> Unit
        RootState.NoAccount -> SetupNavigation(root)
        is RootState.Ready -> NotesNavigation(openTask, onTaskOpened, openTasksTab, onTasksTabOpened, onTick = { root.ticks.setDone(it, true) })
    }
    // A tick box anywhere, on a task with open subtasks.
    val tick by root.ticks.question.collectAsStateWithLifecycle()
    tick?.let { TickDialog(it, onAnswer = { a -> root.ticks.answer(a) }) }
    // "Sync now" away from Wi-Fi, with "Only on Wi-Fi" on: one question, whichever screen asked.
    val ask by root.askWithoutWifi.collectAsStateWithLifecycle()
    if (ask) {
        AlertDialog(
            onDismissRequest = { root.answerWithoutWifi(false) },
            title = { Text(stringResource(R.string.wifi_ask_title)) },
            text = { Text(stringResource(R.string.wifi_ask_text)) },
            confirmButton = { TextButton(onClick = { root.answerWithoutWifi(true) }) { Text(stringResource(R.string.wifi_ask_yes)) } },
            dismissButton = { TextButton(onClick = { root.answerWithoutWifi(false) }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun TickDialog(q: TickQuestion, onAnswer: (TickAnswer) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(TickAnswer.CANCEL) },
        title = { Text(pluralStringResource(R.plurals.tick_ask_title, q.openSubtasks, q.openSubtasks)) },
        text = { Text(stringResource(R.string.tick_ask_text, q.title.ifBlank { stringResource(R.string.untitled) })) },
        confirmButton = { TextButton(onClick = { onAnswer(TickAnswer.ALL) }) { Text(stringResource(R.string.tick_ask_all)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { onAnswer(TickAnswer.CANCEL) }) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = { onAnswer(TickAnswer.ONLY_THIS) }) { Text(stringResource(R.string.tick_ask_only)) }
            }
        },
    )
}

/** Setup while there is no account. Once an account exists, [AppNavigation] shows the notes instead. */
@Composable
private fun SetupNavigation(root: RootViewModel) {
    val backStack = rememberNavBackStack(SetupStart)
    NavDisplay(
        backStack = backStack,
        onBack = { backStack.back() },
        transitionSpec = { ScreenMotion.forward(this) },
        popTransitionSpec = { ScreenMotion.back(this) },
        predictivePopTransitionSpec = { ScreenMotion.back(this) },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<SetupStart> { SetupScreen(onUseLocal = root::useLocal, onConnect = { backStack.open(Login(LoginMode.NEW)) }) }
            entry<Login> { key -> LoginScreen(key.mode, onClose = { backStack.close(key) }) }
        },
    )
}

@Composable
private fun NotesNavigation(openTask: OpenTask?, onTaskOpened: () -> Unit, openTasksTab: Boolean, onTasksTabOpened: () -> Unit, onTick: (Long) -> Unit) {
    val backStack = rememberNavBackStack(NotesHome)
    // The summary notification: back to the main screen; [MainTabs] then shows Tasks.
    androidx.compose.runtime.LaunchedEffect(openTasksTab) {
        if (openTasksTab) backStack.removeAll { it != NotesHome }
    }
    androidx.compose.runtime.LaunchedEffect(openTask) {
        if (openTask != null) {
            // Whatever was open stays below; the task goes on top (its old page, if open, is replaced).
            backStack.removeAll { it is TaskDetail && it.taskId == openTask.taskId }
            backStack.add(TaskDetail(openTask.taskId, openTask.later))
            if (openTask.tick) onTick(openTask.taskId)
            onTaskOpened()
        }
    }
    NavDisplay(
        backStack = backStack,
        onBack = { backStack.back() },
        transitionSpec = { ScreenMotion.forward(this) },
        popTransitionSpec = { ScreenMotion.back(this) },
        predictivePopTransitionSpec = { ScreenMotion.back(this) },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider {
            entry<NotesHome> {
                MainTabs(openTasks = openTasksTab, onTasksOpened = onTasksTabOpened, content = { page ->
                    when (page.tab) {
                        MainTab.NOTES -> NotesHomeScreen(
                            page,
                            onOpenNote = { backStack.open(NoteEditor(it)) },
                            onOpenSettings = { backStack.open(Settings) },
                            onOpenSyncStatus = { backStack.open(SyncStatusPage) },
                            onOpenSearch = { backStack.open(SearchPage) },
                        )
                        MainTab.TASKS -> TasksHomeScreen(
                            onOpenTask = { backStack.open(TaskDetail(it)) },
                            onOpenSearch = { backStack.open(SearchPage) },
                            onOpenSettings = { backStack.open(Settings) },
                            onNewTaskPage = { backStack.open(NewTask) },
                            onManageLists = { backStack.open(ManageListsPage) },
                            active = page.active,
                        )
                    }
                })
            }
            entry<SearchPage> { key ->
                WithUndoBar {
                    SearchScreen(onBack = { backStack.close(key) }, onOpenNote = { backStack.open(NoteEditor(it)) }, onOpenTask = { backStack.open(TaskDetail(it)) })
                }
            }
            entry<Licences> { key -> LicencesScreen(onBack = { backStack.close(key) }) }
            entry<ManageListsPage> { key -> ManageListsScreen(onBack = { backStack.close(key) }) }
            entry<TaskDetail> { key ->
                WithUndoBar {
                    TaskDetailScreen(key.taskId, later = key.later, onBack = { backStack.close(key) }, onOpenTask = { backStack.open(TaskDetail(it)) })
                }
            }
            entry<NewTask> { key -> TaskDetailScreen(NEW_TASK, onBack = { backStack.close(key) }, onOpenTask = {}) }
            entry<NoteEditor> { key ->
                NoteEditorScreen(
                    key.noteId,
                    onBack = { backStack.close(key) },
                    onOpenNote = { backStack.open(NoteEditor(it)) },
                    onReview = { backStack.open(Conflict(it)) },
                    onOpenPicture = { link -> backStack.open(PictureView(key.noteId, link)) },
                )
            }
            entry<PictureView> { key -> PictureViewerScreen(key.noteId, key.link, onBack = { backStack.close(key) }) }
            entry<Settings> { key ->
                SettingsScreen(
                    onBack = { backStack.close(key) },
                    onOpenSyncStatus = { backStack.open(SyncStatusPage) },
                    onSyncWithNextcloud = { backStack.open(Login(LoginMode.NEW)) },
                    onOpenLicences = { backStack.open(Licences) },
                )
            }
            entry<Login> { key -> LoginScreen(key.mode, onClose = { backStack.close(key) }) }
            entry<SyncStatusPage> { key ->
                SyncStatusScreen(
                    onBack = { backStack.close(key) },
                    onLogInAgain = { backStack.open(Login(LoginMode.RELOGIN)) },
                    onReview = { backStack.open(Conflict(it)) },
                    onOpenNote = { backStack.open(NoteEditor(it)) },
                    onOpenTask = { backStack.open(TaskDetail(it)) },
                )
            }
            entry<Conflict> { key ->
                ConflictScreen(
                    key.copyId,
                    onBack = { backStack.close(key) },
                    onDone = { note -> if (note == null) backStack.close(key) else backStack.replace(key, NoteEditor(note)) },
                )
            }
        },
    )
}
