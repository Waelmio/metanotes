package app.metanotes.ui.settings

import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.metanotes.account.ServerSettingsOutcome
import app.metanotes.data.AppIcon
import app.metanotes.data.AppIcons
import app.metanotes.data.AppSettings
import app.metanotes.data.HomeLayout
import app.metanotes.data.MarkdownSymbols
import app.metanotes.data.SyncInterval
import app.metanotes.data.ThemeChoice
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.metanotes.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import app.metanotes.account.AccountSetup
import app.metanotes.account.RevokeOutcome
import app.metanotes.sync.SyncFailure
import app.metanotes.sync.toFailure
import app.metanotes.ui.common.AppLogo
import app.metanotes.ui.common.LocalAppIcon
import app.metanotes.ui.common.failureText
import app.metanotes.ui.login.hostOf
import app.metanotes.data.NotesRepository
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.di.ApplicationScope
import app.metanotes.sync.NotesSync
import app.metanotes.sync.SyncScheduler
import app.metanotes.sync.WifiRule
import app.metanotes.sync.SyncStatus
import app.metanotes.ui.common.syncLine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where logging out stands, for its dialog. */
sealed interface LogoutState {
    data object Asking : LogoutState
    data object Busy : LogoutState
    /** Nextcloud could not be asked to delete the app password; "Log out anyway" goes on. */
    data class RevokeFailed(val reason: SyncFailure) : LogoutState
    data object NotAnAppPassword : LogoutState
}

/** Where changing the server's notes folder stands, for its dialog. */
sealed interface FolderChangeState {
    data object Busy : FolderChangeState
    data object Done : FolderChangeState
    data class Waiting(val count: Int) : FolderChangeState
    data class Failed(val reason: SyncFailure) : FolderChangeState
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: NotesRepository,
    private val setup: AccountSetup,
    private val notesSync: NotesSync,
    private val scheduler: SyncScheduler,
    private val settings: AppSettings,
    private val appIcons: AppIcons,
    wifi: WifiRule,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    val waitsForWifi: StateFlow<Boolean> = wifi.waiting
    val account: StateFlow<AccountEntity?> = repo.currentAccount.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val sync: StateFlow<SyncStatus> = notesSync.status

    /** How many changes wait to be sent. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val waiting: StateFlow<Int> = repo.currentAccount
        .flatMapLatest { a -> if (a == null) flowOf(emptyList()) else repo.waiting(a.id) }
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun syncNow() = scheduler.syncNow()

    val interval: StateFlow<SyncInterval> = settings.syncInterval.stateIn(viewModelScope, SharingStarted.Eagerly, SyncInterval.MIN_15)
    val wifiOnly: StateFlow<Boolean> = settings.syncWifiOnly.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val allPictures: StateFlow<Boolean> = settings.downloadAllPictures.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val layout: StateFlow<HomeLayout> = settings.homeLayout.stateIn(viewModelScope, SharingStarted.Eagerly, HomeLayout.GRID)
    val symbols: StateFlow<MarkdownSymbols> = settings.markdownSymbols.stateIn(viewModelScope, SharingStarted.Eagerly, MarkdownSymbols.CURRENT_LINE)
    val theme: StateFlow<ThemeChoice> = settings.theme.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeChoice.SYSTEM)
    val wallpaper: StateFlow<Boolean> = settings.wallpaperColours.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setInterval(v: SyncInterval) = viewModelScope.launch { settings.setSyncInterval(v) }
    fun setWifiOnly(v: Boolean) = viewModelScope.launch { settings.setSyncWifiOnly(v) }
    /** Switched on, the pictures come with a sync right away (or once there is Wi-Fi). */
    fun setAllPictures(v: Boolean) = viewModelScope.launch {
        settings.setDownloadAllPictures(v)
        if (v) scheduler.requestSoon(0)
    }
    fun setLayout(v: HomeLayout) = viewModelScope.launch { settings.setHomeLayout(v) }
    fun setSymbols(v: MarkdownSymbols) = viewModelScope.launch { settings.setMarkdownSymbols(v) }
    fun setTheme(v: ThemeChoice) = viewModelScope.launch { settings.setTheme(v) }
    fun setWallpaper(v: Boolean) = viewModelScope.launch { settings.setWallpaperColours(v) }

    /** In the app's scope: Android may close the screens while the icon changes. */
    fun setAppIcon(v: AppIcon) {
        appScope.launch { appIcons.choose(v) }
    }

    var folderChange by mutableStateOf<FolderChangeState?>(null)

    /** Sends the notes folder and file ending to the server (see [AccountSetup.changeServerSettings]). */
    fun changeServerFolder(folder: String, suffix: String) {
        if (folderChange == FolderChangeState.Busy) return
        folderChange = FolderChangeState.Busy
        viewModelScope.launch {
            folderChange = when (val r = setup.changeServerSettings(folder, suffix)) {
                ServerSettingsOutcome.Done -> FolderChangeState.Done
                is ServerSettingsOutcome.ChangesWaiting -> FolderChangeState.Waiting(r.count)
                is ServerSettingsOutcome.Failed -> FolderChangeState.Failed(r.error.toFailure().reason)
            }
        }
    }

    var logout by mutableStateOf<LogoutState?>(null)
        private set
    var keepNotes by mutableStateOf(true)

    fun askLogOut() {
        keepNotes = true
        logout = LogoutState.Asking
    }

    fun cancelLogOut() {
        if (logout != LogoutState.Busy) logout = null
    }

    /**
     * Log out: Nextcloud is asked to delete the app password first; if that fails, the dialog says so and
     * "Log out anyway" ([force]) carries on. Runs in the app's scope, as this screen may go away meanwhile.
     */
    fun logOut(force: Boolean = false) {
        if (logout == LogoutState.Busy) return
        logout = LogoutState.Busy
        val keep = keepNotes
        appScope.launch {
            if (!force) {
                when (val r = setup.revoke()) {
                    is RevokeOutcome.Failed -> {
                        logout = LogoutState.RevokeFailed(r.error.toFailure().reason)
                        return@launch
                    }
                    RevokeOutcome.NotAnAppPassword -> {
                        logout = LogoutState.NotAnAppPassword
                        return@launch
                    }
                    RevokeOutcome.Done, RevokeOutcome.NoPassword -> Unit
                }
            }
            setup.logOut(keep)
            logout = null
        }
    }
}

/** Settings, as in the mockup: Account, Sync, Notes, Appearance, About. Tasks and reminders since Phase 3. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenSyncStatus: () -> Unit = {},
    onSyncWithNextcloud: () -> Unit = {},
    onOpenLicences: () -> Unit = {},
    vm: SettingsViewModel = hiltViewModel(),
) {
    val account by vm.account.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val waiting by vm.waiting.collectAsStateWithLifecycle()
    val interval by vm.interval.collectAsStateWithLifecycle()
    val wifiOnly by vm.wifiOnly.collectAsStateWithLifecycle()
    val allPictures by vm.allPictures.collectAsStateWithLifecycle()
    val waitsForWifi by vm.waitsForWifi.collectAsStateWithLifecycle()
    val layout by vm.layout.collectAsStateWithLifecycle()
    val symbols by vm.symbols.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val wallpaper by vm.wallpaper.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val c = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val a = account
            val server = a != null && a.type == AccountType.NEXTCLOUD
            Group(stringResource(R.string.account))
            if (!server) {
                Text(stringResource(R.string.account_local), color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
                OutlinedButton(onClick = onSyncWithNextcloud, modifier = Modifier.padding(horizontal = 20.dp)) {
                    Text(stringResource(R.string.account_sync_with_nextcloud), fontWeight = FontWeight.SemiBold)
                }
            } else {
                // As in the mockup: initial, user, "server · Notes API 1.4", then the log out row.
                SettingRow {
                    Box(Modifier.size(40.dp).background(c.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                        Text(a.userName.orEmpty().take(1).uppercase(), color = c.primary, fontWeight = FontWeight.Bold)
                    }
                    Label(a.userName.orEmpty(), stringResource(R.string.account_where, hostOf(a.serverUrl.orEmpty()), a.apiVersion.orEmpty()), Modifier.padding(start = 12.dp).weight(1f))
                }
                SettingRow(onClick = { vm.askLogOut() }) {
                    Text(stringResource(R.string.log_out_revoke), color = c.error, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }

                Group(stringResource(R.string.settings_sync))
                SettingRow(onClick = { dialog = "interval" }) {
                    Label(stringResource(R.string.settings_sync_background), null, Modifier.weight(1f))
                    Value(intervalText(interval))
                }
                SettingRow(onClick = { vm.setWifiOnly(!wifiOnly) }, role = Role.Switch) {
                    Label(stringResource(R.string.settings_wifi_only), stringResource(R.string.settings_wifi_only_help), Modifier.weight(1f).padding(end = 16.dp))
                    Switch(checked = wifiOnly, onCheckedChange = null)
                }
                SettingRow(onClick = { vm.setAllPictures(!allPictures) }, role = Role.Switch) {
                    Label(stringResource(R.string.settings_all_pictures), stringResource(R.string.settings_all_pictures_help), Modifier.weight(1f).padding(end = 16.dp))
                    Switch(checked = allPictures, onCheckedChange = null)
                }
                SettingRow {
                    Label(
                        syncLine(sync, a.lastFullSync, waitsForWifi),
                        if (waiting == 0) stringResource(R.string.no_changes_waiting) else pluralStringResource(R.plurals.changes_waiting, waiting, waiting),
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.syncNow() }, enabled = !sync.running) { Text(stringResource(R.string.sync_now), fontWeight = FontWeight.Bold) }
                }
                SettingRow(onClick = onOpenSyncStatus) {
                    Label(stringResource(R.string.sync_status), stringResource(R.string.sync_status_summary), Modifier.weight(1f))
                    Icon(painterResource(R.drawable.ic_chevron_right), null, tint = c.onSurfaceVariant)
                }
            }

            Group(stringResource(R.string.settings_notes))
            SettingRow {
                Label(stringResource(R.string.settings_start_view), null, Modifier.weight(1f))
                Segmented(
                    listOf(stringResource(R.string.settings_grid), stringResource(R.string.settings_list)),
                    if (layout == HomeLayout.GRID) 0 else 1,
                ) { vm.setLayout(if (it == 0) HomeLayout.GRID else HomeLayout.LIST) }
            }
            SettingRow(onClick = { dialog = "symbols" }) {
                Label(stringResource(R.string.settings_symbols), null, Modifier.weight(1f))
                Value(stringResource(if (symbols == MarkdownSymbols.ALWAYS) R.string.settings_symbols_always else R.string.settings_symbols_current))
            }
            if (server) {
                SettingRow(onClick = { dialog = "folder" }) {
                    Label(stringResource(R.string.settings_server_folder), null, Modifier.weight(1f))
                    Value(listOfNotNull(a.notesPath, a.fileSuffix).joinToString(" · "))
                }
            }

            if (a != null) TasksSettingsSection(a)

            Group(stringResource(R.string.settings_appearance))
            SettingRow(onClick = { dialog = "theme" }) {
                Label(stringResource(R.string.settings_theme), null, Modifier.weight(1f))
                Value(themeText(theme))
            }
            // Wallpaper colours exist from Android 12 on.
            if (Build.VERSION.SDK_INT >= 31) {
                SettingRow(onClick = { vm.setWallpaper(!wallpaper) }, role = Role.Switch) {
                    Label(stringResource(R.string.settings_wallpaper), null, Modifier.weight(1f))
                    Switch(checked = wallpaper, onCheckedChange = null)
                }
            }
            val icon = LocalAppIcon.current
            SettingRow(onClick = { dialog = "icon" }) {
                Label(stringResource(R.string.app_icon), icon?.let { stringResource(it.label) }.orEmpty(), Modifier.weight(1f))
                AppLogo(34.dp)
            }

            Group(stringResource(R.string.settings_about))
            val context = LocalContext.current
            val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
            SettingRow {
                AppLogo(44.dp)
                Label(stringResource(R.string.app_name), stringResource(R.string.settings_version, version), Modifier.padding(start = 14.dp).weight(1f))
            }
            SettingRow(onClick = onOpenLicences) {
                Label(stringResource(R.string.settings_licences), null, Modifier.weight(1f))
                Icon(painterResource(R.drawable.ic_chevron_right), null, tint = c.onSurfaceVariant)
            }
        }
    }
    when (dialog) {
        "interval" -> ChoiceDialog(
            stringResource(R.string.settings_sync_background),
            SyncInterval.entries.map { intervalText(it) },
            SyncInterval.entries.indexOf(interval),
            help = stringResource(R.string.settings_background_help),
            onDismiss = { dialog = null },
        ) { vm.setInterval(SyncInterval.entries[it]) }
        "symbols" -> ChoiceDialog(
            stringResource(R.string.settings_symbols),
            listOf(stringResource(R.string.settings_symbols_current), stringResource(R.string.settings_symbols_always)),
            if (symbols == MarkdownSymbols.ALWAYS) 1 else 0,
            help = stringResource(R.string.settings_symbols_help),
            onDismiss = { dialog = null },
        ) { vm.setSymbols(if (it == 1) MarkdownSymbols.ALWAYS else MarkdownSymbols.CURRENT_LINE) }
        "theme" -> ChoiceDialog(
            stringResource(R.string.settings_theme),
            ThemeChoice.entries.map { themeText(it) },
            ThemeChoice.entries.indexOf(theme),
            onDismiss = { dialog = null },
        ) { vm.setTheme(ThemeChoice.entries[it]) }
        "icon" -> AppIconSheet(LocalAppIcon.current, onChoose = vm::setAppIcon) { dialog = null }
        "folder" -> account?.let { ServerFolderDialog(it, vm) { dialog = null } }
    }
    vm.logout?.let { state -> LogoutDialog(state, account, waiting, vm) }
}

@Composable
private fun intervalText(i: SyncInterval) = stringResource(
    when (i) {
        SyncInterval.MIN_15 -> R.string.settings_every_15
        SyncInterval.HOUR -> R.string.settings_every_hour
        SyncInterval.OFF -> R.string.settings_off
    },
)

@Composable
private fun themeText(t: ThemeChoice) = stringResource(
    when (t) {
        ThemeChoice.SYSTEM -> R.string.settings_theme_system
        ThemeChoice.LIGHT -> R.string.settings_theme_light
        ThemeChoice.DARK -> R.string.settings_theme_dark
    },
)

/** A section title in the accent colour ("Account", "Sync"…). */
@Composable
internal fun Group(title: String) {
    Text(
        title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 2.dp),
    )
}

/** One settings row, at least 52 dp high, the whole row tappable when it does something. */
@Composable
internal fun SettingRow(onClick: (() -> Unit)? = null, role: Role = Role.Button, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(if (onClick != null) Modifier.clickable(role = role, onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun Label(title: String, subtitle: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, fontSize = 16.sp)
        if (subtitle != null) Text(subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Value(text: String) {
    Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
}

/** Two or three joined buttons, one chosen (the mockup's Grid | List). */
@Composable
internal fun Segmented(options: List<String>, selected: Int, wide: Boolean = false, onSelect: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    // [wide]: over the full width under its title, each choice as wide as the others.
    Row((if (wide) Modifier.fillMaxWidth().padding(top = 8.dp) else Modifier.padding(start = 12.dp)).clip(shape).border(1.dp, c.outlineVariant, shape)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Text(
                label,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (on) c.primary else c.onSurface,
                textAlign = if (wide) androidx.compose.ui.text.style.TextAlign.Center else null,
                modifier = (if (wide) Modifier.weight(1f) else Modifier)
                    .then(if (on) Modifier.background(c.primaryContainer) else Modifier)
                    .selectable(on, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = if (wide) 4.dp else 14.dp, vertical = if (wide) 11.dp else 8.dp),
            )
        }
    }
}

/** A list of choices in a dialog; choosing one closes it. */
@Composable
internal fun ChoiceDialog(title: String, options: List<String>, selected: Int, help: String? = null, helps: List<String>? = null, onDismiss: () -> Unit, onChoose: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEachIndexed { i, label ->
                    Choice(label, i == selected, true, helps?.getOrNull(i)) {
                        onChoose(i)
                        onDismiss()
                    }
                }
                if (help != null) Text(help, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "Notes folder on server": the folder name and the ending of new notes, sent to the Notes app's settings. */
@Composable
private fun ServerFolderDialog(account: AccountEntity, vm: SettingsViewModel, onDismiss: () -> Unit) {
    var folder by rememberSaveable { mutableStateOf(account.notesPath.orEmpty()) }
    var suffix by rememberSaveable { mutableStateOf(account.fileSuffix ?: ".md") }
    val state = vm.folderChange
    val busy = state == FolderChangeState.Busy
    LaunchedEffect(state) {
        if (state == FolderChangeState.Done) {
            vm.folderChange = null
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) { vm.folderChange = null; onDismiss() } },
        title = { Text(stringResource(R.string.settings_server_folder)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_server_folder_help), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text(stringResource(R.string.settings_folder_name)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_file_ending), fontSize = 15.sp, modifier = Modifier.weight(1f))
                    val endings = listOf(".md", ".txt")
                    Segmented(endings, endings.indexOf(suffix).coerceAtLeast(0)) { if (!busy) suffix = endings[it] }
                }
                when (state) {
                    is FolderChangeState.Waiting -> Text(pluralStringResource(R.plurals.settings_folder_waiting, state.count, state.count), color = MaterialTheme.colorScheme.error, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                    is FolderChangeState.Failed -> Text(stringResource(R.string.settings_folder_failed, failureText(state.reason)), color = MaterialTheme.colorScheme.error, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                    else -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.changeServerFolder(folder, suffix) }, enabled = !busy && NotesRepository.normalizeFolder(folder).isNotEmpty()) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = { vm.folderChange = null; onDismiss() }, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "Log out of cloud.example.org?": keep the notes on this phone or remove them; then the revoke's outcome. */
@Composable
private fun LogoutDialog(state: LogoutState, account: AccountEntity?, waiting: Int, vm: SettingsViewModel) {
    val c = MaterialTheme.colorScheme
    val busy = state == LogoutState.Busy
    AlertDialog(
        onDismissRequest = vm::cancelLogOut,
        title = { Text(stringResource(R.string.logout_title, hostOf(account?.serverUrl.orEmpty()))) },
        text = {
            Column {
                when (state) {
                    is LogoutState.RevokeFailed -> Text(stringResource(R.string.logout_failed, failureText(state.reason)))
                    LogoutState.NotAnAppPassword -> Text(stringResource(R.string.logout_not_app_password))
                    else -> {
                        Text(stringResource(R.string.logout_text))
                        if (waiting > 0) Text(pluralStringResource(R.plurals.logout_waiting, waiting, waiting), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        Choice(stringResource(R.string.logout_keep), vm.keepNotes, !busy) { vm.keepNotes = true }
                        Choice(stringResource(R.string.logout_remove), !vm.keepNotes, !busy) { vm.keepNotes = false }
                        if (!vm.keepNotes && waiting > 0) Text(pluralStringResource(R.plurals.logout_lost, waiting, waiting), color = c.error, fontSize = 14.sp)
                        if (busy) Text(stringResource(R.string.logging_out), color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            val again = state is LogoutState.RevokeFailed || state == LogoutState.NotAnAppPassword
            TextButton(onClick = { vm.logOut(force = again) }, enabled = !busy) {
                Text(stringResource(if (again) R.string.logout_anyway else R.string.log_out), color = c.error)
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelLogOut, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, help: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = if (help == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        // [help]: a short line under the choice, saying what it does.
        if (help == null) Text(label, modifier = Modifier.padding(start = 8.dp))
        else Column(Modifier.padding(start = 8.dp, top = 2.dp)) {
            Text(label)
            Text(help, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
