package app.metanotes.tasks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.metanotes.data.TasksRepository
import app.metanotes.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The next reminder's alarm went off, or something changed the times (restart, clock or time zone set, app
 * updated, exact alarms allowed or taken away): ring what came due and set the next alarm.
 */
@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var scheduler: ReminderScheduler
    @Inject lateinit var tasks: TasksRepository
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        appScope.launch {
            try {
                // Due days are the phone's: a new time zone makes them again first.
                if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) tasks.zoneChanged()
                scheduler.run()
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val RING = "app.metanotes.RING_REMINDERS"
    }
}

/** The notification's Done and Snooze 15 min, and swiping it away ("Keep reminding" brings it back). */
@AndroidEntryPoint
class ReminderActionReceiver : BroadcastReceiver() {
    @Inject lateinit var scheduler: ReminderScheduler
    @Inject lateinit var tasks: TasksRepository
    @Inject lateinit var notifier: ReminderNotifier
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(ReminderNotifier.EXTRA_TASK, -1L)
        if (id < 0) return
        val done = goAsync()
        appScope.launch {
            try {
                when (intent.action) {
                    DONE -> {
                        // Open subtasks added a moment ago: not ticked unasked. run() gives the notification
                        // the Done that opens the question.
                        if (tasks.openSubtasksWhenTicked(id) == 0) {
                            notifier.cancel(id)
                            tasks.setDone(id, true)
                        }
                        scheduler.run()
                    }
                    SWIPED -> {
                        notifier.swiped(id)
                        scheduler.run()
                    }
                    SNOOZE -> scheduler.snooze(id, System.currentTimeMillis() + 15 * 60_000L)
                }
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val DONE = "app.metanotes.REMINDER_DONE"
        const val SWIPED = "app.metanotes.REMINDER_SWIPED"
        const val SNOOZE = "app.metanotes.REMINDER_SNOOZE"
    }
}
