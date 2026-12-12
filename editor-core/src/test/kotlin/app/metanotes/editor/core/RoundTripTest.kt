package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoundTripTest {
    @Test
    fun corpusDecodesAndEncodesToTheSameBytes() {
        val bytes = corpusBytes()
        assertContentEquals(bytes, String(bytes, Charsets.UTF_8).toByteArray(Charsets.UTF_8))
    }

    @Test
    fun analysingNeverChangesTheText() {
        val text = corpusText()
        val analysis = MarkdownAnalyzer.analyze(text)
        assertEquals(text, analysis.text)
        assertWellFormed(analysis)
        assertTrue(analysis.checkboxes.size >= 3, "corpus checkboxes found: ${analysis.checkboxes.size}")
    }

    @Test
    fun togglingChangesOnlyTheToggledCharacter() {
        val original = corpusText()
        val doc = NoteDocument(original)
        val count = doc.analysis.checkboxes.size
        for (i in 0 until count) {
            val before = doc.text
            val cb = doc.analysis.checkboxes[i]
            doc.toggleCheckbox(cb)
            val after = doc.text
            assertEquals(before.length, after.length)
            val diffs = before.indices.filter { before[it] != after[it] }
            assertEquals(listOf(cb.toggleOffset), diffs, "checkbox $i")
            // Toggle back.
            doc.toggleCheckbox(doc.analysis.checkboxes[i])
        }
        // A toggled-back capital X becomes a lowercase x: the one documented change. Undo restores it exactly.
        while (doc.canUndo) doc.undo()
        assertEquals(original, doc.text)
        assertTrue(RoundTrip.compare(original, doc.text).identical)
    }

    @Test
    fun blocksJoinBackToTheCorpus() {
        val text = corpusText()
        val analysis = MarkdownAnalyzer.analyze(text)
        val blocks = splitBlocks(text, analysis)
        assertEquals(text, blocks.joinToString("") { text.substring(it.start, it.end) })
        assertTrue(blocks.any { it is TableBlock })
    }

    @Test
    fun roundTripReportsTheFirstDifference() {
        val r = RoundTrip.compare("abc", "abd")
        assertEquals(false, r.identical)
        assertEquals(2, r.firstDifference)
        assertEquals(3, RoundTrip.compare("abc", "abcd").firstDifference)
        assertTrue(RoundTrip.compare("é", "é").identical)
    }
}
