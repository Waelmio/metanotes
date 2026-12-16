package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownAnalyzerTest {
    private fun analyze(s: String) = MarkdownAnalyzer.analyze(s).also { assertWellFormed(it) }

    @Test
    fun atxHeading() {
        val a = analyze("## Title ##\n")
        assertEquals(listOf(MarkerRange(0, 3, 0), MarkerRange(8, 11, 0)), a.markers)
        assertEquals(listOf("## Title ##"), a.styleTexts(StyleKind.HEADING2))
    }

    @Test
    fun onlyATopHeadingOnTheFirstLineIsTheTitle() {
        assertTrue(analyze("# Title\ntext").startsWithHeading1())
        for (s in listOf("", "Title\ntext", "Title", "## Title\ntext", "text\n# Title", "\n# Title", "#Title")) {
            assertEquals(false, analyze(s).startsWithHeading1(), s)
        }
    }

    @Test
    fun setextHeadingHasNoHiddenMarkers() {
        val a = analyze("Title\n=====\n")
        assertTrue(a.markers.isEmpty())
        assertEquals(listOf("Title"), a.styleTexts(StyleKind.HEADING1))
        assertEquals(listOf("====="), a.styleTexts(StyleKind.SYNTAX))
    }

    @Test
    fun emphasisStrongStrikeAndCode() {
        val a = analyze("a **b** _c_ ~~d~~ `e` __f__\n")
        assertEquals(listOf("**", "**", "_", "_", "~~", "~~", "`", "`", "__", "__"), a.markerTexts())
        assertEquals(listOf("**b**", "__f__"), a.styleTexts(StyleKind.BOLD))
        assertEquals(listOf("_c_"), a.styleTexts(StyleKind.ITALIC))
        assertEquals(listOf("~~d~~"), a.styleTexts(StyleKind.STRIKETHROUGH))
        assertEquals(listOf("`e`"), a.styleTexts(StyleKind.INLINE_CODE))
        assertEquals(MarkerRange(2, 4, 0), a.markers.first())
    }

    @Test
    fun nestedEmphasis() {
        val a = analyze("**bold _both_ bold**")
        assertEquals(listOf("**", "**", "_", "_"), a.markerTexts())
        assertEquals(listOf(0, 18, 7, 12), a.markers.map { it.start })
    }

    @Test
    fun links() {
        val a = analyze("see [text](https://x.y \"t\") and ![alt](i.png) and <https://a.b>\n")
        assertEquals(listOf("[", "](https://x.y \"t\")", "![", "](i.png)", "<", ">"), a.markerTexts())
        assertEquals(listOf("text", "alt", "https://a.b"), a.styleTexts(StyleKind.LINK))
    }

    @Test
    fun referenceLink() {
        val a = analyze("[text][ref]\n\n[ref]: https://x.y\n")
        assertEquals(listOf("[", "][ref]"), a.markerTexts())
    }

    @Test
    fun blockQuoteMarkers() {
        val a = analyze("> one\n> > two\n")
        assertEquals(listOf("> ", "> ", "> "), a.markerTexts())
        assertEquals(listOf(0, 6, 8), a.markers.map { it.start })
    }

    @Test
    fun checkboxes() {
        val a = analyze("- [ ] todo\n- [x] done\n1. [X] ordered\n- plain\n")
        assertEquals(3, a.checkboxes.size)
        val (c1, c2, c3) = a.checkboxes
        assertEquals(CheckboxRange(0, 6, false, 3, 0), c1)
        assertEquals(CheckboxRange(11, 17, true, 14, 1), c2)
        assertEquals("1. [X] ", a.text.substring(c3.start, c3.end))
        assertTrue(c3.checked)
        assertEquals(listOf("-"), a.styleTexts(StyleKind.LIST_MARKER))
    }

    @Test
    fun checkboxNotHiddenWhenNotATask() {
        val a = analyze("- [a] not a task\n")
        assertTrue(a.checkboxes.isEmpty())
    }

    @Test
    fun crlfOffsetsAreSourceOffsets() {
        val text = "# A\r\n**b**\r\n- [ ] c\r\n"
        val a = analyze(text)
        assertEquals(listOf(MarkerRange(0, 2, 0), MarkerRange(5, 7, 1), MarkerRange(8, 10, 1)), a.markers)
        assertEquals(CheckboxRange(12, 18, false, 15, 2), a.checkboxes.single())
    }

    @Test
    fun emojiDoesNotShiftOffsets() {
        val text = "\uD83D\uDC4D **b**"
        val a = analyze(text)
        assertEquals(listOf(3, 6), a.markers.map { it.start })
    }

    @Test
    fun codeBlocksHideOnlyTheirFences() {
        val a = analyze("```\n**x**\n```\n")
        assertEquals(listOf("```", "```"), a.markerTexts())
        assertEquals(listOf("```\n**x**\n```"), a.styleTexts(StyleKind.CODE_BLOCK))
        assertTrue(a.styleTexts(StyleKind.SYNTAX).isEmpty())
    }

    @Test
    fun nestedListItemsReportTheirIndentAndDepth() {
        val text = "- [ ] top\n  - [ ] sub\n    - deeper\n- next\n\npara\n\n   - top with spaces\n> - quoted\n>   - quoted sub\n"
        val a = analyze(text)
        assertEquals(
            listOf("  " to 1, "    " to 2, "   " to 1),
            a.indents.map { text.substring(it.start, it.end) to it.depth },
        )
        assertEquals(listOf(1, 2, 9), a.indents.map { it.line })
    }

    @Test
    fun picturesAloneOnTheirLine() {
        val text = "Title\n\n![](.attachments.12/IMG_1.jpg)\n  ![a \\] b](pic%20one.png \"t\")  \ntext ![](inline.png)\n- ![](in-list.png)\n> ![](quoted.png)\n![](a.png)![](b.png)\n\n| ![](cell.png) |\n|---|\n\n![](data:image/png;base64,iVBOR=)"
        val a = analyze(text)
        assertEquals(
            listOf(".attachments.12/IMG_1.jpg", "pic%20one.png", "data:image/png;base64,iVBOR="),
            a.images.map { it.target },
        )
        assertEquals(listOf("![](.attachments.12/IMG_1.jpg)", "![a \\] b](pic%20one.png \"t\")"), a.images.take(2).map { text.substring(it.start, it.end) })
        assertEquals(listOf(2, 3, 12), a.images.map { it.line })
        assertWellFormed(a)
        // The picture's symbols stay markers, so the cursor line shows the Markdown.
        assertTrue(a.markerTexts().contains("![") && a.markerTexts().contains("](.attachments.12/IMG_1.jpg)"))
    }

    @Test
    fun dividersAreReportedWithTheirLine() {
        val text = "Intro\n\n---\n\n  * * *  \r\n___\n> ---\nend\n\nTitle\n---\n\n```\n---\n```\n\n---"
        val a = analyze(text)
        assertEquals(
            listOf("---", "  * * *  ", "___", "---", "---"),
            a.breaks.map { text.substring(it.start, it.end) },
        )
        assertEquals(listOf(2, 4, 5, 6, 16), a.breaks.map { it.line })
        // A divider stays muted syntax (shown while the cursor is on it); a setext underline is not a divider.
        assertEquals(listOf("---", "  * * *  ", "___", "---", "---", "---"), a.styleTexts(StyleKind.SYNTAX))
        assertWellFormed(a)
        assertTrue(analyze("Title\n---\n").breaks.isEmpty())
        assertTrue(analyze("    ---\n").breaks.isEmpty()) // indented code
    }

    @Test
    fun codeFencesCoverTheirWholeLines() {
        val text = "Run:\n  ```kotlin title=x\ncode\n~~~~\n  ```\nafter"
        val a = analyze(text)
        assertEquals(listOf("  ```kotlin title=x\n", "  ```\n"), a.fences.map { text.substring(it.start, it.end) })
        assertEquals(listOf("kotlin", ""), a.fences.map { it.language })
        assertEquals(listOf(1, 4), a.fences.map { it.line })
        assertEquals(listOf("  ```kotlin title=x", "  ```"), a.markerTexts())
        // A closing fence on the last line has no line break; an unclosed block has no closing fence.
        assertEquals(listOf("~~~"), analyze("~~~\nx\n~~~").fences.map { "~~~\nx\n~~~".substring(it.start, it.end) }.drop(1))
        assertEquals(1, analyze("```\nnever closed").fences.size)
    }

    @Test
    fun tableCells() {
        val text = "| a | b \\| c |\n|---|---|\n| 1 |  |\n"
        val a = analyze(text)
        val t = a.tables.single()
        assertTrue(t.topLevel)
        assertEquals(3, t.rows.size)
        assertEquals(listOf("a", "b \\| c"), t.rows[0].cells.map { text.substring(it.start, it.end) })
        assertTrue(t.rows[1].isDelimiter)
        assertEquals(listOf("1", ""), t.rows[2].cells.map { text.substring(it.start, it.end) })
    }

    @Test
    fun corpusMarkersAreSane() {
        val a = analyze(corpusText())
        // __bold__ is bold, ==x== is not syntax: nothing inside "==highlight==" is hidden.
        val hl = a.text.indexOf("==highlight==")
        assertTrue(a.markers.none { it.start >= hl && it.end <= hl + 13 })
        assertTrue(a.tables.isNotEmpty())
    }
}
