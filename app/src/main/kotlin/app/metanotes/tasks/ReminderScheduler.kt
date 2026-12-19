package app.metanotes.tasks

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import app.metanotes.backend.ical.Reminders
import app.metanotes.backend.ical.VTodo
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.OverdueTasks
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.TasksRepository
import app.metanotes.data.db.NotesDatabase
import app.metanotes.data.db.REMINDING_SNOOZE
import app.metanotes.data.db.TaskEntity
import app.metanotes.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rings task reminders on the phone itself, also offline (choice 18). Only the next alarm is set with Android;
 * when it goes off ([run]), the reminders that came due ring and the one after is set. [run] also follows every
 * change of the tasks while the app runs, and the receivers call it after a restart, a time or time-zone change
 * and an app update. Which reminders ring when is worked out by [Reminders.plan] (PC-tested).
 */
@Singleton
class ReminderScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val db: NotesDatabase,
    private val settings: AppSettings,
    private val notifier: ReminderNotifier,
    private val repo: TasksRepository,
    private val clock: Clock,
    private val zone: TimeZoneSource,
    @param:ApplicationScope private val appScope: CoroutineScope,
) {
    private val tasks = db.tasks()
    private val lock = Mutex()
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** While the app runs: plan again whenever a task with reminders changes, or the all-day time does. */
    @OptIn(FlowPreview::class)
    fun start() {
        notifier.createChannel()
        appScope.launch {
            combine(tasks.observeWithAlarms(), settings.allDayReminderMinute, settings.keepReminding) { _, _, _ -> Unit }
                .debounce(300)
                .collect { run() }
        }
    }

    /** Rings what came due, keeps the notifications showing in step with the tasks, and sets the next alarm. */
    suspend fun run() = lock.withLock {
        val now = clock.now()
        val z = zone.zone()
        val allDay = allDayTime()
        val keep = settings.keepReminding.first()
        tasks.forgetReminding()
        // Read before the tasks: a list shown again right after this rings its missed ones at the next run.
        val missed = db.taskLists().toRingMissed()
        val rows = tasks.withAlarms().associateBy { it.id }
        val items = rows.values.map { Reminders.Item(it.id, VTodo.parse(it.ics, z), it.alarmsHandledUntil, it.snoozedUntil, anyAge = it.listId in missed) }
        val times = items.associate { it.taskId to Reminders.times(it.v, z, allDay) }
        val plan = Reminders.plan(items, now, z, allDay)
        // Several at once (a list shown again): one sound.
        for ((i, id) in plan.ring.withIndex()) {
            val rangFor = lastPast(times.getValue(id), now)
            show(rows.getValue(id), quiet = i > 0, keep, rangFor)
            tasks.setAlarmState(id, now, null)
            tasks.setReminding(id, if (keep) rangFor else null)
        }
        for (id in plan.quiet) tasks.setAlarmState(id, now, null)
        if (missed.isNotEmpty()) db.taskLists().missedRung(missed)

        // The ones that came before. Gone: the task was ticked or deleted elsewhere, its list is hidden now, or its
        // reminder moved to later. One that got or lost its open subtasks: its Done now asks, or no longer does.
        val showing = notifier.showing()
        for (id in showing - plan.ring.toSet()) {
            val t = rows[id]
            val rangFor = if (keep) t?.remindingFor else notifier.rangFor(id) ?: continue
            if (t == null || rangFor == null || !stays(rangFor, times.getValue(id), now) || (!keep && t.remindingFor != null)) notifier.cancel(id)
            else if (notifier.doneAsks(id) == (repo.openSubtasksWhenTicked(id) == 0)) show(t, quiet = true, keep, rangFor)
        }
        // "Keep reminding": swiped away, or gone with a restart of the phone: back, without sound.
        for (t in rows.values) {
            val rangFor = t.remindingFor ?: continue
            if (t.id in plan.ring) continue
            if (!keep || !stays(rangFor, times.getValue(t.id), now)) tasks.setReminding(t.id, null)
            else if (t.id !in showing) show(t, quiet = true, keep, rangFor)
        }
        setAlarm(plan.next)
    }

    /** The reminder that rang last, of a task's [times]; [REMINDING_SNOOZE] when a snooze rang and all are to come. */
    private fun lastPast(times: List<Long>, now: Long): Long = times.filter { it <= now }.maxOrNull() ?: REMINDING_SNOOZE

    /** Whether a notification that rang for [rangFor] is still right: that reminder is still there, or all are past anyway. */
    private fun stays(rangFor: Long, times: List<Long>, now: Long): Boolean =
        rangFor == REMINDING_SNOOZE || rangFor in times || (times.isNotEmpty() && times.none { it > now })

    /**
     * Settings → Overdue tasks. "Keep reminding": also for the notifications showing now. Otherwise the ones it kept
     * there go (each rang once already).
     */
    suspend fun setOverdueTasks(choice: OverdueTasks) {
        lock.withLock {
            if (choice == OverdueTasks.KEEP_REMINDING && !settings.keepReminding.first()) {
                val rows = tasks.withAlarms().associateBy { it.id }
                for (id in notifier.showing()) {
                    val t = rows[id] ?: continue
                    val rangFor = notifier.rangFor(id) ?: continue
                    tasks.setReminding(id, rangFor)
                    show(t, quiet = true, keep = true, rangFor)
                }
            }
            settings.setOverdueTasks(choice)
        }
        run()
    }

    private suspend fun allDayTime(): LocalTime = settings.allDayReminderMinute.first().let { LocalTime.of(it / 60, it % 60) }

    private suspend fun show(t: TaskEntity, quiet: Boolean, keep: Boolean, rangFor: Long) {
        val subs = tasks.subtasks(t.listId, t.uid)
        notifier.show(
            t, db.taskLists().get(t.listId)?.name, subs.count { !it.done }, subs.size, zone.zone(),
            doneAsks = repo.openSubtasksWhenTicked(t.id) > 0, quiet = quiet, comesBack = keep, rangFor = rangFor, icon = settings.appIcon.first(),
        )
    }

    /** "Snooze 15 min" and "Later…": rings once more at [at] (this phone only). */
    suspend fun snooze(taskId: Long, at: Long) {
        lock.withLock {
            tasks.setAlarmState(taskId, clock.now(), at)
            tasks.setReminding(taskId, null)
            notifier.cancel(taskId)
        }
        run()
    }

    fun canRingExactly(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    /**
     * Without exact alarms Android may deliver an alarm late by up to 3/4 of the time until it (at most an hour).
     * So a far reminder first wakes the app earlier, early enough that even late it is not past the reminder;
     * each wake plans again, closer, and the last step (10 minutes or less away) is at most about 7 minutes late.
     */
    private fun inexactWake(now: Long, at: Long): Long {
        val d = at - now
        return if (d <= 10 * 60_000L) at else now + (d / 1.75).toLong()
    }

    private fun setAlarm(at: Long?) {
        val pi = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.RING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (at == null) {
            alarms.cancel(pi)
            return
        }
        try {
            if (canRingExactly()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, inexactWake(clock.now(), at), pi)
        } catch (_: SecurityException) {
            // Exact alarms were taken away a moment ago.
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, inexactWake(clock.now(), at), pi)
        }
    }
}
