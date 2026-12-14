package app.metanotes.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.metanotes.R
import app.metanotes.data.AppSettings
import app.metanotes.data.NotesRepository
import app.metanotes.data.TasksRepository
import app.metanotes.ui.tasks.todayFlow
import app.metanotes.ui.theme.LocalExtraColors
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class MainTab { NOTES, TASKS }

/** The Tasks badge (choice 5): open tasks due today or late; 0 while tasks are off. */
@HiltViewModel
class MainTabsViewModel @Inject constructor(notes: NotesRepository, tasks: TasksRepository, private val settings: AppSettings) : ViewModel() {
    /** The tab to show; null until the setting is read. */
    val tab: StateFlow<MainTab?> = settings.tasksTab.map { if (it) MainTab.TASKS else MainTab.NOTES }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun show(t: MainTab) {
        viewModelScope.launch { settings.setTasksTab(t == MainTab.TASKS) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val due: StateFlow<Int> = combine(notes.currentAccount, todayFlow()) { a, d -> a to d }
        .flatMapLatest { (a, d) -> if (a == null || !a.tasksOn) flowOf(0) else tasks.dueCount(a.id, d) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
}

/** The notes home or the Tasks home, with the compact Notes / Tasks bar under them (mockups Main, TasksA). */
@Composable
fun MainTabs(content: @Composable (MainTab) -> Unit, vm: MainTabsViewModel = hiltViewModel()) {
    val due by vm.due.collectAsStateWithLifecycle()
    val tab = vm.tab.collectAsStateWithLifecycle().value ?: return
    val onTab: (MainTab) -> Unit = vm::show
    // Back on Tasks goes to Notes first, as Notes is where the app starts for most.
    BackHandler(enabled = tab == MainTab.TASKS) { onTab(MainTab.NOTES) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The bar takes the space of the phone's navigation bar; the screens above don't add it again.
        Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars)) { content(tab) }
        BottomBar(tab, due, onTab)
    }
}

@Composable
private fun BottomBar(tab: MainTab, due: Int, onTab: (MainTab) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(c.background).navigationBarsPadding()) {
        HorizontalDivider(color = c.outlineVariant)
        Row(Modifier.fillMaxWidth().height(60.dp)) {
            TabItem(MainTab.NOTES == tab, R.drawable.ic_note, stringResource(R.string.tab_notes), 0, null) { onTab(MainTab.NOTES) }
            val badge = if (due > 0) pluralStringResource(R.plurals.tasks_due_badge, due, due) else null
            TabItem(MainTab.TASKS == tab, R.drawable.ic_tasks, stringResource(R.string.tab_tasks), due, badge) { onTab(MainTab.TASKS) }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TabItem(selected: Boolean, icon: Int, label: String, badge: Int, badgeText: String?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val color = if (selected) c.primary else c.onSurfaceVariant
    val description = listOfNotNull(label, badgeText).joinToString(", ")
    Box(
        Modifier.weight(1f).fillMaxSize().clickable(role = Role.Tab, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected; contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.align(Alignment.TopCenter).width(40.dp).height(3.dp).background(c.primary, RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp)))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Box {
                Icon(painterResource(icon), null, Modifier.size(22.dp), tint = color)
                if (badge > 0) {
                    Box(
                        Modifier.offset(x = 14.dp, y = (-4).dp).widthIn(min = 16.dp).height(16.dp)
                            .background(LocalExtraColors.current.attention, RoundedCornerShape(8.dp)).padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(if (badge > 99) "99+" else badge.toString(), color = androidx.compose.ui.graphics.Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                }
            }
            Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = color)
        }
    }
}
