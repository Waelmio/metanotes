package app.metanotes.ui.tasks

import android.text.format.DateFormat
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import app.metanotes.backend.ical.ICalEdit
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.QuickAddSuggestions
import app.metanotes.navigation.ScreenMotion
import app.metanotes.tasks.Drafts
import app.metanotes.tasks.QuickAddParser
import app.metanotes.tasks.QuickAddSuggest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Quick add (mockup QuickAdd): one line that marks the @dates, #tags and ! it recognised. The line is the only
 * truth: the Date button shows what the line says, and what is picked there is written into the line. A date typed
 * without an @ is offered on the button. Below: what can be finished ([QuickAddSuggest]), or the help text.
 * ⚙ opens the new task's page ([onOpenPage]); nothing is saved by that, and going back leads here again with what was
 * set there ([away]: the page is open). Enter adds the task and keeps the sheet open for the next one. [startDay]: the
 * day on the Date button at first, for tasks whose line says none (added while looking at that day).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(ui: TasksUi, startList: Long, startDay: Long?, vm: TasksViewModel, away: Boolean, setAway: (Boolean) -> Unit, onOpenPage: () -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val field = rememberTextFieldState()
    val text = field.text.toString()
    var priority by rememberSaveable { mutableStateOf<Int?>(null) }
    var listId by rememberSaveable { mutableStateOf(startList) }
    var day by rememberSaveable { mutableStateOf(startDay) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val tags = remember(ui.rows) { TaskViews.allTags(ui.rows) }
    val now = remember(text) { LocalDateTime.now() }
    val today = now.toLocalDate()
    val parsed = remember(text, tags) { QuickAddParser.parse(text, now, tags) }
    val cursor = if (field.selection.collapsed) field.selection.start else -1
    val chosenStyle by vm.quickAddSuggestions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Grey text can't be found by touch: with TalkBack, the row instead.
    val talkBack = remember { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
    val style = if (chosenStyle == QuickAddSuggestions.GREY && talkBack) QuickAddSuggestions.ROW else chosenStyle
    val suggestions = remember(text, cursor, tags) { QuickAddSuggest.suggest(text, cursor, parsed, tags, now) }
    val shown = if (style == QuickAddSuggestions.OFF) emptyList() else suggestions
    val lists = ui.lists.filter { it.writable }
    val list = lists.firstOrNull { it.id == listId } ?: lists.firstOrNull()
    val use24h = DateFormat.is24HourFormat(context)
    val words = dueWords()
    val prio = priority ?: parsed.priority
    // What was set on the task's page and the line doesn't say.
    val held by vm.drafts.draft.collectAsStateWithLifecycle()
    val heldTask = remember(held) { held?.let { VTodo.parse(it.ics) } }
    val zone = ZoneId.systemDefault()
    val heldDay = heldTask?.due?.dayHere(zone)
    val heldTime = heldTask?.due?.timeHere(zone)
    // What is added: with the line's date, or the one set on the page, or else the day it started with.
    val whole = if (parsed.date == null && heldDay == null) parsed.copy(date = day?.let(LocalDate::ofEpochDay)) else parsed

    fun setLine(line: String, at: Int = line.length) = field.edit {
        replace(0, length, line)
        placeCursorBeforeCharAt(at.coerceIn(0, length))
    }

    /** Where a picked date goes: instead of the half-typed "@sa", or of the date the line has. */
    fun datePlace(): QuickAddParser.Part? =
        suggestions.firstOrNull { it.kind == QuickAddSuggest.Kind.PICK_DATE || it.kind == QuickAddSuggest.Kind.DATE }
            ?.let { QuickAddParser.Part(it.start, it.end, QuickAddParser.Kind.DATE) } ?: parsed.datePart

    /** Changes the date set on the page, which the line doesn't have. */
    fun changeHeld(due: TaskTime?) = scope.launch {
        val defaults = vm.reminderDefaults()
        vm.drafts.change { d -> Drafts.changeDates(d, defaults) { Repeats.dateChanged(ICalEdit.due(it, due)) } }
    }

    fun picked(day: Long, minute: Int?) {
        val place = datePlace()
        if (place == null && heldDay != null) {
            changeHeld(taskTime(LocalDate.ofEpochDay(day), minute?.let { LocalTime.of(it / 60, it % 60) }))
            dialog = null
            return
        }
        // A repeat stays, and counts from the picked date.
        val repeat = parsed.repeatWords.takeIf { place == parsed.datePart }
        setLine(QuickAddParser.withDate(text, place, LocalDate.ofEpochDay(day), minute?.let { LocalTime.of(it / 60, it % 60) }, today, use24h, repeat))
        dialog = null
    }

    fun choose(s: QuickAddSuggest.Suggestion) {
        if (s.kind == QuickAddSuggest.Kind.PICK_DATE) dialog = "date"
        else QuickAddSuggest.accept(text, s).let { setLine(it.text, it.cursor) }
    }

    fun add() {
        val l = list ?: return
        if (parsed.title.isBlank()) return
        scope.launch {
            if (held == null) vm.add(l.id, whole.title, whole.date, whole.time, whole.tags, prio, whole.repeat)
            else vm.addDraft(vm.draft(text, whole, prio, l.id)).join()
            vm.drafts.set(null)
            field.clearText()
            priority = null
        }
    }

    fun openPage() {
        val l = list ?: return
        scope.launch {
            vm.drafts.set(vm.draft(text, whole, prio, l.id))
            setAway(true)
            keyboard?.hide()
            sheet.hide()
            onOpenPage()
        }
    }

    LaunchedEffect(Unit) {
        val d = vm.drafts.draft.value
        if (away && d != null) {
            val (line, kept) = Drafts.back(d)
            val now = VTodo.parse(d.ics)?.priority ?: 0
            if (now != VTodo.parse(d.sent)?.priority) priority = now
            listId = d.listId
            // The page has changed or removed the date: that counts now.
            if (VTodo.parse(d.ics)?.due != VTodo.parse(d.sent)?.due) day = null
            vm.drafts.set(kept)
            setLine(line)
            setAway(false)
            // While the page slides out, the line can't keep the focus.
            delay(ScreenMotion.MILLIS + 100L)
        }
        focus.requestFocus()
    }
    // Back from the calendar: go on typing.
    var wasPicking by remember { mutableStateOf(false) }
    LaunchedEffect(dialog) {
        val picking = dialog == "date" || dialog == "time"
        if (wasPicking && !picking) {
            focus.requestFocus()
            keyboard?.show()
        }
        wasPicking = picking
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, dragHandle = null) {
        Column(Modifier.padding(top = 16.dp, bottom = 8.dp).imePadding()) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 2.dp).size(22.dp).border(2.dp, c.onSurfaceVariant, RoundedCornerShape(6.dp)))
                val lineStyle = TextStyle(fontSize = 18.sp, lineHeight = 25.sp, color = c.onSurface)
                var layout by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
                val mark = SpanStyle(color = c.primary, background = c.primaryContainer)
                Box(Modifier.weight(1f).padding(start = 10.dp)) {
                    if (text.isEmpty()) Text(stringResource(R.string.quick_add_hint), style = lineStyle, color = c.onSurfaceVariant)
                    BasicTextField(
                        state = field,
                        inputTransformation = NoLineBreaks,
                        outputTransformation = remember(tags, mark) { Marks(tags, mark) },
                        textStyle = lineStyle,
                        cursorBrush = SolidColor(c.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                        onKeyboardAction = { add() },
                        onTextLayout = { layout = it },
                        lineLimits = TextFieldLineLimits.MultiLine(1, 3),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
                            // A real keyboard's Enter would start a new line.
                            (it.key == Key.Enter || it.key == Key.NumPadEnter).also { enter -> if (enter && it.type == KeyEventType.KeyDown) add() }
                        },
                    )
                    if (style == QuickAddSuggestions.GREY && cursor == text.length) shown.firstOrNull { it.rest.isNotEmpty() }?.let { s ->
                        GreyRest(s, lineStyle, Modifier.matchParentSize(), { layout?.invoke()?.takeIf { it.layoutInput.text.text == text } }) { choose(s) }
                    }
                }
            }
            // The list lies over the buttons, and its room is always there, so that nothing jumps while typing.
            Box(if (style == QuickAddSuggestions.LIST) Modifier.heightIn(min = SuggestionListHeight) else Modifier) {
                Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        fun label(d: LocalDate, t: LocalTime?, r: Repeats.Rule?): String {
                            val minute = t?.let { it.hour * 60 + it.minute }
                            return if (r != null) DueText.repeat(r, d.toEpochDay(), minute, today, use24h, words)
                            else DueText.label(d.toEpochDay(), minute, today, use24h, words, full = true)
                        }
                        val offer = parsed.offer
                        when {
                            parsed.date != null -> Chip(label(parsed.date, parsed.time, parsed.repeat), R.drawable.ic_calendar, on = true) { dialog = "date" }
                            offer != null -> {
                                val name = label(offer.date, offer.time, offer.repeat)
                                Chip(stringResource(R.string.quick_add_offer, name), R.drawable.ic_calendar, offered = true, description = stringResource(R.string.quick_add_offer_label, name)) { setLine(offer.line) }
                            }
                            heldDay != null -> {
                                val rule = heldTask?.rrule?.let { Repeats.parse(it, heldTime == null, zone) }
                                Chip(label(heldDay, heldTime, rule), R.drawable.ic_calendar, on = true) { dialog = "date" }
                            }
                            whole.date != null -> Chip(label(whole.date, null, null), R.drawable.ic_calendar, on = true) { dialog = "date" }
                            else -> Chip(stringResource(R.string.quick_add_date), R.drawable.ic_calendar) { dialog = "date" }
                        }
                        Box {
                            // A date in full words needs the room: then only the flag, so that the list stays in view.
                            val flagOnly = prio == 0 && (whole.date != null || offer != null || heldDay != null)
                            val name = stringResource(R.string.quick_add_priority)
                            Chip(
                                if (flagOnly) null else if (prio == 0) name else priorityName(prio),
                                R.drawable.ic_flag, on = prio != 0, description = if (flagOnly) name else null,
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
                                    onClick = { listId = l.id; dialog = null },
                                )
                            }
                        }
                        heldTask?.categories?.takeIf { it.isNotEmpty() }?.let { tags ->
                            Chip(tags.joinToString(" ") { "#$it" }, R.drawable.ic_tag, on = true) { openPage() }
                        }
                    }
                    val ready = parsed.title.isNotBlank() && list != null
                    // Blue while the page has set something that doesn't show here.
                    val more = held?.let(Drafts::hasMore) == true
                    val set = stringResource(R.string.quick_add_more_set)
                    IconButton(onClick = { openPage() }, enabled = list != null, modifier = if (more) Modifier.semantics { stateDescription = set } else Modifier) {
                        Box(Modifier.size(36.dp).background(if (more) c.primaryContainer else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.quick_add_more), tint = if (more) c.primary else c.onSurfaceVariant)
                        }
                    }
                    IconButton(
                        onClick = { add() },
                        enabled = ready,
                        modifier = Modifier.size(44.dp).clip(CircleShape).background(if (ready) c.primary else c.surfaceContainerHigh),
                    ) { Icon(painterResource(R.drawable.ic_arrow_up), stringResource(R.string.quick_add_add), tint = if (ready) c.onPrimary else c.onSurfaceVariant) }
                }
                if (style == QuickAddSuggestions.LIST && shown.isNotEmpty())
                    SuggestionList(shown, Modifier.padding(start = 12.dp, end = 104.dp, top = 4.dp).fillMaxWidth(), ::choose)
            }
            // As high with suggestions as without, so that nothing jumps while typing.
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().heightIn(min = if (style == QuickAddSuggestions.ROW) 48.dp else 24.dp), contentAlignment = Alignment.CenterStart) {
                if (style == QuickAddSuggestions.ROW && shown.isNotEmpty()) SuggestionRow(shown, ::choose)
                else if (text.isEmpty()) Text(stringResource(R.string.quick_add_help), fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                if (style != QuickAddSuggestions.GREY) SuggestionsSpoken(shown.isNotEmpty())
            }
        }
    }
    when (dialog) {
        "date" -> DateDialog(
            start = (whole.date ?: heldDay)?.toEpochDay(),
            onDismiss = { dialog = null },
            onClear = { day = null; if (heldDay != null) changeHeld(null); setLine(QuickAddParser.withoutDate(text, datePlace())); dialog = null },
            onPick = { d -> pickedDay = d; dialog = "time" },
        )
        "time" -> TimeDialog(
            start = (if (parsed.date != null) parsed.time else heldTime)?.let { it.hour * 60 + it.minute },
            use24h = use24h,
            onAllDay = { picked(pickedDay ?: today.toEpochDay(), null) },
            onPick = { m -> picked(pickedDay ?: today.toEpochDay(), m) },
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

/** The parts quick add recognised, marked in the text (read from the very text that is drawn). */
private class Marks(private val tags: List<String>, private val style: SpanStyle) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        for (p in QuickAddParser.parse(asCharSequence().toString(), LocalDateTime.now(), tags).parts) addStyle(style, p.start, p.end)
    }
}

/** A title is one line; it only wraps on the screen. */
private val NoLineBreaks = InputTransformation {
    for (i in length - 1 downTo 0) if (charAt(i) == '\n' || charAt(i) == '\r') replace(i, i + 1, " ")
}

@Composable
private fun Chip(
    label: String?, icon: Int? = null, on: Boolean = false, dot: Color? = null,
    /** Dashed: proposed, not set. */
    offered: Boolean = false,
    description: String? = null,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val blue = on || offered
    Row(
        Modifier.minimumInteractiveComponentSize().heightIn(min = 36.dp).clip(shape)
            .then(if (on) Modifier.background(c.primaryContainer) else if (offered) Modifier.dashedBorder(c.primary) else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(18.dp), tint = if (blue) c.primary else c.onSurface)
        if (dot != null) Box(Modifier.size(8.dp).background(dot, CircleShape))
        if (label != null) Text(label, fontSize = 14.sp, fontWeight = if (blue) FontWeight.Bold else FontWeight.Medium, color = if (blue) c.primary else c.onSurface, maxLines = 1)
    }
}

private fun Modifier.dashedBorder(color: Color) = drawBehind {
    val w = 1.5.dp.toPx()
    drawRoundRect(
        color, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(12.dp.toPx()),
        Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
    )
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
