package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * GitHub's shared machines are slower, and not equally fast each time: there the time limits are 4 times as wide, to
 * notice only something gone badly slow. The real limits hold on a PC.
 */
internal val slack = if (System.getenv("CI") == "true") 4.0 else 1.0

class PerformanceTest {
    @Test
    fun analyse5000LineNoteUnder16ms() {
        val text = SampleNotes.large(5000)
        assertEquals(5000, text.count { it == '\n' })
        repeat(30) { MarkdownAnalyzer.analyze(text) } // warm up the JIT
        val times = (1..30).map { MarkdownAnalyzer.analyze(text).durationNanos / 1_000_000.0 }.sorted()
        val median = times[times.size / 2]
        println("analyze(5000 lines): median %.2f ms, min %.2f ms, max %.2f ms".format(median, times.first(), times.last()))
        assertTrue(median < 16.0 * slack, "median $median ms")
    }

    /** The lit buttons are worked out after every keystroke and cursor move: that must not be felt in a long note. */
    @Test
    fun activeStylesIn5000LineNoteUnder1ms() {
        val a = MarkdownAnalyzer.analyze(SampleNotes.large(5000))
        val places = (0 until 2000).map { it * (a.text.length / 2000) }
        repeat(5) { places.forEach { Formatting.active(a, it, it) } }
        val t0 = System.nanoTime()
        places.forEach { Formatting.active(a, it, it) }
        val ms = (System.nanoTime() - t0) / 1e6 / places.size
        val t1 = System.nanoTime()
        Formatting.active(a, 0, a.text.length)
        println("active styles (5000 lines): %.3f ms at a cursor, %.2f ms for the whole note selected".format(ms, (System.nanoTime() - t1) / 1e6))
        assertTrue(ms < 1.0 * slack, "$ms ms")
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
