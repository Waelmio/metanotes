package app.metanotes.ui.tasks

import android.text.format.DateFormat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import app.metanotes.tasks.SubtaskTyping
import app.metanotes.R
import app.metanotes.data.PriorityLook
import app.metanotes.data.db.TaskListEntity
import app.metanotes.ui.theme.LocalExtraColors
import java.time.LocalDate

/** Colour of a list's dot: the server's colour, or grey. */
fun listColor(l: TaskListEntity?): Color = ListTint.parse(l?.color)?.let { Color(it) } ?: Color(0xFF7A7885)

/** The list's colour for a stripe: as [listColor], but always visible on [surface]. */
@Composable
fun listStripe(l: TaskListEntity?, surface: Color = MaterialTheme.colorScheme.background): Color {
    val own = ListTint.parse(l?.color) ?: MaterialTheme.colorScheme.outline.toArgb()
    return Color(ListTint.stripe(own, surface.toArgb()))
}

/** The list's colour mixed into the background, behind text: [light] of it in the light theme, [dark] in the dark one. */
@Composable
fun listTint(l: TaskListEntity?, light: Float, dark: Float): Color {
    val own = ListTint.parse(l?.color) ?: MaterialTheme.colorScheme.outline.toArgb()
    return Color(ListTint.mix(own, MaterialTheme.colorScheme.background.toArgb(), if (LocalExtraColors.current.dark) dark else light))
}

/** The list's name as the screens show it. */
@Composable
fun listName(l: TaskListEntity): String = l.keptFrom?.let { stringResource(R.string.kept_from, it) } ?: l.name

@Composable
fun dueWords() = DueWords(stringResource(R.string.today), stringResource(R.string.tomorrow), stringResource(R.string.yesterday))

/** What every task row on a screen needs to know besides its task. */
@Immutable
data class RowLook(val today: LocalDate, val now: Long, val use24h: Boolean, val words: DueWords, val priority: PriorityLook)

@Composable
fun rowLook(today: LocalDate, now: Long, priority: PriorityLook): RowLook =
    RowLook(today, now, DateFormat.is24HourFormat(LocalContext.current), dueWords(), priority)

/**
 * One task row: square box, name, and a line with what is set (priority, due, reminder…). With [list] (views that mix
 * lists) the line names the list, and the due shows only its time when the [dateGroup] already says the day.
 * [folded] and [onFold] belong to the subtasks' button; without [onFold] there is none.
 */
@Composable
fun TaskLine(
    item: TaskItem,
    list: TaskListEntity?,
    look: RowLook,
    writable: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    folded: Boolean = item.row.hideSubtasks,
    onFold: (() -> Unit)? = null,
    dateGroup: DateGroup? = null,
    /** Under "Completed": quieter. */
    faded: Boolean = false,
    /** Just ticked or opened again: it changes its look and nothing else, so nothing jumps. */
    turning: Boolean = false,
    /** For screen readers: what swiping and dragging do. */
    actions: List<CustomAccessibilityAction> = emptyList(),
    edge: RowEdge = RowEdge.NARROW,
) {
    val c = MaterialTheme.colorScheme
    val r = item.row
    val wasDone = r.done != turning
    val sub = item.depth > 0
    val band = TaskViews.band(r.priority)
    val late = DueText.late(r, look.today, look.now)
    val height = if (sub) 48.dp else taskRowHeight()
    val button = item.subsTotal > 0 && onFold != null && !wasDone
    Row(modifier.fillMaxWidth().heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
        DoneBox(r.done, late, writable, onToggle, size = if (sub) 20.dp else 22.dp, faded = faded || (sub && wasDone))
        Column(
            Modifier.weight(1f).heightIn(min = height).clickable(onClick = onOpen).semantics { customActions = actions }.padding(top = 10.dp, bottom = 10.dp, end = if (button) edge.between else edge.text),
            verticalArrangement = Arrangement.Center,
        ) {
            Row {
                if (look.priority == PriorityLook.FLAG && !wasDone && (band == TaskViews.Band.HIGH || band == TaskViews.Band.MEDIUM)) {
                    PriorityFlag(band, 19.dp, Modifier.padding(top = 2.dp, end = 6.dp))
                }
                StrikeText(
                    AnnotatedString(r.summary.ifBlank { stringResource(R.string.untitled) }),
                    done = r.done,
                    TextStyle(fontSize = if (sub) 15.sp else 16.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp),
                )
            }
            val dueText = r.dueDay?.let { d ->
                if (dateGroup == DateGroup.TODAY || dateGroup == DateGroup.TOMORROW || dateGroup == DateGroup.DAY) r.dueMinute?.let { DueText.time(it, look.use24h) }
                else DueText.label(d, r.dueMinute, look.today, look.use24h, look.words)
            }
            val tags = TaskViews.tagsOf(r)
            val small = 13.sp
            if (band != TaskViews.Band.NONE || list != null || dueText != null || r.hasAlarms || tags.isNotEmpty() || r.inConflict || r.repeats || item.doneParent != null) {
                // One line, so that every row is as high as the next: long tags are cut off.
                DetailLine {
                    if (band != TaskViews.Band.NONE) PriorityMark(band, look.priority, plain = wasDone)
                    if (dueText != null) {
                        val overdue = stringResource(R.string.overdue_spoken, dueText)
                        Text(
                            dueText, fontSize = small, maxLines = 1, fontWeight = if (late) FontWeight.Bold else FontWeight.Medium, color = if (late) c.error else c.onSurfaceVariant,
                            modifier = if (late) Modifier.semantics { contentDescription = overdue } else Modifier,
                        )
                    }
                    if (list != null) ListLabel(list)
                    item.doneParent?.let { p ->
                        Text(stringResource(R.string.from_done_task, p.ifBlank { stringResource(R.string.untitled) }), fontSize = small, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    }
                    if (r.hasAlarms && !wasDone) Icon(painterResource(R.drawable.ic_bell), stringResource(R.string.has_reminder), Modifier.size(15.dp), tint = c.onSurfaceVariant)
                    if (r.repeats) Icon(painterResource(R.drawable.ic_repeat), stringResource(R.string.repeats), Modifier.size(15.dp), tint = c.onSurfaceVariant)
                    if (r.inConflict) Icon(painterResource(R.drawable.ic_warning), stringResource(R.string.conflict_mark), Modifier.size(15.dp), tint = LocalExtraColors.current.attention)
                    if (tags.isNotEmpty()) Text(tags.joinToString(" ") { "#$it" }, fontSize = small, fontWeight = FontWeight.Medium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
        }
        if (button && onFold != null) SubtasksButton(item.subsDone, item.subsTotal, folded, c.surfaceContainerHigh, edge.button, onFold)
    }
}

/**
 * What stays free at a row's end: after its texts ([text]), or with the subtasks' button after that one ([button]) and
 * between the texts and it ([between], besides the 6 dp that belong to the button).
 */
enum class RowEdge(val text: Dp, val button: Dp, val between: Dp) {
    NARROW(8.dp, 10.dp, 8.dp),

    /** The main screen: as far from the card's edge as the tick box is at the start. */
    AS_THE_BOX(24.dp, 20.dp, 6.dp),
}

/** The height of a task's row, with or without a second line: a name, the line under it and the space around them. */
@Composable
private fun taskRowHeight(): Dp = with(LocalDensity.current) { 25.dp + (NAME_LINE + DETAIL_LINE).sp.toDp() }

private const val NAME_LINE = 21
private const val DETAIL_LINE = 18

/** What is set, on the line under the name. */
@Composable
private fun DetailLine(content: @Composable RowScope.() -> Unit) {
    CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(lineHeight = DETAIL_LINE.sp)) {
        Row(
            Modifier.padding(top = 3.dp).heightIn(min = with(LocalDensity.current) { DETAIL_LINE.sp.toDp() + 2.dp }),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, content = content,
        )
    }
}

/** "1/3" with an arrow: opens and closes a task's subtasks. */
@Composable
private fun SubtasksButton(done: Int, total: Int, folded: Boolean, back: Color, end: Dp, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val label = stringResource(R.string.show_hide_subtasks)
    val count = stringResource(R.string.subtasks_done_spoken, done, total)
    val state = stringResource(if (folded) R.string.folded else R.string.unfolded)
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = label, onClick = onClick).padding(start = 6.dp, end = end)
            .semantics { contentDescription = count; stateDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.background(back, RoundedCornerShape(14.dp)).padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(R.string.subtasks_count, done, total), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            FoldArrow(folded, 18.dp, c.onSurface)
        }
    }
}

/** An arrow down, turned to the side while what it opens is closed. */
@Composable
fun FoldArrow(folded: Boolean, size: Dp, tint: Color) {
    val turn by animateFloatAsState(if (folded) -90f else 0f, tween(220), label = "fold")
    Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(size).rotate(turn), tint = tint)
}

/** The list's name on a label in its colour, for views that mix lists. */
@Composable
fun ListLabel(list: TaskListEntity) {
    Row(
        Modifier.widthIn(max = 150.dp).background(listTint(list, 0.18f, 0.36f), RoundedCornerShape(6.dp)).padding(start = 7.dp, end = 8.dp, top = 1.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(8.dp).background(listStripe(list, listTint(list, 0.18f, 0.36f)), CircleShape))
        Text(listName(list), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- Priority ----

@Composable
fun bandName(b: TaskViews.Band): String = stringResource(
    when (b) {
        TaskViews.Band.HIGH -> R.string.priority_high
        TaskViews.Band.MEDIUM -> R.string.priority_medium
        TaskViews.Band.LOW -> R.string.priority_low
        TaskViews.Band.NONE -> R.string.priority_none
    },
)

/** A filled flag in the priority's colour, with a darker edge so yellow shows on white too; for Low only the outline. */
@Composable
fun PriorityFlag(band: TaskViews.Band, size: Dp, modifier: Modifier = Modifier) {
    val x = LocalExtraColors.current
    val c = MaterialTheme.colorScheme
    Box(modifier) {
        val fill = when (band) { TaskViews.Band.HIGH -> x.high; TaskViews.Band.MEDIUM -> x.medium; else -> null }
        if (fill != null) Icon(painterResource(R.drawable.ic_flag_filled), null, Modifier.size(size), tint = fill)
        Icon(painterResource(R.drawable.ic_flag), null, Modifier.size(size), tint = when (band) { TaskViews.Band.HIGH -> x.high; TaskViews.Band.MEDIUM -> x.mediumEdge; else -> c.onSurfaceVariant })
    }
}

/** A task's priority on the row's second line, in the look chosen in Settings. [plain]: grey, for done tasks. */
@Composable
fun PriorityMark(band: TaskViews.Band, look: PriorityLook, plain: Boolean = false) {
    if (band == TaskViews.Band.NONE) return
    val c = MaterialTheme.colorScheme
    val x = LocalExtraColors.current
    val name = bandName(band)
    val spoken = stringResource(R.string.priority_spoken, name)
    val quiet = plain || band == TaskViews.Band.LOW
    val shape = RoundedCornerShape(6.dp)
    val say = Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }

    @Composable
    fun word(color: Color, weight: FontWeight = FontWeight.Bold) = Text(name, fontSize = 13.sp, fontWeight = weight, color = color)

    @Composable
    fun flag(filled: Boolean, color: Color) =
        Icon(painterResource(if (filled) R.drawable.ic_flag_filled else R.drawable.ic_flag), null, Modifier.size(13.dp), tint = color)

    @Composable
    fun line(modifier: Modifier, gap: Dp, content: @Composable () -> Unit) =
        Row(say.then(modifier), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) { content() }

    when {
        look == PriorityLook.SQUARE -> line(Modifier, 6.dp) {
            val back = if (quiet) c.surfaceContainerHigh else if (band == TaskViews.Band.HIGH) x.high else x.medium
            Box(Modifier.size(20.dp).background(back, shape), contentAlignment = Alignment.Center) {
                flag(filled = !quiet, if (quiet) c.onSurfaceVariant else x.onPriority)
            }
            word(if (quiet) c.onSurfaceVariant else c.onSurface, if (quiet) FontWeight.SemiBold else FontWeight.Bold)
        }
        quiet -> line(Modifier, 4.dp) {
            flag(filled = false, c.onSurfaceVariant)
            word(c.onSurfaceVariant, FontWeight.SemiBold)
        }
        // The flag itself stands before the name.
        look == PriorityLook.FLAG -> line(Modifier, 0.dp) { word(c.onSurface) }
        band == TaskViews.Band.HIGH -> line(Modifier.background(x.highLabel, shape).padding(start = 6.dp, end = 8.dp, top = 1.dp, bottom = 1.dp), 4.dp) {
            flag(filled = true, x.onPriority)
            word(x.onPriority)
        }
        else -> line(Modifier.border(1.5.dp, x.mediumEdge, shape).padding(start = 6.dp, end = 8.dp, top = 1.dp, bottom = 1.dp), 4.dp) {
            PriorityFlag(band, 13.dp)
            word(c.onSurface)
        }
    }
}

// ---- The box and the name ----

/**
 * The square tick box: red while the task is late, filled with a tick when done (grey when [faded], under
 * "Completed"), dashed where nothing can be changed. Ticking fills it in 200 ms (at once with animations off).
 */
@Composable
fun DoneBox(isDone: Boolean, late: Boolean, enabled: Boolean, onToggle: () -> Unit, size: Dp = 22.dp, faded: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val label = stringResource(if (isDone) R.string.mark_not_done else R.string.mark_done)
    val state = stringResource(if (isDone) R.string.state_done else R.string.state_open)
    val on by animateFloatAsState(if (isDone) 1f else 0f, tween(200), label = "tick")
    val full = if (faded || !enabled) c.outline else c.primary
    val check = if (faded || !enabled) c.surface else c.onPrimary
    val edge = if (late) c.error else if (enabled) c.onSurfaceVariant else c.outline
    Box(
        Modifier.size(48.dp).clickable(enabled = enabled, role = Role.Checkbox, onClickLabel = label, onClick = onToggle).semantics { contentDescription = state },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val line = 2.dp.toPx()
            val round = CornerRadius(w * 0.27f)
            if (on < 1f) {
                if (late) drawRoundRect(edge.copy(alpha = 0.12f), cornerRadius = round)
                drawRoundRect(
                    edge, Offset(line / 2, line / 2), Size(w - line, w - line), CornerRadius(w * 0.27f - line / 2),
                    style = Stroke(line, pathEffect = if (enabled) null else PathEffect.dashPathEffect(floatArrayOf(w * 0.16f, w * 0.13f))),
                )
            }
            if (on > 0f) {
                drawRoundRect(full, cornerRadius = round, alpha = on)
                val tick = Path().apply { moveTo(w * 0.27f, w * 0.52f); lineTo(w * 0.43f, w * 0.67f); lineTo(w * 0.74f, w * 0.34f) }
                val part = Path()
                PathMeasure().apply { setPath(tick, false) }.run { getSegment(0f, length * on, part, true) }
                drawPath(part, check, style = Stroke(w * 0.115f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** A name that is crossed out when [done], the line drawn from its start to its end. */
@Composable
fun StrikeText(text: AnnotatedString, done: Boolean, style: TextStyle, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    val c = MaterialTheme.colorScheme
    val color by animateColorAsState(if (done) c.onSurfaceVariant else c.onSurface, tween(250), label = "name")
    val strike by animateFloatAsState(if (done) 1f else 0f, tween(280, delayMillis = if (done) 100 else 0), label = "strike")
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis, onTextLayout = { layout = it },
        modifier = modifier.drawWithContent {
            drawContent()
            val l = layout ?: return@drawWithContent
            if (strike <= 0f) return@drawWithContent
            var left = (0 until l.lineCount).sumOf { (l.getLineRight(it) - l.getLineLeft(it)).toDouble() }.toFloat() * strike
            for (i in 0 until l.lineCount) {
                val from = l.getLineLeft(i)
                val length = minOf(left, l.getLineRight(i) - from)
                if (length <= 0f) break
                val y = (l.getLineTop(i) + l.getLineBottom(i)) / 2 + 1.dp.toPx()
                drawLine(color, Offset(from, y), Offset(from + length, y), 1.5.dp.toPx())
                left -= length
            }
        },
    )
}

// ---- Pieces shared by the main screen and the task page ----

// The tree of subtasks: a task's short strip goes on down beside its subtasks as a thin line in the list's colour.
// Every x is measured from the row's start edge.
private val STRIP_START = 8.dp
private val STRIP_WIDTH = 5.dp
private val STRIP_INSET = 7.dp
private val TREE_LINE = 2.dp

/** Where the middle of the strip, and of the thin line under it, runs. */
private val STRIP_MIDDLE = STRIP_START + STRIP_WIDTH / 2

/** Between a tick box and the line that goes down from under it. */
private val STEM_GAP = 6.dp

/** How the subtasks hang under their task. [firstBox]: where the box of a subtask of the first level starts. */
enum class TreeLook(private val firstBox: Dp, private val firstLine: Dp, val width: Dp, val round: Dp) {
    /** The pages by date: the branches start from the thin line itself, all in the list's colour. */
    FROM_STRIP(34.dp, STRIP_MIDDLE, TREE_LINE, 8.dp),

    /** The main screen: grey branches from under the task's box, and the thin line on its own at the far start. */
    FROM_BOX(58.dp, 34.dp, 1.5.dp, 9.dp);

    /** Where the box of a subtask at [level] (1 to 3) starts. */
    fun box(level: Int): Dp = firstBox + 28.dp * (level - 1)

    /** Where the line that the subtasks of a row at [level] hang on runs: the task's, or the middle of a subtask's box. */
    fun line(level: Int): Dp = if (level == 0) firstLine else box(level) + 10.dp

    /** How far a subtask's row starts in: its box sits 14 dp into its touch area. */
    fun indent(level: Int): Dp = box(level) - 14.dp
}

/**
 * A task's own short strip in its list's colour ([faded] under "Completed"), and when [opens] the thin line that goes
 * on from it to the subtasks below. It moves with the row when swiped.
 */
fun Modifier.taskStrip(color: Color, faded: Boolean = false, opens: Boolean = false): Modifier = this
    .drawWithContent {
        drawContent()
        val c = color.copy(alpha = if (faded) 0.45f else 1f)
        val w = STRIP_WIDTH.toPx()
        val inset = STRIP_INSET.toPx()
        val x = edge(STRIP_START.toPx(), w)
        drawRoundRect(c, Offset(x, inset), Size(w, size.height - 2 * inset), CornerRadius(3.dp.toPx()))
        if (opens) {
            val line = TREE_LINE.toPx()
            drawRect(c, Offset(x + (w - line) / 2, size.height - inset - w), Size(line, inset + w))
        }
    }
    .padding(start = 10.dp)

/**
 * [TreeLook.FROM_BOX]: the short line from under a row's tick box, [box] high, down to the branches of the subtasks
 * below. On the row itself, so it moves with it when swiped.
 */
fun Modifier.boxStem(box: Dp, color: Color): Modifier = drawWithContent {
    drawContent()
    val line = TreeLook.FROM_BOX.width.toPx()
    val top = size.height / 2 + box.toPx() / 2 + STEM_GAP.toPx()
    if (top < size.height) drawRect(color, Offset(edge(24.dp.toPx() - line / 2, line), top), Size(line, size.height - top))
}

/**
 * The tree beside [slot], a subtask's row or the line that adds one: the lines that go on past it and its own branch,
 * in [branches], and with [TreeLook.FROM_BOX] the thin line in the list's colour, [strip], at the far start. It stays
 * in place when the row is swiped.
 */
fun Modifier.subtaskTree(slot: TaskSlot, look: TreeLook, strip: Color, branches: Color): Modifier = drawWithContent {
    drawContent()
    val line = look.width.toPx()
    val h = size.height
    val level = slot.level
    if (look == TreeLook.FROM_BOX) {
        val thin = TREE_LINE.toPx()
        drawRect(strip, Offset(edge(STRIP_MIDDLE.toPx() - thin / 2, thin), 0f), Size(thin, if (slot.ends) h - 14.dp.toPx() else h))
    }
    for (k in 0 until level) {
        if (slot.rail(k)) drawRect(branches, Offset(edge(look.line(k).toPx() - line / 2, line), 0f), Size(line, h))
    }
    val from = look.line(level - 1).toPx()
    val to = look.box(level).toPx() - 5.dp.toPx()
    val r = look.round.toPx().coerceAtMost(h / 2)
    val mid = h / 2
    fun x(v: Float) = if (layoutDirection == LayoutDirection.Ltr) v else size.width - v
    val branch = Path().apply {
        moveTo(x(from), 0f)
        lineTo(x(from), mid - r)
        quadraticTo(x(from), mid, x(from + r), mid)
        lineTo(x(to), mid)
    }
    drawPath(branch, branches, style = Stroke(line, cap = if (slot.last) StrokeCap.Round else StrokeCap.Butt))
}

/** [start] from the start edge, for a shape [width] wide, in either reading direction. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.edge(start: Float, width: Float): Float =
    if (layoutDirection == LayoutDirection.Ltr) start else size.width - start - width

/** A piece of a card; while it is dragged it lies above the others. */
fun Modifier.liftedCard(lifted: Boolean, shape: Shape): Modifier = (if (lifted) shadow(8.dp, shape) else this).clip(shape)

/** How much is done, as a line. */
@Composable
fun ProgressLine(done: Int, all: Int, height: Dp, modifier: Modifier = Modifier, track: Color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    val part by animateFloatAsState(if (all == 0) 0f else done.toFloat() / all, tween(300), label = "progress")
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(height)) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        if (part > 0f) drawRoundRect(color, size = Size((size.width * part).coerceAtLeast(size.height), size.height), cornerRadius = round)
    }
}

/**
 * "Add a subtask": a tap makes it a line to type in. The subtask is there from the first letter ([typer] makes it,
 * renames it and drops it again when the line is emptied), and a new "Add a subtask" line shows under it. Enter, or
 * a tap on that new line, leaves the subtask in the list and empties this line for the next one. Enter on an empty
 * line, or leaving the line, ends it.
 */
@Composable
fun AddSubtask(typing: Boolean, typer: SubtaskTyping<*>?, onStart: () -> Unit, onStop: () -> Unit, end: Dp = 12.dp) {
    val c = MaterialTheme.colorScheme
    if (!typing || typer == null) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onStart).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp), tint = c.primary)
            Text(stringResource(R.string.add_subtask), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.primary)
        }
        return
    }
    val text by typer.text.collectAsStateWithLifecycle()
    val round by typer.round.collectAsStateWithLifecycle()
    var wasIn by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(round) {
        focus.requestFocus()
        if (round > 0) keyboard?.show()
    }
    // The keyboard comes up after the line took the focus: once it is up, the line is moved into view, with room for
    // the "Add a subtask" line that comes under it.
    val bring = remember { BringIntoViewRequester() }
    var lineSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val keyboardHeight = WindowInsets.ime.getBottom(density)
    LaunchedEffect(keyboardHeight) {
        if (keyboardHeight == 0) return@LaunchedEffect
        delay(80) // each step of the keyboard's slide starts this again: only the last one gets here
        val below = with(density) { 64.dp.toPx() }
        bring.bringIntoView(Rect(0f, 0f, lineSize.width.toFloat(), lineSize.height + below))
    }
    val hint = stringResource(R.string.subtask_title_hint)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).bringIntoViewRequester(bring).onSizeChanged { lineSize = it }.padding(start = 14.dp, end = end), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp).border(2.dp, c.onSurfaceVariant, RoundedCornerShape(6.dp)))
        Box(Modifier.weight(1f).padding(start = 14.dp)) {
            if (text.isEmpty()) Text(hint, fontSize = 15.sp, color = c.onSurfaceVariant)
            BasicTextField(
                value = text,
                onValueChange = typer::type,
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = c.onSurface),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isBlank()) onStop() else typer.next() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint }.focusRequester(focus).onFocusChanged {
                    if (it.isFocused) {
                        wasIn = true
                    } else if (wasIn) {
                        wasIn = false
                        typer.finish()
                        onStop()
                    }
                },
            )
        }
    }
}
