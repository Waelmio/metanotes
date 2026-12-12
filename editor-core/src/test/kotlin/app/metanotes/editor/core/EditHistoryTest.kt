package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class EditHistoryTest {
    private var now = 0L
    private fun doc(text: String) = NoteDocument(text, clock = { now })

    private fun NoteDocument.type(s: String) {
        for (c in s) {
            val pos = cursor
            replace(pos, pos, c.toString())
            cursor = pos + 1
            now += 100
        }
    }

    private var cursor = 0

    @Test
    fun quickTypingIsOneUndoStep() {
        val d = doc("")
        cursor = 0
        d.type("hello")
        assertEquals("hello", d.text)
        d.undo()
        assertEquals("", d.text)
        assertFalse(d.canUndo)
    }

    @Test
    fun aPauseStartsANewStep() {
        val d = doc("")
        cursor = 0
        d.type("one")
        now += 5000
        d.type(" two")
        d.undo()
        assertEquals("one", d.text)
        d.undo()
        assertEquals("", d.text)
    }

    @Test
    fun aLineBreakStartsANewStep() {
        val d = doc("")
        cursor = 0
        d.type("ab")
        d.type("\n")
        d.type("cd")
        d.undo()
        assertEquals("ab\n", d.text)
        d.undo()
        assertEquals("ab", d.text)
    }

    @Test
    fun typingThenBackspaceMerges() {
        val d = doc("x")
        cursor = 1
        d.type("abc")
        d.replace(3, 4, "") // backspace the "c"
        assertEquals("xab", d.text)
        d.undo()
        assertEquals("x", d.text)
    }

    @Test
    fun compositionReplacingAWordMerges() {
        // Keyboards replace the word being composed again and again.
        val d = doc("Hi ")
        d.replace(3, 3, "th")
        now += 50
        d.replace(3, 5, "the")
        now += 50
        d.replace(3, 6, "there")
        assertEquals("Hi there", d.text)
        d.undo()
        assertEquals("Hi ", d.text)
    }

    @Test
    fun checkboxToggleIsItsOwnStep() {
        val d = doc("- [ ] a\n")
        cursor = 8
        d.type("b")
        d.toggleCheckbox(d.analysis.checkboxes.single())
        assertEquals("- [x] a\nb", d.text)
        d.undo()
        assertEquals("- [ ] a\nb", d.text)
        d.undo()
        assertEquals("- [ ] a\n", d.text)
    }

    @Test
    fun redoIsClearedByANewEdit() {
        val d = doc("abc")
        d.replace(3, 3, "d")
        d.undo()
        d.replace(0, 0, "z")
        assertNull(d.redo())
    }

    @Test
    fun typingThenDeletingAllLeavesNothingToUndo() {
        val d = doc("")
        d.replace(0, 0, "a")
        d.replace(0, 1, "")
        assertFalse(d.canUndo)
    }

    @Test
    fun aJoinedFixUpIsUndoneTogetherWithTheTyping() {
        val doc = NoteDocument("| a |\n|---|\n", clock = FakeClock()::tick)
        doc.replace(doc.text.length, doc.text.length, "x")
        doc.apply(TextEdit(doc.text.length - 1, "", "\n"), joinPrevious = true)
        assertEquals("| a |\n|---|\n\nx", doc.text)
        doc.undo()
        assertEquals("| a |\n|---|\n", doc.text)
        kotlin.test.assertFalse(doc.canUndo)
    }
}
