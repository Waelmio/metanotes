package app.metanotes.ui.tasks

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.ui.home.keepsSideSwipes
import com.kizitonwose.calendar.compose.HorizontalCalendar
import com.kizitonwose.calendar.compose.WeekCalendar
import com.kizitonwose.calendar.compose.rememberCalendarState
import com.kizitonwose.calendar.compose.weekcalendar.rememberWeekCalendarState
import com.kizitonwose.calendar.core.DayPosition
import com.kizitonwose.calendar.core.daysOfWeek
import com.kizitonwose.calendar.core.firstDayOfWeekFromLocale
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * What the calendar shows, which is not what is picked: the strip's first day ([strip]), and whether it is opened into
 * the [month]. [homes] goes up when it is sent back to today.
 */
internal data class CalendarPlace(val strip: LocalDate, val month: Boolean = false, val homes: Int = 0) {
    fun home(today: LocalDate) = copy(strip = today, homes = homes + 1)

    companion object {
        val Saver: Saver<CalendarPlace, Any> = listSaver(
            save = { listOf(it.strip.toEpochDay(), if (it.month) 1L else 0L) },
            restore = { CalendarPlace(LocalDate.ofEpochDay(it[0]), it[1] == 1L) },
        )
    }
}

/** How far the calendar goes back and on. */
private const val YEARS = 20L

/** The room beside the calendar; the band of picked days goes on through it when the range does. */
private val SIDE = 12.dp

/**
 * The strip of seven days, or the month it opens into. Tapping picks days; the arrows and swipes only look at other
 * weeks or months.
 */
@Composable
internal fun DayCalendar(
    view: DateView, range: DayRange, today: LocalDate, counts: Map<LocalDate, DayCount>,
    place: CalendarPlace, onPlace: (CalendarPlace) -> Unit, onView: (DateView) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val onWeek = {
        onPlace(place.home(today))
        onView(view.copy(picked = null))
    }
    val onDay = { d: LocalDate -> onView(view.tapDay(d, today)) }
    Column {
        AnimatedContent(
            place.month,
            transitionSpec = { fadeIn() togetherWith fadeOut() using SizeTransform(clip = true) },
            label = "week or month",
        ) { month ->
            // At midnight the strip starts with the new day.
            key(today) {
                if (month) MonthView(range, today, counts, place, if (view.picked == null) null else onWeek, onDay)
                else WeekStrip(view.picked == null, range, today, counts, place, onPlace, onWeek, onDay)
            }
        }
        Row(Modifier.padding(start = SIDE, end = 4.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val hint = when {
                view.picked == null -> stringResource(R.string.pick_days_hint)
                range.single -> stringResource(R.string.pick_second_day_hint)
                else -> stringResource(R.string.picked_days_hint, range.days)
            }
            Text(hint, fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.weight(1f))
            val label = stringResource(if (place.month) R.string.show_week else R.string.show_month)
            Row(
                Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) {
                        if (!place.month) onPlace(place.copy(month = true))
                        else {
                            // The strip comes back where it was, or where the picked days are.
                            val seen = range.from <= place.strip.plusDays(6) && range.to >= place.strip
                            onPlace(place.copy(month = false, strip = if (seen) place.strip else DayRange.stripOf(range.from, today)))
                        }
                    }
                    .clearAndSetSemantics { contentDescription = label }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(stringResource(if (place.month) R.string.calendar_week else R.string.calendar_month), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.primary, maxLines = 1)
                Icon(painterResource(if (place.month) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null, Modifier.size(17.dp), tint = c.primary)
            }
        }
    }
}

/** The month's name, "This week" to go back ([onWeek]; null: nothing to go back from), and the two arrows. */
@Composable
private fun CalendarHeader(title: String, onWeek: (() -> Unit)?, before: Int, next: Int, onStep: (Long) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Large text: the name gets smaller rather than breaking in two.
        Text(
            title, fontWeight = FontWeight.Bold, color = c.onSurface, maxLines = 1, softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 15.5.sp, stepSize = 0.5.sp),
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onWeek != null) Box(
            Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onWeek).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.this_week), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.primary, maxLines = 1) }
        IconButton(onClick = { onStep(-1) }, Modifier.size(44.dp)) { Icon(painterResource(R.drawable.ic_chevron_left), stringResource(before), Modifier.size(21.dp)) }
        IconButton(onClick = { onStep(1) }, Modifier.size(44.dp)) { Icon(painterResource(R.drawable.ic_chevron_right), stringResource(next), Modifier.size(21.dp)) }
    }
}

// ---- The strip ----

@Composable
private fun WeekStrip(
    thisWeek: Boolean, range: DayRange, today: LocalDate, counts: Map<LocalDate, DayCount>,
    place: CalendarPlace, onPlace: (CalendarPlace) -> Unit, onWeek: () -> Unit, onDay: (LocalDate) -> Unit,
) {
    val band = MaterialTheme.colorScheme.primaryContainer
    val start = remember { place.strip }
    val state = rememberWeekCalendarState(
        startDate = today.minusYears(YEARS), endDate = today.plusYears(YEARS), firstVisibleWeekDate = start, firstDayOfWeek = today.dayOfWeek,
    )
    val scope = rememberCoroutineScope()
    val first = state.firstVisibleWeek.days.first().date
    // Where an arrow is taking the strip, so that a quick second tap goes on from there.
    var aim by remember { mutableStateOf(start) }
    LaunchedEffect(first, state.isScrollInProgress) {
        if (!state.isScrollInProgress && first != place.strip) onPlace(place.copy(strip = first))
    }
    val homes = remember { place.homes }
    LaunchedEffect(place.homes) { if (place.homes != homes) state.animateScrollToWeek(today) }
    Column {
        Box(Modifier.padding(start = SIDE, end = 4.dp)) {
            CalendarHeader(DayNames.strip(first, today), if (thisWeek && first == today) null else onWeek, R.string.week_before, R.string.week_next) { step ->
                aim = (if (state.isScrollInProgress) aim else first).plusDays(7 * step)
                scope.launch { state.animateScrollToWeek(aim) }
            }
        }
        WeekCalendar(
            Modifier.keepsSideSwipes(state), state,
            dayContent = { day -> StripDay(day.date, today, range, counts[day.date]) { onDay(day.date) } },
            weekContainer = { week, container ->
                val a = week.days.first().date
                val z = week.days.last().date
                Box(
                    Modifier.fillParentMaxWidth().drawBehind {
                        // The range goes on in the week before or after.
                        val side = SIDE.toPx() + 1
                        if (a in range && a > range.from) drawRect(band, Offset.Zero, Size(side, size.height))
                        if (z in range && z < range.to) drawRect(band, Offset(size.width - side, 0f), Size(side, size.height))
                    }.padding(horizontal = SIDE),
                ) { container() }
            },
        )
    }
}

@Composable
private fun StripDay(d: LocalDate, today: LocalDate, range: DayRange, count: DayCount?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val end = d == range.from || d == range.to
    Column(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .drawBehind {
                val corner = 15.dp.toPx()
                band(d, range, c.primaryContainer, 0f, size.height, inset = corner)
                if (end) drawRoundRect(c.primary, cornerRadius = CornerRadius(corner))
                if (d == today) ring(if (end) c.onPrimary else c.primary, if (end) 2.5.dp.toPx() else 0f, Offset.Zero, size, corner)
            }
            .dayClick(d, today, d in range, count, onClick)
            .padding(top = 6.dp, bottom = 5.dp, start = 1.dp, end = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        // Large text: the name gets smaller rather than losing letters.
        Text(
            DayNames.short(d), fontWeight = FontWeight.SemiBold, color = if (end) c.onPrimary else c.onSurfaceVariant, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
        )
        Text("${d.dayOfMonth}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (end) c.onPrimary else c.onSurface, maxLines = 1)
        Row(Modifier.padding(top = 3.dp).height(6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (count != null) repeat(minOf(count.all, 3)) { i -> Dot(if (end) c.onPrimary else if (i < count.late) c.error else c.primary) }
        }
    }
}

// ---- The month ----

@Composable
private fun MonthView(range: DayRange, today: LocalDate, counts: Map<LocalDate, DayCount>, place: CalendarPlace, onWeek: (() -> Unit)?, onDay: (LocalDate) -> Unit) {
    val c = MaterialTheme.colorScheme
    val now = remember { YearMonth.from(today) }
    val start = remember { YearMonth.from(place.strip) }
    val firstDay = remember { firstDayOfWeekFromLocale() }
    val state = rememberCalendarState(
        startMonth = now.minusYears(YEARS), endMonth = now.plusYears(YEARS), firstVisibleMonth = start, firstDayOfWeek = firstDay,
    )
    val scope = rememberCoroutineScope()
    val first = state.firstVisibleMonth.yearMonth
    var aim by remember { mutableStateOf(start) }
    val homes = remember { place.homes }
    LaunchedEffect(place.homes) { if (place.homes != homes) state.animateScrollToMonth(now) }
    Column(
        Modifier.padding(start = SIDE, end = SIDE, top = 4.dp, bottom = 2.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.surfaceContainerLow).padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
    ) {
        CalendarHeader(DayNames.month(first.atDay(1)), onWeek, R.string.month_before, R.string.month_next) { step ->
            aim = (if (state.isScrollInProgress) aim else first).plusMonths(step)
            scope.launch { state.animateScrollToMonth(aim) }
        }
        // Each day says its own name to screen readers.
        Row(Modifier.fillMaxWidth().semantics { hideFromAccessibility() }) {
            for (d in daysOfWeek(firstDay)) Text(
                d.getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault()), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(1f),
            )
        }
        HorizontalCalendar(
            Modifier.keepsSideSwipes(state).animateContentSize(), state,
            dayContent = { day -> MonthDay(day.date, day.position != DayPosition.MonthDate, today, range, counts[day.date]) { onDay(day.date) } },
        )
    }
}

/** [out]: a day of the month before or after, at the edges. */
@Composable
private fun MonthDay(d: LocalDate, out: Boolean, today: LocalDate, range: DayRange, count: DayCount?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val end = d == range.from || d == range.to
    // The circle grows with the text, as far as seven of them fit beside each other.
    val round = (34 * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)).dp
    Box(
        Modifier.fillMaxWidth().height(round + 6.dp)
            .drawBehind {
                val w = round.toPx()
                val at = Offset((size.width - w) / 2, (size.height - w) / 2)
                band(d, range, c.primaryContainer, at.y, w, inset = size.width / 2)
                if (end) drawCircle(c.primary, w / 2)
                if (d == today) ring(if (end) c.onPrimary else c.primary, if (end) 2.5.dp.toPx() else 0f, at, Size(w, w), w / 2)
            }
            .dayClick(d, today, d in range, count, onClick),
        contentAlignment = Alignment.Center,
    ) {
        val color = when {
            end -> c.onPrimary
            d == today -> c.primary
            !out -> c.onSurface
            d in range -> c.onSurfaceVariant
            else -> c.onSurface.copy(alpha = 0.38f)
        }
        Text(
            "${d.dayOfMonth}", color = color, fontWeight = if (end || d == today) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 14.sp, stepSize = 0.5.sp), modifier = Modifier.padding(horizontal = 4.dp),
        )
        if (count != null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)) {
            Dot(if (end) c.onPrimary else (if (count.late > 0) c.error else c.primary).copy(alpha = if (out && d !in range) 0.38f else 1f))
        }
    }
}

// ---- Both ----

@Composable
private fun Dot(color: Color) = Box(Modifier.size(5.dp).background(color, CircleShape))

/** The band behind the days of a range; in the first and the last one it starts or ends [inset] from the cell's edge, under their round shape. */
private fun DrawScope.band(d: LocalDate, range: DayRange, color: Color, top: Float, height: Float, inset: Float) {
    if (range.single || d !in range) return
    val from = if (d == range.from) inset else 0f
    val to = if (d == range.to) size.width - inset else size.width
    drawRect(color, Offset(from, top), Size(to - from, height))
}

/** A thin line around today, [inset] from the edge of its shape. */
private fun DrawScope.ring(color: Color, inset: Float, at: Offset, around: Size, corner: Float) {
    val line = 1.5.dp.toPx()
    val i = inset + line / 2
    drawRoundRect(color, at + Offset(i, i), Size(around.width - 2 * i, around.height - 2 * i), CornerRadius(corner - i), Stroke(line))
}

/** A day to tap; screen readers hear its date, how many tasks it has, and whether it is picked. */
@Composable
private fun Modifier.dayClick(d: LocalDate, today: LocalDate, picked: Boolean, count: DayCount?, onClick: () -> Unit): Modifier {
    val n = count?.all ?: 0
    val spoken = DayNames.spoken(d, today, dueWords()) + ", " + if (n == 0) stringResource(R.string.no_tasks) else pluralStringResource(R.plurals.open_tasks, n, n)
    return clip(RoundedCornerShape(15.dp)).clickable(role = Role.Button, onClick = onClick).clearAndSetSemantics {
        contentDescription = spoken
        selected = picked
    }
}
