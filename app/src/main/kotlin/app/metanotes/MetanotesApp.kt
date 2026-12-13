package app.metanotes

import android.app.Application
import app.metanotes.sync.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/** The app itself. Hilt starts here and hands each part (database, backends, screens' models) what it needs. */
@HiltAndroidApp
class MetanotesApp : Application() {
    @Inject lateinit var syncScheduler: SyncScheduler

    override fun onCreate() {
        super.onCreate()
        // Background sync follows the account (on while there is a server account).
        syncScheduler.start()
    }
}
