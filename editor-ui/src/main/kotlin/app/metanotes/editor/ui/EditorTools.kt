package app.metanotes.editor.ui

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import app.metanotes.editor.core.FormatCommand

/** Height of the formatting panel until the keyboard's own height is known. */
private val DEFAULT_PANEL_HEIGHT = 270.dp

/**
 * The editor's tools, to place at the bottom of the screen, right above the keyboard: the Row / Column bar while
 * the cursor is in a table ([EditorTableBar]), and the formatting bar while you type (Undo, Redo, Heading, Bold,
 * Italic, Bulleted list, Checklist, and › for more). › opens the formatting panel in the keyboard's place (H1,
 * H2, H3, Strike, Link, Code, Quote, 1. List, Indent, Outdent, Divider, Table); the keyboard button, a tap in
 * the text or Back closes it again.
 *
 * The button of a style that applies at the cursor, or to the whole selection, is lit ([EditorState.activeFormats]).
 *
 * Each button is one change to the note's text and one undo step ([EditorState.applyFormat]). Nothing shows for a
 * read-only note, or while no text box of the editor has the cursor and the keyboard is closed.
 *
 * With [onInsertImage], the panel has an Image button too: it closes the panel and calls [onInsertImage], which
 * should let the user pick a picture and then call [EditorState.insertImage].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorTools(
    state: EditorState,
    modifier: Modifier = Modifier,
    settings: EditorSettings = EditorSettings(),
    onInsertImage: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.isImeVisible
    val imeHeight = WindowInsets.ime.getBottom(density) - WindowInsets.navigationBars.getBottom(density)
    val imeTarget = WindowInsets.imeAnimationTarget.getBottom(density) - WindowInsets.navigationBars.getBottom(density)
    // The panel takes the keyboard's last settled height (not while it slides in or out).
    var keyboardHeight by remember { mutableIntStateOf(0) }
    LaunchedEffect(imeVisible, imeHeight, imeTarget) {
        if (imeVisible && imeHeight > 0 && imeHeight == imeTarget) keyboardHeight = imeHeight
    }
    var panelOpen by remember(state) { mutableStateOf(false) }
    var imeWasVisible by remember { mutableStateOf(imeVisible) }

    // The keyboard coming back (a tap in the text, or a button that puts the cursor somewhere) closes the panel.
    LaunchedEffect(imeVisible) {
        if (imeVisible && !imeWasVisible) panelOpen = false
        imeWasVisible = imeVisible
    }
    val editing = state.editorFocused && !state.readOnly
    LaunchedEffect(editing) { if (!editing) panelOpen = false }
    BackHandler(enabled = panelOpen) { panelOpen = false }

    val imm = remember(view) { view.context.getSystemService(InputMethodManager::class.java) }
    fun openPanel() {
        panelOpen = true
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }
    fun openKeyboard() {
        panelOpen = false
        view.rootView.findFocus()?.let { imm?.showSoftInput(it, 0) }
    }

    @Suppress("UNUSED_VARIABLE") val rev = state.revision
    val colors = settings.colors
    val active = state.activeFormats
    Column(modifier.fillMaxWidth()) {
        EditorTableBar(state, settings = settings)
        if (!editing || !(imeVisible || panelOpen)) return@Column
        val line = Color(colors.tableLines)
        val barModifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(Color(colors.tableBackground))
            .drawBehind { drawLine(line, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(horizontal = 4.dp)
        if (!panelOpen) {
            Row(barModifier, verticalAlignment = Alignment.CenterVertically) {
                ToolButton(Icons.undo, stringResource(R.string.editor_undo), state.canUndo, colors) { state.undo() }
                ToolButton(Icons.redo, stringResource(R.string.editor_redo), state.canRedo, colors) { state.redo() }
                for ((command, icon, label) in barCommands) {
                    ToolButton(icon, stringResource(label), state.canFormat(command), colors, lit = command in active) {
                        state.applyFormat(command, showKeyboard = true)
                    }
                }
                Spacer(Modifier.weight(1f))
                ToolButton(Icons.more, stringResource(R.string.editor_more_formatting), true, colors) { openPanel() }
            }
        } else {
            Row(barModifier, verticalAlignment = Alignment.CenterVertically) {
                ToolButton(Icons.keyboard, stringResource(R.string.editor_back_to_keyboard), true, colors) { openKeyboard() }
                Text(
                    stringResource(R.string.editor_formatting),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(colors.muted),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            val height = if (keyboardHeight > 0) with(density) { keyboardHeight.toDp() } else DEFAULT_PANEL_HEIGHT
            val imageAction = onInsertImage?.let { insert -> { panelOpen = false; insert() } }
            FormatPanel(state, colors, Modifier.height(maxOf(height, 220.dp)), imageAction) { command ->
                // Indent and Outdent are often tapped several times: the panel stays. The rest go back to typing.
                val stay = command == FormatCommand.INDENT || command == FormatCommand.OUTDENT
                if (!stay) panelOpen = false
                state.applyFormat(command, showKeyboard = !stay)
            }
        }
    }
}

private val barCommands = listOf(
    Triple(FormatCommand.HEADING, Icons.heading, R.string.editor_heading),
    Triple(FormatCommand.BOLD, Icons.bold, R.string.editor_bold),
    Triple(FormatCommand.ITALIC, Icons.italic, R.string.editor_italic),
    Triple(FormatCommand.BULLET_LIST, Icons.bullets, R.string.editor_bulleted_list),
    Triple(FormatCommand.CHECKLIST, Icons.checklist, R.string.editor_checklist),
)

/** The panel's buttons; a null command is the Image button (shown only when the host can insert pictures). */
private val panelCommands: List<Pair<FormatCommand?, Int>> = listOf(
    FormatCommand.HEADING1 to R.string.editor_h1,
    FormatCommand.HEADING2 to R.string.editor_h2,
    FormatCommand.HEADING3 to R.string.editor_h3,
    FormatCommand.STRIKETHROUGH to R.string.editor_strike,
    FormatCommand.LINK to R.string.editor_link,
    FormatCommand.CODE to R.string.editor_code,
    FormatCommand.QUOTE to R.string.editor_quote,
    FormatCommand.NUMBERED_LIST to R.string.editor_numbered_list,
    FormatCommand.INDENT to R.string.editor_indent,
    FormatCommand.OUTDENT to R.string.editor_outdent,
    FormatCommand.DIVIDER to R.string.editor_divider,
    FormatCommand.TABLE to R.string.editor_table,
    null to R.string.editor_image,
)

@Composable
private fun ToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    colors: EditorColors,
    /** Whether the button's style applies at the cursor; null for a button that isn't a style (Undo). */
    lit: Boolean? = null,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(44.dp).then(if (lit == null) Modifier else Modifier.semantics { selected = lit }),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (lit == true) litBackground(colors) else Color.Transparent,
            contentColor = Color(if (lit == true) colors.accent else colors.text),
            disabledContentColor = Color(colors.muted).copy(alpha = 0.45f),
        ),
    ) {
        Icon(icon, label, Modifier.size(22.dp))
    }
}

/** Behind the button of a style that applies at the cursor. */
private fun litBackground(colors: EditorColors) = Color(colors.accent).copy(alpha = 0.16f).compositeOver(Color(colors.tableBackground))

/** The panel's commands that are styles (Indent, Divider and the others only do something). */
private val styleCommands = setOf(
    FormatCommand.HEADING1, FormatCommand.HEADING2, FormatCommand.HEADING3, FormatCommand.STRIKETHROUGH,
    FormatCommand.LINK, FormatCommand.CODE, FormatCommand.QUOTE, FormatCommand.NUMBERED_LIST,
)

/** The panel in the keyboard's place: 12 or 13 buttons in a 4-column grid and a line about Full text mode. */
@Composable
private fun FormatPanel(
    state: EditorState,
    colors: EditorColors,
    modifier: Modifier,
    onImage: (() -> Unit)?,
    onCommand: (FormatCommand) -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Color(colors.tableHeader))
            .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val items = panelCommands.filter { it.first != null || onImage != null }
            for (row in items.chunked(4)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((command, label) in row) {
                        val enabled = if (command == null) state.canInsertImage() else state.canFormat(command)
                        val text = stringResource(label)
                        val lit = command != null && command in state.activeFormats
                        Box(
                            Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (lit) litBackground(colors) else Color(colors.tableBackground))
                                .clickable(enabled = enabled) { if (command == null) onImage?.invoke() else onCommand(command) }
                                .semantics {
                                    role = Role.Button
                                    if (command in styleCommands) selected = lit
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (!enabled) Color(colors.muted).copy(alpha = 0.45f) else Color(if (lit) colors.accent else colors.text),
                                maxLines = 1,
                            )
                        }
                    }
                    // A short last row keeps the buttons' width.
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Text(
            stringResource(R.string.editor_formatting_note),
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = Color(colors.muted),
            modifier = Modifier.padding(horizontal = 6.dp).padding(top = 4.dp),
        )
    }
}

/** The bar's icons, drawn from the mockup's stroke paths (24 × 24, 2 wide, round ends). */
private object Icons {
    private fun stroke(vararg paths: String): ImageVector {
        val b = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        for (d in paths) {
            b.addPath(
                pathData = addPathNodes(d),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val undo = stroke("M9 14 4 9l5-5M4 9h10.5a5.5 5.5 0 0 1 0 11H11")
    val redo = stroke("M15 14l5-5-5-5M20 9H9.5a5.5 5.5 0 0 0 0 11H13")
    val heading = stroke("M6 4v16M18 4v16M6 12h12")
    val bold = stroke("M7 4h6.5a4 4 0 0 1 0 8H7zM7 12h7.5a4 4 0 0 1 0 8H7z")
    val italic = stroke("M10 4h8M6 20h8M14 4l-4 16")
    val bullets = stroke("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01")
    val checklist = stroke("M3.5 6.5l2 2 3-3.5M3.5 15.5l2 2 3-3.5M12 7h8M12 16h8")
    val more = stroke("m9 6 6 6-6 6")
    val keyboard = stroke("M5 6h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z", "M7 10h.01M11 10h.01M15 10h.01M8 14h8")
}
