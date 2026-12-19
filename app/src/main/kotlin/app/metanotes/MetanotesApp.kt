package app.metanotes

import android.app.Application
import app.metanotes.sync.SyncScheduler
import app.metanotes.tasks.ReminderScheduler
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The app itself. Hilt starts here and hands each part (database, backends, screens' models) what it needs. */
@HiltAndroidApp
class MetanotesApp : Application() {
    private companion object {
        const val TASK_FIELDS_VERSION = 5
    }

    @Inject lateinit var syncScheduler: SyncScheduler
    @Inject lateinit var reminders: ReminderScheduler
    @Inject lateinit var overdue: app.metanotes.tasks.OverdueSummary
    @Inject lateinit var tasks: app.metanotes.data.TasksRepository
    @Inject lateinit var settings: app.metanotes.data.AppSettings
    @Inject lateinit var appIcons: app.metanotes.data.AppIcons
    @Inject @app.metanotes.di.ApplicationScope lateinit var appScope: kotlinx.coroutines.CoroutineScope

    override fun onCreate() {
        super.onCreate()
        // Background sync follows the account (on while there is a server account).
        syncScheduler.start()
        // Task reminders follow the tasks while the app runs; Android's alarm rings them when it doesn't.
        reminders.start()
        // Settings → Overdue tasks → Summary notification: counts again when the tasks or the day change.
        overdue.start()
        // Settings → App icon: finishes a change that was cut short when Android closed the app.
        appScope.launch { appIcons.followSetting() }
        // Database 5 copies CREATED into the rows ("My order"): made once from the tasks' texts.
        appScope.launch {
            if (settings.taskFieldsVersion.first() < TASK_FIELDS_VERSION) {
                tasks.zoneChanged()
                settings.setTaskFieldsVersion(TASK_FIELDS_VERSION)
            }
        }
    }
}
