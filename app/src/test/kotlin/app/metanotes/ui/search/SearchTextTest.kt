package app.metanotes.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    /** The text with its marks in [brackets], to compare at a glance. */
    private fun Highlighted.shown(): String {
        val sb = StringBuilder(text)
        for (r in marks.sortedByDescending { it.first }) {
            sb.insert(r.last + 1, ']')
            sb.insert(r.first, '[')
        }
        return sb.toString()
    }

    @Test fun termsAreWordsWithoutCaseOrAccents() {
        assertEquals(listOf("creme", "brulee"), SearchText.terms("  Crème BRÛLÉE! "))
        assertEquals(listOf("red", "lentil"), SearchText.terms("red, lentil red"))
        assertEquals(emptyList<String>(), SearchText.terms(" -*\"() "))
        // Search operators can't get in: only letters and digits are kept, in lower case.
        assertEquals("or* near* a1*", SearchText.indexQuery(SearchText.terms("OR \"NEAR\" a1*")))
        assertEquals(listOf("日本語"), SearchText.terms("日本語"))
    }

    @Test fun highlightMarksWordStartsOnly() {
        val t = SearchText.terms("lentil")
        assertEquals("200 g red [lentil]s, [Lentil] soup, prelentil", SearchText.highlight("200 g red lentils, Lentil soup, prelentil", t).shown())
        assertEquals("[Café] au lait, [cafe]", SearchText.highlight("Café au lait, cafe", SearchText.terms("café")).shown())
        // A decomposed accent (e + combining acute) stays with its letter.
        assertEquals("[Café]s", SearchText.highlight("Cafés", SearchText.terms("cafe")).shown())
        assertEquals("no match here", SearchText.highlight("no match here", t).shown())
    }

    @Test fun matchesAllNeedsEveryWord() {
        assertTrue(SearchText.matchesAll("Lentil soup", SearchText.terms("soup lent")))
        assertFalse(SearchText.matchesAll("Lentil soup", SearchText.terms("soup bread")))
    }

    @Test fun snippetIsTheFirstMatchingLineAsPlainText() {
        val note = "Lentil soup\n\n## Shopping\n- [ ] 1 onion, 2 carrots, 200 g **red lentils**, 1 l stock\n- [ ] bread"
        assertEquals("1 onion, 2 carrots, 200 g red [lentil]s, 1 l stock", SearchText.snippet(note, SearchText.terms("lentil")).shown())
        // Only the title matched: the first lines are shown, without marks.
        assertEquals("Shopping · 1 onion, 2 carrots, 200 g red lentils, 1 l stock · bread", SearchText.snippet(note, SearchText.terms("soup"), 200).shown())
        // A table row reads as its cells.
        assertEquals("Mon · [rice]", SearchText.snippet("Plan\n| Day | Food |\n|---|---|\n| Mon | rice |", SearchText.terms("rice")).shown())
    }

    @Test fun theLineWithMostWordsIsShown() {
        val note = "Test note 129\n\nLine one of note 129.\n- [ ] task 129\n- [x] done 129"
        assertEquals("[task] [12]9", SearchText.snippet(note, SearchText.terms("task 12")).shown())
    }

    @Test fun longLinesAreCutAroundTheMatch() {
        val words = (1..40).joinToString(" ") { "word$it" }
        val note = "Title\n$words basil red lentils and more $words"
        val s = SearchText.snippet(note, SearchText.terms("lentils"), maxLength = 60)
        assertTrue(s.text, s.text.startsWith("…") && s.text.endsWith("…"))
        assertTrue(s.text, s.text.length <= 62)
        assertEquals("lentils", s.text.substring(s.marks.single().first, s.marks.single().last + 1))
    }

    @Test fun emojiAndCrlfAreKept() {
        val s = SearchText.snippet("Trip\r\n👍 packed boots\r\n", SearchText.terms("boot"))
        assertEquals("👍 packed [boot]s", s.shown())
    }
}
