package app.metanotes.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.ui.common.FolderNameDialog

/** The folders drawer, as in the mockup: fixed views, the folder tree, New folder, Settings. */
@Composable
fun FoldersDrawer(
    state: HomeState,
    filter: NoteFilter,
    accountLabel: String,
    /** For a server account: "Synced 2 minutes ago", "Sync failed: …". Null for local notes. */
    syncLine: String?,
    syncing: Boolean,
    onSyncNow: () -> Unit,
    onSelect: (NoteFilter) -> Unit,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onSettings: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var actionsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    ModalDrawerSheet(
        drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
        drawerContainerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.width(316.dp),
    ) {
        Column(Modifier.fillMaxHeight().padding(horizontal = 12.dp, vertical = 20.dp)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)) {
                Text(stringResource(R.string.folders), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(accountLabel, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                if (syncLine != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(syncLine, fontSize = 13.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = onSyncNow, enabled = !syncing) { Text(stringResource(R.string.sync_now)) }
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                DrawerRow(R.drawable.ic_all_notes, stringResource(R.string.drawer_all_notes), state.totalNotes, 0, filter == NoteFilter.All) { onSelect(NoteFilter.All) }
                DrawerRow(R.drawable.ic_star, stringResource(R.string.favourites), state.favouriteCount, 0, filter == NoteFilter.Favourites) { onSelect(NoteFilter.Favourites) }
                DrawerRow(R.drawable.ic_no_folder, stringResource(R.string.no_folder), state.noFolderCount, 0, filter == NoteFilter.NoFolder) { onSelect(NoteFilter.NoFolder) }
                if (state.conflictCopyCount > 0 || filter == NoteFilter.ConflictCopies) {
                    DrawerRow(R.drawable.ic_note, stringResource(R.string.conflict_copies), state.conflictCopyCount, 0, filter == NoteFilter.ConflictCopies) {
                        onSelect(NoteFilter.ConflictCopies)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
                if (state.folders.isNotEmpty()) {
                    Text(
                        stringResource(R.string.folders),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                for (f in state.folders) {
                    DrawerRow(
                        R.drawable.ic_folder,
                        f.substringAfterLast('/'),
                        state.folderCounts[f] ?: 0,
                        f.count { it == '/' },
                        filter == NoteFilter.Folder(f),
                        onLongClick = { actionsFor = f },
                    ) { onSelect(NoteFilter.Folder(f)) }
                }
                DrawerRow(R.drawable.ic_add, stringResource(R.string.new_folder), null, 0, false, accent = true) { creating = true }
            }
            if (state.folders.isNotEmpty()) {
                Text(
                    stringResource(if (syncLine != null) R.string.folders_help_server else R.string.folders_help),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                )
            }
            DrawerRow(R.drawable.ic_settings, stringResource(R.string.settings), null, 0, false, onClick = onSettings)
        }
    }

    if (creating) {
        FolderNameDialog(stringResource(R.string.new_folder), "", onDone = { onCreate(it); creating = false }, onDismiss = { creating = false })
    }
    actionsFor?.let { f ->
        AlertDialog(
            onDismissRequest = { actionsFor = null },
            title = { Text(f.substringAfterLast('/')) },
            text = null,
            confirmButton = {
                TextButton(onClick = { renaming = f; actionsFor = null }) { Text(stringResource(R.string.rename)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = f; actionsFor = null }) { Text(stringResource(R.string.delete)) }
            },
        )
    }
    renaming?.let { f ->
        FolderNameDialog(stringResource(R.string.rename_folder), f, onDone = { onRename(f, it); renaming = null }, onDismiss = { renaming = null })
    }
    deleting?.let { f ->
        val count = state.folderCounts[f] ?: 0
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_folder_title, f.substringAfterLast('/'))) },
            text = {
                Text(
                    if (count == 0) stringResource(R.string.delete_folder_empty)
                    else pluralStringResource(R.plurals.delete_folder_notes, count, count),
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (count > 0) {
                        TextButton(onClick = { onDelete(f, false); deleting = null }) { Text(stringResource(R.string.delete_folder_keep_notes)) }
                        TextButton(onClick = { onDelete(f, true); deleting = null }) {
                            Text(stringResource(R.string.delete_folder_and_notes), color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        TextButton(onClick = { onDelete(f, false); deleting = null }) { Text(stringResource(R.string.delete)) }
                    }
                    TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    icon: Int,
    label: String,
    count: Int?,
    depth: Int,
    selected: Boolean,
    accent: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val color = if (selected || accent) c.primary else c.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .height(if (accent) 48.dp else 46.dp)
            .clip(RoundedCornerShape(23.dp))
            .background(if (selected) c.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = (16 + depth * 28).dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = color)
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else if (accent) FontWeight.SemiBold else FontWeight.Medium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (count != null) Text(count.toString(), fontSize = 13.sp, color = c.onSurfaceVariant)
    }
}
