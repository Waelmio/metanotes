package app.metanotes.editor.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import kotlin.test.assertTrue

/** The partial re-analysis after an edit must always give the same result as analysing the whole note again. */
class IncrementalAnalysisTest {
    /** Set the environment variable EDITOR_FUZZ_SCALE (for example 10) for a longer run. */
    private val scale = System.getenv("EDITOR_FUZZ_SCALE")?.toIntOrNull() ?: 1
    private val snippets = listOf(
        "a", " ", "\n", "\n\n", "**", "_", "`", "~~", "# ", "## ", "- ", "- [ ] ", "- [x] ", "1. ", "> ",
        "```", "```\n", "~~~\n", "---\n", "***\n", " - - -  \n", "===\n", "| a | b |\n", "|---|---|\n", "| 1 | 2 |\n", "[x](y)", "![](a.png)\n", "![b](c d.png)", "<b>",
        "<div>\n", "    ", "\t", "\r\n", "\uD83D\uDC4D", "word ", "**bold** ", "\\", "|", "[", "]", "(", ")",
    )

    private fun canonical(a: Analysis): List<String> {
        val out = ArrayList<String>()
        a.styles.sortedWith(compareBy({ it.start }, { it.end }, { it.kind })).forEach { out.add("S$it") }
        a.markers.sortedWith(compareBy({ it.start }, { it.end })).forEach { out.add("M$it") }
        a.checkboxes.sortedBy { it.start }.forEach { out.add("C$it") }
        a.tables.sortedBy { it.start }.forEach { out.add("T$it") }
        a.fences.sortedBy { it.start }.forEach { out.add("F$it") }
        a.indents.sortedBy { it.start }.forEach { out.add("I$it") }
        a.breaks.sortedBy { it.start }.forEach { out.add("D$it") }
        a.images.sortedBy { it.start }.forEach { out.add("P$it") }
        a.topBlocks.forEach { out.add("B$it") }
        return out
    }

    private fun String.visible() = replace("\r", "␍").replace("\t", "⇥").replace("\n", "⏎\n")

    private fun randomEdit(text: String, rnd: Random): TextEdit {
        val pos = rnd.nextInt(text.length + 1)
        return when (rnd.nextInt(4)) {
            0 -> { // delete a short range
                val end = (pos + rnd.nextInt(1, 12)).coerceAtMost(text.length)
                TextEdit(pos, text.substring(pos, end), "")
            }
            1 -> { // replace
                val end = (pos + rnd.nextInt(0, 6)).coerceAtMost(text.length)
                TextEdit(pos, text.substring(pos, end), snippets.random(rnd))
            }
            else -> TextEdit(pos, "", snippets.random(rnd)) // insert
        }
    }

    private fun runRandomEdits(start: String, seed: Int, steps: Int): Int {
        val rnd = Random(seed)
        var analysis = MarkdownAnalyzer.analyze(start)
        var text = start
        var partial = 0
        repeat(steps) { step ->
            var edit = randomEdit(text, rnd)
            // Never split a surrogate pair or a CRLF: a keyboard does not do that either.
            if (edit.offset in 1 until text.length && text[edit.offset - 1].isHighSurrogate()) edit = TextEdit(edit.offset + 1, "", edit.inserted)
            val end = edit.offset + edit.removed.length
            if (end in 1 until text.length && text[end - 1].isHighSurrogate()) return@repeat
            val newText = edit.applyTo(text)
            val updated = MarkdownAnalyzer.update(analysis, edit, newText)
            val full = MarkdownAnalyzer.analyze(newText)
            if (!updated.isFull) partial++
            val want = canonical(full)
            val got = canonical(updated)
            if (want != got) {
                val missing = want - got.toSet()
                val extra = got - want.toSet()
                fail(
                    "seed $seed step $step edit $edit region ${updated.changedStart}..${updated.changedEnd}\n" +
                        "missing: $missing\nextra: $extra\nOLD:\n${text.visible()}\nNEW:\n${newText.visible()}",
                )
            }
            text = newText
            analysis = updated
        }
        return partial
    }

    @Test
    fun randomEditsOnTheLargeNote() {
        val start = SampleNotes.large(400)
        var partial = 0
        for (seed in 1..40 * scale) partial += runRandomEdits(start, seed, 60)
        assertTrue(partial > 1000, "most edits should be re-analysed partially, was $partial")
    }

    @Test
    fun randomEditsOnTheCorpus() {
        // The corpus has link reference definitions, so it always takes the full path; this checks the fallback.
        for (seed in 1..10) runRandomEdits(corpusText(), seed, 40)
    }

    @Test
    fun randomEditsOnSmallNotes() {
        val notes = listOf(
            "# A\n\npara\n\n- [ ] t\n- [x] u\n\n> q\n\ntext **b**\n\n| a |\n|---|\n| 1 |\n\nend\n",
            "one\ntwo\nthree\n\n```\ncode\n```\n\nfour\n\n---\n\nfive _i_\n",
            "* a\n* b\n\n  c\n\n1. x\n2. y\n\nTitle\n-----\n\n<div>\nhtml\n</div>\n\nafter\n",
        )
        for ((i, n) in notes.withIndex()) for (seed in 1..60 * scale) runRandomEdits(n.repeat(4), seed * 31 + i, 50)
    }

    @Test
    fun typingIntoTheLargeNoteIsFast() {
        var text = SampleNotes.large(5000)
        var analysis = MarkdownAnalyzer.analyze(text)
        val pos = text.indexOf("First ordered item") + 5
        repeat(200) { MarkdownAnalyzer.update(analysis, TextEdit(pos, "", "x"), text.substring(0, pos) + "x" + text.substring(pos)) }
        val times = ArrayList<Double>()
        for (i in 0 until 50) {
            val edit = TextEdit(pos + i, "", "x")
            text = edit.applyTo(text)
            analysis = MarkdownAnalyzer.update(analysis, edit, text)
            assertTrue(!analysis.isFull)
            times.add(analysis.durationNanos / 1e6)
        }
        times.sort()
        println("update() per keystroke on 5000 lines: median %.3f ms".format(times[times.size / 2]))
        assertTrue(times[times.size / 2] < 2.0 * slack)
    }
}
