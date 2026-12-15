package app.metanotes.ui.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.ui.draw.alpha
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.ListChange
import app.metanotes.data.db.TaskListEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Colours offered for a list (choice 6): Nextcloud's blue first, then ones that read well on light and dark. */
val LIST_COLORS = listOf(
    "#0082C9", "#2F5BEA", "#3949AB", "#9C4DCC", "#D81B60", "#E53935",
    "#C2410C", "#F9A825", "#2E7D32", "#00897B", "#6D4C41", "#7A7885",
)

/** Manage lists (mockup Lists): order by dragging, rename, colour, default list, delete, new list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageListsScreen(onBack: () -> Unit, vm: ManageListsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val eventOnly by vm.eventOnly.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<ListDialog?>(null) }

    LaunchedEffect(Unit) {
        vm.results.collect { r ->
            val text = when (r) {
                ListChange.Offline -> context.getString(R.string.lists_offline)
                ListChange.Refused -> context.getString(R.string.lists_refused)
                is ListChange.Failed -> context.getString(R.string.lists_failed, r.message)
                ListChange.Done -> return@collect
            }
            snackbar.showSnackbar(text)
        }
    }

    // The order shown while dragging and until the server answered; otherwise the saved one.
    var order by remember { mutableStateOf(ui.lists.map { it.id }) }
    var dragging by remember { mutableStateOf(false) }
    if (!dragging && order != ui.lists.map { it.id }) order = ui.lists.map { it.id }
    val byId = ui.lists.associateBy { it.id }
    fun save() {
        val wanted = order
        scope.launch {
            dragging = true
            vm.reorder(wanted)?.join()
            // Saved: wait for the page's lists to follow. Refused or offline: back to the old order (the message says why).
            withTimeoutOrNull(300) { vm.ui.first { u -> u.lists.map { it.id } == wanted } }
            dragging = false
        }
    }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val fromId = from.key as? Long ?: return@rememberReorderableLazyListState
        val toId = to.key as? Long ?: return@rememberReorderableLazyListState
        val i = order.indexOf(fromId)
        val j = order.indexOf(toId)
        if (i >= 0 && j >= 0) order = order.toMutableList().apply { add(j, removeAt(i)) }
    }
    fun move(id: Long, by: Int) {
        val i = order.indexOf(id)
        val j = i + by
        if (i < 0 || j !in order.indices) return
        order = order.toMutableList().apply { add(j, removeAt(i)) }
        save()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.manage_lists), fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.fillMaxWidth().height(3.dp)) { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                item(key = "intro") {
                    Text(
                        if (ui.server) stringResource(R.string.lists_intro_server, ui.host ?: "") else stringResource(R.string.lists_intro_phone),
                        fontSize = 13.sp,
                        color = c.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 0.dp, bottom = 6.dp),
                    )
                    Text(
                        stringResource(if (ui.server) R.string.lists_hide_help_server else R.string.lists_hide_help_phone),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = c.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                    )
                }
                items(order.mapNotNull { byId[it] }, key = { it.id }) { l ->
                    ReorderableItem(reorder, key = l.id) { isDragging ->
                        val moveUp = stringResource(R.string.move_up)
                        val moveDown = stringResource(R.string.move_down)
                        ListRow(
                            l = l,
                            sub = subtitle(l, ui),
                            isDragging = isDragging,
                            handle = Modifier.draggableHandle(
                                enabled = !busy,
                                onDragStarted = { dragging = true },
                                onDragStopped = { save() },
                            ),
                            a11y = Modifier.semantics {
                                customActions = listOf(
                                    CustomAccessibilityAction(moveUp) { move(l.id, -1); true },
                                    CustomAccessibilityAction(moveDown) { move(l.id, 1); true },
                                )
                            },
                            isDefault = l.id == ui.defaultId,
                            onRename = { dialog = ListDialog.Rename(l) },
                            onColor = { dialog = ListDialog.Color(l) },
                            onDefault = { vm.makeDefault(l) },
                            onShown = { on ->
                                if (l.id != ui.defaultId) vm.setShown(l, on)
                                else scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    snackbar.showSnackbar(context.getString(R.string.default_list_stays))
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    val n = ui.counts[l.id]?.let { it.open + it.done } ?: 0
                                    dialog = ListDialog.Delete(l, n, vm.unsentIn(l))
                                }
                            },
                        )
                    }
                }
                item(key = "new") {
                    Row(
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).fillMaxWidth().height(52.dp)
                            .clip(RoundedCornerShape(26.dp)).dashedBorder(c.onSurfaceVariant)
                            .clickable(enabled = !busy, role = Role.Button) { dialog = ListDialog.New },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_add), null, tint = c.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.new_list), color = c.primary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
                val events = eventOnly
                if (ui.server && events != null && events > 0) {
                    item(key = "events") {
                        Text(
                            pluralStringResource(R.plurals.lists_event_only, events, events),
                            fontSize = 13.sp,
                            color = c.onSurfaceVariant,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> {}
        ListDialog.New -> NameAndColorDialog(
            title = stringResource(R.string.new_list),
            initialName = "",
            initialColor = LIST_COLORS.first(),
            confirm = stringResource(R.string.create),
            onDone = { name, color -> dialog = null; vm.create(name, color) },
            onDismiss = { dialog = null },
        )
        is ListDialog.Rename -> NameAndColorDialog(
            title = stringResource(R.string.rename_list),
            initialName = d.list.name,
            initialColor = null,
            confirm = stringResource(R.string.ok),
            onDone = { name, _ -> dialog = null; vm.rename(d.list, name) },
            onDismiss = { dialog = null },
        )
        is ListDialog.Color -> ColorDialog(
            current = d.list.color,
            onPick = { dialog = null; vm.recolor(d.list, it) },
            onDismiss = { dialog = null },
        )
        is ListDialog.Delete -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.delete_list_title, d.list.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (d.list.href != null) pluralStringResource(R.plurals.delete_list_server, d.tasks, d.tasks)
                        else pluralStringResource(R.plurals.delete_list_phone, d.tasks, d.tasks),
                    )
                    if (d.unsent > 0) Text(pluralStringResource(R.plurals.delete_list_unsent, d.unsent, d.unsent), color = c.error)
                }
            },
            confirmButton = {
                TextButton(onClick = { dialog = null; vm.delete(d.list) }) { Text(stringResource(R.string.delete), color = c.error) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The mockup's dashed outline around "New list". */
private fun Modifier.dashedBorder(color: Color): Modifier = drawBehind {
    val w = 1.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(w / 2, w / 2),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(size.height / 2),
        style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
    )
}

private sealed interface ListDialog {
    data object New : ListDialog
    data class Rename(val list: TaskListEntity) : ListDialog
    data class Color(val list: TaskListEntity) : ListDialog
    data class Delete(val list: TaskListEntity, val tasks: Int, val unsent: Int) : ListDialog
}

/** "Default list · 4 open", "Hidden, reminders still ring · 2 open", "Shared by Sam · read only · 2 open", "9 open · 5 done". */
@Composable
private fun subtitle(l: TaskListEntity, ui: ManageListsUi): String {
    val parts = ArrayList<String>()
    if (l.hidden) parts += stringResource(R.string.list_hidden)
    if (l.id == ui.defaultId) parts += stringResource(R.string.default_list)
    if (l.sharedBy != null) parts += stringResource(R.string.shared_by, l.sharedBy)
    if (!l.writable) parts += stringResource(R.string.read_only_lower)
    if (ui.server && l.href == null) parts += stringResource(R.string.list_on_this_phone)
    val n = ui.counts[l.id]
    parts += stringResource(R.string.list_open, n?.open ?: 0)
    if ((n?.done ?: 0) > 0) parts += stringResource(R.string.list_done, n!!.done)
    return parts.joinToString(" · ")
}

@Composable
private fun ListRow(
    l: TaskListEntity,
    sub: String,
    isDragging: Boolean,
    handle: Modifier,
    a11y: Modifier,
    isDefault: Boolean,
    onRename: () -> Unit,
    onColor: () -> Unit,
    onDefault: () -> Unit,
    onShown: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val own = l.sharedBy == null
    Surface(color = if (isDragging) c.surfaceVariant else c.surface, shadowElevation = if (isDragging) 6.dp else 0.dp) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(end = 4.dp).then(a11y), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(40.dp).height(48.dp).then(handle), contentAlignment = Alignment.Center) {
                val drag = stringResource(R.string.drag_to_reorder)
                Icon(painterResource(R.drawable.ic_drag), null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp).semantics { contentDescription = drag })
            }
            Box(Modifier.size(14.dp).background(listColor(l), CircleShape))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(listName(l), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (l.hidden) c.onSurfaceVariant else c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val shows = stringResource(R.string.show_list, l.name)
            // The default's switch answers with the reason, so it looks off-limits but can still be tapped.
            Switch(
                checked = !l.hidden,
                onCheckedChange = onShown,
                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = shows }.then(if (isDefault) Modifier.alpha(0.45f) else Modifier),
            )
            Box {
                IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.list_options, l.name)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (own) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.rename)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(20.dp)) },
                            onClick = { menu = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.change_colour)) },
                            leadingIcon = { Box(Modifier.size(18.dp).background(listColor(l), CircleShape)) },
                            onClick = { menu = false; onColor() },
                        )
                    }
                    if (l.writable && !isDefault) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.make_default_list)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_star), null, Modifier.size(20.dp)) },
                            onClick = { menu = false; onDefault() },
                        )
                    }
                    if (own) {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete_list), color = c.error) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(20.dp), tint = c.error) },
                            onClick = { menu = false; onDelete() },
                        )
                    } else {
                        Text(
                            stringResource(R.string.shared_list_note, l.sharedBy ?: ""),
                            fontSize = 12.sp,
                            color = c.onSurfaceVariant,
                            lineHeight = 17.sp,
                            modifier = Modifier.width(236.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** A name, and (for a new list) a colour. */
@Composable
private fun NameAndColorDialog(
    title: String,
    initialName: String,
    initialColor: String?,
    confirm: String,
    onDone: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initialName, TextRange(0, initialName.length))) }
    var color by rememberSaveable { mutableStateOf(initialColor ?: "") }
    val focus = remember { FocusRequester() }
    val clean = value.text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.list_name)) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                if (initialColor != null) Palette(color) { color = it }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(clean, color) }, enabled = clean.isNotEmpty()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun ColorDialog(current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.change_colour)) },
        text = { Palette(current?.uppercase()?.take(7) ?: "") { onPick(it) } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Palette(chosen: String, onPick: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LIST_COLORS.forEachIndexed { i, hex ->
            val on = hex.equals(chosen, ignoreCase = true)
            val name = stringResource(R.string.colour_n, i + 1)
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .border(if (on) 3.dp else 0.dp, if (on) c.onSurface else Color.Transparent, CircleShape)
                    .padding(if (on) 5.dp else 0.dp).clip(CircleShape)
                    .background(Color(0xFF000000 or hex.removePrefix("#").toLong(16)))
                    .clickable(role = Role.RadioButton) { onPick(hex) }
                    .semantics { contentDescription = name; selected = on },
            )
        }
    }
}
