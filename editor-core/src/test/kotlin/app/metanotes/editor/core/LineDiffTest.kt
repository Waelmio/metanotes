package app.metanotes.editor.core

import app.metanotes.editor.core.LineDiff.Changed
import app.metanotes.editor.core.LineDiff.Same
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LineDiffTest {
    @Test
    fun sameTextIsOneSameRun() {
        assertEquals(listOf(Same(listOf("a", "b", ""))), LineDiff.compare("a\nb\n", "a\nb\n"))
        assertEquals(listOf(Same(listOf(""))), LineDiff.compare("", ""))
    }

    @Test
    fun theMockupsGroceryList() {
        val phone = "- [ ] Oat milk\n- [ ] Coffee beans, *the dark roast*\n- [x] Rice\n- [ ] Basil, if it looks fresh"
        val server = "- [ ] Oat milk\n- [ ] Eggs (6)\n- [x] Rice"
        assertEquals(
            listOf(
                Same(listOf("- [ ] Oat milk")),
                Changed(listOf("- [ ] Eggs (6)"), listOf("- [ ] Coffee beans, *the dark roast*")),
                Same(listOf("- [x] Rice")),
                Changed(emptyList(), listOf("- [ ] Basil, if it looks fresh")),
            ),
            LineDiff.compare(server, phone),
        )
    }

    @Test
    fun addedAndRemovedAtTheEnds() {
        assertEquals(listOf(Changed(listOf("new"), emptyList()), Same(listOf("a", "b"))), LineDiff.compare("new\na\nb", "a\nb"))
        assertEquals(listOf(Same(listOf("a", "b")), Changed(emptyList(), listOf("c"))), LineDiff.compare("a\nb", "a\nb\nc"))
        assertEquals(listOf(Changed(listOf(""), listOf("x"))), LineDiff.compare("", "x"))
    }

    @Test
    fun aCarriageReturnStaysWithItsLine() {
        val parts = LineDiff.compare("a\r\nb", "a\nb")
        assertEquals(listOf(Changed(listOf("a\r"), listOf("a")), Same(listOf("b"))), parts)
    }

    @Test
    fun bothTextsComeBackFromTheParts() {
        val r = Random(7)
        repeat(500) {
            val a = randomText(r)
            val b = randomText(r)
            val parts = LineDiff.compare(a, b)
            assertEquals(a, firstOf(parts), "first of\n$a\n---\n$b")
            assertEquals(b, secondOf(parts), "second of\n$a\n---\n$b")
            // The fewest changed lines: as many shared lines as the longest common subsequence.
            val shared = parts.filterIsInstance<Same>().sumOf { it.lines.size }
            assertEquals(lcs(LineDiff.lines(a), LineDiff.lines(b)), shared)
            // No two runs of the same kind in a row.
            for (i in 1 until parts.size) assertTrue(parts[i]::class != parts[i - 1]::class)
        }
    }

    @Test
    fun veryDifferentLongTextsStillComeBack() {
        val a = (1..5000).joinToString("\n") { "a$it" }
        val b = (1..5000).joinToString("\n") { "b$it" }
        val parts = LineDiff.compare("top\n$a\nend", "top\n$b\nend")
        assertEquals(3, parts.size)
        assertEquals("top\n$a\nend", firstOf(parts))
        assertEquals("top\n$b\nend", secondOf(parts))
    }

    @Test
    fun combineKeepsEveryLineOfBoth() {
        val server = "Groceries\n- [ ] Oat milk\n- [ ] Eggs (6)\n- [x] Rice\n"
        val phone = "Groceries\n- [ ] Oat milk\n- [ ] Coffee beans\n- [x] Rice\n- [ ] Basil\n"
        assertEquals(
            "Groceries\n- [ ] Oat milk\n- [ ] Coffee beans\n- [ ] Eggs (6)\n- [x] Rice\n- [ ] Basil\n",
            LineDiff.combine(server, phone),
        )
        assertEquals("same\r\ntext 😀", LineDiff.combine("same\r\ntext 😀", "same\r\ntext 😀"))
        val r = Random(11)
        repeat(200) {
            val a = randomText(r)
            val b = randomText(r)
            val all = LineDiff.lines(LineDiff.combine(a, b))
            for (l in LineDiff.lines(a) + LineDiff.lines(b)) assertTrue(l in all)
        }
    }

    private fun randomText(r: Random): String =
        List(r.nextInt(0, 12)) { listOf("a", "b", "c", "", "- [ ] d", "e\r")[r.nextInt(6)] }.joinToString("\n")

    private fun firstOf(parts: List<LineDiff.Part>) = parts.flatMap { if (it is Same) it.lines else (it as Changed).first }.joinToString("\n")
    private fun secondOf(parts: List<LineDiff.Part>) = parts.flatMap { if (it is Same) it.lines else (it as Changed).second }.joinToString("\n")

    private fun lcs(a: List<String>, b: List<String>): Int {
        val t = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            t[i][j] = if (a[i] == b[j]) t[i + 1][j + 1] + 1 else maxOf(t[i + 1][j], t[i][j + 1])
        }
        return t[0][0]
    }
}
