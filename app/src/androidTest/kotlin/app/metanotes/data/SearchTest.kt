package app.metanotes.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.metanotes.data.db.AccountEntity
import app.metanotes.data.db.AccountType
import app.metanotes.data.db.NoteState
import app.metanotes.data.db.NotesDatabase
import app.metanotes.ui.search.SearchText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Search through the database's index, as the search page does it. */
@RunWith(AndroidJUnit4::class)
class SearchTest {
    private lateinit var db: NotesDatabase
    private lateinit var repo: NotesRepository
    private var time = 1_000L
    private var acc = 0L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NotesDatabase::class.java).build()
        repo = NotesRepository(db, Clock { time++ })
        kotlinx.coroutines.runBlocking { acc = repo.createLocalAccount() }
    }

    @After
    fun tearDown() = db.close()

    private suspend fun find(query: String, account: Long = acc): List<Long> =
        repo.search(account, SearchText.indexQuery(SearchText.terms(query))).first().map { it.id }

    @Test
    fun newChangedAndDeletedNotes() = runTest {
        val soup = repo.createNote(acc, "Recipes", "Lentil soup\n1 onion, 200 g red lentils")
        val shop = repo.createNote(acc, "Home", "Weekly groceries\ncoffee beans, rice, red lentils")
        assertEquals(setOf(soup, shop), find("lentil").toSet())
        // Newest first.
        assertEquals(listOf(shop, soup), find("red"))
        // Every word must match.
        assertEquals(listOf(soup), find("lentil onion"))
        // A changed note is found by its new text only.
        repo.saveContent(shop, "Weekly groceries\ncoffee beans, rice, pasta")
        assertEquals(listOf(soup), find("lentil"))
        assertEquals(listOf(shop), find("pasta"))
        // A deleted note is not found (even before the Undo time is over), and found again after Undo.
        val before = repo.delete(soup)!!
        assertEquals(emptyList<Long>(), find("lentil"))
        repo.undoDelete(soup, before)
        assertEquals(listOf(soup), find("lentil"))
        repo.delete(soup)
        repo.finishDeletes()
        assertEquals(emptyList<Long>(), find("lentil"))
    }

    @Test
    fun wordStartsCaseAndAccents() = runTest {
        val cafe = repo.createNote(acc, "", "Café crème\nÜber den Fluss, naïve façade")
        assertEquals(listOf(cafe), find("cafe"))
        assertEquals(listOf(cafe), find("CAFÉ"))
        assertEquals(listOf(cafe), find("cre"))
        assertEquals(listOf(cafe), find("uber fluss"))
        assertEquals(listOf(cafe), find("naive facade"))
        assertEquals(emptyList<Long>(), find("afe")) // only word starts
        assertEquals(emptyList<Long>(), find(" -* ")) // nothing to search for
        // Operators typed in the field are just words.
        assertEquals(emptyList<Long>(), find("café OR nothing"))
        assertEquals(listOf(cafe), find("\"crème")) // a stray quote is ignored
    }

    @Test
    fun textAsTypedComesBack() = runTest {
        // A byte-order mark is stored with a guard character; the search gives the text back as typed.
        val text = "﻿Trip\r\n👍 packed boots"
        val id = repo.createNote(acc, "", text)
        val row = repo.search(acc, SearchText.indexQuery(SearchText.terms("boots"))).first().single()
        assertEquals(id, row.id)
        assertEquals(text, row.content)
        assertEquals(listOf(id), find("trip"))
    }

    @Test
    fun conflictCopiesAreFoundOtherAccountsAreNot() = runTest {
        val note = repo.createNote(acc, "", "Plan\nmeet at the station")
        val copy = db.notes().insert(
            db.notes().get(note)!!.copy(id = 0, content = "Plan\nmeet at the harbour", state = NoteState.CONFLICT_COPY, conflictOf = note),
        )
        assertEquals(listOf(copy), find("harbour"))
        val other = db.accounts().insert(AccountEntity(type = AccountType.NEXTCLOUD, displayName = "other"))
        db.notes().insert(db.notes().get(note)!!.copy(id = 0, accountId = other, content = "Plan\nharbour too"))
        assertEquals(listOf(copy), find("harbour"))
    }

    @Test
    fun manyNotes() = runTest {
        repeat(400) { i -> repo.createNote(acc, "", "Note $i\nword$i common text") }
        val all = repo.search(acc, SearchText.indexQuery(SearchText.terms("common"))).first()
        assertEquals(NotesRepository.SEARCH_LIMIT, all.size)
        assertEquals(11, find("word12").size) // word12, word120…word129
        assertTrue(find("word399").isNotEmpty())
    }
}
