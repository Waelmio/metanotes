package app.metanotes.ui.tasks

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.R
import app.metanotes.backend.ical.Repeats
import app.metanotes.backend.ical.VTodo
import app.metanotes.ui.settings.Segmented
import app.metanotes.ui.theme.LocalExtraColors
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

private val FREQS = listOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")

/**
 * The repeat sheet: how often, on which weekdays, and until when. Only rules ticking can move on ([Repeats]); one
 * from another app that is more than that is shown as too complex, and replaced only when a choice is saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepeatSheet(v: VTodo, onSave: (Repeats.Rule?) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val use24h = DateFormat.is24HourFormat(LocalContext.current)
    val words = dueWords()
    val date = v.due ?: v.start
    val day = date?.dayHere(zone)
    val old = v.rrule?.let { Repeats.parse(it, date?.allDay ?: true, zone) }
    val complex = v.rrule != null && old == null
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // "" = nothing chosen yet (a complex rule), "NONE" = does not repeat.
    var freq by rememberSaveable { mutableStateOf(old?.freq ?: if (complex) "" else "NONE") }
    var interval by rememberSaveable { mutableIntStateOf(old?.interval ?: 1) }
    // Weekdays as bits, Monday first.
    var days by rememberSaveable {
        mutableIntStateOf((old?.days?.ifEmpty { null } ?: listOf((day ?: today).dayOfWeek)).sumOf { 1 shl (it.value - 1) })
    }
    var end by rememberSaveable { mutableIntStateOf(if (old?.count != null) 2 else if (old?.until != null) 1 else 0) }
    var until by rememberSaveable { mutableLongStateOf((old?.until ?: (day ?: today).plusMonths(3)).toEpochDay()) }
    var count by rememberSaveable { mutableIntStateOf(old?.count ?: 10) }
    var pickUntil by rememberSaveable { mutableStateOf(false) }

    val chosen = DayOfWeek.entries.filter { days and (1 shl (it.value - 1)) != 0 }
    val sameDay = old != null && freq == old.freq && day != null && Repeats.fits(old, day)
    val draft = if (freq !in FREQS) null else Repeats.Rule(
        freq = freq,
        interval = interval,
        count = if (end == 2) count else null,
        days = if (freq == "WEEKLY") chosen else emptyList(),
        // The rule's own day ("on the last day") stays while the kind stays and the date is still that day.
        monthDay = old?.monthDay.takeIf { sameDay },
        month = old?.month.takeIf { sameDay },
        weekStart = old?.weekStart ?: DayOfWeek.MONDAY,
    )
    val first = draft?.let { Repeats.firstDay(it, day, today) }
    // Not before the task's own date.
    val untilDay = LocalDate.ofEpochDay(until).let { u -> if (first != null && u < first) first else u }
    val rule = draft?.copy(until = if (end == 1) untilDay else null)
    fun dayText(d: LocalDate) = DueText.label(d.toEpochDay(), null, today, use24h, words)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = c.background) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.field_repeat), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp))
                if (complex) Text(
                    stringResource(R.string.repeat_replaces),
                    fontSize = 14.sp, lineHeight = 20.sp,
                    modifier = Modifier.padding(bottom = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(LocalExtraColors.current.attentionSoft).padding(horizontal = 14.dp, vertical = 12.dp),
                )
                Kind(stringResource(R.string.does_not_repeat), freq == "NONE") { freq = "NONE" }
                Kind(stringResource(R.string.repeat_daily), freq == "DAILY") { freq = "DAILY" }
                Kind(stringResource(R.string.repeat_weekly), freq == "WEEKLY") { freq = "WEEKLY" }
                Kind(stringResource(R.string.repeat_monthly), freq == "MONTHLY") { freq = "MONTHLY" }
                Kind(stringResource(R.string.repeat_yearly), freq == "YEARLY") { freq = "YEARLY" }

                if (rule != null && first != null) {
                    val unit = pluralStringResource(
                        when (freq) {
                            "DAILY" -> R.plurals.repeat_unit_days
                            "WEEKLY" -> R.plurals.repeat_unit_weeks
                            "MONTHLY" -> R.plurals.repeat_unit_months
                            else -> R.plurals.repeat_unit_years
                        },
                        interval,
                    )
                    Line(stringResource(R.string.repeat_every)) {
                        Stepper(interval, 1..99, stringResource(R.string.repeat_interval_less), stringResource(R.string.repeat_interval_more)) { interval = it }
                        Text(unit, fontSize = 15.sp, modifier = Modifier.padding(start = 10.dp))
                    }
                    if (freq == "WEEKLY") Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        for (d in DayOfWeek.entries) {
                            val on = d in chosen
                            val name = d.getDisplayName(TextStyle.FULL, Locale.getDefault())
                            Box(
                                Modifier.size(42.dp).clip(CircleShape)
                                    .then(if (on) Modifier.background(c.primary) else Modifier.border(1.dp, c.outline, CircleShape))
                                    // One day at least stays chosen.
                                    .toggleable(on, role = Role.Checkbox) { if (!on || chosen.size > 1) days = days xor (1 shl (d.value - 1)) }
                                    .semantics { contentDescription = name },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(d.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(2), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) c.onPrimary else c.onSurface)
                            }
                        }
                    }
                    Line(stringResource(R.string.repeat_ends)) {
                        Segmented(listOf(stringResource(R.string.repeat_never), stringResource(R.string.repeat_on_date), stringResource(R.string.repeat_after)), end) { end = it }
                    }
                    if (end == 1) Line(stringResource(R.string.repeat_until)) {
                        Text(
                            dayText(untilDay), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.primary,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.primaryContainer).clickable(role = Role.Button) { pickUntil = true }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                    if (end == 2) Line(stringResource(R.string.repeat_after)) {
                        Stepper(count, 1..999, stringResource(R.string.repeat_count_less), stringResource(R.string.repeat_count_more)) { count = it }
                        Text(pluralStringResource(R.plurals.repeat_times, count), fontSize = 15.sp, modifier = Modifier.padding(start = 10.dp))
                    }

                    val next = Repeats.after(rule, first, 4)
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (day == null) Text(stringResource(R.string.repeat_sets_due, dayText(first)), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                        else if (first != day) Text(
                            stringResource(if (v.due != null) R.string.repeat_moves_due else R.string.repeat_moves_start, dayText(day), dayText(first)),
                            fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (next.isEmpty()) stringResource(R.string.repeat_only, dayText(first))
                            else stringResource(R.string.repeat_then, (listOf(first) + next.take(3)).joinToString(" · ") { dayText(it) } + if (next.size > 3) " · …" else ""),
                            fontSize = 14.sp, lineHeight = 20.sp, color = c.onSurfaceVariant,
                        )
                    }
                }
            }
            Button(
                onClick = { onSave(rule) },
                enabled = freq.isNotEmpty(),
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp).fillMaxWidth().height(48.dp),
            ) { Text(stringResource(if (complex) R.string.repeat_replace else R.string.save), fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
    }
    if (pickUntil) DateDialog(
        start = untilDay.toEpochDay(),
        onDismiss = { pickUntil = false },
        onClear = { pickUntil = false },
        onPick = { until = it; pickUntil = false },
        clearText = R.string.cancel,
    )
}

@Composable
private fun Kind(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(12.dp)).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(text, fontSize = 16.sp, modifier = Modifier.padding(start = 14.dp))
    }
}

@Composable
private fun Line(label: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 56.dp).padding(end = 12.dp))
        content()
    }
}

@Composable
private fun Stepper(value: Int, range: IntRange, less: String, more: String, onChange: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    @Composable
    fun Press(sign: String, label: String, enabled: Boolean, to: Int) = Box(
        Modifier.size(44.dp).clickable(enabled = enabled, role = Role.Button) { onChange(to) }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(sign, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) c.primary else c.onSurfaceVariant.copy(alpha = 0.4f)) }
    Row(Modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(10.dp)), verticalAlignment = Alignment.CenterVertically) {
        Press("−", less, value > range.first, value - 1)
        Text("$value", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 32.dp))
        Press("+", more, value < range.last, value + 1)
    }
}
