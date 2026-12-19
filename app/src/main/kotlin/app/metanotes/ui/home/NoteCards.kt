package app.metanotes.ui.home

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.data.db.NoteState
import app.metanotes.ui.common.NotSyncedMark
import app.metanotes.ui.common.folderLabel

/** A card of the grid: title (with a star when favourite), up to eight preview lines, and the folder tag. */
@Composable
fun NoteGridCard(card: NoteCard, showFolder: Boolean, actions: NoteActionsViewModel, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val s = card.summary
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, c.outlineVariant, RoundedCornerShape(16.dp))
            .noteClicks(s.id, s.favourite, s.readOnly, actions, onClick)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
    ) {
        TitleRow(card, 15)
        val lines = card.preview.lines
        if (lines.isNotEmpty()) Spacer(Modifier.size(4.dp))
        for (l in lines) PreviewRow(l)
        val waiting = s.waiting()
        if ((showFolder && s.folder.isNotEmpty()) || s.readOnly || s.serverError || waiting) {
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showFolder && s.folder.isNotEmpty()) FolderTag(s.folder)
                ServerTag(s.readOnly, s.serverError)
                if (waiting) NotSyncedMark()
            }
        }
    }
}

/** Changed on the phone, not sent yet (only server notes get these states; local notes stay SYNCED). */
private fun app.metanotes.data.db.NoteSummary.waiting() = state == NoteState.DIRTY || state == NoteState.NEW

/** "Read-only" or "Can't read on server", for notes the phone may not change. */
@Composable
private fun ServerTag(readOnly: Boolean, serverError: Boolean) {
    val c = MaterialTheme.colorScheme
    if (!readOnly && !serverError) return
    Text(
        stringResource(if (serverError) R.string.server_error else R.string.read_only),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (serverError) c.error else c.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.border(1.dp, if (serverError) c.error else c.outlineVariant, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 1.dp),
    )
}

/** A row of the list view: title, star, date; two lines of text; folder tag and checklist progress. */
@Composable
fun NoteListRow(card: NoteCard, showFolder: Boolean, actions: NoteActionsViewModel, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val s = card.summary
    Column(Modifier.fillMaxWidth().noteClicks(s.id, s.favourite, s.readOnly, actions, onClick)) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { TitleRow(card, 16) }
                // A change the server hasn't had yet shows "Not synced" in place of the date (as in the mockup).
                if (s.waiting()) Row(Modifier.padding(start = 8.dp)) { NotSyncedMark() }
                else Text(whenText(s.modified), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
            }
            val text = card.preview.joined
            if (text.isNotEmpty()) {
                Text(text, fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            val p = card.preview
            if ((showFolder && s.folder.isNotEmpty()) || p.total > 0 || s.readOnly || s.serverError) {
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showFolder && s.folder.isNotEmpty()) FolderTag(s.folder)
                    ServerTag(s.readOnly, s.serverError)
                    if (p.total > 0) Text("${p.done}/${p.total}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = c.primary)
                }
            }
        }
        HorizontalDivider(color = c.outlineVariant)
    }
}

@Composable
private fun TitleRow(card: NoteCard, size: Int) {
    val c = MaterialTheme.colorScheme
    val title = card.summary.title
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title.ifEmpty { stringResource(R.string.untitled) },
            fontSize = size.sp,
            lineHeight = (size + 5).sp,
            fontWeight = FontWeight.Bold,
            color = if (title.isEmpty()) c.onSurfaceVariant else c.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (card.summary.favourite) {
            Icon(
                painterResource(R.drawable.ic_star_filled),
                stringResource(R.string.favourite),
                tint = c.primary,
                modifier = Modifier.padding(start = 6.dp).size(15.dp),
            )
        }
    }
}

@Composable
private fun PreviewRow(l: PreviewLine) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 1.dp), verticalAlignment = Alignment.Top) {
        when (l.kind) {
            PreviewLine.Kind.TODO, PreviewLine.Kind.DONE -> {
                MiniCheckbox(l.kind == PreviewLine.Kind.DONE, Modifier.padding(top = 3.dp, end = 8.dp))
            }
            PreviewLine.Kind.BULLET -> Canvas(Modifier.padding(start = 4.dp, top = 8.dp, end = 10.dp).size(4.dp)) { drawCircle(c.onSurfaceVariant) }
            else -> Unit
        }
        val done = l.kind == PreviewLine.Kind.DONE
        Text(
            l.text,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = if (l.kind == PreviewLine.Kind.HEADING) FontWeight.Bold else FontWeight.Normal,
            color = if (done || l.kind == PreviewLine.Kind.TEXT) c.onSurfaceVariant else c.onSurface,
            textDecoration = if (done) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A small checkbox like the editor's: an outline, or filled with a tick. */
@Composable
private fun MiniCheckbox(checked: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val label = stringResource(if (checked) R.string.done else R.string.not_done)
    Canvas(modifier.size(14.dp).semantics { contentDescription = label }) {
        val u = size.width / 20f
        if (checked) {
            drawRoundRect(c.primary, cornerRadius = CornerRadius(4 * u))
            val p = Path().apply { moveTo(5.5f * u, 10.3f * u); lineTo(8.5f * u, 13.3f * u); lineTo(14.5f * u, 7.1f * u) }
            drawPath(p, c.onPrimary, style = Stroke(2.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawRoundRect(c.onSurfaceVariant, Offset(1.2f * u, 1.2f * u), androidx.compose.ui.geometry.Size(17.6f * u, 17.6f * u), CornerRadius(4 * u), style = Stroke(2.2f * u))
        }
    }
}

@Composable
private fun FolderTag(folder: String) {
    val c = MaterialTheme.colorScheme
    Text(
        folderLabel(folder),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = c.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(c.surfaceContainer, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** "14:05" today, "12 Dec" this year, "12 Dec 2025" before. */
@Composable
internal fun whenText(millis: Long): String {
    val context = LocalContext.current
    return when {
        DateUtils.isToday(millis) -> DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_TIME)
        else -> DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}

