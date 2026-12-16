package app.metanotes.di

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import app.metanotes.data.Clock
import app.metanotes.data.UndoTime
import app.metanotes.data.db.NotesDatabase
import app.metanotes.pictures.PictureFiles
import java.io.File
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

/** Work that must finish even after the screen that started it is gone (saving a note when you leave it). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): NotesDatabase =
        Room.databaseBuilder(context, NotesDatabase::class.java, "notes.db")
            // Until the app holds real notes, a change of the database layout wipes it (told to the user each
            // time). From then on every change gets a migration and a migration test instead.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    @Singleton
    fun dataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("settings") }

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Picture files of notes, in the app's private storage (no other app sees them; removed with the app). */
    @Provides
    @Singleton
    fun pictureFiles(@ApplicationContext context: Context): PictureFiles = PictureFiles(File(context.filesDir, "pictures"))

    /**
     * Reads picture files for the screens (Coil): only files already on the phone and `data:` pictures; it never
     * goes to the network itself (downloads go through PictureStore, with the account's login).
     */
    @Provides
    @Singleton
    fun imageLoader(@ApplicationContext context: Context): coil3.ImageLoader = coil3.ImageLoader.Builder(context).build()

    @Provides
    fun clock(): Clock = Clock { System.currentTimeMillis() }

    /** The phone's time zone as it is at each call (it can change while the app runs). */
    @Provides
    fun defaultReminders(settings: app.metanotes.data.AppSettings): app.metanotes.data.DefaultReminderSource = app.metanotes.data.DefaultReminderSource {
        val minute = settings.allDayReminderMinute.first()
        app.metanotes.data.DefaultReminders(settings.defaultReminders.first(), java.time.LocalTime.of(minute / 60, minute % 60))
    }

    @Provides
    fun timeZone(): app.metanotes.data.TimeZoneSource = app.metanotes.data.TimeZoneSource { java.time.ZoneId.systemDefault() }

    /** The Undo bar shows 10 seconds, or as long as "Time to take action" in the phone's accessibility settings says. */
    @Provides
    fun undoTime(@ApplicationContext context: Context): UndoTime = UndoTime {
        val shown = 10_000
        val manager = context.getSystemService(AccessibilityManager::class.java)
        if (Build.VERSION.SDK_INT < 29 || manager == null) shown.toLong()
        else manager.getRecommendedTimeoutMillis(shown, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
    }
}
