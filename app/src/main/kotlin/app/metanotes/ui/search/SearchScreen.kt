package app.metanotes.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.PriorityLook
import app.metanotes.ui.tasks.DoneBox
import app.metanotes.ui.tasks.DueText
import app.metanotes.ui.tasks.ListLabel
import app.metanotes.ui.tasks.PriorityFlag
import app.metanotes.ui.tasks.PriorityMark
import app.metanotes.ui.tasks.StrikeText
import app.metanotes.ui.tasks.TaskViews
import app.metanotes.ui.tasks.dueWords
import app.metanotes.ui.common.folderLabel
import app.metanotes.ui.home.NoteActions
import app.metanotes.ui.home.NoteActionsViewModel
import app.metanotes.ui.home.noteClicks
import app.metanotes.ui.home.whenText
import app.metanotes.ui.theme.LocalExtraColors

/**
 * Search, as in the mockup: the query field with Back and Clear, filter chips, then "Notes · N" with each note's
 * title and matching line, the matches marked, and its folder and date. With tasks on: All / Notes / Tasks chips
 * and a "Tasks · N" group (tick or open each).
 */
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenNote: (Long) -> Unit,
    onOpenTask: (Long) -> Unit = {},
    vm: SearchViewModel = hiltViewModel(),
    actions: NoteActionsViewModel = hiltViewModel(),
) {
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val folder by vm.folder.collectAsStateWithLifecycle()
    val favourites by vm.favouritesOnly.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val taskResults by vm.taskResults.collectAsStateWithLifecycle()
    val priority by vm.priorityLook.collectAsStateWithLifecycle()
    val kind by vm.kind.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }

    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                val label = stringResource(R.string.search_hint)
                BasicTextField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.onSurface),
                    cursorBrush = SolidColor(c.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .focusRequester(focus)
                        .semantics { contentDescription = label },
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(c.surfaceContainer)
                                .border(2.dp, c.primary, RoundedCornerShape(24.dp))
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (query.isEmpty()) Text(label, fontSize = 16.sp, color = c.onSurfaceVariant)
                            inner()
                        }
                    },
                )
                IconButton(onClick = { if (query.isEmpty()) onBack() else vm.clear() }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                }
            }
            Chips(
                folder, favourites, folders,
                kind = kind.takeIf { taskResults.shown },
                onKind = { vm.kind.value = it },
                onFolder = { vm.folder.value = it },
                onFavourites = { vm.favouritesOnly.value = !favourites },
            )
            val terms = SearchText.terms(query)
            val notes = if (kind == SearchKind.TASKS && taskResults.shown) emptyList() else results.hits
            val tasks = if (kind == SearchKind.NOTES || !taskResults.shown) emptyList() else taskResults.hits
            when {
                terms.isEmpty() -> Hint(stringResource(R.string.search_start))
                results.query.trim() != query.trim() || (taskResults.shown && taskResults.query.trim() != query.trim()) -> Unit // the results for the new text are on their way
                notes.isEmpty() && tasks.isEmpty() -> Hint(
                    stringResource(
                        when {
                            !taskResults.shown || kind == SearchKind.NOTES -> R.string.search_nothing
                            kind == SearchKind.TASKS -> R.string.search_nothing_tasks
                            else -> R.string.search_nothing_any
                        },
                        query.trim(),
                    ),
                )
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (notes.isNotEmpty()) {
                        item(key = "header") {
                            Header(
                                pluralStringResource(R.plurals.search_notes_count, notes.size, notes.size) +
                                    if (results.limited) " · " + stringResource(R.string.search_limited) else "",
                            )
                        }
                        items(notes, key = { it.id }) { hit -> HitRow(hit, actions) { onOpenNote(hit.id) } }
                    }
                    if (tasks.isNotEmpty()) {
                        item(key = "tasks-header") { Header(pluralStringResource(R.plurals.search_tasks_count, tasks.size, tasks.size)) }
                        items(tasks, key = { "task-${it.id}" }) { hit ->
                            TaskHitRow(hit, priority, onToggle = { vm.setDone(hit.id, !hit.done) }, onOpen = { onOpenTask(hit.id) })
                        }
                    }
                }
            }
        }
    }
    NoteActions(actions)
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
    )
}

/** A task found: the box, the name with the matches marked, then its priority, due date and list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskHitRow(hit: TaskHit, priority: PriorityLook, onToggle: () -> Unit, onOpen: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val mark = LocalExtraColors.current.searchMark
    val today = java.time.LocalDate.now()
    val use24h = android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)
    val band = TaskViews.band(hit.priority)
    val dueAt = if (hit.dueDay != null && hit.dueMinute != null) {
        java.time.LocalDate.ofEpochDay(hit.dueDay).atTime(hit.dueMinute / 60, hit.dueMinute % 60).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    } else null
    val late = DueText.late(hit.done, hit.dueDay, dueAt, today, System.currentTimeMillis())
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        DoneBox(hit.done, late, hit.list?.writable == true, onToggle)
        Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(top = 12.dp, bottom = 10.dp)) {
            Row {
                if (priority == PriorityLook.FLAG && !hit.done && (band == TaskViews.Band.HIGH || band == TaskViews.Band.MEDIUM)) {
                    PriorityFlag(band, 19.dp, Modifier.padding(top = 2.dp, end = 6.dp))
                }
                StrikeText(
                    if (hit.title.text.isEmpty()) AnnotatedString(stringResource(R.string.untitled)) else marked(hit.title, mark),
                    done = hit.done, TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp), maxLines = 2,
                )
            }
            FlowRow(
                Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PriorityMark(band, priority, plain = hit.done)
                hit.dueDay?.let {
                    val due = DueText.label(it, hit.dueMinute, today, use24h, dueWords())
                    val overdue = stringResource(R.string.overdue_spoken, due)
                    Text(
                        due, fontSize = 13.sp, fontWeight = if (late) FontWeight.Bold else FontWeight.Medium, color = if (late) c.error else c.onSurfaceVariant,
                        modifier = if (late) Modifier.semantics { contentDescription = overdue } else Modifier,
                    )
                }
                hit.list?.let { ListLabel(it) }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        fontSize = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
    )
}

/** "Any folder ▾" (a menu of folders) and "Favourites" (on or off). */
@Composable
private fun Chips(
    folder: FolderFilter,
    favourites: Boolean,
    folders: List<String>,
    kind: SearchKind?,
    onKind: (SearchKind) -> Unit,
    onFolder: (FolderFilter) -> Unit,
    onFavourites: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (kind != null) {
            Chip(stringResource(R.string.search_all), selected = kind == SearchKind.ALL) { onKind(SearchKind.ALL) }
            Chip(stringResource(R.string.tab_notes), selected = kind == SearchKind.NOTES) { onKind(SearchKind.NOTES) }
            Chip(stringResource(R.string.tab_tasks), selected = kind == SearchKind.TASKS) { onKind(SearchKind.TASKS) }
            // The folder and favourites filters are for notes.
            if (kind == SearchKind.TASKS) return@Row
        }
        Box {
            val label = when (folder) {
                FolderFilter.Any -> stringResource(R.string.search_any_folder)
                FolderFilter.None -> stringResource(R.string.no_folder)
                is FolderFilter.In -> folderLabel(folder.path)
            }
            Chip(label, selected = folder != FolderFilter.Any, dropdown = true) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.search_any_folder)) }, onClick = { menu = false; onFolder(FolderFilter.Any) })
                DropdownMenuItem(text = { Text(stringResource(R.string.no_folder)) }, onClick = { menu = false; onFolder(FolderFilter.None) })
                for (p in folders) {
                    val depth = p.count { it == '/' }
                    DropdownMenuItem(
                        text = { Text(p.substringAfterLast('/'), modifier = Modifier.padding(start = (depth * 16).dp)) },
                        onClick = { menu = false; onFolder(FolderFilter.In(p)) },
                    )
                }
            }
        }
        Chip(stringResource(R.string.favourites), selected = favourites, onClick = onFavourites)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, dropdown: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Row(
        Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .then(if (selected) Modifier.background(c.primaryContainer) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = if (selected) c.primary else c.onSurface, maxLines = 1)
        if (dropdown) Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.padding(start = 4.dp).size(16.dp), tint = if (selected) c.primary else c.onSurface)
    }
}

@Composable
private fun HitRow(hit: SearchHit, actions: NoteActionsViewModel, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val mark = LocalExtraColors.current.searchMark
    Column(Modifier.fillMaxWidth().noteClicks(hit.id, hit.favourite, hit.readOnly, actions, onClick)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            val title = hit.title.text.ifEmpty { stringResource(R.string.untitled) }
            Text(
                if (hit.title.text.isEmpty()) AnnotatedString(title) else marked(hit.title, mark),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (hit.snippet.text.isNotEmpty()) {
                Text(
                    marked(hit.snippet, mark),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = c.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            val where = buildList {
                add(folderLabel(hit.folder))
                if (hit.conflictCopy) add(stringResource(R.string.conflict_copy_label))
                add(whenText(hit.modified))
            }.joinToString(" · ")
            Text(where, fontSize = 12.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
        HorizontalDivider(color = c.outlineVariant)
    }
}

private fun marked(h: Highlighted, mark: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    append(h.text)
    for (r in h.marks) addStyle(SpanStyle(background = mark), r.first, r.last + 1)
}
