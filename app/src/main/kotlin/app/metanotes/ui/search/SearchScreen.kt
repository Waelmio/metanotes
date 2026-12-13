package app.metanotes.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import app.metanotes.ui.common.folderLabel
import app.metanotes.ui.home.whenText
import app.metanotes.ui.theme.LocalExtraColors

/**
 * Search, as in the mockup: the query field with Back and Clear, filter chips, then "Notes · N" with each note's
 * title and matching line, the matches marked, and its folder and date. The mockup's "Tasks" group and its
 * All / Notes / Tasks chips come with the tasks.
 */
@Composable
fun SearchScreen(onBack: () -> Unit, onOpenNote: (Long) -> Unit, vm: SearchViewModel = hiltViewModel()) {
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val folder by vm.folder.collectAsStateWithLifecycle()
    val favourites by vm.favouritesOnly.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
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
            Chips(folder, favourites, folders, onFolder = { vm.folder.value = it }, onFavourites = { vm.favouritesOnly.value = !favourites })
            val terms = SearchText.terms(query)
            when {
                terms.isEmpty() -> Hint(stringResource(R.string.search_start))
                results.query.trim() != query.trim() -> Unit // the results for the new text are on their way
                results.hits.isEmpty() -> Hint(stringResource(R.string.search_nothing, query.trim()))
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item(key = "header") {
                        Text(
                            pluralStringResource(R.plurals.search_notes_count, results.hits.size, results.hits.size) +
                                if (results.limited) " · " + stringResource(R.string.search_limited) else "",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.onSurfaceVariant,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
                        )
                    }
                    items(results.hits, key = { it.id }) { hit -> HitRow(hit) { onOpenNote(hit.id) } }
                }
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
private fun Chips(folder: FolderFilter, favourites: Boolean, folders: List<String>, onFolder: (FolderFilter) -> Unit, onFavourites: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
private fun HitRow(hit: SearchHit, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val mark = LocalExtraColors.current.searchMark
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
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
