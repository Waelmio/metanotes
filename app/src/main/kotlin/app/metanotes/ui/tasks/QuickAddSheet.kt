package app.metanotes.ui.tasks

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.data.db.TaskListEntity
import app.metanotes.tasks.QuickAddParser
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.launch

/**
 * Quick add (mockup QuickAdd): the title line marks the dates, #tags and ! it recognised (choice 14); chips for
 * the date (tap: keep the words in the title), priority, list, recognised tags and "Subtask of…"; ⚙ adds the task
 * and opens it in full. Enter adds the task and keeps the sheet open for the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(ui: TasksUi, startList: Long, vm: TasksViewModel, onOpenTask: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(TextFieldValue("")) }
    var ignoreDate by rememberSaveable { mutableStateOf(false) }
    var pickedDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var pickedMinute by rememberSaveable { mutableStateOf<Int?>(null) }
    var priority by rememberSaveable { mutableStateOf<Int?>(null) }
    var listId by rememberSaveable { mutableStateOf(startList) }
    var parentUid by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val now = remember(text.text) { LocalDateTime.now() }
    val parsed = remember(text.text, ignoreDate) { QuickAddParser.parse(text.text, now, ignoreDate) }
    val lists = ui.lists.filter { it.writable }
    val list = lists.firstOrNull { it.id == listId } ?: lists.firstOrNull()
    val use24h = DateFormat.is24HourFormat(LocalContext.current)
    val words = dueWords()
    val date: LocalDate? = parsed.date ?: pickedDate?.let { LocalDate.ofEpochDay(it) }
    val time: LocalTime? = if (parsed.date != null) parsed.time else pickedMinute?.let { LocalTime.of(it / 60, it % 60) }
    val prio = priority ?: parsed.priority
    val parents = remember(ui.rows, list?.id) {
        ui.rows.filter { it.listId == list?.id && !it.done }.sortedWith(if (ui.order == app.metanotes.data.TaskOrder.MINE) MyOrder.order else TaskViews.order)
    }

    fun add(open: Boolean) {
        val l = list ?: return
        if (parsed.title.isBlank()) return
        scope.launch {
            val id = vm.add(l.id, parsed.title, date, time, parsed.tags, prio, parentUid)
            text = TextFieldValue("")
            ignoreDate = false
            pickedDate = null
            pickedMinute = null
            priority = null
            if (open && id != null) onOpenTask(id)
        }
    }

    LaunchedEffect(Unit) { focus.requestFocus() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, dragHandle = null) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp).imePadding()) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 3.dp).size(22.dp).border(2.dp, c.onSurfaceVariant, CircleShape))
                val mark = SpanStyle(color = c.primary, background = c.primaryContainer)
                Box(Modifier.weight(1f).padding(start = 10.dp)) {
                    if (text.text.isEmpty()) Text(stringResource(R.string.quick_add_hint), fontSize = 18.sp, color = c.onSurfaceVariant)
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = TextStyle(fontSize = 18.sp, lineHeight = 25.sp, color = c.onSurface),
                        cursorBrush = SolidColor(c.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { add(open = false) }),
                        singleLine = true,
                        visualTransformation = remember(parsed, mark) { Marks(parsed, mark) },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
            }
            Row(Modifier.padding(top = 14.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    parsed.date != null -> Chip(
                        DueText.label(parsed.date!!.toEpochDay(), parsed.time?.let { it.hour * 60 + it.minute }, now.toLocalDate(), use24h, words),
                        R.drawable.ic_calendar, on = true,
                    ) { ignoreDate = true }
                    pickedDate != null -> Chip(DueText.label(pickedDate!!, pickedMinute, now.toLocalDate(), use24h, words), R.drawable.ic_calendar, on = true) { dialog = "date" }
                    else -> Chip(stringResource(R.string.quick_add_date), R.drawable.ic_calendar) { dialog = "date" }
                }
                Box {
                    Chip(
                        if (prio == 0) stringResource(R.string.quick_add_priority) else priorityName(prio),
                        R.drawable.ic_flag, on = prio != 0,
                    ) { dialog = "priority" }
                    DropdownMenu(expanded = dialog == "priority", onDismissRequest = { dialog = null }) {
                        for ((p, name) in listOf(1 to R.string.priority_high, 5 to R.string.priority_medium, 9 to R.string.priority_low, 0 to R.string.priority_none)) {
                            DropdownMenuItem(text = { Text(stringResource(name)) }, onClick = { priority = p; dialog = null })
                        }
                    }
                }
                Box {
                    if (list != null) Chip(listName(list), dot = listColor(list)) { dialog = "list" }
                    DropdownMenu(expanded = dialog == "list", onDismissRequest = { dialog = null }) {
                        for (l in lists) DropdownMenuItem(
                            text = { Text(listName(l)) },
                            leadingIcon = { Box(Modifier.size(10.dp).background(listColor(l), CircleShape)) },
                            onClick = { listId = l.id; parentUid = null; dialog = null },
                        )
                    }
                }
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in parsed.tags) Chip("#$t", on = true) {}
                    Box {
                        val parent = parents.firstOrNull { it.uid == parentUid }
                        Chip(
                            parent?.let { stringResource(R.string.quick_add_subtask_of_name, it.summary) } ?: stringResource(R.string.quick_add_subtask_of),
                            R.drawable.ic_subtask, on = parent != null,
                        ) { dialog = "parent" }
                        DropdownMenu(expanded = dialog == "parent", onDismissRequest = { dialog = null }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.quick_add_no_parent)) }, onClick = { parentUid = null; dialog = null })
                            for (p in parents.take(40)) DropdownMenuItem(text = { Text(p.summary, maxLines = 1) }, onClick = { parentUid = p.uid; dialog = null })
                        }
                    }
                }
                IconButton(onClick = { add(open = true) }, enabled = parsed.title.isNotBlank()) {
                    Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.quick_add_more), tint = c.onSurfaceVariant)
                }
                IconButton(
                    onClick = { add(open = false) },
                    enabled = parsed.title.isNotBlank() && list != null,
                    modifier = Modifier.size(48.dp).clip(CircleShape).background(if (parsed.title.isNotBlank()) c.primary else c.surfaceContainerHigh),
                ) { Icon(painterResource(R.drawable.ic_arrow_up), stringResource(R.string.quick_add_add), tint = if (parsed.title.isNotBlank()) c.onPrimary else c.onSurfaceVariant) }
            }
            Text(stringResource(R.string.quick_add_help), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
    when (dialog) {
        "date" -> DateDialog(
            start = pickedDate,
            onDismiss = { dialog = null },
            onClear = { pickedDate = null; pickedMinute = null; dialog = null },
            onPick = { d -> pickedDate = d; dialog = "time" },
        )
        "time" -> TimeDialog(
            start = pickedMinute,
            use24h = use24h,
            onAllDay = { pickedMinute = null; dialog = null },
            onPick = { m -> pickedMinute = m; dialog = null },
        )
    }
}

@Composable
fun priorityName(p: Int): String = stringResource(
    when (TaskViews.band(p)) {
        TaskViews.Band.HIGH -> R.string.priority_high
        TaskViews.Band.MEDIUM -> R.string.priority_medium
        TaskViews.Band.LOW -> R.string.priority_low
        TaskViews.Band.NONE -> R.string.priority_none
    },
)

/** The parts quick add recognised, marked in the text. */
private class Marks(private val parsed: QuickAddParser.Result, private val style: SpanStyle) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val b = AnnotatedString.Builder(text)
        for (p in parsed.parts) if (p.end <= text.length) b.addStyle(style, p.start, p.end)
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is Marks && other.parsed == parsed && other.style == style
    override fun hashCode() = parsed.hashCode()
}

@Composable
private fun Chip(label: String, icon: Int? = null, on: Boolean = false, dot: Color? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.height(36.dp).clip(shape)
            .then(if (on) Modifier.background(c.primaryContainer) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(18.dp), tint = if (on) c.primary else c.onSurface)
        if (dot != null) Box(Modifier.size(8.dp).background(dot, CircleShape))
        Text(label, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) c.primary else c.onSurface, maxLines = 1)
    }
}

/** Picks a day (all-day, or a time next). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateDialog(start: Long?, onDismiss: () -> Unit, onClear: () -> Unit, clearText: Int = R.string.quick_add_no_date, onPick: (Long) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = (start ?: LocalDate.now().toEpochDay()) * 86_400_000L,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()) } ?: onDismiss() }) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onClear) { Text(stringResource(clearText)) } },
    ) { DatePicker(state) }
}

/** Picks a time of day, or "All day". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(start: Int?, use24h: Boolean, onAllDay: () -> Unit, onPick: (Int) -> Unit, dismissText: Int = R.string.all_day) {
    val state = rememberTimePickerState(initialHour = (start ?: 9 * 60) / 60, initialMinute = (start ?: 0) % 60, is24Hour = use24h)
    AlertDialog(
        onDismissRequest = onAllDay,
        title = { Text(stringResource(R.string.pick_time)) },
        text = { TimePicker(state) },
        confirmButton = { TextButton(onClick = { onPick(state.hour * 60 + state.minute) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onAllDay) { Text(stringResource(dismissText)) } },
    )
}
