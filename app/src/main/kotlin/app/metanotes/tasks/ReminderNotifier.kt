package app.metanotes.tasks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.metanotes.MainActivity
import app.metanotes.R
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.db.TaskEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The reminder notification (mockup Reminder, choice 19): the task's title, "Due 18:00 · Home · 2 of 3 subtasks
 * open", and Done, Snooze 15 min, Later…; tapping it opens the task. One notification per task.
 */
@Singleton
class ReminderNotifier @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    fun createChannel() {
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_HIGH)
        channel.description = context.getString(R.string.reminders_channel_text)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun enabled(): Boolean = manager.areNotificationsEnabled()

    /**
     * [doneAsks]: Done opens the task page with the "open subtasks" question, as a notification can't ask.
     * [quiet]: puts a new version in place of the one showing, without sound.
     */
    fun show(task: TaskEntity, listName: String?, subtasksOpen: Int, subtasksAll: Int, zone: ZoneId, doneAsks: Boolean = false, quiet: Boolean = false) {
        if (!enabled()) return
        createChannel()
        val v = VTodo.parse(task.ics, zone)
        val details = buildList {
            v?.due?.let { d ->
                val day = d.dayHere(zone)
                val time = d.timeHere(zone)
                val timeText = time?.let { java.time.LocalTime.of(it.hour, it.minute).format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm a")) }
                val dayText = when (day) {
                    LocalDate.now(zone) -> null
                    LocalDate.now(zone).plusDays(1) -> context.getString(R.string.tomorrow)
                    else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
                }
                add(context.getString(R.string.reminder_due, listOfNotNull(dayText, timeText).joinToString(" ").ifEmpty { context.getString(R.string.today) }))
            }
            if (listName != null) add(listName)
            if (subtasksAll > 0) add(context.getString(R.string.reminder_subtasks_open, subtasksOpen, subtasksAll))
        }.joinToString(" · ")
        val id = notificationId(task.id)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tasks)
            .setContentTitle(task.summary.ifBlank { context.getString(R.string.untitled) })
            .setContentText(details.ifEmpty { null })
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(Instant.now().toEpochMilli())
            .setAutoCancel(true)
            .addExtras(android.os.Bundle().apply { putLong(EXTRA_TASK, task.id); putBoolean(EXTRA_DONE_ASKS, doneAsks) })
            .setSilent(quiet)
            .setContentIntent(activity(task.id, MainActivity.EXTRA_OPEN_TASK, 0))
            .addAction(0, context.getString(R.string.reminder_done), if (doneAsks) activity(task.id, MainActivity.EXTRA_DONE_TASK, 2) else action(task.id, ReminderActionReceiver.DONE))
            .addAction(0, context.getString(R.string.reminder_snooze), action(task.id, ReminderActionReceiver.SNOOZE))
            .addAction(0, context.getString(R.string.reminder_later), activity(task.id, MainActivity.EXTRA_LATER_TASK, 1))
            .build()
        try {
            leaving.remove(task.id)
            manager.notify(TAG, id, n)
        } catch (_: SecurityException) {
            // Notifications were switched off a moment ago.
        }
    }

    /** Just cancelled, with when (since the phone started): Android takes a moment, and still lists them meanwhile. */
    private val leaving = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    fun cancel(taskId: Long) {
        leaving[taskId] = SystemClock.elapsedRealtime()
        manager.cancel(TAG, notificationId(taskId))
    }

    /** The tasks whose notification is showing. */
    fun showing(): List<Long> {
        leaving.values.removeIf { it < SystemClock.elapsedRealtime() - 2_000 }
        return context.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.tag == TAG }.map { it.notification.extras.getLong(EXTRA_TASK, -1L) }.filter { it >= 0 && !leaving.containsKey(it) }
    }

    /** Whether the notification showing for this task has the Done that asks; null when none is showing. */
    fun doneAsks(taskId: Long): Boolean? = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.tag == TAG && it.id == notificationId(taskId) }?.notification?.extras?.getBoolean(EXTRA_DONE_ASKS)

    private fun notificationId(taskId: Long): Int = (taskId xor (taskId ushr 32)).toInt()

    private fun activity(taskId: Long, extra: String, kind: Int): PendingIntent {
        val i = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(extra, taskId)
        return PendingIntent.getActivity(context, requestCode(taskId, kind), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(taskId: Long, what: String): PendingIntent {
        val i = Intent(context, ReminderActionReceiver::class.java).setAction(what).putExtra(EXTRA_TASK, taskId)
        return PendingIntent.getBroadcast(context, requestCode(taskId, if (what == ReminderActionReceiver.DONE) 2 else 3), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun requestCode(taskId: Long, kind: Int) = notificationId(taskId) * 4 + kind

    companion object {
        const val CHANNEL = "reminders"
        const val TAG = "task"
        const val EXTRA_TASK = "app.metanotes.task"
        private const val EXTRA_DONE_ASKS = "app.metanotes.done_asks"
    }
}
