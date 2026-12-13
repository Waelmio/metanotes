package app.metanotes.ui.conflict

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.data.ConflictChoice
import app.metanotes.ui.theme.LocalExtraColors

/**
 * "Two versions of this note", as in the mockup: who changed what and when, both versions with only the
 * changed lines (and one line around each) shown, and the four answers. [onDone] gets the note to open after
 * the choice, or null to go back.
 */
@Composable
fun ConflictScreen(
    copyId: Long,
    onBack: () -> Unit,
    onDone: (Long?) -> Unit,
    vm: ConflictViewModel = hiltViewModel<ConflictViewModel, ConflictViewModel.Factory>(key = "conflict-$copyId") { it.create(copyId) },
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var whole by rememberSaveable { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val extra = LocalExtraColors.current
    val copy = s.copy
    val note = s.note

    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                Text(stringResource(R.string.conflict_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            if (!s.loaded) return@Column
            if (copy == null || !s.open) {
                Text(stringResource(R.string.conflict_settled), color = c.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                return@Column
            }
            // The intro is a little HTML (the title in bold): the title itself is escaped.
            val title = android.text.TextUtils.htmlEncode((note?.title ?: copy.title).ifEmpty { stringResource(R.string.untitled) })
            val intro = when {
                note == null -> stringResource(R.string.conflict_intro_note_gone, timeText(copy.modified))
                s.readOnly -> stringResource(R.string.conflict_intro_read_only, title, timeText(copy.modified))
                else -> stringResource(R.string.conflict_intro, title, timeText(note.modified), timeText(copy.modified))
            }
            Text(
                AnnotatedString.fromHtml(intro),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
                    .fillMaxWidth()
                    .background(c.surfaceContainer, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            )
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // The phone's version is the second text of the comparison; without a note it is shown whole.
                VersionCard(
                    label = stringResource(R.string.conflict_on_phone, timeText(copy.modified)),
                    icon = R.drawable.ic_phone,
                    color = c.primary,
                    soft = c.primaryContainer,
                    rows = if (note == null) ConflictLines.rows(listOf(app.metanotes.editor.core.LineDiff.Same(app.metanotes.editor.core.LineDiff.lines(copy.content))), first = false, whole = true)
                    else ConflictLines.rows(s.parts, first = false, whole = whole),
                )
                if (note != null) {
                    VersionCard(
                        label = stringResource(if (s.noteChangedSince) R.string.conflict_in_note_now else R.string.conflict_on_server, timeText(note.modified)),
                        icon = R.drawable.ic_cloud,
                        color = extra.attention,
                        soft = extra.attentionSoft,
                        rows = ConflictLines.rows(s.parts, first = true, whole = whole),
                    )
                    if (s.noteChangedSince) {
                        Text(stringResource(R.string.conflict_note_changed_since), fontSize = 13.sp, color = c.onSurfaceVariant)
                    }
                    if (s.parts.none { it is app.metanotes.editor.core.LineDiff.Changed }) {
                        Text(stringResource(R.string.conflict_identical), fontSize = 13.sp, color = c.onSurfaceVariant)
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            if (!whole) Text(stringResource(R.string.conflict_hidden_lines) + " · ", fontSize = 13.sp, color = c.onSurfaceVariant)
                            Text(
                                stringResource(if (whole) R.string.conflict_show_changes else R.string.conflict_show_whole),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = c.primary,
                                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { whole = !whole }.padding(horizontal = 4.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
            }
            HorizontalDivider(color = c.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val choose = { choice: ConflictChoice -> vm.choose(choice, onDone) }
                val canChangeNote = note != null && !s.readOnly
                if (canChangeNote) {
                    Button(
                        onClick = { choose(ConflictChoice.MERGE) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary),
                    ) { Text(stringResource(R.string.conflict_merge), fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canChangeNote) Choice(stringResource(R.string.conflict_use_phone), !busy, Modifier.weight(1f)) { choose(ConflictChoice.USE_PHONE) }
                    if (note != null) Choice(stringResource(R.string.conflict_use_server), !busy, Modifier.weight(1f)) { choose(ConflictChoice.USE_SERVER) }
                    Choice(
                        stringResource(if (note == null) R.string.conflict_keep_as_note else R.string.conflict_keep_both),
                        !busy,
                        Modifier.weight(1f),
                    ) { choose(ConflictChoice.KEEP_BOTH) }
                }
                Text(
                    stringResource(R.string.conflict_footer) + " " + stringResource(R.string.conflict_footer_keep_both),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = c.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun Choice(label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1) }
}

/** One version: a coloured header (phone or server) and its lines, changed lines marked with + on a tint. */
@Composable
private fun VersionCard(label: String, icon: Int, color: Color, soft: Color, rows: List<ConflictRow>) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(2.dp, color, shape)) {
        Row(
            Modifier.fillMaxWidth().background(soft).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, tint = color, modifier = Modifier.padding(end = 8.dp).size(18.dp))
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = color)
        }
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp)) {
            if (rows.isEmpty()) {
                Text(stringResource(R.string.conflict_no_lines), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp))
            }
            for (r in rows) when (r) {
                is ConflictRow.Skipped -> Text(
                    pluralStringResource(R.plurals.conflict_skipped, r.count, r.count),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
                is ConflictRow.Line -> Row(
                    Modifier.fillMaxWidth().then(if (r.changed) Modifier.background(soft) else Modifier).padding(horizontal = 14.dp),
                ) {
                    if (r.changed) Text("+ ", fontSize = 15.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = color)
                    Text(r.text.ifEmpty { " " }, fontSize = 15.sp, lineHeight = 24.sp)
                }
            }
        }
    }
}

/** "10:41" today, "12 Dec, 10:41" on other days. */
@Composable
fun timeText(millis: Long): String {
    val context = LocalContext.current
    val flags = if (DateUtils.isToday(millis)) DateUtils.FORMAT_SHOW_TIME
    else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME
    return DateUtils.formatDateTime(context, millis, flags)
}
