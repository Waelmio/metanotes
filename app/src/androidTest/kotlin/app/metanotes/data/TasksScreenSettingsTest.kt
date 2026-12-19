package app.metanotes.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What is open and closed on the Tasks screen is still so after the app is closed and started again. */
@RunWith(AndroidJUnit4::class)
class TasksScreenSettingsTest {
    private val file = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "screen-${System.nanoTime()}.preferences_pb")

    @After
    fun tearDown() {
        file.delete()
    }

    /** The app running once: the settings are read from the file anew. */
    private fun <T> run(block: suspend (AppSettings) -> T): T = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        try {
            block(AppSettings(PreferenceDataStoreFactory.create(scope = scope) { file }))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun nothingIsClosedAtFirst() = run { s ->
        assertEquals(emptySet<Long>(), s.foldedLists.first())
        assertEquals(emptyMap<Long, Boolean>(), s.foldedTasks.first())
        assertFalse("Completed starts closed", s.completedOpen.first())
        assertEquals(PriorityLook.LABEL, s.priorityLook.first())
    }

    @Test
    fun closedListsAreRemembered() {
        run { s ->
            s.foldList(1, true, setOf(1, 2, 3))
            s.foldList(2, true, setOf(1, 2, 3))
            s.foldList(3, true, setOf(1, 2, 3))
            s.foldList(2, false, setOf(1, 2, 3))
        }
        run { s -> assertEquals(setOf(1L, 3L), s.foldedLists.first()) }
        // List 3 is gone since: it is forgotten at the next change.
        run { s -> s.foldList(2, true, setOf(1, 2)) }
        run { s -> assertEquals(setOf(1L, 2L), s.foldedLists.first()) }
    }

    @Test
    fun allListsCloseAndOpenAtOnce() {
        run { s ->
            s.foldList(7, true, setOf(1, 2, 7))
            s.setFoldedLists(setOf(1, 2, 7))
        }
        run { s ->
            assertEquals(setOf(1L, 2L, 7L), s.foldedLists.first())
            s.setFoldedLists(emptySet())
        }
        run { s -> assertEquals(emptySet<Long>(), s.foldedLists.first()) }
    }

    @Test
    fun completedSubtasksAndPriorityLookAreRemembered() {
        run { s ->
            s.setCompletedOpen(true)
            s.foldTask(10, true, setOf(10, 11))
            s.foldTask(11, false, setOf(10, 11))
            s.setPriorityLook(PriorityLook.FLAG)
        }
        run { s ->
            assertTrue(s.completedOpen.first())
            assertEquals(mapOf(10L to true, 11L to false), s.foldedTasks.first())
            assertEquals(PriorityLook.FLAG, s.priorityLook.first())
        }
    }

    /** Settings → Overdue tasks: the old "Keep reminding" switch decides until a choice is made. */
    @Test
    fun overdueTasksStartFromTheOldSwitch() {
        val old = androidx.datastore.preferences.core.booleanPreferencesKey("keep_reminding")
        // What an older version of the app saved.
        fun oldSwitch(on: Boolean) = runBlocking {
            val scope = CoroutineScope(Dispatchers.IO + Job())
            try {
                PreferenceDataStoreFactory.create(scope = scope) { file }.edit { it[old] = on }
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
        // Never touched: "Keep reminding".
        run { s -> assertEquals(OverdueTasks.KEEP_REMINDING, s.overdueTasks.first()) }
        oldSwitch(false)
        run { s ->
            assertEquals(OverdueTasks.REMIND_ONCE, s.overdueTasks.first())
            assertFalse(s.keepReminding.first())
        }
        oldSwitch(true)
        run { s -> assertEquals(OverdueTasks.KEEP_REMINDING, s.overdueTasks.first()) }
        // A choice made is kept, whatever the old switch said.
        run { s -> s.setOverdueTasks(OverdueTasks.SUMMARY) }
        run { s ->
            assertEquals(OverdueTasks.SUMMARY, s.overdueTasks.first())
            assertFalse(s.keepReminding.first())
        }
    }
}
