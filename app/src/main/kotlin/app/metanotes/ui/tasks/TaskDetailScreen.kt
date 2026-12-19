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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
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
import app.metanotes.data.PriorityLook
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import app.metanotes.tasks.TaskDraft
import app.metanotes.tasks.TaskDrafts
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
    if (vm.isNew) KeepDraft(vm.drafts)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteSubs by rememberSaveable { mutableStateOf(0) }
    // The priority's choices, and the line for a new subtask, opened by their buttons.
    var setPriority by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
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
                                .then(if (canMove) Modifier.clickable(onClickLabel = moveLabel, role = Role.Button) { if (ui.draft != null) dialog = "list" else scope.launch { move = vm.moveOffer() } } else Modifier)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(8.dp).background(listStripe(list, c.surfaceContainer), CircleShape))
                            Text(listName(list), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (canMove) Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = dialog == "list", onDismissRequest = { dialog = null }) {
                            for (l in ui.lists) DropdownMenuItem(
                                text = { Text(listName(l)) },
                                leadingIcon = { Box(Modifier.size(10.dp).background(listColor(l), CircleShape)) },
                                onClick = { vm.setDraftList(l.id); dialog = null },
                            )
                        }
                    }
                }
                if (ui.draft != null) {
                    Button(onClick = { vm.addNew(onBack) }, enabled = t?.summary?.isNotBlank() == true && ui.writable, modifier = Modifier.padding(end = 12.dp)) {
                        Text(stringResource(R.string.quick_add_add), fontWeight = FontWeight.Bold)
                    }
                } else if (t != null && !ui.gone && ui.writable) {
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

                // Tick box and title.
                Row(Modifier.padding(start = if (ui.draft == null) 4.dp else 18.dp, end = 20.dp, top = 6.dp), verticalAlignment = Alignment.Top) {
                    if (ui.draft == null) DoneBox(v.done, DueText.late(t.done, t.dueDay, t.dueAt, LocalDate.now(), System.currentTimeMillis()), writable, onToggle = { vm.setDone(!v.done) }, size = 26.dp)
                    EditableText(
                        stored = t.summary,
                        hint = stringResource(R.string.task_title_hint),
                        enabled = writable,
                        style = TextStyle(
                            fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp, color = c.onSurface,
                            textDecoration = if (v.done) TextDecoration.LineThrough else null,
                        ),
                        onChange = vm::setTitle,
                        focusFirst = ui.draft != null && t.summary.isBlank(),
                        modifier = Modifier.weight(1f).padding(start = 2.dp, top = 9.dp),
                    )
                }
                if (writable || t.description.isNotBlank()) EditableText(
                    stored = t.description,
                    hint = stringResource(R.string.task_notes_hint),
                    enabled = writable,
                    style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = c.onSurfaceVariant),
                    onChange = vm::setNotes,
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth().padding(start = if (ui.draft == null) 54.dp else 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
                )

                val today = LocalDate.now()
                val use24h = DateFormat.is24HourFormat(LocalContext.current)
                val words = dueWords()
                val zone = ZoneId.systemDefault()
                val late = DueText.late(t.done, t.dueDay, t.dueAt, today, System.currentTimeMillis())
                val allDay = java.time.LocalTime.of(allDayMinute / 60, allDayMinute % 60)
                val rings = v.alarms.filter { TaskFields.ringable(it, v) }.mapNotNull { AlarmTimes.ringAt(it, v, zone, allDay) }.sorted()
                fun day(x: TaskTime) = DueText.label(x.dayHere(zone).toEpochDay(), x.timeHere(zone)?.let { it.hour * 60 + it.minute }, today, use24h, words)
                fun opens(name: String): (() -> Unit)? = if (writable) ({ dialog = name }) else null

                // What is set, each with its icon.
                val facts = buildList<@Composable () -> Unit> {
                    v.due?.let { d ->
                        add {
                            Fact(R.drawable.ic_calendar, stringResource(R.string.field_due), opens("due")) {
                                Text(day(d), color = if (late) c.error else c.onSurface, fontWeight = if (late) FontWeight.Bold else FontWeight.Medium)
                                if (late) {
                                    val days = (today.toEpochDay() - (t.dueDay ?: today.toEpochDay())).toInt()
                                    Small(if (days > 0) pluralStringResource(R.plurals.days_late, days, days) else stringResource(R.string.late_today))
                                }
                            }
                        }
                    }
                    if (rings.isNotEmpty()) add {
                        Fact(R.drawable.ic_bell, stringResource(R.string.field_reminders), opens("reminders")) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (r in rings) Pill(ringLabel(r, zone, today, use24h, words))
                            }
                        }
                    }
                    v.start?.let { s ->
                        add { Fact(R.drawable.ic_start, stringResource(R.string.field_start), opens("start")) { Text(stringResource(R.string.starts_on, day(s)), fontWeight = FontWeight.Medium) } }
                    }
                    v.rrule?.let { rule ->
                        add {
                            Fact(R.drawable.ic_repeat, stringResource(R.string.field_repeat), opens("repeat")) {
                                val days = (v.due ?: v.start)?.allDay ?: true
                                Text(Repeats.describe(rule, days, zone), fontWeight = FontWeight.Medium)
                                Small(stringResource(if (Repeats.parse(rule, days, zone) != null) R.string.repeat_moves else R.string.repeat_closes))
                            }
                        }
                    }
                    val band = TaskViews.band(v.priority)
                    if (band != TaskViews.Band.NONE || setPriority && writable) add {
                        Fact(R.drawable.ic_flag, stringResource(R.string.field_priority), null) {
                            if (writable) PriorityChoice(v.priority, vm::setPriority) else PriorityMark(band, PriorityLook.LABEL)
                        }
                    }
                    if (v.categories.isNotEmpty()) add {
                        Fact(R.drawable.ic_tag, stringResource(R.string.field_tags), null) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (tag in v.categories) TagChip(tag, if (writable) ({ vm.setTags(v.categories - tag) }) else null)
                                if (writable) Text(
                                    stringResource(R.string.add_tag), color = c.primary, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { dialog = "tag" }.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (facts.isNotEmpty()) Card {
                    facts.forEachIndexed { i, fact ->
                        if (i > 0) HorizontalDivider(color = c.outlineVariant)
                        fact()
                    }
                }
                val newSubtasks = ui.draft?.subtasks.orEmpty()
                if (ui.subtasks.isNotEmpty() || newSubtasks.isNotEmpty() || adding) Subtasks(ui, writable, adding, { adding = it }, onOpenTask, vm)

                // What isn't set yet: a small button each.
                if (writable) FlowRow(
                    Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (v.due == null) AddButton(R.drawable.ic_calendar, R.string.add_due) { dialog = "due" }
                    if (rings.isEmpty()) AddButton(R.drawable.ic_bell, R.string.add_reminder_short) { dialog = "reminders" }
                    if (TaskViews.band(v.priority) == TaskViews.Band.NONE && !setPriority) AddButton(R.drawable.ic_flag, R.string.field_priority) { setPriority = true }
                    if (v.categories.isEmpty()) AddButton(R.drawable.ic_tag, R.string.add_tag_short) { dialog = "tag" }
                    if (v.start == null) AddButton(R.drawable.ic_start, R.string.add_start) { dialog = "start" }
                    if (v.rrule == null) AddButton(R.drawable.ic_repeat, R.string.field_repeat) { dialog = "repeat" }
                    if (ui.subtasks.isEmpty() && newSubtasks.isEmpty() && !adding) AddButton(R.drawable.ic_subtask, R.string.add_subtask_short) { adding = true }
                }
                Spacer(Modifier.height(16.dp))
                if (ui.draft == null) Footer(v)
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
    /** Ready to type when the page opens. */
    focusFirst: Boolean = false,
) {
    var field by remember { mutableStateOf(TextFieldValue(stored)) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusFirst) focus.requestFocus() }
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
            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = hint },
        )
    }
}

/** Keeps the new task when Android closes the app in the background. */
@Composable
fun KeepDraft(drafts: TaskDrafts) {
    var kept by rememberSaveable { mutableStateOf<TaskDraft?>(null) }
    remember { drafts.restore(kept) }
    val now by drafts.draft.collectAsStateWithLifecycle()
    LaunchedEffect(now) { kept = now }
}

/** A group of rows on a card of its own. */
@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)) { content() }
}

/** "1 of 3", and the subtasks with the line that adds one. */
@Composable
private fun Subtasks(ui: TaskDetailUi, writable: Boolean, adding: Boolean, setAdding: (Boolean) -> Unit, onOpenTask: (Long) -> Unit, vm: TaskDetailViewModel) {
    val c = MaterialTheme.colorScheme
    val done = ui.subtasks.count { it.done }
    val all = ui.subtasks.size
    Card {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.subtasks_title), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
            if (all > 0) Text(stringResource(R.string.count_of, done, all), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant)
        }
        if (all > 0) ProgressLine(done, all, 4.dp, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp))
        // The subtask being typed shows in its line, not here.
        val typer = if (writable) vm.typing() else null
        val typed = typer?.key?.collectAsStateWithLifecycle()?.value
        for (s in ui.subtasks) {
            if (s.uid == typed) continue
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 4.dp), verticalAlignment = Alignment.Top) {
                DoneBox(s.done, DueText.late(s.done, s.dueDay, s.dueAt, LocalDate.now(), System.currentTimeMillis()), writable, onToggle = { vm.setSubDone(s.id, !s.done) }, size = 20.dp, faded = s.done)
                StrikeText(
                    AnnotatedString(s.summary.ifBlank { stringResource(R.string.untitled) }), s.done, TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
                    Modifier.weight(1f).clickable { onOpenTask(s.id) }.padding(top = 14.dp, bottom = 14.dp, end = 12.dp),
                )
            }
        }
        ui.draft?.subtasks?.forEachIndexed { i, name ->
            if (i == typed) return@forEachIndexed
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp).border(2.dp, c.outline, RoundedCornerShape(6.dp)))
                Text(name, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 14.dp))
                IconButton(onClick = { vm.removeDraftSubtask(i) }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_subtask, name), Modifier.size(18.dp), tint = c.onSurfaceVariant)
                }
            }
        }
        if (writable) Box(Modifier.padding(start = 4.dp)) {
            AddSubtask(adding, typer, onStart = { setAdding(true) }, onStop = { setAdding(false) })
        }
        // Under the line being typed in: a tap leaves that subtask in the list and goes on with the next.
        if (writable && adding && typed != null) Box(Modifier.padding(start = 4.dp)) {
            AddSubtask(typing = false, typer = null, onStart = { typer?.next() }, onStop = {})
        }
    }
}

/** One thing that is set: its icon ([name] for screen readers) and its value; [onClick] changes it. */
@Composable
private fun Fact(icon: Int, name: String, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(painterResource(icon), name, Modifier.size(20.dp), tint = c.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalTextStyle provides TextStyle(fontSize = 15.sp),
                androidx.compose.material3.LocalContentColor provides c.onSurface,
            ) { content() }
        }
    }
}

@Composable
private fun Small(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A small button for something that isn't set. */
@Composable
private fun AddButton(icon: Int, label: Int, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.heightIn(min = 40.dp).clip(shape).border(1.dp, c.outlineVariant, shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
        Text(stringResource(label), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.onSurfaceVariant)
    }
}

@Composable
private fun TagChip(tag: String, onRemove: (() -> Unit)?) {
    val c = MaterialTheme.colorScheme
    val remove = stringResource(R.string.remove_tag, tag)
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(c.primaryContainer)
            .then(if (onRemove != null) Modifier.clickable(onClickLabel = remove, onClick = onRemove) else Modifier)
            .padding(start = 10.dp, end = if (onRemove != null) 6.dp else 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tag, color = c.primary, fontWeight = FontWeight.SemiBold)
        if (onRemove != null) Icon(painterResource(R.drawable.ic_close), null, Modifier.padding(start = 4.dp).size(14.dp), tint = c.primary)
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

/** None / Low / Medium / High (choice 13: 9 / 5 / 1), the chosen one with its flag. */
@Composable
private fun PriorityChoice(priority: Int, onPick: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val x = LocalExtraColors.current
    val band = TaskViews.band(priority)
    val shape = RoundedCornerShape(10.dp)
    FlowRow(Modifier.clip(shape).border(1.dp, c.outlineVariant, shape)) {
        for ((b, value) in listOf(TaskViews.Band.NONE to 0, TaskViews.Band.LOW to 9, TaskViews.Band.MEDIUM to 5, TaskViews.Band.HIGH to 1)) {
            val on = b == band
            val high = on && b == TaskViews.Band.HIGH
            Row(
                Modifier.heightIn(min = 40.dp).background(if (high) x.highLabel else if (on) c.primaryContainer else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { if (!on) onPick(value) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (high) Icon(painterResource(R.drawable.ic_flag_filled), null, Modifier.size(14.dp), tint = x.onPriority)
                else if (on && b != TaskViews.Band.NONE) PriorityFlag(b, 14.dp)
                Text(bandName(b), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (high) x.onPriority else c.onSurface)
            }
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
