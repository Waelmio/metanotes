package app.metanotes.ui.home

import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.data.AppSettings
import app.metanotes.data.Clock
import app.metanotes.data.NoteHolds
import app.metanotes.data.NotesRepository
import app.metanotes.data.TaskHolds
import app.metanotes.data.TasksRepository
import app.metanotes.data.TimeZoneSource
import app.metanotes.data.Undo
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.tasks.TaskTicks
import app.metanotes.ui.ScreenTest
import app.metanotes.ui.common.UndoBar
import app.metanotes.ui.common.UndoBarViewModel
import app.metanotes.ui.search.SearchScreen
import app.metanotes.ui.search.SearchViewModel
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The long press on a note in the lists and in the search results, with a database of its own. */
@RunWith(AndroidJUnit4::class)
class NoteActionsTest : ScreenTest() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settingsFile = File(context.cacheDir, "note-actions-${System.nanoTime()}.preferences_pb")
    private val zone = TimeZoneSource { ZoneId.systemDefault() }
    private var time = 1_000L
    private lateinit var db: NotesDatabase
    private lateinit var notes: NotesRepository
    private lateinit var tasks: TasksRepository
    private lateinit var undo: Undo
    private lateinit var actions: NoteActionsViewModel
    private var search: SearchViewModel? = null
    private var account = 0L
    private var opened: Long? = null
    private val ids = HashMap<String, Long>()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        val clock = Clock { time++ }
        val noteHolds = NoteHolds()
        val taskHolds = TaskHolds()
        notes = NotesRepository(db, clock, holds = noteHolds)
        tasks = TasksRepository(db, clock, zone = zone, holds = taskHolds)
        undo = Undo(notes, tasks, noteHolds, taskHolds, { 60_000L }, scope)
        actions = NoteActionsViewModel(notes, undo, scope, SavedStateHandle())
        account = notes.createLocalAccount()
        for ((folder, title) in listOf("Work" to "Report", "Home" to "Shopping", "" to "Loose")) ids[title] = notes.createNote(account, folder, "# $title\nwords")
        // As a note shared for reading comes from the server.
        ids["Cake"] = notes.createNote(account, "Home", "# Cake\nwords")
        db.notes().update(db.notes().get(ids["Cake"]!!)!!.copy(readOnly = true))
    }

    @After fun tearDown() {
        closeScreen()
        actions.viewModelScope.cancel()
        search?.viewModelScope?.cancel()
        scope.cancel()
        // The database is left open: the page may be in the middle of reading it, and closing it then stops the whole
        // test run. It is in memory only, and goes with it.
        settingsFile.delete()
    }

    private fun showList(grid: Boolean = false) = show {
        Box(Modifier.fillMaxSize()) {
            val state by remember {
                combine(notes.summaries(account), notes.folders(account)) { list, folders ->
                    HomeState(true, list.size, listOf(NoteSection(null, list.map { NoteCard(it, NotePreview.of(it.preview)) })), folders)
                }
            }.collectAsState(HomeState())
            if (grid) NotesGrid(state, NoteFilter.All, 0.dp, actions) { opened = it } else NotesList(state, NoteFilter.All, 0.dp, actions) { opened = it }
            UndoBar(Modifier.align(Alignment.BottomCenter), UndoBarViewModel(undo))
        }
        NoteActions(actions)
    }

    private fun showSearch() {
        val settings = AppSettings(PreferenceDataStoreFactory.create(scope = scope) { settingsFile })
        val vm = SearchViewModel(notes, tasks, TaskTicks(tasks, undo, scope), settings).also { it.query.value = "words" }
        search = vm
        show {
            Box(Modifier.fillMaxSize()) {
                SearchScreen(onBack = {}, onOpenNote = { opened = it }, vm = vm, actions = actions)
                // Above the keyboard, as in the app (WithUndoBar).
                UndoBar(Modifier.align(Alignment.BottomCenter).imePadding(), UndoBarViewModel(undo))
            }
        }
    }

    private fun note(title: String) = runBlocking { notes.note(ids[title]!!) }

    private fun inFolder(title: String, folder: String) = soon("$title is not in \"$folder\" but in \"${note(title)?.folder}\"") { if (note(title)?.folder == folder) true else null }

    /** The note's own line for a screen reader: the one that can be held. */
    private fun line(title: String): AccessibilityNodeInfo = soon("No note \"$title\"") {
        generateSequence(find(title)) { it.parent }.firstOrNull { n -> n.actionList.any { it.id == AccessibilityAction.ACTION_LONG_CLICK.id } }
    }

    // ---- The tests ----

    @Test fun movesToAFolderThatIsThere() {
        showList()
        hold("Report")
        for (t in listOf("Report", "Add to favourites", "Move to folder", "Delete note")) sees(t)
        tap("Move to folder")
        for (t in listOf("No folder", "Home", "Work", "New folder")) sees(t)
        tap("Home")
        inFolder("Report", "Home")
        sees("Report")
        seesNot("Move to folder")
        assertNull("a long press doesn't open the note", opened)

        hold("Report")
        tap("Move to folder")
        tap("No folder")
        inFolder("Report", "")
    }

    @Test fun movesToANewFolder() {
        showList(grid = true)
        hold("Loose")
        tap("Move to folder")
        tap("New folder")
        val field = soon("No field for the name") { nodes().firstOrNull { it.isEditable } }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Trips/Summer") })
        sees("Trips/Summer")
        tap("OK")
        inFolder("Loose", "Trips/Summer")
        sees("Summer")

        // It is now among the folders to choose.
        hold("Shopping")
        tap("Move to folder")
        tap("Trips")
        inFolder("Shopping", "Trips")
    }

    @Test fun deletesWithUndo() {
        showList()
        hold("Shopping")
        tap("Delete note")
        sees("Note deleted")
        seesNot("Shopping")
        assertEquals(NoteState.DELETED, note("Shopping")!!.state)
        tap("Undo")
        sees("Shopping")
        assertEquals(NoteState.SYNCED, note("Shopping")!!.state)
        assertEquals("Home", note("Shopping")!!.folder)
    }

    @Test fun favouriteOnAndOff() {
        showList()
        hold("Report")
        tap("Add to favourites")
        soon("Not a favourite") { if (note("Report")!!.favourite) true else null }
        hold("Report")
        tap("Remove from favourites")
        soon("Still a favourite") { if (!note("Report")!!.favourite) true else null }
    }

    @Test fun aViewOnlyNoteCanOnlyBeAFavourite() {
        showList()
        hold("Cake")
        sees("Add to favourites")
        assertNull(find("Move to folder"))
        assertNull(find("Delete note"))
    }

    @Test fun theSameInTheSearchResults() {
        showSearch()
        // On a small phone it covers most of the results.
        sees("Cake")
        closeKeyboard()
        hold("Report")
        tap("Move to folder")
        tap("Home")
        inFolder("Report", "Home")
        hold("Shopping")
        tap("Delete note")
        sees("Note deleted")
        seesNot("Shopping")
        tap("Undo")
        sees("Shopping")
        hold("Cake")
        sees("Add to favourites")
        assertNull(find("Delete note"))
    }

    @Test fun aScreenReaderHasTheChoicesOnTheNote() {
        showList()
        val report = line("Report")
        assertEquals("Show options", report.actionList.first { it.id == AccessibilityAction.ACTION_LONG_CLICK.id }.label)
        fun names(title: String) = line(title).actionList.mapNotNull { it.label?.toString() }
        assertTrue(names("Report").containsAll(listOf("Add to favourites", "Move to folder", "Delete note")))
        assertTrue("Add to favourites" in names("Cake"))
        assertFalse("Move to folder" in names("Cake"))
        assertFalse("Delete note" in names("Cake"))

        report.performAction(report.actionList.first { it.label == "Move to folder" }.id)
        tap("Home")
        inFolder("Report", "Home")
        val shopping = line("Shopping")
        shopping.performAction(shopping.actionList.first { it.label == "Delete note" }.id)
        sees("Note deleted")
        seesNot("Shopping")
    }

    @Test fun aTapStillOpensTheNote() {
        showList()
        tap("Report")
        soon("Not opened") { opened }
        assertEquals(ids["Report"], opened)
        assertNotNull(find("Shopping"))
        assertNull(find("Delete note"))
    }
}
