package app.metanotes.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class HomeLayout { GRID, LIST }

/** Light, dark, or as the phone is set. */
enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/** How often the background sync runs. Changes on the phone are sent a few seconds after you make them anyway. */
enum class SyncInterval(val minutes: Long?) { MIN_15(15), HOUR(60), OFF(null) }

/**
 * Markdown symbols in the editor: shown only on the line with the cursor (the formatted view), or always
 * (every note opens in Full text mode).
 */
enum class MarkdownSymbols { CURRENT_LINE, ALWAYS }

/** Small app settings kept in DataStore. */
@Singleton
class AppSettings @Inject constructor(private val store: DataStore<Preferences>) {
    private val layoutKey = stringPreferencesKey("home_layout")

    /** The notes home's start view (also switched by the button in the search bar). */
    val homeLayout: Flow<HomeLayout> = store.data.map { p -> p.enumOf(layoutKey, HomeLayout.GRID) }

    suspend fun setHomeLayout(layout: HomeLayout) {
        store.edit { it[layoutKey] = layout.name }
    }

    private val wifiOnlyKey = booleanPreferencesKey("sync_wifi_only")

    /** Background sync only on Wi-Fi (or another network that isn't metered). */
    val syncWifiOnly: Flow<Boolean> = store.data.map { it[wifiOnlyKey] ?: false }

    suspend fun setSyncWifiOnly(value: Boolean) {
        store.edit { it[wifiOnlyKey] = value }
    }

    private val intervalKey = stringPreferencesKey("sync_interval")

    val syncInterval: Flow<SyncInterval> = store.data.map { p -> p.enumOf(intervalKey, SyncInterval.MIN_15) }

    suspend fun setSyncInterval(value: SyncInterval) {
        store.edit { it[intervalKey] = value.name }
    }

    private val symbolsKey = stringPreferencesKey("markdown_symbols")

    val markdownSymbols: Flow<MarkdownSymbols> = store.data.map { p -> p.enumOf(symbolsKey, MarkdownSymbols.CURRENT_LINE) }

    suspend fun setMarkdownSymbols(value: MarkdownSymbols) {
        store.edit { it[symbolsKey] = value.name }
    }

    private val themeKey = stringPreferencesKey("theme")

    val theme: Flow<ThemeChoice> = store.data.map { p -> p.enumOf(themeKey, ThemeChoice.SYSTEM) }

    suspend fun setTheme(value: ThemeChoice) {
        store.edit { it[themeKey] = value.name }
    }

    private val wallpaperKey = booleanPreferencesKey("wallpaper_colours")

    /** Colours taken from the wallpaper (Android 12 and later). Off: the app's own colours. */
    val wallpaperColours: Flow<Boolean> = store.data.map { it[wallpaperKey] ?: false }

    suspend fun setWallpaperColours(value: Boolean) {
        store.edit { it[wallpaperKey] = value }
    }

    private val shrinkKey = booleanPreferencesKey("shrink_pictures")

    /** "Make smaller before upload" in the Add image sheet: remembered, on until turned off. */
    val shrinkPictures: Flow<Boolean> = store.data.map { it[shrinkKey] ?: true }

    suspend fun setShrinkPictures(value: Boolean) {
        store.edit { it[shrinkKey] = value }
    }

    private inline fun <reified E : Enum<E>> Preferences.enumOf(key: Preferences.Key<String>, default: E): E =
        this[key]?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: default
}
