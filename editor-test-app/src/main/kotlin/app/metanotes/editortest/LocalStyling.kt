package app.metanotes.editortest

import app.metanotes.editor.core.Analysis
import app.metanotes.editor.core.Block
import app.metanotes.editor.core.CheckboxRange
import app.metanotes.editor.core.StyleKind
import app.metanotes.editor.core.StyleRange

/**
 * The analysis ranges that fall inside one block, shifted to the block's own offsets (0 = block start).
 * Both editors use this, so A and B show exactly the same styling.
 */
class LocalStyling(
    val styles: List<StyleRange>,
    /** Markers hidden because the cursor is not on their line. */
    val hidden: List<IntRange>,
    /** Markers on the cursor line: shown, but muted. */
    val revealed: List<IntRange>,
    val checkboxes: List<CheckboxRange>,
    /** Text of a checked task (after its checkbox, to the end of the line). */
    val done: List<IntRange>,
) {
    companion object {
        val EMPTY = LocalStyling(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        /** [revealLine] is the global line of the cursor, or -1 when no block has focus. */
        fun of(analysis: Analysis, block: Block, revealLine: Int): LocalStyling {
            val bs = block.start
            val be = block.end
            val styles = ArrayList<StyleRange>()
            for (s in analysis.styles) {
                if (s.end <= bs || s.start >= be) continue
                styles.add(StyleRange(maxOf(s.start, bs) - bs, minOf(s.end, be) - bs, s.kind))
            }
            val hidden = ArrayList<IntRange>()
            val revealed = ArrayList<IntRange>()
            for (m in analysis.markers) {
                if (m.start < bs || m.end > be) continue
                val r = (m.start - bs) until (m.end - bs)
                if (m.line == revealLine) revealed.add(r) else hidden.add(r)
            }
            val checkboxes = ArrayList<CheckboxRange>()
            val done = ArrayList<IntRange>()
            for (c in analysis.checkboxes) {
                if (c.start < bs || c.end > be) continue
                checkboxes.add(CheckboxRange(c.start - bs, c.end - bs, c.checked, c.toggleOffset - bs, c.line))
                if (c.checked) {
                    val lineEnd = minOf(analysis.lineIndex.lineEnd(c.line), be)
                    if (lineEnd > c.end) done.add((c.end - bs) until (lineEnd - bs))
                }
            }
            return LocalStyling(styles, hidden, revealed, checkboxes, done)
        }
    }
}

/** Relative text size of each heading level. */
fun headingScale(kind: StyleKind): Float = when (kind) {
    StyleKind.HEADING1 -> 1.6f
    StyleKind.HEADING2 -> 1.4f
    StyleKind.HEADING3 -> 1.25f
    StyleKind.HEADING4 -> 1.15f
    StyleKind.HEADING5 -> 1.05f
    StyleKind.HEADING6 -> 1.0f
    else -> 1f
}

fun StyleKind.isHeading(): Boolean = ordinal <= StyleKind.HEADING6.ordinal

/** Colours shared by both editors (ARGB). */
object EditorColors {
    const val TEXT = 0xFF1B1B1F.toInt()
    const val MUTED = 0xFF8A8A92.toInt()
    const val LINK = 0xFF1A5FB4.toInt()
    const val ACCENT = 0xFF6750A4.toInt()
    const val CODE_BG = 0xFFEFEFF3.toInt()
    const val QUOTE = 0xFF5E5E66.toInt()
    const val CHECK_FILL = 0xFF6750A4.toInt()
}
