package app.metanotes.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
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

/** What a tab's screen needs to know: whether it is the one shown, and the folders drawer (Notes). */
class TabPage(val tab: MainTab, val active: Boolean, val drawer: DrawerState)

/**
 * The notes home and the Tasks home side by side, with the compact Notes / Tasks bar under them (mockups Main,
 * TasksA). Swiping left or right changes the tab; rows that have swipes of their own keep them. Tapping Notes while
 * Notes is shown opens the folders.
 */
@Composable
fun MainTabs(content: @Composable (TabPage) -> Unit, openTasks: Boolean = false, onTasksOpened: () -> Unit = {}, vm: MainTabsViewModel = hiltViewModel()) {
    val due by vm.due.collectAsStateWithLifecycle()
    val start = vm.tab.collectAsStateWithLifecycle().value ?: return
    val pager = rememberPagerState(initialPage = if (openTasks) MainTab.TASKS.ordinal else start.ordinal) { MainTab.entries.size }
    // [openTasks]: the summary notification was tapped.
    LaunchedEffect(openTasks) {
        if (openTasks) {
            pager.scrollToPage(MainTab.TASKS.ordinal)
            onTasksOpened()
        }
    }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val shown = MainTab.entries[pager.targetPage]
    val onTab: (MainTab) -> Unit = { t ->
        scope.launch {
            when {
                drawer.isOpen -> drawer.close()
                t == MainTab.NOTES && pager.settledPage == t.ordinal -> drawer.open()
            }
        }
        scope.launch { pager.animateScrollToPage(t.ordinal) }
    }
    // Remembered for the next start, however the tab was changed.
    LaunchedEffect(pager.settledPage) { vm.show(MainTab.entries[pager.settledPage]) }
    // Back on Tasks goes to Notes first, as Notes is where the app starts for most.
    BackHandler(enabled = shown == MainTab.TASKS) { onTab(MainTab.NOTES) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The bar takes the space of the phone's navigation bar; the screens above don't add it again.
        HorizontalPager(
            pager,
            Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars),
            userScrollEnabled = !drawer.isOpen,
            key = { it },
        ) { page ->
            val tab = MainTab.entries[page]
            content(TabPage(tab, active = tab == shown, drawer))
        }
        BottomBar(shown, due, onTab)
    }
}

/** For a row of chips that scrolls sideways: at its end, the rest of the swipe doesn't change the tab. */
fun Modifier.keepsSideSwipes(row: ScrollableState): Modifier = nestedScroll(
    object : NestedScrollConnection {
        private val scrolls get() = row.canScrollForward || row.canScrollBackward
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
            if (scrolls) Offset(available.x, 0f) else Offset.Zero

        override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
            if (scrolls) Velocity(available.x, 0f) else Velocity.Zero
    },
)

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
            BadgedBox(badge = { if (badge > 0) Badge { Text(if (badge > 99) "99+" else badge.toString()) } }) {
                Icon(painterResource(icon), null, Modifier.size(22.dp), tint = color)
            }
            Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = color)
        }
    }
}
