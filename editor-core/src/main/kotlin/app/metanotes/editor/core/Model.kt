package app.metanotes.editor.core

/**
 * Everything here uses offsets into the raw note text (the "source").
 * The editors never remove characters from what they display: hidden markers are only styled
 * (zero width, transparent), so a display offset is always the same as a source offset.
 */

enum class StyleKind {
    HEADING1, HEADING2, HEADING3, HEADING4, HEADING5, HEADING6,
    BOLD, ITALIC, STRIKETHROUGH, INLINE_CODE, CODE_BLOCK, LINK, QUOTE, LIST_ITEM,

    /** The visible `-`, `*`, `+` or `1.` of a normal (non-task) list item. */
    LIST_MARKER,

    /** Syntax shown muted: code fences, setext underlines, and a `---` break while the cursor is on it. */
    SYNTAX;

    companion object {
        fun heading(level: Int): StyleKind = entries[(level.coerceIn(1, 6)) - 1]
    }
}

data class StyleRange(val start: Int, val end: Int, val kind: StyleKind)

/** Characters hidden unless the cursor is on [line]: `#`, `**`, `_`, `` ` ``, `~~`, `[`, `](url)`, `>`. Never contains a line break. */
data class MarkerRange(val start: Int, val end: Int, val line: Int)

/**
 * The `- [ ] ` prefix of a task list item. It is never shown in normal mode: the editor draws a checkbox instead.
 * Toggling replaces exactly one character, at [toggleOffset] (space <-> `x`).
 */
data class CheckboxRange(val start: Int, val end: Int, val checked: Boolean, val toggleOffset: Int, val line: Int)

data class TableCellRange(val start: Int, val end: Int)

data class TableRowRange(val start: Int, val end: Int, val cells: List<TableCellRange>, val isDelimiter: Boolean)

/** A GFM table. [topLevel] is false for a table nested in a quote or list; those stay inside a text block. */
data class TableRange(val start: Int, val end: Int, val rows: List<TableRowRange>, val topLevel: Boolean)

/** The source range of one top-level Markdown block (a direct child of the document). */
data class TopBlock(val start: Int, val end: Int)

/**
 * One fence line of a fenced code block (```` ```kotlin ```` or the closing ```` ``` ````). [start, end) covers the
 * whole line including its line break, so an editor can shrink the line to almost nothing while the cursor is
 * elsewhere. The fence characters themselves are also listed as markers. [language] is the info string's first
 * word on an opening fence ("" if none, and always "" on a closing fence).
 */
data class CodeFenceRange(val start: Int, val end: Int, val line: Int, val language: String)

/**
 * The spaces or tabs before the marker of a nested list item (`  - [ ] Nuts`). [depth] is how many list items
 * it sits inside (1 for a sub-item). Editors may draw this wider than the raw spaces so sub-items stand out; the
 * characters are never changed.
 */
data class IndentRange(val start: Int, val end: Int, val depth: Int, val line: Int)

/**
 * A thematic break (`---`, `***`, `___`, `- - -`): a divider. [start, end) covers its characters on [line], never
 * the line break. Editors draw a thin line across the text box in its place, and show the characters themselves
 * (muted) only while the cursor is on that line. The text is never changed.
 */
data class BreakRange(val start: Int, val end: Int, val line: Int)

/**
 * A picture alone on its line (`![](.attachments.12/photo.jpg)`, only blanks around it). [start, end) covers the
 * picture's Markdown, never the line break. [target] is its link as written (backslash escapes undone, `%20`
 * kept). Editors may draw the picture there; pictures inside a line of text stay text.
 */
data class ImageRange(val start: Int, val end: Int, val line: Int, val target: String)

class Analysis(
    val text: String,
    val styles: List<StyleRange>,
    val markers: List<MarkerRange>,
    val checkboxes: List<CheckboxRange>,
    val tables: List<TableRange>,
    val fences: List<CodeFenceRange>,
    val indents: List<IndentRange>,
    val lineIndex: LineIndex,
    val durationNanos: Long,
    /** Top-level blocks in file order; used to re-analyse only the part of the note an edit touched. */
    val topBlocks: List<TopBlock> = emptyList(),
    /** Link reference definitions apply to the whole note, so their presence forces a full re-analysis. */
    val hasLinkDefinitions: Boolean = false,
    /** The part of [text] that was (re-)analysed to produce this analysis; the whole text for a full analysis. */
    val changedStart: Int = 0,
    val changedEnd: Int = text.length,
    /** Dividers (`---` lines), in file order. */
    val breaks: List<BreakRange> = emptyList(),
    /** Pictures alone on their line, in file order. */
    val images: List<ImageRange> = emptyList(),
) {
    val isFull: Boolean get() = changedStart == 0 && changedEnd == text.length

    /** The first line is a top heading (`# Title`). */
    fun startsWithHeading1(): Boolean {
        if (text.isEmpty()) return false
        val end = lineIndex.lineEnd(0)
        return styles.any { it.kind == StyleKind.HEADING1 && it.start < end }
    }
}
