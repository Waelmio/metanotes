package app.metanotes.tasks

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.metanotes.AppActivity
import app.metanotes.R
import app.metanotes.data.AppIcon
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.OverdueTasks
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.db.NotesDatabase
import app.metanotes.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Settings → Overdue tasks → Summary notification: one quiet notification, "5 tasks due today or overdue", with
 * the number for launchers that show one on the app's icon. It counts what the Tasks tab's badge counts (hidden
 * lists left out), also tasks without a reminder. It follows the tasks while the app runs; an alarm just after
 * midnight counts again for the new day. Whether it shows: [OverdueRules].
 */
@Singleton
class OverdueSummary @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val db: NotesDatabase,
    private val settings: AppSettings,
    private val clock: Clock,
    private val zone: TimeZoneSource,
    @param:ApplicationScope private val appScope: CoroutineScope,
) {
    private val manager = NotificationManagerCompat.from(context)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val lock = Mutex()

    /** What was posted last, so the same isn't posted again at every change of a task. */
    private var posted: List<String>? = null

    /** While the app runs: counts again when the tasks, the account, the setting or the day change. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start() {
        appScope.launch {
            combine(db.accounts().observeCurrent(), settings.overdueTasks, days()) { a, c, d -> Triple(a, c, d) }
                .flatMapLatest { (a, c, d) ->
                    // Also when only the setting or the day changes (the midnight alarm, a swipe of yesterday).
                    val key = listOf(a?.id, a?.tasksOn, c, d)
                    if (a == null || !a.tasksOn || c != OverdueTasks.SUMMARY) flowOf(key to emptyList())
                    else db.tasks().observeDueTitles(a.id, d.toEpochDay()).map { key to it }
                }
                .distinctUntilChanged()
                .debounce(300)
                .collect { refresh() }
        }
    }

    private fun days() = flow {
        while (true) {
            emit(today())
            delay(60_000)
        }
    }.distinctUntilChanged()

    private fun today(): LocalDate = Instant.ofEpochMilli(clock.now()).atZone(zone.zone()).toLocalDate()

    /** Shows, updates or takes away the notification, and sets the alarm for the next midnight. */
    suspend fun refresh() = lock.withLock {
        val choice = settings.overdueTasks.first()
        val account = db.accounts().current()
        val today = today()
        val on = choice == OverdueTasks.SUMMARY && account != null && account.tasksOn
        val titles = if (on) db.tasks().observeDueTitles(account.id, today.toEpochDay()).first() else emptyList()
        val swiped = settings.summarySwiped.first()
        val d = OverdueRules.summary(choice, titles.size, today.toEpochDay(), swiped)
        if (d.swiped != swiped) settings.setSummarySwiped(d.swiped)
        if (d.show) show(titles, settings.appIcon.first()) else cancel()
        setMidnightAlarm(if (on) today.plusDays(1) else null)
    }

    /** The user swiped it away (or cleared all) while it said [count]. */
    suspend fun swiped(count: Int) = lock.withLock {
        posted = null
        if (count > 0) settings.setSummarySwiped(OverdueRules.Swiped(count, today().toEpochDay()))
    }

    /** Whether the notification is showing, and with which number. */
    fun showing(): Int? = context.getSystemService(NotificationManager::class.java).activeNotifications
        .firstOrNull { it.tag == TAG }?.notification?.number

    fun createChannel() {
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.overdue_channel), NotificationManager.IMPORTANCE_LOW)
        channel.description = context.getString(R.string.overdue_channel_text)
        channel.setShowBadge(true)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun show(titles: List<String>, icon: AppIcon) {
        if (!manager.areNotificationsEnabled()) return
        if (titles == posted && showing() != null) return
        createChannel()
        val count = titles.size
        val names = titles.map { it.ifBlank { context.getString(R.string.untitled) } }
        val text = if (names.size <= MAX_NAMES) names.joinToString(", ")
        else context.resources.getQuantityString(R.plurals.overdue_summary_more, names.size - MAX_NAMES, names.take(MAX_NAMES).joinToString(", "), names.size - MAX_NAMES)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, AppActivity::class.java).setAction(OPEN_TASKS)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(AppActivity.EXTRA_OPEN_TASKS_TAB, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val swipe = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.SUMMARY_SWIPED).putExtra(ReminderReceiver.EXTRA_COUNT, count),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(icon.colour))
            .setContentTitle(context.resources.getQuantityString(R.plurals.overdue_summary_title, count, count))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setShowWhen(false)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            // Tapping opens the Tasks tab and leaves it there: it goes when nothing is due any more.
            .setAutoCancel(false)
            .setContentIntent(open)
            .setDeleteIntent(swipe)
            .build()
        try {
            manager.notify(TAG, ID, n)
            posted = titles
        } catch (_: SecurityException) {
            // Notifications were switched off a moment ago.
        }
    }

    private fun cancel() {
        posted = null
        manager.cancel(TAG, ID)
    }

    /**
     * Just after midnight the count is made again (tasks due tomorrow become due today). Not exact, and it may
     * wait until the phone wakes up: nobody looks at it before.
     */
    private fun setMidnightAlarm(day: LocalDate?) {
        val pi = PendingIntent.getBroadcast(
            context, 1,
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.MIDNIGHT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (day == null) {
            alarms.cancel(pi)
            return
        }
        val at = day.atStartOfDay(zone.zone()).toInstant().toEpochMilli() + 1_000
        alarms.setWindow(AlarmManager.RTC_WAKEUP, at, 10 * 60_000L, pi)
    }

    companion object {
        const val CHANNEL = "overdue"
        const val TAG = "overdue"
        private const val ID = 1
        private const val MAX_NAMES = 5
        private const val OPEN_TASKS = "app.metanotes.OPEN_TASKS"
    }
}
