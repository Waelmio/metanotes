package app.metanotes

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.data.AppSettings
import app.metanotes.data.ThemeChoice
import app.metanotes.navigation.AppNavigation
import app.metanotes.navigation.OpenTask
import app.metanotes.ui.common.LocalAppIcon
import app.metanotes.ui.theme.MetanotesTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class AppActivity : ComponentActivity() {
    @Inject lateinit var settings: AppSettings

    /** A task to open, from a reminder notification (tapped, or its Later…). */
    private val openTask = mutableStateOf<OpenTask?>(null)

    /** The Tasks tab is to be shown, from the summary notification. */
    private val openTasksTab = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) taskFrom(intent)
        setContent {
            // Null until the settings are read (a few milliseconds): the phone's own setting meanwhile.
            val theme by settings.theme.collectAsStateWithLifecycle(initialValue = null)
            val icon by settings.appIcon.collectAsStateWithLifecycle(initialValue = null)
            val wallpaper by settings.wallpaperColours.collectAsStateWithLifecycle(initialValue = false)
            val dark = when (theme) {
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
                else -> isSystemInDarkTheme()
            }
            // Status and navigation bar icons follow the app's theme, which may differ from the phone's.
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
                )
                onDispose {}
            }
            // The next launch screen shows the logo in this icon's colour (Android remembers it).
            if (Build.VERSION.SDK_INT >= 31) LaunchedEffect(icon) { icon?.let { splashScreen.setSplashScreenTheme(it.launchTheme) } }
            // The recent apps show it too, not the app's first one.
            if (Build.VERSION.SDK_INT >= 33) LaunchedEffect(icon) {
                icon?.let { setTaskDescription(ActivityManager.TaskDescription.Builder().setIcon(it.launcher).build()) }
            }
            MetanotesTheme(darkTheme = dark, dynamicColor = wallpaper) {
                CompositionLocalProvider(LocalAppIcon provides icon) {
                    AppNavigation(
                        openTask = openTask.value, onTaskOpened = { openTask.value = null },
                        openTasksTab = openTasksTab.value, onTasksTabOpened = { openTasksTab.value = false },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        taskFrom(intent)
    }

    private fun taskFrom(intent: Intent?) {
        intent ?: return
        val open = intent.getLongExtra(EXTRA_OPEN_TASK, -1L)
        val later = intent.getLongExtra(EXTRA_LATER_TASK, -1L)
        val done = intent.getLongExtra(EXTRA_DONE_TASK, -1L)
        if (intent.getBooleanExtra(EXTRA_OPEN_TASKS_TAB, false)) openTasksTab.value = true
        when {
            done >= 0 -> openTask.value = OpenTask(done, later = false, tick = true)
            later >= 0 -> openTask.value = OpenTask(later, later = true)
            open >= 0 -> openTask.value = OpenTask(open, later = false)
        }
        intent.removeExtra(EXTRA_OPEN_TASK)
        intent.removeExtra(EXTRA_LATER_TASK)
        intent.removeExtra(EXTRA_DONE_TASK)
        intent.removeExtra(EXTRA_OPEN_TASKS_TAB)
    }

    companion object {
        const val EXTRA_OPEN_TASK = "app.metanotes.open_task"
        const val EXTRA_LATER_TASK = "app.metanotes.later_task"
        const val EXTRA_DONE_TASK = "app.metanotes.done_task"
        const val EXTRA_OPEN_TASKS_TAB = "app.metanotes.open_tasks_tab"

        // The same see-through bars Android's edge-to-edge uses by default.
        private val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
