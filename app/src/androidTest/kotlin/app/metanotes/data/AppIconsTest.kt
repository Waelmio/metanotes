package app.metanotes.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Settings → App icon: the choice is kept, and the home screen has exactly that one icon, which opens the app. */
@RunWith(AndroidJUnit4::class)
class AppIconsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packages = context.packageManager
    private val file = File(context.cacheDir, "icons-${System.nanoTime()}.preferences_pb")
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var store: DataStore<Preferences>
    private lateinit var settings: AppSettings
    private lateinit var icons: AppIcons
    private lateinit var before: AppIcon

    @Before
    fun setUp() {
        store = PreferenceDataStoreFactory.create(scope = scope) { file }
        settings = AppSettings(store)
        icons = AppIcons(context, settings)
        before = icons.showing().first()
    }

    @After
    fun tearDown() {
        icons.show(before)
        scope.cancel()
        file.delete()
    }

    /** What a home screen finds of this app. */
    private fun onHomeScreen() = packages.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0,
    ).map { it.activityInfo }

    @Test
    fun purpleUntilChosen() = runBlocking {
        assertEquals(AppIcon.PURPLE, settings.appIcon.first())
        store.edit { it[stringPreferencesKey("app_icon")] = "AN_ICON_THAT_IS_GONE" }
        assertEquals(AppIcon.PURPLE, settings.appIcon.first())
    }

    @Test
    fun eachChoiceIsSavedAndIsTheOnlyOneOnTheHomeScreen() = runBlocking {
        for (icon in AppIcon.entries + AppIcon.PURPLE) {
            icons.choose(icon)
            assertEquals(icon, settings.appIcon.first())
            assertEquals(listOf(icon), icons.showing())
            val shown = onHomeScreen().single()
            assertEquals(icon.entrance, shown.name)
            assertEquals("app.metanotes.AppActivity", shown.targetActivity)
            assertNotNull(packages.getLaunchIntentForPackage(context.packageName))
        }
    }

    @Test
    fun aChangeCutShortIsFinishedWhenTheAppStarts() = runBlocking {
        icons.show(AppIcon.PURPLE)
        // Saved and the new one turned on, but the app was closed before the old one was turned off.
        settings.setAppIcon(AppIcon.TEAL)
        packages.setComponentEnabledSetting(
            ComponentName(context, AppIcon.TEAL.entrance), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
        )
        assertEquals(listOf(AppIcon.PURPLE, AppIcon.TEAL), icons.showing())
        icons.followSetting()
        assertEquals(listOf(AppIcon.TEAL), icons.showing())
        assertEquals(AppIcon.TEAL.entrance, onHomeScreen().single().name)
    }

    @Test
    fun everyIconTakesThePhonesShapeAndHasAOneColourVersion() {
        val drawables = AppIcon.entries.map { icon ->
            icons.show(icon)
            onHomeScreen().single()
        }
        assertEquals("each has its own picture", AppIcon.entries.size, drawables.map { it.iconResource }.toSet().size)
        for (info in drawables) {
            val d = context.getDrawable(info.iconResource)
            assertTrue(d is AdaptiveIconDrawable)
            if (Build.VERSION.SDK_INT >= 33) assertNotNull((d as AdaptiveIconDrawable).monochrome)
        }
    }
}
