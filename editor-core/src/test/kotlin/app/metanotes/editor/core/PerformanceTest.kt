package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PerformanceTest {
    @Test
    fun analyse5000LineNoteUnder16ms() {
        val text = SampleNotes.large(5000)
        assertEquals(5000, text.count { it == '\n' })
        repeat(30) { MarkdownAnalyzer.analyze(text) } // warm up the JIT
        val times = (1..30).map { MarkdownAnalyzer.analyze(text).durationNanos / 1_000_000.0 }.sorted()
        val median = times[times.size / 2]
        println("analyze(5000 lines): median %.2f ms, min %.2f ms, max %.2f ms".format(median, times.first(), times.last()))
        assertTrue(median < 16.0, "median $median ms")
    }

    @Test
    fun largeNoteIsWellFormed() {
        val a = MarkdownAnalyzer.analyze(SampleNotes.large(5000))
        assertWellFormed(a)
        assertTrue(a.tables.isNotEmpty())
        val blocks = splitBlocks(a.text, a)
        assertEquals(a.text, blocks.joinToString("") { a.text.substring(it.start, it.end) })
    }
}
