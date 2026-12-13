package app.metanotes.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.metanotes.data.db.NotesDatabase
import app.metanotes.editor.core.SampleNotes
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** A note's text comes back from the database with exactly the same bytes, after the database is closed. */
@RunWith(AndroidJUnit4::class)
class RoundTripDbTest {
    @Test
    fun corpusKeepsItsExactBytes() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The round-trip corpus from editor-core (CRLF lines, lone CR, no final newline, every syntax).
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("testdata/unsupported.md").use { it.readBytes() }
        val texts = listOf(String(bytes, Charsets.UTF_8), "", "\uFEFFbom\r\n", "\uE000guard", "\uE000\uFEFFboth", "\uFEFF",
            "emoji \uD83D\uDC69\u200D\uD83D\uDC67 e\u0301 \u0000 nul", "trailing  \n\n\n") +
            SampleNotes.large()
        val name = "roundtrip-test.db"
        context.deleteDatabase(name)
        val ids = ArrayList<Long>()
        Room.databaseBuilder(context, NotesDatabase::class.java, name).build().let { db ->
            val repo = NotesRepository(db, Clock { 1L })
            val acc = repo.createLocalAccount()
            for (t in texts) {
                val id = repo.createNote(acc, "", "")
                repo.saveContent(id, t)
                ids.add(id)
            }
            db.close()
        }
        Room.databaseBuilder(context, NotesDatabase::class.java, name).build().let { db ->
            val repo = NotesRepository(db, Clock { 1L })
            for ((i, id) in ids.withIndex()) {
                val back = repo.note(id)!!.content
                assertEquals("note $i", texts[i], back)
                assertArrayEquals("note $i bytes", texts[i].toByteArray(Charsets.UTF_8), back.toByteArray(Charsets.UTF_8))
            }
            db.close()
        }
        context.deleteDatabase(name)
    }
}
