package app.metanotes.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.metanotes.editor.core.TableBlock

/**
 * The live Markdown editor for [state]'s note: text styled as you type, symbols shown only on the cursor line,
 * tappable checkboxes, tables as grids.
 *
 * It takes the full height of the note, so put it in a vertically scrolling container (a `Column` with
 * `verticalScroll`). [tapAreaHeight] is the empty space below the note; a tap there puts the cursor at the end.
 * While the cursor is in a table, show [EditorTableBar] somewhere above the keyboard.
 *
 * With [images], a line holding only a picture (`![](link)`) shows the picture, loaded through [images]; without,
 * pictures stay as their Markdown text.
 */
@Composable
fun MarkdownEditor(
    state: EditorState,
    modifier: Modifier = Modifier,
    settings: EditorSettings = EditorSettings(),
    tapAreaHeight: Dp = 240.dp,
    images: EditorImages? = null,
) {
    state.images = images
    @Suppress("UNUSED_VARIABLE") val rev = state.revision
    @Suppress("UNUSED_VARIABLE") val bump = state.revisionBump
    val blocks = state.blocks()
    val fullText = state.fullText
    // A change of look or of read-only rebuilds every box.
    key(settings, state.readOnly, images) {
        Column(modifier) {
            blocks.forEachIndexed { i, block ->
                val isTable = block is TableBlock
                key(i, isTable, fullText) {
                    if (isTable && !fullText) {
                        val t = state.tableAt(i)
                        val tableText = t?.let { state.doc.text.substring(it.start, it.end) }
                        TableGrid(
                            state, i, tableText, settings,
                            Modifier.fillMaxWidth().padding(horizontal = settings.sideMargin, vertical = 10.dp),
                        )
                    } else {
                        // Text boxes carry the side margin inside themselves, so a checkbox can be tapped in it.
                        BlockEditor(state, i, settings, Modifier.fillMaxWidth(), settings.sideMargin)
                    }
                }
            }
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(tapAreaHeight)
                    .clickable(interactionSource = null, indication = null) {
                        if (!state.readOnly) state.requestFocusAt(state.doc.text.length)
                    },
            )
        }
    }
}

/**
 * The Row / Column bar for the table cell with the cursor: Row +, Row −, Column +, Column −, Copy and
 * Delete table. It shows only while the cursor is in a table cell (and never in Full text mode or for a
 * read-only note); place it just above the keyboard.
 */
@Composable
fun EditorTableBar(state: EditorState, modifier: Modifier = Modifier, settings: EditorSettings = EditorSettings()) {
    val f = state.tableFocus
    if (state.fullText || state.readOnly || f == null || state.tableAt(f.block) == null) return
    @Suppress("UNUSED_VARIABLE") val rev = state.revision
    val context = LocalContext.current
    val actions = listOf(
        "Row +" to TableAction.ADD_ROW,
        "Row −" to TableAction.DELETE_ROW,
        "Column +" to TableAction.ADD_COLUMN,
        "Column −" to TableAction.DELETE_COLUMN,
        "Copy" to TableAction.COPY,
        "Delete table" to TableAction.DELETE_TABLE,
    )
    Row(
        modifier
            .fillMaxWidth()
            .background(Color(settings.colors.tableHeader))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((label, action) in actions) {
            TextButton(onClick = { state.tableAction(action, context) }, enabled = state.canTableAction(action)) { Text(label) }
        }
    }
}
