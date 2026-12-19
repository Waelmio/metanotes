package app.metanotes.data

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import app.metanotes.AppActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Which of the app's entrances (one per icon, see the manifest) the phone shows. Android may close the app when
 * that changes, so the choice is saved first, and [followSetting] finishes a change that was cut short.
 */
@Singleton
class AppIcons @Inject constructor(@param:ApplicationContext private val context: Context, private val settings: AppSettings) {
    private val packages: PackageManager = context.packageManager

    /**
     * The icon chosen in Settings becomes the phone's. Android closes the app's window if it was opened through an
     * entrance that is turned off: then the app is opened in a new window first, which belongs to no entrance.
     */
    suspend fun choose(icon: AppIcon) {
        settings.setAppIcon(icon)
        if (!isOn(icon) && openedThroughEntrance()) {
            turn(icon, true)
            context.startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, AppActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            )
            // Android takes the old window away itself; the new one is to be in front of it by then.
            delay(1_000)
        }
        show(icon)
    }

    private fun openedThroughEntrance(): Boolean {
        val entrances = AppIcon.entries.map { it.entrance }
        return context.getSystemService(ActivityManager::class.java).appTasks.any { task ->
            // A window that was closed this moment is no longer there to ask.
            val opened = runCatching { task.taskInfo }.getOrNull()
            (opened?.origActivity ?: opened?.baseIntent?.component)?.className in entrances
        }
    }

    /** When the app starts: the phone's icon is the one saved. */
    suspend fun followSetting() = show(settings.appIcon.first())

    /** The icons the phone shows now: always one, or two for a moment while it changes. */
    fun showing(): List<AppIcon> = AppIcon.entries.filter(::isOn)

    /** The new entrance is turned on before the others are turned off, so the app always has one. */
    fun show(icon: AppIcon) {
        if (!isOn(icon)) turn(icon, true)
        for (other in AppIcon.entries) if (other != icon && isOn(other)) turn(other, false)
    }

    private fun isOn(icon: AppIcon): Boolean = when (packages.getComponentEnabledSetting(entrance(icon))) {
        COMPONENT_ENABLED_STATE_DEFAULT -> icon == AppIcon.PURPLE // as in the manifest
        COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }

    private fun turn(icon: AppIcon, on: Boolean) = packages.setComponentEnabledSetting(
        entrance(icon),
        if (on) COMPONENT_ENABLED_STATE_ENABLED else COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP,
    )

    // The test version's package is app.metanotes.test; its entrances have the same names.
    private fun entrance(icon: AppIcon) = ComponentName(context, icon.entrance)
}
