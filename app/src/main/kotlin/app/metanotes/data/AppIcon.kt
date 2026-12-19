package app.metanotes.data

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import app.metanotes.R

/**
 * Settings → App icon. [entrance] is the icon's activity-alias in the manifest, [launcher] the icon itself,
 * [logo] its picture inside the app, [launchTheme] the launch screen with that logo, [colour] its notifications'.
 */
enum class AppIcon(
    val entrance: String,
    @param:StringRes val label: Int,
    @param:DrawableRes val launcher: Int,
    @param:DrawableRes val logo: Int,
    @param:StyleRes val launchTheme: Int,
    @param:ColorRes val colour: Int,
) {
    PURPLE("app.metanotes.MainActivity", R.string.app_icon_purple, R.mipmap.ic_launcher_purple, R.drawable.logo_purple, R.style.Theme_Metanotes, R.color.icon_purple),
    PINK("app.metanotes.IconPink", R.string.app_icon_pink, R.mipmap.ic_launcher_pink, R.drawable.logo_pink, R.style.Theme_Metanotes_Pink, R.color.icon_pink),
    TEAL("app.metanotes.IconTeal", R.string.app_icon_teal, R.mipmap.ic_launcher_teal, R.drawable.logo_teal, R.style.Theme_Metanotes_Teal, R.color.icon_teal),
    GREEN("app.metanotes.IconGreen", R.string.app_icon_green, R.mipmap.ic_launcher_green, R.drawable.logo_green, R.style.Theme_Metanotes_Green, R.color.icon_green),
    YELLOW("app.metanotes.IconYellow", R.string.app_icon_yellow, R.mipmap.ic_launcher_yellow, R.drawable.logo_yellow, R.style.Theme_Metanotes_Yellow, R.color.icon_yellow),
}
