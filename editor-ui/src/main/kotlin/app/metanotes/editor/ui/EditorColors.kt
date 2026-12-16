package app.metanotes.editor.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.metanotes.editor.core.StyleKind

/** The editor's colours, as ARGB numbers (Android text styling takes plain numbers). */
data class EditorColors(
    val text: Int,
    /** Markers on the cursor line, unticked checkboxes, done items, the code block's language. */
    val muted: Int,
    val link: Int,
    /** List bullets and numbers, the selected table's outline. */
    val accent: Int,
    val codeBackground: Int,
    val quote: Int,
    val checkFill: Int,
    val checkMark: Int,
    /** Selected text. */
    val selection: Int,
    val tableBackground: Int,
    val tableHeader: Int,
    /** Table grid lines, and the line drawn for a `---` divider. */
    val tableLines: Int,
) {
    companion object {
        val Light = EditorColors(
            text = 0xFF1B1B1F.toInt(),
            muted = 0xFF8A8A92.toInt(),
            link = 0xFF1A5FB4.toInt(),
            accent = 0xFF6750A4.toInt(),
            codeBackground = 0xFFEFEFF3.toInt(),
            quote = 0xFF5E5E66.toInt(),
            checkFill = 0xFF6750A4.toInt(),
            checkMark = 0xFFFFFFFF.toInt(),
            selection = 0x406750A4,
            tableBackground = 0xFFFFFFFF.toInt(),
            tableHeader = 0xFFF3F0FA.toInt(),
            tableLines = 0xFFD9D4E6.toInt(),
        )

        val Dark = EditorColors(
            text = 0xFFE5E1E6.toInt(),
            muted = 0xFF938F99.toInt(),
            link = 0xFF9ECAFF.toInt(),
            accent = 0xFFCFBCFF.toInt(),
            codeBackground = 0xFF2B2930.toInt(),
            quote = 0xFFCAC4D0.toInt(),
            checkFill = 0xFFCFBCFF.toInt(),
            checkMark = 0xFF381E72.toInt(),
            selection = 0x50CFBCFF,
            tableBackground = 0xFF1C1B1F.toInt(),
            tableHeader = 0xFF2B2930.toInt(),
            tableLines = 0xFF49454F.toInt(),
        )

        /** Colours taken from the app's Material theme (light, dark, or colours from the wallpaper). */
        fun from(scheme: ColorScheme): EditorColors = EditorColors(
            text = scheme.onSurface.toArgb(),
            muted = scheme.onSurfaceVariant.copy(alpha = 0.75f).compositeOver(scheme.surface),
            link = scheme.primary.toArgb(),
            accent = scheme.primary.toArgb(),
            codeBackground = scheme.surfaceContainerHigh.toArgb(),
            quote = scheme.onSurfaceVariant.toArgb(),
            checkFill = scheme.primary.toArgb(),
            checkMark = scheme.onPrimary.toArgb(),
            selection = scheme.primary.copy(alpha = 0.28f).toArgb(),
            tableBackground = scheme.surface.toArgb(),
            tableHeader = scheme.surfaceContainer.toArgb(),
            tableLines = scheme.outlineVariant.toArgb(),
        )

        private fun Color.compositeOver(background: Color): Int {
            val a = alpha
            return Color(
                red = red * a + background.red * (1 - a),
                green = green * a + background.green * (1 - a),
                blue = blue * a + background.blue * (1 - a),
            ).toArgb()
        }
    }
}

/**
 * How the editor looks. A change rebuilds the text boxes (the cursor is kept), so it is meant for settings
 * changes, not for every frame.
 */
data class EditorSettings(
    val textSizeSp: Float = 16f,
    val colors: EditorColors = EditorColors.Light,
    /** Space left and right of the text. Checkboxes can be tapped in it. */
    val sideMargin: Dp = 16.dp,
    /**
     * Draws a `# Heading` on the note's first line as its title: bigger than other headings, with a gap below
     * it. A first line without `#` looks like any other line. The text is unchanged.
     */
    val titleFirstLine: Boolean = false,
)

/** Relative text size of each heading level. */
internal fun headingScale(kind: StyleKind): Float = when (kind) {
    StyleKind.HEADING1 -> 1.6f
    StyleKind.HEADING2 -> 1.4f
    StyleKind.HEADING3 -> 1.25f
    StyleKind.HEADING4 -> 1.15f
    StyleKind.HEADING5 -> 1.05f
    StyleKind.HEADING6 -> 1.0f
    else -> 1f
}

internal fun StyleKind.isHeading(): Boolean = ordinal <= StyleKind.HEADING6.ordinal
