package app.metanotes

import android.app.Application
import app.metanotes.sync.SyncScheduler
import app.metanotes.tasks.ReminderScheduler
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** The app itself. Hilt starts here and hands each part (database, backends, screens' models) what it needs. */
@HiltAndroidApp
class MetanotesApp : Application() {
    @Inject lateinit var syncScheduler: SyncScheduler
    @Inject lateinit var reminders: ReminderScheduler

    override fun onCreate() {
        super.onCreate()
        // Background sync follows the account (on while there is a server account).
        syncScheduler.start()
        // Task reminders follow the tasks while the app runs; Android's alarm rings them when it doesn't.
        reminders.start()
    }
}
