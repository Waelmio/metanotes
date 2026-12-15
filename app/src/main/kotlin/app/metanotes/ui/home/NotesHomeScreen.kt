package app.metanotes.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import app.metanotes.ui.common.syncLine
import app.metanotes.ui.theme.LocalExtraColors
import app.metanotes.data.HomeLayout
import app.metanotes.data.db.AccountType
import app.metanotes.ui.common.folderLabel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** The notes home: search bar, folder chips, the notes as a grid or a list, the + button and the folders drawer. */
@Composable
fun NotesHomeScreen(
    onOpenNote: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSyncStatus: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    vm: HomeViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val layout by vm.layout.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val banner by vm.banner.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // Back closes the open drawer instead of leaving the app; with a folder shown, it goes back to All notes.
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(enabled = !drawer.isOpen && filter != NoteFilter.All) { vm.setFilter(NoteFilter.All) }

    val deletedText = stringResource(R.string.note_deleted)
    val undoText = stringResource(R.string.undo)
    // One Undo bar per deleted note. Taking it clears the offer; the bar keeps showing (collect waits for it).
    LaunchedEffect(Unit) {
        vm.pendingDelete.filterNotNull().collect {
            val p = vm.takePendingDelete() ?: return@collect
            var undone = false
            try {
                undone = snackbar.showSnackbar(deletedText, undoText, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed
            } finally {
                // Leaving the screen while the bar shows also ends the chance to undo.
                if (undone) vm.undo(p) else vm.finishDeletes(p)
            }
        }
    }

    val waitsForWifi by vm.waitsForWifi.collectAsStateWithLifecycle()
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            FoldersDrawer(
                state = state,
                filter = filter,
                accountLabel = if (account?.type == AccountType.LOCAL) stringResource(R.string.on_this_phone) else account?.displayName.orEmpty(),
                syncLine = account?.takeIf { it.type != AccountType.LOCAL }?.let { syncLine(sync, it.lastFullSync, waitsForWifi) },
                syncing = sync.running,
                onSyncNow = vm::syncNow,
                onSelect = {
                    vm.setFilter(it)
                    scope.launch { drawer.close() }
                },
                onCreate = { vm.createFolder(it) },
                onRename = { from, to -> vm.renameFolder(from, to) },
                onDelete = { path, notes -> vm.deleteFolder(path, notes) },
                onSettings = {
                    scope.launch { drawer.close() }
                    onOpenSettings()
                },
            )
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = { vm.newNote(onOpenNote) },
                    shape = RoundedCornerShape(18.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(60.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.new_note), Modifier.size(28.dp))
                }
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                SearchBar(
                    layout = layout,
                    offline = banner is HomeBanner.Offline,
                    onOpenFolders = { scope.launch { drawer.open() } },
                    onOpenSearch = onOpenSearch,
                    onToggleLayout = { vm.toggleLayout() },
                )
                banner?.let { Banner(it, onOpenSyncStatus) }
                Chips(state, filter, onSelect = vm::setFilter, onFolders = { scope.launch { drawer.open() } })
                val bottom = padding.calculateBottomPadding() + 96.dp
                when {
                    !state.loaded -> Unit
                    state.totalNotes == 0 && filter == NoteFilter.All ->
                        EmptyNotes(Modifier.weight(1f), stringResource(R.string.empty_title), stringResource(R.string.empty_local))
                    state.sections.isEmpty() -> EmptyNotes(
                        Modifier.weight(1f),
                        stringResource(if (filter == NoteFilter.Favourites) R.string.empty_favourites_title else R.string.empty_folder_title),
                        stringResource(if (filter == NoteFilter.Favourites) R.string.empty_favourites else R.string.empty_folder),
                        picture = false,
                    )
                    layout == HomeLayout.GRID -> NotesGrid(state, filter, bottom, onOpenNote)
                    else -> NotesList(state, filter, bottom, onOpenNote)
                }
            }
        }
    }
}

/** The rounded bar at the top: folders button, search (a tap opens the search page), grid/list switch. */
@Composable
private fun SearchBar(layout: HomeLayout, offline: Boolean, onOpenFolders: () -> Unit, onOpenSearch: () -> Unit, onToggleLayout: () -> Unit) {
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
            .fillMaxWidth()
            .height(52.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(26.dp))
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onOpenFolders) {
            Icon(painterResource(R.drawable.ic_menu), contentDescription = stringResource(R.string.open_folders))
        }
        Text(
            stringResource(R.string.search_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 16.sp,
            maxLines = 1,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClickLabel = stringResource(R.string.search_hint), onClick = onOpenSearch)
                .padding(vertical = 14.dp),
        )
        if (offline) {
            Icon(
                painterResource(R.drawable.ic_cloud_off),
                contentDescription = stringResource(R.string.offline),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        IconButton(onClick = onToggleLayout) {
            if (layout == HomeLayout.GRID) Icon(painterResource(R.drawable.ic_list), contentDescription = stringResource(R.string.list_view))
            else Icon(painterResource(R.drawable.ic_grid), contentDescription = stringResource(R.string.grid_view))
        }
    }
}

/**
 * "You're offline. 3 changes are saved on this phone…" (as in the mockup), "Waiting for Wi-Fi. …", or, online, "2 sync problems need
 * your attention", which opens Sync status. All open Sync status when tapped.
 */
@Composable
private fun Banner(b: HomeBanner, onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val extra = LocalExtraColors.current
    val quiet = b is HomeBanner.WaitsForWifi // chosen in Settings, not a problem
    Row(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (quiet) c.surfaceContainer else extra.attentionSoft)
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (quiet) Icon(painterResource(R.drawable.ic_cloud_off), null, tint = c.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
        else Icon(painterResource(R.drawable.ic_warning), null, tint = extra.attention, modifier = Modifier.padding(end = 12.dp))
        val text = when (b) {
            is HomeBanner.Offline -> buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(stringResource(R.string.offline_banner_title)) }
                append(" ")
                append(
                    when {
                        b.waiting == 0 -> stringResource(if (b.wifiOnly) R.string.wifi_banner_no_changes else R.string.offline_banner_no_changes)
                        else -> pluralStringResource(if (b.wifiOnly) R.plurals.wifi_banner_changes else R.plurals.offline_banner_changes, b.waiting, b.waiting)
                    },
                )
            }
            is HomeBanner.WaitsForWifi -> buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(stringResource(R.string.wifi_banner_title)) }
                append(" ")
                append(pluralStringResource(R.plurals.wifi_banner_changes, b.waiting, b.waiting))
            }
            is HomeBanner.Attention -> buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(pluralStringResource(R.plurals.attention_banner, b.count, b.count)) }
                append(" ")
                append(stringResource(R.string.sync_status))
                append(" ›")
            }
        }
        Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurface)
    }
}

/** Folders button, All, and the top folders; the folder being shown is always among them. */
@Composable
private fun Chips(state: HomeState, filter: NoteFilter, onSelect: (NoteFilter) -> Unit, onFolders: () -> Unit) {
    val top = state.folders.filter { '/' !in it }
    val extra = when (filter) {
        NoteFilter.Favourites -> listOf(filter)
        NoteFilter.NoFolder -> listOf(filter)
        NoteFilter.ConflictCopies -> listOf(filter)
        is NoteFilter.Folder -> if ('/' in filter.path) listOf(filter) else emptyList()
        else -> emptyList()
    }
    val chips = listOf(NoteFilter.All) + extra + top.map { NoteFilter.Folder(it) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Chip(stringResource(R.string.folders), selected = false, icon = R.drawable.ic_folder, onClick = onFolders)
        for (c in chips) {
            val label = when (c) {
                NoteFilter.All -> stringResource(R.string.chip_all)
                NoteFilter.Favourites -> stringResource(R.string.favourites)
                NoteFilter.NoFolder -> stringResource(R.string.no_folder)
                NoteFilter.ConflictCopies -> stringResource(R.string.conflict_copies)
                is NoteFilter.Folder -> folderLabel(c.path)
            }
            Chip(label, selected = c == filter) { onSelect(c) }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, icon: Int? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Row(
        Modifier
            .height(34.dp)
            .clip(shape)
            .then(if (selected) Modifier.background(c.primaryContainer) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.padding(end = 6.dp).size(18.dp))
        Text(
            label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = if (selected) c.primary else c.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun SectionHeader(section: Section) {
    Text(
        stringResource(if (section == Section.FAVOURITES) R.string.favourites else R.string.recent),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
}

/** Folder tags are left out when only one folder is shown. */
private fun showFolder(filter: NoteFilter) = filter !is NoteFilter.NoFolder && !(filter is NoteFilter.Folder)

@Composable
private fun NotesGrid(state: HomeState, filter: NoteFilter, bottom: androidx.compose.ui.unit.Dp, onOpen: (Long) -> Unit) {
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Fixed(2),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalItemSpacing = 10.dp,
        modifier = Modifier.fillMaxSize(),
    ) {
        for (s in state.sections) {
            if (s.title != null) item(key = "h-${s.title}", span = StaggeredGridItemSpan.FullLine) { SectionHeader(s.title) }
            items(s.cards, key = { it.summary.id }) { card ->
                NoteGridCard(card, showFolder(filter)) { onOpen(card.summary.id) }
            }
        }
    }
}

@Composable
private fun NotesList(state: HomeState, filter: NoteFilter, bottom: androidx.compose.ui.unit.Dp, onOpen: (Long) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom)) {
        for (s in state.sections) {
            if (s.title != null) item(key = "h-${s.title}") { Row(Modifier.padding(start = 16.dp, top = 4.dp)) { SectionHeader(s.title) } }
            items(s.cards, key = { it.summary.id }) { card ->
                NoteListRow(card, showFolder(filter)) { onOpen(card.summary.id) }
            }
        }
    }
}
