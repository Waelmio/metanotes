package app.metanotes.ui.tasks

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.metanotes.R
import app.metanotes.backend.ical.AlarmTimes
import app.metanotes.backend.ical.Reminders
import app.metanotes.backend.ical.TaskTime
import app.metanotes.backend.ical.VTodo
import app.metanotes.tasks.TaskFields
import app.metanotes.ui.theme.LocalExtraColors
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The reminder sheet (mockup Reminder, choices 17 and 20): the task's reminders with ×, the ways to add one,
 * and the cards for notifications or exact alarms that are off.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReminderSheet(v: VTodo, allDayMinute: Int, vm: TaskDetailViewModel, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val use24h = DateFormat.is24HourFormat(context)
    val words = dueWords()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pick by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    // Notifications and exact alarms can be switched on the phone's pages and back: looked at again on return.
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose { }
    }
    val exact = remember(resumed) { vm.canRingExactly() }
    var notificationsOn by remember(resumed) { mutableStateOf(vm.notificationsOn()) }
    var fromCard by remember { mutableStateOf(false) }
    fun openNotificationSettings() =
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsOn = vm.notificationsOn()
        // Refused for good earlier: Android answers at once without asking; its page is the only way left.
        if (!notificationsOn && fromCard) openNotificationSettings()
        fromCard = false
    }

    fun added() {
        // Android 13+: the notification permission is asked when a reminder is set (choice 20).
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = c.background) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.field_reminders), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
            val due = v.due
            Text(
                if (due == null) stringResource(R.string.reminders_no_due)
                else stringResource(
                    R.string.reminders_due,
                    DueText.label(due.dayHere(zone).toEpochDay(), due.timeHere(zone)?.let { it.hour * 60 + it.minute }, today, use24h, words),
                ),
                fontSize = 14.sp, color = c.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 10.dp),
            )
            val alarms = v.alarms.filter { TaskFields.ringable(it, v) }
                .mapNotNull { a -> AlarmTimes.ringAt(a, v, zone, LocalTime.of(allDayMinute / 60, allDayMinute % 60))?.let { a to it } }
                .sortedBy { it.second }
            if (alarms.isNotEmpty()) {
                FlowRow(
                    Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((a, at) in alarms) {
                        Row(
                            Modifier.height(36.dp).clip(RoundedCornerShape(12.dp)).background(c.primaryContainer).padding(start = 12.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(ringLabel(at, zone, today, use24h, words), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.primary)
                            Icon(
                                painterResource(R.drawable.ic_close), stringResource(R.string.remove_reminder),
                                Modifier.size(32.dp).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { vm.removeReminder(a.index) }.padding(8.dp),
                                tint = c.primary,
                            )
                        }
                    }
                }
            }
            Text(stringResource(R.string.reminders_add), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 6.dp))
            if (due != null) {
                for (p in Reminders.Preset.entries) {
                    // Without a due time, "1 day before" already rings at the time for all-day tasks.
                    if (p == Reminders.Preset.DAY_BEFORE && due is TaskTime.Day) continue
                    Option(if (p < Reminders.Preset.DAY_BEFORE) R.drawable.ic_clock else R.drawable.ic_calendar, presetName(p, use24h)) { vm.addReminder(p); added() }
                }
            }
            Option(R.drawable.ic_calendar, stringResource(R.string.reminder_pick)) { pick = "day" }

            // Only once there is a reminder: the first one asks by itself (choice 20).
            if (!notificationsOn && alarms.isNotEmpty()) Card(
                stringResource(R.string.notifications_off_title), stringResource(R.string.notifications_off_text), stringResource(R.string.allow_notifications),
            ) {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    fromCard = true
                    ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else openNotificationSettings()
            } else if (!exact && Build.VERSION.SDK_INT >= 31) Card(
                stringResource(R.string.exact_off_title), stringResource(R.string.exact_off_text), stringResource(R.string.exact_allow),
            ) {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName)))
            }
        }
    }

    when (pick) {
        "day" -> DateDialog(
            start = v.due?.dayHere(zone)?.toEpochDay(),
            onDismiss = { pick = null },
            onClear = { pick = null },
            onPick = { d -> pickedDay = d; pick = "time" },
        )
        "time" -> TimeDialog(
            start = v.due?.timeHere(zone)?.let { it.hour * 60 + it.minute },
            use24h = use24h,
            onAllDay = { pick = null },
            onPick = { m ->
                pickedDay?.let { d -> vm.addReminderAt(LocalDate.ofEpochDay(d).atTime(m / 60, m % 60).atZone(zone).toInstant()); added() }
                pick = null
            },
            dismissText = R.string.cancel,
        )
    }
}

/** A reminder choice in words, for the sheet and Settings → Default reminders. */
@Composable
internal fun presetName(p: Reminders.Preset, use24h: Boolean): String = when (p) {
    Reminders.Preset.AT_DUE -> stringResource(R.string.reminder_at_due)
    Reminders.Preset.MINUTES_15 -> stringResource(R.string.reminder_15_min)
    Reminders.Preset.HOUR_1 -> stringResource(R.string.reminder_1_hour)
    Reminders.Preset.DAY_BEFORE -> stringResource(R.string.reminder_day_before, timeText(9 * 60, use24h))
    Reminders.Preset.DAY_1 -> stringResource(R.string.reminder_1_day)
    Reminders.Preset.DAYS_3 -> stringResource(R.string.reminder_3_days)
    Reminders.Preset.WEEK_1 -> stringResource(R.string.reminder_1_week)
    Reminders.Preset.WEEKS_2 -> stringResource(R.string.reminder_2_weeks)
}

/** "Later…" from the notification (choice 19): ring once more, on this phone only. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaterSheet(allDayMinute: Int, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val use24h = DateFormat.is24HourFormat(context)
    val zone = ZoneId.systemDefault()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pick by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val now = Instant.now()
    val today = LocalDate.now(zone)
    val evening = today.atTime(18, 0).atZone(zone).toInstant()
    val tomorrow = today.plusDays(1).atTime(allDayMinute / 60, allDayMinute % 60).atZone(zone).toInstant()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = c.background) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.later_title), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
            Text(stringResource(R.string.later_text), fontSize = 14.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 6.dp))
            Option(R.drawable.ic_clock, stringResource(R.string.later_hour)) { onPick(now.plusSeconds(3600).toEpochMilli()) }
            // "This evening" only while there is still time before it.
            if (now.isBefore(evening.minusSeconds(3600))) {
                Option(R.drawable.ic_clock, stringResource(R.string.later_evening, timeText(18 * 60, use24h))) { onPick(evening.toEpochMilli()) }
            }
            Option(R.drawable.ic_calendar, stringResource(R.string.later_tomorrow, timeText(allDayMinute, use24h))) { onPick(tomorrow.toEpochMilli()) }
            Option(R.drawable.ic_calendar, stringResource(R.string.reminder_pick)) { pick = "day" }
        }
    }
    when (pick) {
        "day" -> DateDialog(start = today.toEpochDay(), onDismiss = { pick = null }, onClear = { pick = null }, onPick = { d -> pickedDay = d; pick = "time" })
        "time" -> TimeDialog(
            start = allDayMinute, use24h = use24h, onAllDay = { pick = null },
            onPick = { m ->
                pickedDay?.let { d -> onPick(LocalDate.ofEpochDay(d).atTime(m / 60, m % 60).atZone(zone).toInstant().toEpochMilli()) }
                pick = null
            },
            dismissText = R.string.cancel,
        )
    }
}

@Composable
private fun Option(icon: Int, text: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = c.onSurfaceVariant)
        Text(text, fontSize = 16.sp)
    }
}

/** The mockup's warm card: a bold first sentence, the rest, and one button. */
@Composable
private fun Card(title: String, text: String, button: String, onClick: () -> Unit) {
    val x = LocalExtraColors.current
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(x.attentionSoft).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold))
                append(title)
                pop()
                append(" ")
                append(text)
            },
            fontSize = 14.sp, lineHeight = 20.sp,
        )
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(containerColor = x.attention, contentColor = Color.White),
            modifier = Modifier.padding(top = 8.dp).height(40.dp),
        ) { Text(button, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
    }
}

internal fun timeText(minute: Int, use24h: Boolean): String =
    LocalTime.of(minute / 60, minute % 60).format(java.time.format.DateTimeFormatter.ofPattern(if (use24h) "H:mm" else "h:mm a"))
