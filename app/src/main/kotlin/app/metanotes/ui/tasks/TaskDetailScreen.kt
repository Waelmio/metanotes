package app.metanotes.ui.tasks

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.backend.ical.AlarmTimes
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskMerge
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.tasks.TaskFields
import app.metanotes.ui.theme.LocalExtraColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
/** The task page (mockup TaskDetail). Changes are saved as you make them; title and notes after a short pause. */
@Composable
fun TaskDetailScreen(
    taskId: Long,
    later: Boolean = false,
    onBack: () -> Unit,
    onOpenTask: (Long) -> Unit,
    vm: TaskDetailViewModel = hiltViewModel<TaskDetailViewModel, TaskDetailViewModel.Factory>(key = "task-$taskId") { it.create(taskId) },
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteSubs by rememberSaveable { mutableStateOf(0) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    // Opened from a reminder's "Later…": the sheet is up first.
    var showLater by rememberSaveable { mutableStateOf(later) }
    var move by remember { mutableStateOf<MoveOffer?>(null) }
    val context = LocalContext.current
    val allDayMinute by vm.allDayMinute.collectAsStateWithLifecycle()

    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            val t = ui.task
            val v = ui.v
            val list = ui.list
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                Box(Modifier.weight(1f)) {
                    if (list != null) {
                        // The chip opens "Move to another list" (mockup MoveTask).
                        val canMove = ui.writable && !ui.gone && t != null
                        val moveLabel = stringResource(R.string.move_title)
                        Row(
                            Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceContainer)
                                .then(if (canMove) Modifier.clickable(onClickLabel = moveLabel, role = Role.Button) { scope.launch { move = vm.moveOffer() } } else Modifier)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(8.dp).background(listColor(list), CircleShape))
                            Text(listName(list), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (canMove) Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
                        }
                    }
                }
                if (t != null && !ui.gone && ui.writable) {
                    IconButton(onClick = {
                        scope.launch {
                            deleteSubs = vm.subtaskCount()
                            dialog = "delete"
                        }
                    }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_task)) }
                }
            }
            if (!ui.loaded) return@Column
            if (ui.gone || t == null || v == null) {
                Text(stringResource(R.string.task_gone), color = c.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                return@Column
            }
            val writable = ui.writable
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (ui.conflict.isNotEmpty()) ConflictCard(ui.conflict, writable, vm::useMine, vm::keepThis)
                if (!writable) Notice(stringResource(R.string.task_read_only))

                // Done circle and title.
                Row(Modifier.padding(start = 6.dp, end = 20.dp, top = 6.dp), verticalAlignment = Alignment.Top) {
                    DoneBox(v.done, DueText.late(t.done, t.dueDay, t.dueAt, LocalDate.now(), System.currentTimeMillis()), writable, onToggle = { vm.setDone(!v.done) }, size = 26.dp)
                    EditableText(
                        stored = t.summary,
                        hint = stringResource(R.string.task_title_hint),
                        enabled = writable,
                        style = TextStyle(
                            fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp, color = c.onSurface,
                            textDecoration = if (v.done) TextDecoration.LineThrough else null,
                        ),
                        onChange = vm::setTitle,
                        modifier = Modifier.weight(1f).padding(start = 2.dp, top = 6.dp),
                    )
                }
                EditableText(
                    stored = t.description,
                    hint = stringResource(R.string.task_notes_hint),
                    enabled = writable,
                    style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = c.onSurfaceVariant),
                    onChange = vm::setNotes,
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth().padding(start = 58.dp, end = 20.dp, top = 4.dp, bottom = 10.dp),
                )

                Subtasks(ui, writable, onOpenTask, vm)
                HorizontalDivider(color = c.outlineVariant, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))

                val today = LocalDate.now()
                val use24h = DateFormat.is24HourFormat(LocalContext.current)
                val words = dueWords()
                val zone = ZoneId.systemDefault()
                val late = DueText.late(t.done, t.dueDay, t.dueAt, today, System.currentTimeMillis())
                Field(stringResource(R.string.field_due), onClick = if (writable) ({ dialog = "due" }) else null) {
                    val d = v.due
                    if (d == null) Text(stringResource(R.string.not_set), color = c.onSurfaceVariant)
                    else Text(
                        DueText.label(d.dayHere(zone).toEpochDay(), d.timeHere(zone)?.let { it.hour * 60 + it.minute }, today, use24h, words),
                        color = if (late) c.error else c.onSurface,
                        fontWeight = if (late) FontWeight.Bold else FontWeight.Medium,
                    )
                }
                Field(stringResource(R.string.field_reminders), onClick = if (writable) ({ dialog = "reminders" }) else null) {
                    val allDay = java.time.LocalTime.of(allDayMinute / 60, allDayMinute % 60)
                    val rings = v.alarms.filter { TaskFields.ringable(it, v) }.mapNotNull { AlarmTimes.ringAt(it, v, zone, allDay) }.sorted()
                    if (rings.isEmpty()) Text(stringResource(R.string.no_reminders), color = c.onSurfaceVariant)
                    else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (r in rings) Pill(ringLabel(r, zone, today, use24h, words))
                    }
                }
                Field(stringResource(R.string.field_priority), onClick = null) { PriorityChoice(v.priority, writable, vm::setPriority) }
                Field(stringResource(R.string.field_tags), onClick = null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (tag in v.categories) {
                            val remove = stringResource(R.string.remove_tag, tag)
                            Row(
                                Modifier.clip(RoundedCornerShape(8.dp)).background(c.primaryContainer)
                                    .clickable(enabled = writable, onClickLabel = remove) { vm.setTags(v.categories - tag) }
                                    .padding(start = 10.dp, end = if (writable) 6.dp else 10.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(tag, color = c.primary, fontWeight = FontWeight.SemiBold)
                                if (writable) Icon(painterResource(R.drawable.ic_close), null, Modifier.padding(start = 4.dp).size(14.dp), tint = c.primary)
                            }
                        }
                        if (writable) Text(
                            stringResource(R.string.add_tag), color = c.onSurfaceVariant,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { dialog = "tag" }.padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
                Field(stringResource(R.string.field_start), onClick = if (writable) ({ dialog = "start" }) else null) {
                    val s = v.start
                    if (s == null) Text(stringResource(R.string.not_set), color = c.onSurfaceVariant)
                    else Text(DueText.label(s.dayHere(zone).toEpochDay(), s.timeHere(zone)?.let { it.hour * 60 + it.minute }, today, use24h, words), fontWeight = FontWeight.Medium)
                }
                Field(stringResource(R.string.field_repeat), onClick = if (writable) ({ dialog = "repeat" }) else null) {
                    val rule = v.rrule
                    val allDay = (v.due ?: v.start)?.allDay ?: true
                    if (rule == null) Text(stringResource(R.string.does_not_repeat), color = c.onSurfaceVariant)
                    else Column {
                        Text(Repeats.describe(rule, allDay, zone), fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(if (Repeats.parse(rule, allDay, zone) != null) R.string.repeat_moves else R.string.repeat_closes),
                            fontSize = 13.sp, color = c.onSurfaceVariant, lineHeight = 18.sp,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Footer(v)
            }

            move?.let { offer ->
                MoveSheet(
                    offer,
                    onMove = { to ->
                        move = null
                        scope.launch {
                            val problem = when (vm.move(to)) {
                                is app.metanotes.data.MoveResult.Moved -> null
                                app.metanotes.data.MoveResult.NotPossible -> R.string.move_not_possible
                                app.metanotes.data.MoveResult.InConflict -> R.string.move_in_conflict
                                app.metanotes.data.MoveResult.AlreadyThere -> R.string.move_already_there
                            }
                            if (problem != null) android.widget.Toast.makeText(context, problem, android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                    onDismiss = { move = null },
                )
            }
            if (showLater) LaterSheet(allDayMinute, onPick = { at -> vm.later(at); showLater = false }, onDismiss = { showLater = false })
            when (dialog) {
                "reminders" -> ReminderSheet(v, allDayMinute, vm, onDismiss = { dialog = null })
                "repeat" -> RepeatSheet(v, onSave = { vm.setRepeat(it); dialog = null }, onDismiss = { dialog = null })
                "delete" -> AlertDialog(
                    onDismissRequest = { dialog = null },
                    title = {
                        Text(
                            if (deleteSubs > 0) pluralStringResource(R.plurals.delete_task_with_subtasks, deleteSubs, deleteSubs)
                            else stringResource(R.string.delete_task_title),
                        )
                    },
                    confirmButton = { TextButton(onClick = { dialog = null; vm.delete(onBack) }) { Text(stringResource(R.string.delete), color = c.error) } },
                    dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
                )
                "due", "start" -> DateDialog(
                    start = (if (dialog == "due") v.due else v.start)?.dayHere(ZoneId.systemDefault())?.toEpochDay(),
                    onDismiss = { dialog = null },
                    onClear = {
                        val last = if (dialog == "due") v.start == null else v.due == null
                        if (dialog == "due") vm.setDue(null) else vm.setStart(null)
                        if (last && v.rrule != null) android.widget.Toast.makeText(context, R.string.repeat_removed_too, android.widget.Toast.LENGTH_LONG).show()
                        dialog = null
                    },
                    onPick = { d -> pickedDay = d; dialog = dialog + "-time" },
                )
                "due-time", "start-time" -> {
                    val field = dialog!!.removeSuffix("-time")
                    val old = (if (field == "due") v.due else v.start)?.timeHere(ZoneId.systemDefault())
                    TimeDialog(
                        start = old?.let { it.hour * 60 + it.minute },
                        use24h = DateFormat.is24HourFormat(LocalContext.current),
                        onAllDay = {
                            val tt = taskTime(pickedDay?.let(LocalDate::ofEpochDay), null)
                            if (field == "due") vm.setDue(tt) else vm.setStart(tt)
                            dialog = null
                        },
                        onPick = { m ->
                            val tt = taskTime(pickedDay?.let(LocalDate::ofEpochDay), java.time.LocalTime.of(m / 60, m % 60))
                            if (field == "due") vm.setDue(tt) else vm.setStart(tt)
                            dialog = null
                        },
                    )
                }
                "tag" -> TagDialog(onDismiss = { dialog = null }) { tag ->
                    dialog = null
                    val clean = tag.trim().removePrefix("#").trim()
                    if (clean.isNotEmpty() && v.categories.none { it.equals(clean, true) }) vm.setTags(v.categories + clean)
                }
            }
        }
    }
}

/** A text field that shows the stored text, saves what you type, and follows outside changes while not focused. */
@Composable
private fun EditableText(
    stored: String,
    hint: String,
    enabled: Boolean,
    style: TextStyle,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
) {
    var field by remember { mutableStateOf(TextFieldValue(stored)) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(stored, focused) { if (!focused && field.text != stored) field = TextFieldValue(stored) }
    Box(modifier) {
        if (field.text.isEmpty()) Text(hint, style = style.copy(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), textDecoration = null))
        BasicTextField(
            value = field,
            onValueChange = {
                val changed = it.text != field.text
                field = it
                if (changed) onChange(it.text)
            },
            enabled = enabled,
            textStyle = style,
            singleLine = singleLine,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
        )
    }
}

@Composable
private fun Subtasks(ui: TaskDetailUi, writable: Boolean, onOpenTask: (Long) -> Unit, vm: TaskDetailViewModel) {
    val c = MaterialTheme.colorScheme
    var adding by rememberSaveable { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    Column(Modifier.padding(start = 40.dp, end = 12.dp)) {
        for (s in ui.subtasks) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                DoneBox(s.done, DueText.late(s.done, s.dueDay, s.dueAt, LocalDate.now(), System.currentTimeMillis()), writable, onToggle = { vm.setSubDone(s.id, !s.done) }, size = 20.dp, faded = s.done)
                Text(
                    s.summary.ifBlank { stringResource(R.string.untitled) },
                    fontSize = 15.sp,
                    color = if (s.done) c.onSurfaceVariant else c.onSurface,
                    textDecoration = if (s.done) TextDecoration.LineThrough else null,
                    modifier = Modifier.weight(1f).clickable { onOpenTask(s.id) }.padding(vertical = 10.dp),
                )
            }
        }
        if (writable) {
            if (adding) {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(20.dp).border(2.dp, c.onSurfaceVariant, RoundedCornerShape(6.dp)))
                    Box(Modifier.weight(1f).padding(start = 12.dp)) {
                        if (text.isEmpty()) Text(stringResource(R.string.subtask_title_hint), fontSize = 15.sp, color = c.onSurfaceVariant)
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 15.sp, color = c.onSurface),
                            cursorBrush = SolidColor(c.primary),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                if (text.isBlank()) adding = false else { vm.addSubtask(text); text = "" }
                            }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button) { adding = true }.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp), tint = c.primary)
                    Text(stringResource(R.string.add_subtask), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.primary, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Box(Modifier.weight(1f)) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalTextStyle provides TextStyle(fontSize = 15.sp),
            ) { content() }
        }
    }
}

@Composable
private fun Pill(text: String) {
    Text(
        text, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** When a reminder rings, in the due date's words ("Today 17:30", "Tue 9:00"). */
internal fun ringLabel(at: Instant, zone: ZoneId, today: LocalDate, use24h: Boolean, words: DueWords): String {
    val z = at.atZone(zone)
    return DueText.label(z.toLocalDate().toEpochDay(), z.hour * 60 + z.minute, today, use24h, words)
}

/** None / Low / Medium / High (choice 13: 9 / 5 / 1); High in the attention colour as in the mockup. */
@Composable
private fun PriorityChoice(priority: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val attention = LocalExtraColors.current.attention
    val band = TaskViews.band(priority)
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.clip(shape).border(1.dp, c.outlineVariant, shape)) {
        val options = listOf(
            Triple(TaskViews.Band.NONE, 0, R.string.priority_none),
            Triple(TaskViews.Band.LOW, 9, R.string.priority_low),
            Triple(TaskViews.Band.MEDIUM, 5, R.string.priority_medium),
            Triple(TaskViews.Band.HIGH, 1, R.string.priority_high),
        )
        options.forEachIndexed { i, (b, value, name) ->
            val on = b == band
            if (i > 0) Box(Modifier.width(1.dp).height(32.dp).background(c.outlineVariant))
            Text(
                stringResource(name),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = when {
                    on && b == TaskViews.Band.HIGH -> Color.White
                    on -> c.primary
                    else -> c.onSurface
                },
                modifier = Modifier
                    .background(
                        when {
                            on && b == TaskViews.Band.HIGH -> attention
                            on -> c.primaryContainer
                            else -> Color.Transparent
                        },
                    )
                    .clickable(enabled = enabled && !on, role = Role.RadioButton) { onPick(value) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ConflictCard(fields: List<TaskMerge.Field>, writable: Boolean, onUseMine: () -> Unit, onKeepThis: () -> Unit) {
    val extra = LocalExtraColors.current
    val names = fields.map { stringResource(fieldName(it)) }.joinToString(", ")
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(extra.attentionSoft).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(20.dp), tint = extra.attention)
            Text(stringResource(R.string.task_conflict_title), fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
        }
        Text(stringResource(R.string.task_conflict_text, names), fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (writable) androidx.compose.material3.Button(onClick = onUseMine) { Text(stringResource(R.string.use_mine)) }
            OutlinedButton(onClick = onKeepThis) { Text(stringResource(R.string.keep_this)) }
        }
    }
}

private fun fieldName(f: TaskMerge.Field): Int = when (f) {
    TaskMerge.Field.TITLE -> R.string.field_title
    TaskMerge.Field.NOTES -> R.string.field_notes
    TaskMerge.Field.DONE -> R.string.field_done
    TaskMerge.Field.DUE -> R.string.field_due_lower
    TaskMerge.Field.START -> R.string.field_start_lower
    TaskMerge.Field.PRIORITY -> R.string.field_priority_lower
    TaskMerge.Field.TAGS -> R.string.field_tags_lower
    TaskMerge.Field.PARENT -> R.string.field_parent
    TaskMerge.Field.COLLAPSED -> R.string.field_collapsed
    TaskMerge.Field.ORDER -> R.string.field_order
    TaskMerge.Field.REPEAT -> R.string.field_repeat_lower
    TaskMerge.Field.REMINDERS -> R.string.field_reminders_lower
}

@Composable
private fun Notice(text: String) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceContainer).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
        Text(text, fontSize = 14.sp, color = c.onSurfaceVariant, lineHeight = 20.sp, modifier = Modifier.padding(start = 10.dp))
    }
}

/** "Created 3 Dec · Also kept unchanged from other apps: location, URL, 1 attachment link." */
@Composable
private fun Footer(v: VTodo) {
    val c = MaterialTheme.colorScheme
    val k = v.kept
    val keptParts = buildList {
        if (k.location != null) add(stringResource(R.string.kept_location))
        if (k.url != null) add(stringResource(R.string.kept_url))
        if (k.attachments > 0) add(pluralStringResource(R.plurals.kept_attachments, k.attachments, k.attachments))
        if (k.otherAlarms > 0) add(pluralStringResource(R.plurals.kept_other_reminders, k.otherAlarms, k.otherAlarms))
        if (k.other.isNotEmpty()) add(pluralStringResource(R.plurals.kept_other_fields, k.other.size, k.other.size))
    }
    val created = v.created?.let {
        val d = it.atZone(ZoneId.systemDefault()).toLocalDate()
        val pattern = if (d.year == LocalDate.now().year) "d MMM" else "d MMM yyyy"
        stringResource(R.string.created_on, d.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault())))
    }
    val text = listOfNotNull(created, keptParts.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.kept_from_other_apps, it.joinToString(", ")) })
        .joinToString(" · ")
    if (text.isEmpty()) return
    Text(
        text, fontSize = 13.sp, color = c.onSurfaceVariant, lineHeight = 19.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 18.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(c.surfaceContainer).padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun TagDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_tag_title)) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onAdd(text) }),
            )
        },
        confirmButton = { TextButton(onClick = { onAdd(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
