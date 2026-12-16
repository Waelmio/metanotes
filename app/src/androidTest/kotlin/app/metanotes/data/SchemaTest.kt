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

    /** 2 → 3 adds the pictures table; notes stay. */
    @Test
    fun version2To3AddsPictures() {
        helper.createDatabase("schema-test-3.db", 2).use { db ->
            db.execSQL("INSERT INTO accounts (id, type, displayName) VALUES (1, 'LOCAL', 'This phone')")
            db.execSQL("INSERT INTO notes (id, accountId, title, content, folder, favourite, modified, state, readOnly, serverError, editCounter) VALUES (1, 1, 'T', 'Text ![](a.png)', '', 0, 5, 'SYNCED', 0, 0, 0)")
        }
        helper.runMigrationsAndValidate("schema-test-3.db", 3, true).use { db ->
            db.execSQL("INSERT INTO attachments (accountId, noteId, target, file, state, mimeType, size, created) VALUES (1, 1, 'a.png', 'f.png', 'DOWNLOADED', 'image/png', 3, 6)")
            db.query("SELECT n.content, a.target FROM notes n JOIN attachments a ON a.noteId = n.id").use { c ->
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals("Text ![](a.png)", c.getString(0))
                org.junit.Assert.assertEquals("a.png", c.getString(1))
            }
        }
    }

    /** 3 → 4 adds the task tables and columns; notes stay, tasks are off. */
    @Test
    fun version3To4AddsTasks() {
        helper.createDatabase("schema-test-4.db", 3).use { db ->
            db.execSQL("INSERT INTO accounts (id, type, displayName) VALUES (1, 'LOCAL', 'This phone')")
            db.execSQL("INSERT INTO notes (id, accountId, title, content, folder, favourite, modified, state, readOnly, serverError, editCounter) VALUES (1, 1, 'T', 'Text', '', 0, 5, 'SYNCED', 0, 0, 0)")
            db.execSQL("INSERT INTO sync_issues (accountId, noteId, kind, message, firstSeen) VALUES (1, 1, 'REFUSED', 'm', 1)")
        }
        helper.runMigrationsAndValidate("schema-test-4.db", 4, true).use { db ->
            db.execSQL("INSERT INTO task_lists (id, accountId, name, writable) VALUES (1, 1, 'Inbox', 1)")
            db.execSQL(
                """INSERT INTO tasks (accountId, listId, uid, ics, state, summary, description, done, priority, tags, hideSubtasks, repeats, hasAlarms, modified, editCounter, alarmsHandledUntil)
                   VALUES (1, 1, 'u', 'BEGIN:VCALENDAR', 'SYNCED', 'Task', '', 0, 0, '', 0, 0, 0, 1, 0, 0)""",
            )
            db.query("SELECT a.tasksOn, n.content, i.taskId, t.summary FROM accounts a JOIN notes n JOIN sync_issues i JOIN tasks t").use { c ->
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals(0, c.getInt(0))
                org.junit.Assert.assertEquals("Text", c.getString(1))
                org.junit.Assert.assertTrue(c.isNull(2))
                org.junit.Assert.assertEquals("Task", c.getString(3))
            }
        }
    }

    /** 4 → 5 adds who shared a list, moved tasks and creation times: lists and tasks stay as they were. */
    @Test
    fun version4To5KeepsTasks() {
        helper.createDatabase("schema-test-5.db", 4).use { db ->
            db.execSQL("INSERT INTO accounts (id, type, displayName) VALUES (1, 'LOCAL', 'This phone')")
            db.execSQL("INSERT INTO task_lists (id, accountId, name, writable) VALUES (1, 1, 'Inbox', 1)")
            db.execSQL(
                """INSERT INTO tasks (accountId, listId, uid, ics, state, summary, description, done, priority, tags, hideSubtasks, repeats, hasAlarms, modified, editCounter, alarmsHandledUntil)
                   VALUES (1, 1, 'u', 'BEGIN:VCALENDAR', 'SYNCED', 'Task', '', 0, 0, '', 0, 0, 0, 1, 0, 0)""",
            )
        }
        helper.runMigrationsAndValidate("schema-test-5.db", 5, true).use { db ->
            db.query("SELECT l.name, l.sharedBy, t.summary, t.movedToId, t.createdAt FROM task_lists l JOIN tasks t").use { c ->
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals("Inbox", c.getString(0))
                org.junit.Assert.assertTrue(c.isNull(1))
                org.junit.Assert.assertEquals("Task", c.getString(2))
                org.junit.Assert.assertTrue(c.isNull(3) && c.isNull(4))
            }
        }
    }

    /** 5 → 6 adds hidden lists: every list and task stays as it was, and no list is hidden. */
    @Test
    fun version5To6KeepsListsShown() {
        helper.createDatabase("schema-test-6.db", 5).use { db ->
            db.execSQL("INSERT INTO accounts (id, type, displayName) VALUES (1, 'NEXTCLOUD', 'alex')")
            db.execSQL("INSERT INTO task_lists (id, accountId, href, name, color, serverOrder, writable, syncToken, sharedBy) VALUES (1, 1, '/a/', 'Home', '#2E7D32', 3, 1, 'tok', 'Sam')")
            db.execSQL("INSERT INTO task_lists (id, accountId, name, writable) VALUES (2, 1, 'Phone', 1)")
            db.execSQL(
                """INSERT INTO tasks (accountId, listId, uid, ics, state, summary, description, done, priority, tags, hideSubtasks, repeats, hasAlarms, modified, editCounter, alarmsHandledUntil, createdAt)
                   VALUES (1, 1, 'u', 'BEGIN:VCALENDAR', 'DIRTY', 'Task', '', 0, 0, '', 0, 0, 0, 1, 2, 0, 5)""",
            )
        }
        // 7 adds "ring what was missed", also 0 for every list.
        helper.runMigrationsAndValidate("schema-test-6.db", 6, true).close()
        helper.runMigrationsAndValidate("schema-test-6.db", 7, true).close()
        // 8 adds "Keep reminding": empty for every task.
        helper.runMigrationsAndValidate("schema-test-6.db", 8, true).close()
        // 9 adds "this order is not sent yet": 0 for every list.
        helper.runMigrationsAndValidate("schema-test-6.db", 9, true).use { db ->
            db.query("SELECT href, name, color, serverOrder, syncToken, sharedBy, hidden + ringMissed + orderWaiting FROM task_lists ORDER BY id").use { c ->
                org.junit.Assert.assertEquals(2, c.count)
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals(listOf("/a/", "Home", "#2E7D32", "3", "tok", "Sam", "0"), (0..6).map { c.getString(it) })
                org.junit.Assert.assertTrue(c.moveToNext())
                org.junit.Assert.assertEquals("Phone", c.getString(1))
                org.junit.Assert.assertEquals(0, c.getInt(6))
            }
            db.query("SELECT summary, state, editCounter, createdAt, remindingFor FROM tasks").use { c ->
                org.junit.Assert.assertTrue(c.moveToFirst())
                org.junit.Assert.assertEquals(listOf("Task", "DIRTY", "2", "5"), (0..3).map { c.getString(it) })
                org.junit.Assert.assertTrue(c.isNull(4))
            }
        }
    }
}
