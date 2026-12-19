package app.metanotes.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.metanotes.R
import app.metanotes.backend.ical.Reminders
import app.metanotes.data.AppSettings
import app.metanotes.data.OverdueTasks
import app.metanotes.data.PriorityLook
import app.metanotes.data.QuickAddSuggestions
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
    private val reminders: app.metanotes.tasks.ReminderScheduler,
    private val notifier: app.metanotes.tasks.ReminderNotifier,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val accountId = MutableStateFlow<Long?>(null)

    fun follow(id: Long) {
        accountId.value = id
    }

    val defaultList: StateFlow<Long?> = settings.defaultTaskList.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val lists: StateFlow<List<TaskListEntity>> = accountId.flatMapLatest { id ->
        if (id == null) kotlinx.coroutines.flow.flowOf(emptyList()) else tasks.lists(id)
    }.map { TaskViews.sortLists(it).filter { l -> l.writable && !l.hidden } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allDayMinute: StateFlow<Int> = settings.allDayReminderMinute.stateIn(viewModelScope, SharingStarted.Eagerly, 9 * 60)
    fun setAllDayMinute(m: Int) = viewModelScope.launch { settings.setAllDayReminderMinute(m) }
    val defaultReminders: StateFlow<Set<Reminders.Preset>> = settings.defaultReminders.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    fun setDefaultReminders(p: Set<Reminders.Preset>) = viewModelScope.launch { settings.setDefaultReminders(p) }
    val overdueTasks: StateFlow<OverdueTasks> = settings.overdueTasks.stateIn(viewModelScope, SharingStarted.Eagerly, OverdueTasks.KEEP_REMINDING)
    fun setOverdueTasks(choice: OverdueTasks) = appScope.launch { reminders.setOverdueTasks(choice) }
    val suggestions: StateFlow<QuickAddSuggestions> = settings.quickAddSuggestions.stateIn(viewModelScope, SharingStarted.Eagerly, QuickAddSuggestions.ROW)
    fun setSuggestions(s: QuickAddSuggestions) = viewModelScope.launch { settings.setQuickAddSuggestions(s) }
    val priorityLook: StateFlow<PriorityLook> = settings.priorityLook.stateIn(viewModelScope, SharingStarted.Eagerly, PriorityLook.LABEL)
    fun setPriorityLook(p: PriorityLook) = viewModelScope.launch { settings.setPriorityLook(p) }
    fun canRingExactly() = reminders.canRingExactly()
    fun notificationsOn() = notifier.enabled()

    fun setDefaultList(id: Long) = viewModelScope.launch { settings.setDefaultTaskList(id) }
    fun turnOn(id: Long) = appScope.launch { tasks.turnOn(id) }
    fun turnOff(id: Long) = appScope.launch { tasks.turnOff(id) }
    suspend fun unsent(id: Long) = tasks.unsentCount(id)
}

/** Settings → "Tasks and reminders" (mockup Settings). */
@Composable
fun TasksSettingsSection(account: AccountEntity, vm: TasksSettingsViewModel = hiltViewModel()) {
    vm.follow(account.id)
    val c = MaterialTheme.colorScheme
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
    val current = lists.firstOrNull { it.id == defaultId } ?: lists.firstOrNull()
    if (current != null) {
        SettingRow(onClick = { dialog = "list" }) {
            Label(stringResource(R.string.settings_default_list), null, Modifier.weight(1f))
            Value(listName(current))
        }
    }
    val priorityLook by vm.priorityLook.collectAsStateWithLifecycle()
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp)) {
        Label(stringResource(R.string.setting_priority_look), null, Modifier)
        Segmented(
            listOf(stringResource(R.string.priority_look_label), stringResource(R.string.priority_look_square), stringResource(R.string.priority_look_flag)),
            priorityLook.ordinal,
            wide = true,
        ) { vm.setPriorityLook(PriorityLook.entries[it]) }
        // What it looks like, as there are three to choose from.
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            for (b in listOf(TaskViews.Band.HIGH, TaskViews.Band.MEDIUM, TaskViews.Band.LOW)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (priorityLook == PriorityLook.FLAG && b != TaskViews.Band.LOW) app.metanotes.ui.tasks.PriorityFlag(b, 19.dp, Modifier.padding(end = 6.dp))
                    app.metanotes.ui.tasks.PriorityMark(b, priorityLook)
                }
            }
        }
    }
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    SettingRow(onClick = { dialog = "suggestions" }) {
        Label(stringResource(R.string.setting_suggestions), null, Modifier.weight(1f).padding(end = 12.dp))
        Value(suggestionsName(suggestions))
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val use24h = android.text.format.DateFormat.is24HourFormat(context)
    val allDay by vm.allDayMinute.collectAsStateWithLifecycle()
    // The phone's pages can change these two: looked at again on return.
    var resumed by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose { }
    }
    val notificationsOn = remember(resumed) { vm.notificationsOn() }
    val exact = remember(resumed) { vm.canRingExactly() }
    val defaults by vm.defaultReminders.collectAsStateWithLifecycle()
    SettingRow(onClick = { dialog = "reminders" }) {
        Label(stringResource(R.string.setting_default_reminders), null, Modifier.weight(1f).padding(end = 12.dp))
        Value(
            when (defaults.size) {
                0 -> stringResource(R.string.setting_default_reminders_none)
                1 -> app.metanotes.ui.tasks.presetName(defaults.single(), use24h, allDay)
                else -> pluralStringResource(R.plurals.setting_default_reminders_count, defaults.size, defaults.size)
            },
        )
    }
    SettingRow(onClick = { dialog = "allday" }) {
        Label(stringResource(R.string.setting_all_day_time), null, Modifier.weight(1f))
        Value(app.metanotes.ui.tasks.timeText(allDay, use24h))
    }
    val overdue by vm.overdueTasks.collectAsStateWithLifecycle()
    SettingRow(onClick = { dialog = "overdue" }) {
        Label(stringResource(R.string.setting_overdue), null, Modifier.weight(1f).padding(end = 12.dp))
        Value(overdueName(overdue))
    }
    SettingRow(onClick = {
        context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
        )
    }) {
        Label(stringResource(R.string.setting_notifications), null, Modifier.weight(1f))
        Value(stringResource(if (notificationsOn) R.string.setting_on else R.string.setting_off))
    }
    if (android.os.Build.VERSION.SDK_INT >= 31) {
        SettingRow(onClick = {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:" + context.packageName)),
            )
        }) {
            Label(
                stringResource(R.string.setting_exact_alarms),
                if (exact) null else stringResource(R.string.setting_not_allowed),
                Modifier.weight(1f),
            )
            Value(stringResource(if (exact) R.string.setting_allowed else R.string.setting_off))
        }
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
    when (dialog) {
        "reminders" -> DefaultRemindersDialog(defaults, use24h, allDay, onDismiss = { dialog = null }) { chosen ->
            vm.setDefaultReminders(chosen)
            dialog = null
            // Reminders need Android's permission (choice 20): asked here, as these come without the reminder sheet.
            if (chosen.isNotEmpty() && !notificationsOn && android.os.Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        "allday" -> app.metanotes.ui.tasks.TimeDialog(
            start = allDay, use24h = use24h, onAllDay = { dialog = null },
            onPick = { vm.setAllDayMinute(it); dialog = null },
            dismissText = R.string.cancel,
        )
        "overdue" -> ChoiceDialog(
            stringResource(R.string.setting_overdue),
            OverdueTasks.entries.map { overdueName(it) },
            overdue.ordinal,
            helps = OverdueTasks.entries.map { overdueHelp(it) },
            onDismiss = { dialog = null },
        ) {
            val choice = OverdueTasks.entries[it]
            vm.setOverdueTasks(choice)
            if (choice == OverdueTasks.SUMMARY && !notificationsOn && android.os.Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        "suggestions" -> ChoiceDialog(
            stringResource(R.string.setting_suggestions),
            QuickAddSuggestions.entries.map { suggestionsName(it) },
            suggestions.ordinal,
            help = stringResource(R.string.setting_suggestions_help),
            onDismiss = { dialog = null },
        ) { vm.setSuggestions(QuickAddSuggestions.entries[it]) }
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

/** Settings → Default reminders: any number of them, or none. */
@Composable
private fun DefaultRemindersDialog(chosen: Set<Reminders.Preset>, use24h: Boolean, allDayMinute: Int, onDismiss: () -> Unit, onSave: (Set<Reminders.Preset>) -> Unit) {
    var names by rememberSaveable { mutableStateOf(chosen.map { it.name }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.setting_default_reminders)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.setting_default_reminders_help), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                for (p in Reminders.Preset.entries) {
                    val on = p.name in names
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(on, role = androidx.compose.ui.semantics.Role.Checkbox) { names = if (on) names - p.name else names + p.name },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null)
                        Text(app.metanotes.ui.tasks.presetName(p, use24h, allDayMinute), fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(Reminders.Preset.entries.filter { it.name in names }.toSet()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun suggestionsName(s: QuickAddSuggestions) = stringResource(
    when (s) {
        QuickAddSuggestions.ROW -> R.string.setting_suggestions_row
        QuickAddSuggestions.LIST -> R.string.setting_suggestions_list
        QuickAddSuggestions.GREY -> R.string.setting_suggestions_grey
        QuickAddSuggestions.OFF -> R.string.setting_suggestions_off
    },
)

@Composable
private fun overdueName(o: OverdueTasks) = stringResource(
    when (o) {
        OverdueTasks.REMIND_ONCE -> R.string.setting_overdue_once
        OverdueTasks.KEEP_REMINDING -> R.string.setting_overdue_keep
        OverdueTasks.SUMMARY -> R.string.setting_overdue_summary
    },
)

@Composable
private fun overdueHelp(o: OverdueTasks) = stringResource(
    when (o) {
        OverdueTasks.REMIND_ONCE -> R.string.setting_overdue_once_help
        OverdueTasks.KEEP_REMINDING -> R.string.setting_overdue_keep_help
        OverdueTasks.SUMMARY -> R.string.setting_overdue_summary_help
    },
)
