package app.metanotes.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.metanotes.R
import app.metanotes.data.AppSettings
import app.metanotes.data.TaskView
import app.metanotes.data.TasksRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.TaskListEntity
import app.metanotes.di.ApplicationScope
import app.metanotes.ui.tasks.TaskViews
import app.metanotes.ui.tasks.listName
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class TasksSettingsViewModel @Inject constructor(
    private val tasks: TasksRepository,
    private val settings: AppSettings,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val accountId = MutableStateFlow<Long?>(null)

    fun follow(id: Long) {
        accountId.value = id
    }

    val view: StateFlow<TaskView> = settings.taskView.stateIn(viewModelScope, SharingStarted.Eagerly, TaskView.LISTS)
    val defaultList: StateFlow<Long?> = settings.defaultTaskList.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val lists: StateFlow<List<TaskListEntity>> = accountId.flatMapLatest { id ->
        if (id == null) kotlinx.coroutines.flow.flowOf(emptyList()) else tasks.lists(id)
    }.map { TaskViews.sortLists(it).filter { l -> l.writable } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun setView(v: TaskView) = viewModelScope.launch { settings.setTaskView(v) }
    fun setDefaultList(id: Long) = viewModelScope.launch { settings.setDefaultTaskList(id) }
    fun turnOn(id: Long) = appScope.launch { tasks.turnOn(id) }
    fun turnOff(id: Long) = appScope.launch { tasks.turnOff(id) }
    suspend fun unsent(id: Long) = tasks.unsentCount(id)
}

/** Settings → "Tasks and reminders" (mockup Settings; reminders' rows come with the reminders). */
@Composable
fun TasksSettingsSection(account: AccountEntity, vm: TasksSettingsViewModel = hiltViewModel()) {
    vm.follow(account.id)
    val c = MaterialTheme.colorScheme
    val view by vm.view.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val defaultId by vm.defaultList.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var unsent by rememberSaveable { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val server = account.type == AccountType.NEXTCLOUD

    Group(stringResource(R.string.settings_tasks))
    if (!account.tasksOn) {
        SettingRow(onClick = { vm.turnOn(account.id) }) {
            Label(stringResource(R.string.settings_tasks_switch), null, Modifier.weight(1f))
            Text(stringResource(R.string.settings_tasks_off_value), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.primary)
        }
        return
    }
    SettingRow(onClick = {
        scope.launch {
            unsent = vm.unsent(account.id)
            dialog = "off"
        }
    }, role = androidx.compose.ui.semantics.Role.Switch) {
        Label(
            stringResource(R.string.settings_tasks_switch),
            stringResource(if (server) R.string.settings_tasks_on_help_server else R.string.settings_tasks_on_help_local),
            Modifier.weight(1f),
        )
        androidx.compose.material3.Switch(checked = true, onCheckedChange = null)
    }
    SettingRow {
        Label(stringResource(R.string.settings_default_task_view), null, Modifier.weight(1f))
        Segmented(
            listOf(stringResource(R.string.task_view_lists), stringResource(R.string.task_view_by_date)),
            if (view == TaskView.LISTS) 0 else 1,
        ) { vm.setView(if (it == 0) TaskView.LISTS else TaskView.BY_DATE) }
    }
    val current = lists.firstOrNull { it.id == defaultId } ?: lists.firstOrNull()
    if (current != null) {
        SettingRow(onClick = { dialog = "list" }) {
            Label(stringResource(R.string.settings_default_list), null, Modifier.weight(1f))
            Value(listName(current))
        }
    }
    when (dialog) {
        "list" -> ChoiceDialog(
            stringResource(R.string.settings_default_list),
            lists.map { listName(it) },
            lists.indexOf(current),
            onDismiss = { dialog = null },
        ) { vm.setDefaultList(lists[it].id) }
        "off" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.settings_tasks_off_title)) },
            text = {
                val base = stringResource(if (server) R.string.settings_tasks_off_text else R.string.settings_tasks_off_text_local)
                Text(if (unsent > 0) base + "\n\n" + pluralStringResource(R.plurals.settings_tasks_off_unsent, unsent, unsent) else base)
            },
            confirmButton = {
                TextButton(onClick = { dialog = null; vm.turnOff(account.id) }) { Text(stringResource(R.string.turn_off), color = c.error) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
