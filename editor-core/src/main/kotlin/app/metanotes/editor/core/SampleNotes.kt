package app.metanotes.editor.core

/** Generated test notes, the same in the JVM tests and in the editor test app. */
object SampleNotes {
    /** A deterministic note of [lineCount] lines mixing every syntax the editor styles, with a table now and then. */
    fun large(lineCount: Int = 5000): String {
        val sb = StringBuilder()
        var line = 0
        var section = 1
        fun add(s: String) {
            sb.append(s).append('\n')
            line++
        }
        while (line < lineCount) {
            add("## Section $section")
            add("")
            add("Some **bold** text, some _italic_ text, a `code span` and a [link](https://example.com/$section).")
            add("A line with ~~struck~~ words and an emoji 👍 in the middle.")
            add("- [ ] Task number $section")
            add("- [x] Done task $section")
            add("- A plain list item with **bold**")
            add("1. First ordered item")
            add("> A quote with _emphasis_ inside")
            add("")
            if (section % 25 == 0) {
                add("| Item | Count | Note |")
                add("|---|---:|---|")
                add("| apples | $section | fresh |")
                add("| pears | ${section * 2} | ripe |")
                add("")
            }
            add("Plain paragraph text that goes on for a while so the line wraps on a phone screen, number $section.")
            add("")
            section++
        }
        // Keep exactly lineCount lines.
        val lines = sb.split('\n').take(lineCount)
        return lines.joinToString("\n") + "\n"
    }
}
