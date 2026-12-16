package app.metanotes.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.metanotes.backend.ical.Reminders
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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

/** The Tasks home's view: one list at a time, or every list by due date. */
enum class TaskView { LISTS, BY_DATE }

/** The order of tasks inside a list: by due date, or the one set by dragging. */
enum class TaskOrder { DUE, MINE }

/** How a task's priority shows in the lists: a label under the name, a flag in a small square, or a big flag before the name. */
enum class PriorityLook { LABEL, SQUARE, FLAG }

/** How quick add shows what it can finish: a row above the keyboard, a list under the line, the rest of the word in grey, or not at all. */
enum class QuickAddSuggestions { ROW, LIST, GREY, OFF }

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

    private val allPicturesKey = booleanPreferencesKey("download_all_pictures")

    /** Settings → Download all pictures: each sync also copies every note's pictures to the phone. Off: each when first shown. */
    val downloadAllPictures: Flow<Boolean> = store.data.map { it[allPicturesKey] ?: false }

    suspend fun setDownloadAllPictures(value: Boolean) {
        store.edit { it[allPicturesKey] = value }
    }

    private val taskViewKey = stringPreferencesKey("task_view")
    private val tasksTabKey = booleanPreferencesKey("tasks_tab")

    /**
     * The Tasks home's view: switched in its header and remembered; Settings' "Default task view" is the same
     * setting (choice 33).
     */
    val taskView: Flow<TaskView> = store.data.map { p -> p.enumOf(taskViewKey, TaskView.LISTS) }

    private val taskOrderKey = stringPreferencesKey("task_order")

    /** The order in the Lists view and of subtasks, for all lists. */
    val taskOrder: Flow<TaskOrder> = store.data.map { p -> p.enumOf(taskOrderKey, TaskOrder.DUE) }

    suspend fun setTaskOrder(value: TaskOrder) {
        store.edit { it[taskOrderKey] = value.name }
    }

    /** The app opens on the tab it was left on: Tasks when true (choice 35). */
    val tasksTab: Flow<Boolean> = store.data.map { p -> p[tasksTabKey] ?: false }

    suspend fun setTasksTab(value: Boolean) {
        store.edit { it[tasksTabKey] = value }
    }

    suspend fun setTaskView(value: TaskView) {
        store.edit { it[taskViewKey] = value.name }
    }

    private val shownListKey = androidx.datastore.preferences.core.longPreferencesKey("task_list_shown")

    /** The list the Lists view showed last; null until one is chosen. */
    val shownTaskList: Flow<Long?> = store.data.map { it[shownListKey] }

    suspend fun setShownTaskList(id: Long) {
        store.edit { it[shownListKey] = id }
    }

    private val defaultListKey = androidx.datastore.preferences.core.longPreferencesKey("task_list_default")

    /** Settings → Default list (choice 23): where quick add from By date puts tasks; null: the first list. */
    val defaultTaskList: Flow<Long?> = store.data.map { it[defaultListKey] }

    /** Before lists are moved: with no default chosen the first list is it ([shown]), and moving lists must not change that. */
    suspend fun keepDefaultList(shown: Long?) {
        if (shown != null && defaultTaskList.first() != shown) setDefaultTaskList(shown)
    }

    suspend fun setDefaultTaskList(id: Long) {
        store.edit { it[defaultListKey] = id }
    }

    private val taskFieldsKey = androidx.datastore.preferences.core.intPreferencesKey("task_fields_version")

    /** The database version whose task field copies were last made again from the texts (Phase 4 added CREATED). */
    val taskFieldsVersion: Flow<Int> = store.data.map { it[taskFieldsKey] ?: 0 }

    suspend fun setTaskFieldsVersion(v: Int) {
        store.edit { it[taskFieldsKey] = v }
    }

    private val allDayReminderKey = androidx.datastore.preferences.core.intPreferencesKey("all_day_reminder_minute")

    /** Settings → All-day reminder time (choice 17), minutes after midnight; 9:00 until changed. */
    val allDayReminderMinute: Flow<Int> = store.data.map { it[allDayReminderKey] ?: 9 * 60 }

    private val defaultRemindersKey = androidx.datastore.preferences.core.stringSetPreferencesKey("default_reminders")

    /** Settings → Default reminders: what a task gets when it gets a due date; none until chosen. */
    val defaultReminders: Flow<Set<Reminders.Preset>> =
        store.data.map { p -> p[defaultRemindersKey].orEmpty().mapNotNull { n -> Reminders.Preset.entries.firstOrNull { it.name == n } }.toSet() }

    suspend fun setDefaultReminders(presets: Set<Reminders.Preset>) {
        store.edit { p -> p[defaultRemindersKey] = presets.map { it.name }.toSet() }
    }

    private val keepRemindingKey = androidx.datastore.preferences.core.booleanPreferencesKey("keep_reminding")

    /** Settings → Keep reminding: a reminder swiped away comes back until its task is ticked or snoozed. Off: it rings once. */
    val keepReminding: Flow<Boolean> = store.data.map { it[keepRemindingKey] ?: false }

    suspend fun setKeepReminding(on: Boolean) {
        store.edit { it[keepRemindingKey] = on }
    }

    suspend fun setAllDayReminderMinute(minute: Int) {
        store.edit { it[allDayReminderKey] = minute.coerceIn(0, 24 * 60 - 1) }
    }

    private val priorityLookKey = stringPreferencesKey("priority_look")

    /** Settings → Show priority as. */
    val priorityLook: Flow<PriorityLook> = store.data.map { p -> p.enumOf(priorityLookKey, PriorityLook.LABEL) }

    suspend fun setPriorityLook(value: PriorityLook) {
        store.edit { it[priorityLookKey] = value.name }
    }

    private val suggestionsKey = stringPreferencesKey("quick_add_suggestions")

    val quickAddSuggestions: Flow<QuickAddSuggestions> = store.data.map { p -> p.enumOf(suggestionsKey, QuickAddSuggestions.ROW) }

    suspend fun setQuickAddSuggestions(value: QuickAddSuggestions) {
        store.edit { it[suggestionsKey] = value.name }
    }

    private inline fun <reified E : Enum<E>> Preferences.enumOf(key: Preferences.Key<String>, default: E): E =
        this[key]?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: default
}
