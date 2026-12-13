package app.metanotes.sync

import app.metanotes.backend.NoteChanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "who changed what" rules, as tables of cases. */
class ConflictRulesTest {
    private fun v(content: String, folder: String = "", favourite: Boolean = false) = NoteVersion(content, folder, favourite)
    private fun b(content: String?, folder: String? = "", favourite: Boolean? = false) = BaseVersion(content, folder, favourite)

    // ---- text ----

    private data class TextCase(val base: String?, val phone: String, val server: String, val result: String, val copy: Boolean)

    @Test
    fun textDecisions() {
        val cases = listOf(
            // Only the phone changed: the phone's text is sent again.
            TextCase("a", "a phone", "a", "a phone", false),
            // Only the server changed: the server's text is taken.
            TextCase("a", "a", "a server", "a server", false),
            // Both made the same change: nothing to keep twice.
            TextCase("a", "same", "same", "same", false),
            // Both changed: the server's text, and the phone's kept as a copy.
            TextCase("a", "a phone", "a server", "a server", true),
            // Base unknown (an old dirty note): differing texts count as both changed.
            TextCase(null, "phone", "server", "server", true),
            TextCase(null, "same", "same", "same", false),
            // Tricky text is compared byte for byte: CRLF vs LF is a change, emoji and empty notes work.
            TextCase("x\ny", "x\r\ny", "x\ny", "x\r\ny", false),
            TextCase("x\ny", "x\r\ny", "x\nY", "x\nY", true),
            TextCase("😀", "😀😀", "😀", "😀😀", false),
            TextCase("", "", "new on the server", "new on the server", false),
            TextCase("text", "", "text", "", false), // emptied on the phone: sent as empty
            TextCase("text", "", "other", "other", true), // emptied here, changed there: the empty version is still kept
        )
        for (c in cases) {
            val m = ConflictRules.merge(b(c.base), v(c.phone), v(c.server), serverReadOnly = false)
            assertEquals("$c", c.result, m.result.content)
            assertEquals("$c", c.copy, m.keepPhoneCopy)
        }
    }

    @Test
    fun readOnlyOnTheServerKeepsThePhoneTextAsACopy() {
        val m = ConflictRules.merge(b("a"), v("a phone", folder = "Mine"), v("a"), serverReadOnly = true)
        assertEquals("a", m.result.content)
        assertEquals("", m.result.folder)
        assertTrue(m.keepPhoneCopy)
        // Only the favourite changed: no copy needed, and the favourite still goes through.
        val fav = ConflictRules.merge(b("a"), v("a", favourite = true), v("a"), serverReadOnly = true)
        assertFalse(fav.keepPhoneCopy)
        assertTrue(fav.result.favourite)
    }

    // ---- folder and favourite, each on its own ----

    @Test
    fun folderAndFavouriteAreMergedPartByPart() {
        val base = b("text", "Home", false)
        // Phone moved it, server changed the text: both changes survive, no copy.
        val a = ConflictRules.merge(base, v("text", "Work", false), v("text changed", "Home", false), false)
        assertEquals(v("text changed", "Work", false), a.result)
        assertFalse(a.keepPhoneCopy)
        // Server moved it and starred it, phone changed the text.
        val c = ConflictRules.merge(base, v("mine", "Home", false), v("text", "Ideas", true), false)
        assertEquals(v("mine", "Ideas", true), c.result)
        // Both moved it to different folders: the server's folder.
        val d = ConflictRules.merge(base, v("text", "Work", false), v("text", "Ideas", false), false)
        assertEquals("Ideas", d.result.folder)
        // Both changed the favourite the same way.
        val e = ConflictRules.merge(base, v("text", "Home", true), v("text", "Home", true), false)
        assertTrue(e.result.favourite)
    }

    // ---- what is sent ----

    @Test
    fun onlyChangedPartsAreSent() {
        val base = b("Title\nbody", "Home", false)
        assertEquals(NoteChanges(content = "Title\nnew body"), ConflictRules.changesToSend(v("Title\nnew body", "Home"), base, false))
        assertEquals(
            NoteChanges(content = "New title\nbody", title = "New title"),
            ConflictRules.changesToSend(v("New title\nbody", "Home"), base, false),
        )
        assertEquals(NoteChanges(folder = "Work"), ConflictRules.changesToSend(v("Title\nbody", "Work"), base, false))
        assertEquals(NoteChanges(favourite = true), ConflictRules.changesToSend(v("Title\nbody", "Home", true), base, false))
        assertTrue(ConflictRules.changesToSend(v("Title\nbody", "Home"), base, false).isEmpty)
        // Read-only: only the favourite.
        assertEquals(NoteChanges(favourite = true), ConflictRules.changesToSend(v("changed", "Work", true), base, true))
        // Unknown base: everything.
        val all = ConflictRules.changesToSend(v("# Hi\nthere", "Home"), BaseVersion(null, null, null), false)
        assertEquals(NoteChanges("# Hi\nthere", "Hi", "Home", false), all)
    }

    @Test
    fun newNotes() {
        assertEquals(NoteChanges("# Groceries\n- [ ] milk", "Groceries", "Home", null), ConflictRules.forCreate(v("# Groceries\n- [ ] milk", "Home")))
        assertEquals(NoteChanges("---", null, "", true), ConflictRules.forCreate(v("---", "", true)))
    }

    // ---- when to try again ----

    @Test
    fun whichResultsAreRetried() {
        assertTrue(SyncWork.retryable(SyncResult.Failed(SyncFailure.OFFLINE)))
        assertTrue(SyncWork.retryable(SyncResult.Failed(SyncFailure.LOCKED)))
        assertTrue(SyncWork.retryable(SyncResult.Failed(SyncFailure.SERVER)))
        assertTrue(SyncWork.retryable(SyncResult.Done(3, notSent = 1)))
        assertFalse(SyncWork.retryable(SyncResult.Done(3)))
        assertFalse(SyncWork.retryable(SyncResult.Failed(SyncFailure.LOGIN)))
        assertFalse(SyncWork.retryable(SyncResult.Failed(SyncFailure.UNTRUSTED)))
        assertFalse(SyncWork.retryable(SyncResult.Failed(SyncFailure.LOCAL_NETWORK)))
        assertFalse(SyncWork.retryable(SyncResult.NothingNew))
    }
}
