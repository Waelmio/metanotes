package app.metanotes.editor.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every formatting command, written as before → after. In the strings, `‸` is the cursor and `«…»` a selection;
 * the result shows where the cursor or selection ends up. Every case also checks that undoing the change (as one
 * undo step of a [NoteDocument]) gives back the identical text.
 */
class FormattingTest {
    private fun parse(input: String): Triple<String, Int, Int> {
        val c = input.indexOf('‸')
        if (c >= 0) return Triple(input.removeRange(c, c + 1), c, c)
        val s = input.indexOf('«')
        val e = input.indexOf('»') - 1
        require(s >= 0 && e >= s) { "no cursor or selection in: $input" }
        return Triple(input.replace("«", "").replace("»", ""), s, e)
    }

    private fun render(text: String, s: Int, e: Int): String =
        if (s == e) text.substring(0, s) + "‸" + text.substring(s)
        else text.substring(0, s) + "«" + text.substring(s, e) + "»" + text.substring(e)

    /** Runs [command] on [input]; null when it does nothing. Checks undo gives back the identical text. */
    private fun run(input: String, command: FormatCommand): String? {
        val (text, s, e) = parse(input)
        val r = Formatting.apply(text, command, s, e) ?: return null
        val out = r.edit.applyTo(text)
        assertTrue(r.selectionStart in 0..out.length && r.selectionEnd in r.selectionStart..out.length, "selection out of range")
        val doc = NoteDocument(text)
        assertTrue(doc.apply(r.edit, mergeable = false))
        assertEquals(out, doc.text)
        doc.undo()
        assertEquals(text, doc.text, "undo must give back the identical text")
        doc.redo()
        assertEquals(out, doc.text)
        assertWellFormed(MarkdownAnalyzer.analyze(out))
        return render(out, r.selectionStart, r.selectionEnd)
    }

    private fun check(before: String, command: FormatCommand, after: String) = assertEquals(after, run(before, command), "$command on: $before")

    private val table = "| a | b |\n|---|---|\n"

    @Test
    fun anUnderlinedHeadingLosesItsUnderline() {
        check("Ti‸tle\n===\ntext", FormatCommand.HEADING1, "Ti‸tle\ntext")
        check("Ti‸tle\n---\ntext", FormatCommand.HEADING3, "### Ti‸tle\ntext")
        check("Ti‸tle\n===", FormatCommand.HEADING, "## Ti‸tle")
    }

    @Test
    fun anEmptyPairComesOffAgain() {
        check("a **‸** b", FormatCommand.BOLD, "a ‸ b")
        check("a **‸** b", FormatCommand.ITALIC, "a ***‸*** b")
        check("a ***‸*** b", FormatCommand.BOLD, "a *‸* b")
        check("a `‸` b", FormatCommand.CODE, "a ‸ b")
        check("> ‸", FormatCommand.QUOTE, "‸")
    }

    // ---- bold, italic, strikethrough, code ----

    @Test
    fun insertImagePutsThePictureOnItsOwnLine() {
        fun ins(text: String, at: Int): Pair<String, Int> {
            val r = Formatting.insertImage(MarkdownAnalyzer.analyze(text), at, at, ".attachments.new/IMG_1.jpg")!!
            val out = r.edit.applyTo(text)
            assertEquals(text, TextEdit(r.edit.offset, r.edit.inserted, r.edit.removed).applyTo(out), "undo gives the text back")
            return out to r.selectionEnd
        }
        val p = "![](.attachments.new/IMG_1.jpg)"
        // In the middle of a line: after it, with an empty line on each side; the cursor on the empty line below.
        val (a, ca) = ins("Wall is 182 cm.\nNext line", 4)
        assertEquals("Wall is 182 cm.\n\n$p\n\nNext line", a)
        assertEquals(a.indexOf("Next") - 1, ca)
        // Empty lines already there are used, not doubled.
        val (b, cb) = ins("One\n\nTwo", 4)
        assertEquals("One\n\n$p\n\nTwo", b)
        assertEquals(b.indexOf("Two") - 1, cb)
        assertEquals("One\n\n$p\n\nTwo", ins("One\n\n\nTwo", 5).first)
        assertEquals("One\n\n$p\n\nTwo", ins("One\n\nTwo", 2).first)
        // At the end of the note: an empty line after it, the cursor there, so typing starts a new paragraph.
        val (c, cc) = ins("Last", 4)
        assertEquals("Last\n\n$p\n\n", c)
        assertEquals(c.length, cc)
        // Empty note; CRLF notes keep CRLF.
        assertEquals("$p\n\n", ins("", 0).first)
        assertEquals("a\r\n\r\n$p\r\n\r\nb", ins("a\r\nb", 1).first)
        // Every inserted picture is found as a picture alone on its line.
        assertEquals(1, MarkdownAnalyzer.analyze(a).images.size)
        // Not inside a table.
        assertNull(Formatting.insertImage(MarkdownAnalyzer.analyze("| a |\n|---|\n| 1 |\n"), 2, 2, "x.png"))
    }

    @Test
    fun boldOnASelection() {
        check("Buy «milk» today", FormatCommand.BOLD, "Buy **«milk»** today")
        check("Buy **«milk»** today", FormatCommand.BOLD, "Buy «milk» today")
        check("Buy «**milk**» today", FormatCommand.BOLD, "Buy «milk» today")
        // Blanks at the edges stay outside the symbols (`** milk**` would not be bold).
        check("Buy« milk »today", FormatCommand.BOLD, "Buy **«milk»** today")
        // Part of a bold range selected: the whole range loses its bold.
        check("**Buy «milk» today**", FormatCommand.BOLD, "Buy «milk» today")
        // A selection overlapping bold text merges with it instead of nesting.
        check("«a **b» c**", FormatCommand.BOLD, "**«a b c»**")
        check("«a **b** c»", FormatCommand.BOLD, "**«a b c»**")
    }

    @Test
    fun boldOnACursor() {
        check("Buy mi‸lk", FormatCommand.BOLD, "Buy **mi‸lk**")
        check("Buy ‸milk", FormatCommand.BOLD, "Buy **‸milk**")
        check("Buy milk‸", FormatCommand.BOLD, "Buy **milk‸**")
        check("Buy **mi‸lk**", FormatCommand.BOLD, "Buy mi‸lk")
        check("Buy ‸", FormatCommand.BOLD, "Buy **‸**")
        check("‸", FormatCommand.BOLD, "**‸**")
        check("don't‸", FormatCommand.BOLD, "**don't‸**")
    }

    @Test
    fun boldAtLineStartsAndInsideLists() {
        check("‸milk", FormatCommand.BOLD, "**‸milk**")
        check("- ‸milk", FormatCommand.BOLD, "- **‸milk**")
        check("«- [ ] milk»", FormatCommand.BOLD, "- [ ] **«milk»**")
        check("«1. milk\n2. eggs»", FormatCommand.BOLD, "1. **«milk**\n2. **eggs»**")
        check("# Ti‸tle", FormatCommand.BOLD, "# **Ti‸tle**")
        check("> quo‸te", FormatCommand.BOLD, "> **quo‸te**")
    }

    @Test
    fun boldOverSeveralLines() {
        check("«one\ntwo»", FormatCommand.BOLD, "**«one**\n**two»**")
        check("«one\n\ntwo»", FormatCommand.BOLD, "**«one**\n\n**two»**")
        check("«**one**\n**two**»", FormatCommand.BOLD, "«one\ntwo»")
        // A selection ending at the very start of a line leaves that line alone.
        check("«one\n»two", FormatCommand.BOLD, "**«one»**\ntwo")
    }

    @Test
    fun boldInsideTableCells() {
        check("$table| c‸ | d |\n", FormatCommand.BOLD, "$table| **c‸** | d |\n")
        check("$table| «cat» | d |\n", FormatCommand.BOLD, "$table| **«cat»** | d |\n")
        check("$table| **c‸at** | d |\n", FormatCommand.BOLD, "$table| c‸at | d |\n")
        // A cell with an escaped pipe and a line break keeps them.
        check("$table| «a \\| b<br>c» | d |\n", FormatCommand.BOLD, "$table| **«a \\| b<br>c»** | d |\n")
        // An empty cell gets an empty pair.
        check("$table| ‸ | d |\n", FormatCommand.BOLD, "$table| **‸** | d |\n")
    }

    @Test
    fun italicStrikethroughAndCode() {
        check("«word»", FormatCommand.ITALIC, "*«word»*")
        check("*wo‸rd*", FormatCommand.ITALIC, "wo‸rd")
        check("_wo‸rd_", FormatCommand.ITALIC, "wo‸rd")
        check("***bo‸th***", FormatCommand.ITALIC, "**bo‸th**")
        check("**bo‸ld**", FormatCommand.ITALIC, "***bo‸ld***")
        check("«gone»", FormatCommand.STRIKETHROUGH, "~~«gone»~~")
        check("~~go‸ne~~", FormatCommand.STRIKETHROUGH, "go‸ne")
        check("use «x»", FormatCommand.CODE, "use `«x»`")
        check("use `co‸de`", FormatCommand.CODE, "use co‸de")
        // Backticks inside: a longer run of backticks around them.
        check("use «a`b»", FormatCommand.CODE, "use ``«a`b»``")
        check("$table| c‸ | d |\n", FormatCommand.STRIKETHROUGH, "$table| ~~c‸~~ | d |\n")
    }

    @Test
    fun inlineKeepsOtherCharactersExactly() {
        check("😀 «x» 😀\r\nnext", FormatCommand.BOLD, "😀 **«x»** 😀\r\nnext")
        check("«a\r\nb»", FormatCommand.ITALIC, "*«a*\r\n*b»*")
    }

    // ---- links ----

    @Test
    fun links() {
        check("«Nextcloud»", FormatCommand.LINK, "[Nextcloud](‸)")
        check("see «https://example.org/a»", FormatCommand.LINK, "see [‸](https://example.org/a)")
        check("see clo‸ud", FormatCommand.LINK, "see [cloud](‸)")
        check("see ‸", FormatCommand.LINK, "see [‸]()")
        check("[Next‸cloud](https://x.org)", FormatCommand.LINK, "Next‸cloud")
        check("«[Nextcloud](https://x.org)»", FormatCommand.LINK, "«Nextcloud»")
        check("[](https://x.‸org)", FormatCommand.LINK, "‸")
        check("- [ ] «docs»", FormatCommand.LINK, "- [ ] [docs](‸)")
        check("$table| c‸ | d |\n", FormatCommand.LINK, "$table| [c](‸) | d |\n")
        assertNull(run("«one\ntwo»", FormatCommand.LINK))
    }

    // ---- headings ----

    @Test
    fun headingButtonGoesRound() {
        check("Ti‸tle", FormatCommand.HEADING, "# Ti‸tle")
        check("# Ti‸tle", FormatCommand.HEADING, "## Ti‸tle")
        check("## Ti‸tle", FormatCommand.HEADING, "### Ti‸tle")
        check("### Ti‸tle", FormatCommand.HEADING, "Ti‸tle")
        check("##### Ti‸tle", FormatCommand.HEADING, "Ti‸tle")
        check("‸", FormatCommand.HEADING, "# ‸")
        check("‸Title", FormatCommand.HEADING, "# ‸Title")
    }

    @Test
    fun headingLevels() {
        check("Ti‸tle", FormatCommand.HEADING2, "## Ti‸tle")
        check("# Ti‸tle", FormatCommand.HEADING2, "## Ti‸tle")
        check("### Ti‸tle", FormatCommand.HEADING1, "# Ti‸tle")
        check("## Ti‸tle", FormatCommand.HEADING2, "Ti‸tle")
        check("###\tTi‸tle", FormatCommand.HEADING3, "Ti‸tle")
        check("«a\n\nb»", FormatCommand.HEADING1, "# «a\n\n# b»")
        check("> Quo‸te", FormatCommand.HEADING3, "> ### Quo‸te")
        check("text\n‸line", FormatCommand.HEADING1, "text\n# ‸line")
    }

    // ---- lists ----

    @Test
    fun bulletedList() {
        check("mi‸lk", FormatCommand.BULLET_LIST, "- mi‸lk")
        check("- mi‸lk", FormatCommand.BULLET_LIST, "mi‸lk")
        check("* mi‸lk", FormatCommand.BULLET_LIST, "mi‸lk")
        check("1. mi‸lk", FormatCommand.BULLET_LIST, "- mi‸lk")
        check("- [x] mi‸lk", FormatCommand.BULLET_LIST, "- mi‸lk")
        check("‸", FormatCommand.BULLET_LIST, "- ‸")
        check("«a\n\nb»", FormatCommand.BULLET_LIST, "- «a\n\n- b»")
        check("«- a\nb»", FormatCommand.BULLET_LIST, "«- a\n- b»")
        check("> a‸", FormatCommand.BULLET_LIST, "> - a‸")
        check("  - su‸b", FormatCommand.BULLET_LIST, "  su‸b")
    }

    @Test
    fun numberedList() {
        check("«a\nb\nc»", FormatCommand.NUMBERED_LIST, "1. «a\n2. b\n3. c»")
        check("1. a\n‸b", FormatCommand.NUMBERED_LIST, "1. a\n2. ‸b")
        check("- a‸", FormatCommand.NUMBERED_LIST, "1. a‸")
        check("1. a‸", FormatCommand.NUMBERED_LIST, "a‸")
        check("- [ ] a‸", FormatCommand.NUMBERED_LIST, "1. a‸")
        check("«1. a\nb\nc»", FormatCommand.NUMBERED_LIST, "«1. a\n2. b\n3. c»")
        check("«1. a\n2. b»", FormatCommand.NUMBERED_LIST, "«a\nb»")
    }

    @Test
    fun checklist() {
        check("milk‸", FormatCommand.CHECKLIST, "- [ ] milk‸")
        check("- milk‸", FormatCommand.CHECKLIST, "- [ ] milk‸")
        check("- [ ] milk‸", FormatCommand.CHECKLIST, "milk‸")
        check("- [x] milk‸", FormatCommand.CHECKLIST, "milk‸")
        check("1. milk‸", FormatCommand.CHECKLIST, "1. [ ] milk‸")
        check("-‸", FormatCommand.CHECKLIST, "- [ ] ‸")
        check("  - a‸", FormatCommand.CHECKLIST, "  - [ ] a‸")
        check("«a\n- [x] b\nc»", FormatCommand.CHECKLIST, "- [ ] «a\n- [x] b\n- [ ] c»")
        check("‸", FormatCommand.CHECKLIST, "- [ ] ‸")
        // The analysis sees a real checkbox afterwards.
        val r = Formatting.apply("milk", FormatCommand.CHECKLIST, 4)!!
        assertEquals(1, MarkdownAnalyzer.analyze(r.edit.applyTo("milk")).checkboxes.size)
    }

    @Test
    fun quote() {
        check("a‸", FormatCommand.QUOTE, "> a‸")
        check("> a‸", FormatCommand.QUOTE, "a‸")
        check(">a‸", FormatCommand.QUOTE, "a‸")
        check("«a\n\nb»", FormatCommand.QUOTE, "> «a\n>\n> b»")
        check("«> a\n>\n> b»", FormatCommand.QUOTE, "«a\n\nb»")
        check("> > a‸", FormatCommand.QUOTE, "> a‸")
        check("‸", FormatCommand.QUOTE, "> ‸")
        check("- [ ] a‸", FormatCommand.QUOTE, "> - [ ] a‸")
    }

    // ---- indent and outdent ----

    @Test
    fun indent() {
        check("- a\n- b‸", FormatCommand.INDENT, "- a\n  - b‸")
        check("1. a\n2. b‸", FormatCommand.INDENT, "1. a\n   2. b‸")
        check("- [ ] a\n- [ ] b‸", FormatCommand.INDENT, "- [ ] a\n  - [ ] b‸")
        // Its sub-items move with it.
        check("- a\n- b‸\n  - c\n- d", FormatCommand.INDENT, "- a\n  - b‸\n    - c\n- d")
        // Nothing above at its level to go under: nothing happens.
        assertNull(run("- a‸", FormatCommand.INDENT))
        assertNull(run("- a\n  - b‸", FormatCommand.INDENT))
        assertNull(run("text‸", FormatCommand.INDENT))
        assertNull(run("para\n\n- a‸", FormatCommand.INDENT))
        // Several items at once.
        check("- a\n«- b\n- c»", FormatCommand.INDENT, "- a\n  «- b\n  - c»")
        check("> - a\n> - b‸", FormatCommand.INDENT, "> - a\n>   - b‸")
    }

    @Test
    fun outdent() {
        check("- a\n  - b‸", FormatCommand.OUTDENT, "- a\n- b‸")
        check("- a\n  - b‸\n    - c\n- d", FormatCommand.OUTDENT, "- a\n- b‸\n  - c\n- d")
        check("1. a\n   1. b‸", FormatCommand.OUTDENT, "1. a\n1. b‸")
        check("- a\n  - b\n    - c‸", FormatCommand.OUTDENT, "- a\n  - b\n  - c‸")
        check("- a\n\t- b‸", FormatCommand.OUTDENT, "- a\n- b‸")
        assertNull(run("- a‸", FormatCommand.OUTDENT))
        assertNull(run("text‸", FormatCommand.OUTDENT))
    }

    // ---- divider and table ----

    @Test
    fun divider() {
        check("abc‸", FormatCommand.DIVIDER, "abc\n\n---\n‸")
        check("ab‸c\ndef", FormatCommand.DIVIDER, "abc\n\n---\n‸\ndef")
        check("abc‸\n\ndef", FormatCommand.DIVIDER, "abc\n\n---\n‸\ndef")
        check("‸", FormatCommand.DIVIDER, "---\n‸")
        check("abc\n‸", FormatCommand.DIVIDER, "abc\n\n---\n‸")
        check("abc\n\n‸", FormatCommand.DIVIDER, "abc\n\n---\n‸")
        check("abc‸\r\ndef", FormatCommand.DIVIDER, "abc\r\n\r\n---\r\n‸\r\ndef")
        // It is a divider, not a heading underline.
        val out = Formatting.apply("abc\ndef", FormatCommand.DIVIDER, 2)!!.edit.applyTo("abc\ndef")
        val a = MarkdownAnalyzer.analyze(out)
        assertTrue(a.styles.none { it.kind.ordinal <= StyleKind.HEADING6.ordinal })
        assertEquals(listOf("---"), a.styleTexts(StyleKind.SYNTAX))
    }

    @Test
    fun table() {
        check("abc‸", FormatCommand.TABLE, "abc\n\n| ‸ |  |\n|---|---|\n|  |  |\n")
        check("abc‸\ndef", FormatCommand.TABLE, "abc\n\n| ‸ |  |\n|---|---|\n|  |  |\n\ndef")
        check("‸", FormatCommand.TABLE, "| ‸ |  |\n|---|---|\n|  |  |\n")
        // A real 2 × 2 grid (header row and one body row), cursor in the first cell.
        for (before in listOf("abc", "abc\ndef", "", "- item\n", "x\r\ny")) {
            val r = Formatting.apply(before, FormatCommand.TABLE, minOf(1, before.length))!!
            val out = r.edit.applyTo(before)
            val a = MarkdownAnalyzer.analyze(out)
            val t = a.tables.single()
            assertTrue(t.topLevel)
            assertEquals(3, t.rows.size)
            assertEquals(2, TableEdits.columnCount(t))
            val first = t.rows[0].cells[0]
            assertTrue(r.selectionStart in t.rows[0].start until t.rows[0].cells[1].start, "cursor in the first cell: $first")
            val blocks = splitBlocks(out, a)
            assertEquals(1, blocks.count { it is TableBlock })
        }
    }

    @Test
    fun lineCommandsDoNothingInATable() {
        val cell = "$table| c‸ | d |\n"
        for (c in FormatCommand.entries.filter { !it.worksInTableCell }) assertNull(run(cell, c), "$c in a table")
    }

    // ---- every command anywhere ----

    @Test
    fun everyCommandAnywhereUndoesExactly() {
        val note = SampleNotes.large(120) + corpusText()
        val a = MarkdownAnalyzer.analyze(note)
        val random = Random(7)
        var applied = 0
        repeat(1500) {
            val command = FormatCommand.entries[random.nextInt(FormatCommand.entries.size)]
            val s = random.nextInt(note.length + 1)
            val e = if (random.nextBoolean()) s else (s + random.nextInt(60)).coerceAtMost(note.length)
            // Never split an emoji or a CRLF in two.
            if (s in 1 until note.length && note[s].isLowSurrogate()) return@repeat
            if (e in 1 until note.length && note[e].isLowSurrogate()) return@repeat
            val r = Formatting.apply(a, command, s, e) ?: return@repeat
            applied++
            val out = r.edit.applyTo(note)
            assertEquals(note, r.edit.inverse().applyTo(out), "$command at $s..$e")
            assertTrue(r.selectionStart in 0..out.length && r.selectionEnd in 0..out.length)
            assertWellFormed(MarkdownAnalyzer.analyze(out))
        }
        assertTrue(applied > 800, "only $applied commands did something")
    }

    @Test
    fun applyingTheSameToggleTwiceGivesTheTextBack() {
        val cases = listOf(
            "Buy «milk» today" to FormatCommand.BOLD,
            "Buy mi‸lk" to FormatCommand.ITALIC,
            "«one\ntwo»" to FormatCommand.STRIKETHROUGH,
            "mi‸lk" to FormatCommand.BULLET_LIST,
            "mi‸lk" to FormatCommand.CHECKLIST,
            "«a\nb»" to FormatCommand.NUMBERED_LIST,
            "«a\n\nb»" to FormatCommand.QUOTE,
            "Ti‸tle" to FormatCommand.HEADING2,
            "«Nextcloud»" to FormatCommand.LINK,
        )
        for ((input, command) in cases) {
            val (text, s, e) = parse(input)
            val r1 = assertNotNull(Formatting.apply(text, command, s, e))
            val once = r1.edit.applyTo(text)
            val r2 = assertNotNull(Formatting.apply(once, command, r1.selectionStart, r1.selectionEnd), "$command twice on $input")
            assertEquals(text, r2.edit.applyTo(once), "$command twice on $input")
        }
    }
}
