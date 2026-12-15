package app.metanotes.editor.core

import app.metanotes.editor.core.FormatCommand.*
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which buttons are lit at the cursor (`‸`) or for a selection (`«…»`). */
class ActiveStylesTest {
    private fun lit(input: String, vararg commands: FormatCommand) {
        val c = input.indexOf('‸')
        val text = input.replace("‸", "").replace("«", "").replace("»", "")
        val s = if (c >= 0) c else input.indexOf('«')
        val e = if (c >= 0) c else input.indexOf('»') - 1
        assertEquals(commands.toSet(), Formatting.active(MarkdownAnalyzer.analyze(text), s, e), input)
    }

    @Test
    fun inlineStyles() {
        lit("plain ‸text")
        lit("a **bo‸ld** b", BOLD)
        lit("a **bold**‸ b")
        lit("a ‸**bold** b")
        lit("a *it‸alic* _b_", ITALIC)
        lit("a _it‸alic_ b", ITALIC)
        lit("a ~~go‸ne~~ b", STRIKETHROUGH)
        lit("a `co‸de` b", CODE)
        lit("a **bold *bo‸th* x** b", BOLD, ITALIC)
        lit("| **a‸** | b |\n|---|---|\n", BOLD)
    }

    @Test
    fun anEmptyPairWaitingForTextIsLit() {
        lit("a **‸** b", BOLD)
        lit("a *‸* b", ITALIC)
        lit("a ***‸*** b", BOLD, ITALIC)
        lit("a ~~‸~~ b", STRIKETHROUGH)
        lit("a `‸` b", CODE)
        lit("a **bold*‸* b", BOLD) // between the symbols of a style that has text
    }

    @Test
    fun selections() {
        lit("a **«bold»** b", BOLD)
        lit("a **«bold** b»")
        lit("- **«one**\n- **two»**", BOLD, BULLET_LIST)
        lit("- **«one**\n- two»", BULLET_LIST)
        lit("«# a\n# b»", HEADING, HEADING1)
        lit("«# a\n## b»", HEADING)
        lit("«# a\nb»")
        lit("«- a\n- [ ] b»")
        lit("«- a\n\n- b»", BULLET_LIST)
    }

    @Test
    fun links() {
        lit("see [the ‸page](https://example.com) now", LINK)
        lit("see [the page](https://exa‸mple.com) now", LINK)
        lit("see [‸]() now", LINK)
        lit("see [the page](https://example.com)‸ now")
        lit("[a](b)\nsee [the\npa‸ge](https://example.com) now", LINK)
    }

    @Test
    fun wholeLines() {
        lit("# Ti‸tle", HEADING, HEADING1)
        lit("## Ti‸tle", HEADING, HEADING2)
        lit("### ‸", HEADING, HEADING3)
        lit("##### Ti‸tle", HEADING)
        lit("Ti‸tle\n===\n", HEADING, HEADING1)
        lit("- it‸em", BULLET_LIST)
        lit("- ‸", BULLET_LIST)
        lit("  2. it‸em", NUMBERED_LIST)
        lit("- [x] it‸em", CHECKLIST)
        lit("> quo‸te", QUOTE)
        lit("> ‸", QUOTE)
        lit("> - **it‸em**", QUOTE, BULLET_LIST, BOLD)
        lit("a\n‸\n- b")
    }

    @Test
    fun symbolsInACodeBlockAreText() {
        lit("```\n# no‸t a heading\n```\n")
        lit("```\n- **no‸t** bold\n```\n")
    }

    /** Lit means: pressing the button takes the style off. */
    @Test
    fun pressingALitButtonTurnsItOff() {
        val rnd = Random(7)
        val parts = listOf("**", "*", "~~", "`", "a", " word ", "[x](y)", "\n", "\n- ", "\n- [ ] ", "\n1. ", "\n> ", "\n# ", "\n## ", "\n\n")
        val toggles = listOf(BOLD, ITALIC, STRIKETHROUGH, CODE, LINK, HEADING1, HEADING2, HEADING3, BULLET_LIST, NUMBERED_LIST, CHECKLIST, QUOTE)
        var checked = 0
        repeat(4000) {
            val text = buildString { repeat(rnd.nextInt(1, 9)) { append(parts.random(rnd)) } }
            val p = rnd.nextInt(text.length + 1)
            val a = MarkdownAnalyzer.analyze(text)
            for (command in Formatting.active(a, p, p).filter { it in toggles }) {
                val r = Formatting.apply(a, command, p, p)
                check(r != null) { "$command does nothing in ${text.replace("\n", "⏎")} at $p" }
                check(r.edit.inserted.length < r.edit.removed.length) { "$command added to ${text.replace("\n", "⏎")} at $p" }
                checked++
            }
        }
        check(checked > 1000) { "only $checked" }
    }
}
