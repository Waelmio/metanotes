package app.metanotes.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.metanotes.data.db.NotesDatabase
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The database layout saved in app/schemas is the one the app builds (later: each migration is tested here). */
@RunWith(AndroidJUnit4::class)
class SchemaTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), NotesDatabase::class.java)

    @Test
    fun version1MatchesTheSavedLayout() {
        helper.createDatabase("schema-test.db", 1).close()
        helper.runMigrationsAndValidate("schema-test.db", 1, true)
    }

    /** 1 → 2 adds the base folder and favourite; a note written in version 1 keeps its text. */
    @Test
    fun version1To2KeepsNotes() {
        helper.createDatabase("schema-test-2.db", 1).use { db ->
            db.execSQL("INSERT INTO accounts (id, type, displayName) VALUES (1, 'LOCAL', 'This phone')")
            db.execSQL("INSERT INTO notes (id, accountId, title, content, folder, favourite, modified, state, readOnly, serverError, editCounter) VALUES (1, 1, 'T', 'Text 😀', '', 0, 5, 'SYNCED', 0, 0, 0)")
        }
        helper.runMigrationsAndValidate("schema-test-2.db", 2, true).use { db ->
            db.query("SELECT content, baseFolder, baseFavourite FROM notes WHERE id = 1").use { c ->
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals("Text 😀", c.getString(0))
                org.junit.Assert.assertTrue(c.isNull(1) && c.isNull(2))
            }
        }
    }
}
