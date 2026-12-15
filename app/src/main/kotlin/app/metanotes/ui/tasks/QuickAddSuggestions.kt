package app.metanotes.ui.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.tasks.QuickAddSuggest.Kind
import app.metanotes.tasks.QuickAddSuggest.Suggestion
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** A suggestion's words: "Saturday" and, in grey, "19 December". */
@Composable
private fun wordsOf(s: Suggestion): Pair<String, String?> = when (s.kind) {
    Kind.PICK_DATE -> stringResource(R.string.quick_add_pick_date) to null
    Kind.DATE -> (s.insert.drop(1).replaceFirstChar { it.uppercase() } + if (s.date == null) "…" else "") to
        s.date?.takeIf { s.insert != "@today" && s.insert != "@tonight" && !s.insert.startsWith("@every") }?.format(DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault()))
    Kind.TAG -> s.insert to null
    Kind.PRIORITY -> s.insert to priorityName(s.priority)
}

/** The suggestions side by side, above the keyboard. */
@Composable
fun SuggestionRow(suggestions: List<Suggestion>, onChoose: (Suggestion) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(suggestions) { state.scrollToItem(0) }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items(suggestions) { s ->
            val shape = RoundedCornerShape(12.dp)
            SuggestionWords(
                s,
                Modifier.minimumInteractiveComponentSize().heightIn(min = 38.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
            ) { onChoose(s) }
        }
    }
}

/** Three rows and the start of a fourth, which shows that there are more. */
val SuggestionListHeight = 176.dp

/** The suggestions as a small list under the line: three rows show, the others by scrolling. */
@Composable
fun SuggestionList(suggestions: List<Suggestion>, modifier: Modifier, onChoose: (Suggestion) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(suggestions) { state.scrollToItem(0) }
    Surface(modifier, RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        LazyColumn(Modifier.heightIn(max = SuggestionListHeight - 4.dp), state) {
            items(suggestions) { s -> SuggestionWords(s, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { onChoose(s) } }
        }
    }
}

/**
 * The rest of the word in grey behind the cursor; tapping it finishes the word. It lies over the line and is never
 * in its text. [layout]: where the line's text is drawn now (null while that isn't known: then nothing shows).
 */
@Composable
fun GreyRest(s: Suggestion, style: TextStyle, modifier: Modifier, layout: () -> TextLayoutResult?, onClick: () -> Unit) {
    val spoken = stringResource(R.string.quick_add_suggestion, s.insert)
    Layout(
        content = {
            Box(
                Modifier.clickable(interactionSource = null, indication = null, onClick = onClick)
                    .clearAndSetSemantics { contentDescription = spoken; role = Role.Button; onClick { onClick(); true } },
                contentAlignment = Alignment.CenterStart,
            ) { Text(s.rest, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val at = layout()?.let { it.getCursorRect(it.layoutInput.text.length) }
        val room = if (at == null) 0 else constraints.maxWidth - at.right.roundToInt()
        // As high as a finger needs; only as wide as the line has room.
        val height = 48.dp.roundToPx()
        val word = if (room < 24.dp.roundToPx()) null
            else measurables.first().measure(Constraints(minWidth = minOf(48.dp.roundToPx(), room), maxWidth = room, minHeight = height, maxHeight = height))
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (at != null) word?.place(at.right.roundToInt(), (at.center.y - height / 2).roundToInt())
        }
    }
}

@Composable
private fun SuggestionWords(s: Suggestion, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val (word, more) = wordsOf(s)
    val spoken = stringResource(R.string.quick_add_suggestion, listOfNotNull(word, more).joinToString(" "))
    Row(
        modifier.clickable(onClick = onClick)
            .clearAndSetSemantics { contentDescription = spoken; role = Role.Button; onClick { onClick(); true } }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (s.kind == Kind.PICK_DATE) Icon(painterResource(R.drawable.ic_calendar), null, Modifier.size(18.dp), tint = c.primary)
        Text(word, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.primary, maxLines = 1)
        if (more != null) Text(more, fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1)
    }
}

/** Tells TalkBack once that there are suggestions, not at every letter. */
@Composable
fun SuggestionsSpoken(there: Boolean) {
    val text = stringResource(R.string.quick_add_suggestions)
    if (there) Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = text })
}
