package app.metanotes.ui.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.data.db.TaskListEntity

/** A list a task can move to, with what its row says. */
data class MoveTarget(val list: TaskListEntity, val open: Int, val isDefault: Boolean)

/** What the Move sheet shows, read when it opens. */
data class MoveOffer(val title: String, val subtasks: List<String>, val parentTitle: String?, val targets: List<MoveTarget>, val server: Boolean)

/** "Move to another list" (mockup MoveTask), from the list chip on the task page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveSheet(offer: MoveOffer, onMove: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = c.background) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.move_title), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
            // Lists can be many: this part scrolls, the buttons stay.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Column(
                    Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 14.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp)).background(c.surfaceContainer).padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(offer.title.ifBlank { stringResource(R.string.untitled) }, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    val n = offer.subtasks.size
                    val more = if (n > 0) pluralStringResource(R.plurals.move_subtasks, n, n, offer.subtasks.joinToString(", ")) else null
                    val parent = offer.parentTitle?.let { stringResource(R.string.move_leaves_parent, it) }
                    for (text in listOfNotNull(more, parent)) {
                        Text(text, fontSize = 14.sp, color = c.onSurfaceVariant, lineHeight = 21.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (offer.targets.isEmpty()) {
                    Text(stringResource(R.string.move_no_list), fontSize = 15.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(8.dp))
                }
                Column(Modifier.selectableGroup()) {
                    for (t in offer.targets) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
                                .selectable(selected = chosen == t.list.id, role = Role.RadioButton) { chosen = t.list.id }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(Modifier.size(12.dp).background(listColor(t.list), CircleShape))
                            Column(Modifier.weight(1f)) {
                                Text(listName(t.list), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = listOfNotNull(
                                    if (t.isDefault) stringResource(R.string.default_list) else null,
                                    t.list.sharedBy?.let { stringResource(R.string.shared_by, it) },
                                    stringResource(R.string.list_open, t.open),
                                )
                                Text(sub.joinToString(" · "), fontSize = 13.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            RadioButton(selected = chosen == t.list.id, onClick = null)
                        }
                    }
                }
                Text(
                    stringResource(if (offer.server) R.string.move_note_server else R.string.move_note_phone),
                    fontSize = 13.sp, color = c.onSurfaceVariant, lineHeight = 19.sp, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).height(48.dp)) { Text(stringResource(R.string.cancel), fontSize = 15.sp) }
                val all = offer.subtasks.size + 1
                Button(onClick = { chosen?.let(onMove) }, enabled = chosen != null, modifier = Modifier.weight(1f).height(48.dp)) {
                    Text(pluralStringResource(R.plurals.move_button, all, all), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
