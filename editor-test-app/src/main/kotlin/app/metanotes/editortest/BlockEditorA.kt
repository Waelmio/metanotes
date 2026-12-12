package app.metanotes.editortest

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.metanotes.editor.core.Analysis
import app.metanotes.editor.core.CheckboxRange
import app.metanotes.editor.core.StyleKind
import app.metanotes.editor.core.TextEdit

private val muted = Color(EditorColors.MUTED)
private val hiddenStyle = SpanStyle(color = Color.Transparent, fontSize = 0.01.sp, letterSpacing = 0.sp)
/** Drawn checkbox size, and the width it takes (box plus gap), in multiples of the 16 sp text size (as in B). */
private const val CHECKBOX_BOX_EM = 1.05f
private const val CHECKBOX_WIDTH_EM = 1.75f
private const val TEXT_SP = 16f

/**
 * Natural widths (in sp) of short runs of text at the editor's 16 sp, measured once each and cached. A has no
 * way to replace characters with a box of a chosen width, so [fixedWidth] widens or narrows the real characters
 * with letter spacing, and needs their natural width for that.
 */
private class NaturalWidths(private val measurer: TextMeasurer, private val density: Density) {
    private val cache = HashMap<String, Float>()
    private val style = TextStyle(fontSize = TEXT_SP.sp)

    // Measured between two letters, because a measured width leaves out spaces at the end of the text.
    private val bare by lazy { width("xx") }

    fun of(text: String): Float = cache.getOrPut(text) { width("x${text}x") - bare }

    private fun width(text: String): Float = with(density) { measurer.measure(text, style).multiParagraph.getLineRight(0).toSp().value }
}

/**
 * Makes [start, end) invisible and [widthSp] wide, whatever its characters: they keep their font size (letter
 * spacing behaves unpredictably on squashed text) and get letter spacing that turns their natural width into
 * [widthSp]. Used for the "- [ ] " under a drawn checkbox, so the item text lines up whatever the prefix holds
 * (`x`, `1.`), and for a sub-item's indentation.
 */
private fun TextFieldBuffer.fixedWidth(start: Int, end: Int, widthSp: Float, widths: NaturalWidths) {
    val n = end - start
    if (n <= 0) return
    val text = asCharSequence()
    val natural = widths.of(text.substring(start, end))
    // Android leaves out the first half-gap of letter spacing at the start of a line, so a run there gets n - 0.5 gaps.
    val gaps = if (start == 0 || text[start - 1] == '\n') n - 0.5f else n.toFloat()
    addStyle(SpanStyle(color = Color.Transparent, letterSpacing = ((widthSp - natural) / gaps).sp), start, end)
}
private val revealedStyle = SpanStyle(color = muted)
private val doneStyle = SpanStyle(color = muted, textDecoration = TextDecoration.LineThrough)
/** A fence line away from the cursor: every character, line break included, so the line shrinks to almost nothing. */
private val collapsedStyle = SpanStyle(fontSize = 0.01.sp, letterSpacing = 0.sp)
private val labelStyle = TextStyle(fontSize = 11.sp, color = muted)

private val kindStyles: Array<SpanStyle?> = StyleKind.entries.map { kind ->
    when {
        kind.isHeading() -> SpanStyle(fontSize = headingScale(kind).em, fontWeight = FontWeight.Bold)
        kind == StyleKind.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
        kind == StyleKind.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
        kind == StyleKind.STRIKETHROUGH -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        kind == StyleKind.INLINE_CODE || kind == StyleKind.CODE_BLOCK ->
            SpanStyle(fontFamily = FontFamily.Monospace, background = Color(EditorColors.CODE_BG))
        kind == StyleKind.LINK -> SpanStyle(color = Color(EditorColors.LINK), textDecoration = TextDecoration.Underline)
        kind == StyleKind.QUOTE -> SpanStyle(color = Color(EditorColors.QUOTE))
        kind == StyleKind.LIST_MARKER -> SpanStyle(color = Color(EditorColors.ACCENT), fontWeight = FontWeight.Bold)
        kind == StyleKind.SYNTAX -> SpanStyle(color = muted)
        else -> null
    }
}.toTypedArray()

/**
 * Adds the analysis styles for the block [bs, be) to the displayed text. The text itself is never changed, so
 * display offsets equal source offsets. Compose rebuilds the styled text on every change, so this runs over
 * the whole block each time; it reads the analysis directly to keep that pass cheap.
 */
private fun TextFieldBuffer.applyStyles(a: Analysis, bs: Int, be: Int, revealLine: Int, revealCheckbox: Int, widths: NaturalWidths) {
    for (s in a.styles) {
        if (s.end <= bs || s.start >= be) continue
        val style = kindStyles[s.kind.ordinal] ?: continue
        addStyle(style, maxOf(s.start, bs) - bs, minOf(s.end, be) - bs)
    }
    for (c in a.checkboxes) {
        if (c.start < bs || c.end > be) continue
        if (c.checked) {
            val lineEnd = minOf(a.lineIndex.lineEnd(c.line), be)
            if (lineEnd > c.end) addStyle(doneStyle, c.end - bs, lineEnd - bs)
        }
        // The "- [ ] " text is invisible with a fixed width and a checkbox is drawn over it, unless the cursor
        // is inside it: then the text itself shows.
        if (c.start == revealCheckbox) addStyle(revealedStyle, c.start - bs, c.end - bs)
        else fixedWidth(c.start - bs, c.end - bs, CHECKBOX_WIDTH_EM * TEXT_SP, widths)
    }
    // A sub-item's leading spaces: one checkbox width per level, so a sub-task's box sits under its parent's text.
    for (r in a.indents) {
        if (r.start < bs || r.end > be) continue
        fixedWidth(r.start - bs, r.end - bs, r.depth * CHECKBOX_WIDTH_EM * TEXT_SP, widths)
    }
    for (m in a.markers) {
        if (m.start < bs || m.end > be) continue
        addStyle(if (m.line == revealLine) revealedStyle else hiddenStyle, m.start - bs, m.end - bs)
    }
    for (f in a.fences) {
        if (f.start < bs || f.start >= be || f.line == revealLine) continue
        addStyle(collapsedStyle, f.start - bs, minOf(f.end, be) - bs)
    }
}

/** Approach A: one Compose BasicTextField(TextFieldState) per text block. */
@Composable
/**
 * [edge] is the side margin. It sits inside this editor (outside the text, but inside the checkbox tap handler
 * and the drawing), so a tap in the margin next to a checkbox still reaches it.
 */
fun BlockEditorA(c: EditorController, index: Int, modifier: Modifier = Modifier, edge: Dp = 0.dp) {
    val plain = c.isPlain(index)
    val state = remember { TextFieldState(c.blockText(index)) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    val view = remember {
        object : BlockView {
            override val index = index
            override fun currentText() = state.text.toString()
            override fun applyExternal(edit: TextEdit) {
                state.edit { replace(edit.offset, edit.offset + edit.removed.length, edit.inserted) }
            }
            override fun restyle(globalStart: Int, globalEnd: Int) = Unit
        }
    }
    DisposableEffect(view) {
        c.register(view)
        onDispose { c.unregister(view) }
    }

    // Every user edit (typing, IME composition, paste, delete) is sent to the note before it is shown.
    val input = remember {
        object : InputTransformation {
            override fun TextFieldBuffer.transformInput() {
                val before = originalText.toString()
                val after = asCharSequence().toString()
                val edit = TextEdit.between(before, after) ?: return
                if (!c.onUserEdit(index, before, edit, selection.end)) revertAllChanges()
            }
        }
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widths = remember(measurer, density) { NaturalWidths(measurer, density) }
    // Styles from the analysis. Reading c.revision and c.revealLine makes Compose re-run this when they change.
    val output = remember(widths) {
        object : OutputTransformation {
            override fun TextFieldBuffer.transformOutput() {
                @Suppress("UNUSED_VARIABLE") val rev = c.revision
                val reveal = c.revealLine
                val revealBox = c.revealCheckbox
                if (c.isPlain(index)) return
                val block = c.blockOrNull(index) ?: return
                if (length != block.end - block.start) return // not yet in step after a re-split
                applyStyles(c.doc.analysis, block.start, block.end, reveal, revealBox, widths)
            }
        }
    }

    LaunchedEffect(state) {
        snapshotFlow { state.selection }.collect { sel ->
            if (focused) c.onCursor(index, sel.start, sel.end, true)
        }
    }

    val request = c.focusRequest
    LaunchedEffect(request) {
        if (request != null && request.block == index) {
            state.edit {
                val s = request.start.coerceIn(0, length)
                val e = request.end.coerceIn(s, length)
                selection = TextRange(s, e)
            }
            try {
                focusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                // The text field is not attached yet; the cursor position is set, focus is skipped.
            }
            c.consumeFocusRequest(request)
        }
    }

    // Checkbox boxes, in text-field coordinates, from the current layout. Recomputed when the note or layout changes.
    val rev = c.revision
    val l = layout
    val revealBox = c.revealCheckbox
    val edgePx = with(LocalDensity.current) { edge.toPx() }
    val checkboxWidthPx = with(LocalDensity.current) { (CHECKBOX_WIDTH_EM * TEXT_SP).sp.toPx() }
    val boxes = remember(rev, l, revealBox, edgePx) {
        if (plain || l == null) emptyList() else checkboxRects(c, index, l, revealBox, checkboxWidthPx).map { (r, cb) -> r.translate(edgePx, 0f) to cb }
    }
    val reveal = c.revealLine
    val labels = remember(rev, l, reveal) { if (plain || l == null) emptyList() else fenceLabels(c, index, l, reveal, measurer) }

    val baseStyle = TextStyle(
        fontSize = 16.sp,
        color = Color(EditorColors.TEXT),
        fontFamily = if (plain) FontFamily.Monospace else FontFamily.Default,
    )

    BasicTextField(
        state = state,
        modifier = modifier
            .fillMaxWidth()
            // A tap on a drawn checkbox toggles it; the text field never sees that tap.
            .pointerInput(boxes) {
                if (boxes.isEmpty()) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val hit = boxes.firstOrNull { hitArea(it.first).contains(down.position) } ?: return@awaitEachGesture
                    down.consume()
                    val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                    if (up != null) {
                        up.consume()
                        if (hitArea(hit.first).contains(up.position)) c.toggleCheckbox(index, hit.second)
                    }
                }
            }
            .drawWithContent {
                drawContent()
                for ((rect, cb) in boxes) drawCheckbox(rect, cb.checked, baseStyle.fontSize.toPx())
                for ((y, label) in labels) {
                    drawText(label, topLeft = Offset(size.width - edgePx - label.size.width - 6f, y + 2f))
                }
            }
            .padding(horizontal = edge)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                c.onCursor(index, state.selection.start, state.selection.end, it.isFocused)
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val tl = layout
                when {
                    ev.isCtrlPressed && ev.key == Key.Z -> {
                        if (ev.isShiftPressed) c.redo() else c.undo()
                        true
                    }
                    ev.isCtrlPressed && ev.key == Key.Y -> {
                        c.redo()
                        true
                    }
                    ev.key == Key.DirectionDown && tl != null &&
                        tl.getLineForOffset(state.selection.end) == tl.lineCount - 1 -> c.moveFocus(index, down = true)
                    ev.key == Key.DirectionUp && tl != null &&
                        tl.getLineForOffset(state.selection.end) == 0 -> c.moveFocus(index, down = false)
                    else -> false
                }
            },
        inputTransformation = input,
        outputTransformation = output,
        textStyle = baseStyle,
        cursorBrush = SolidColor(Color(EditorColors.ACCENT)),
        onTextLayout = { getResult -> layout = getResult() },
    )
}

/** Each code block's language label: drawn at the right edge, just below its shrunk opening fence line. */
private fun fenceLabels(
    c: EditorController, index: Int, l: TextLayoutResult, revealLine: Int, measurer: TextMeasurer,
): List<Pair<Float, TextLayoutResult>> {
    val block = c.blockOrNull(index) ?: return emptyList()
    if (l.layoutInput.text.length != block.end - block.start) return emptyList()
    val out = ArrayList<Pair<Float, TextLayoutResult>>()
    for (f in c.doc.analysis.fences) {
        if (f.language.isEmpty() || f.line == revealLine || f.start < block.start || f.start >= block.end) continue
        val line = l.getLineForOffset(f.start - block.start)
        out.add(l.getLineBottom(line) to measurer.measure(f.language, labelStyle))
    }
    return out
}

/** Where each checkbox of block [index] is drawn: over its invisible "- [ ] " text, on its line. */
/**
 * Where a finger toggles a checkbox: the whole line height, from the left edge of the editor (margin and
 * indentation included: a line holds one checkbox and nothing else sits left of it) up to where the item's text starts.
 */
private fun hitArea(r: Rect): Rect = Rect(0f, r.top, r.right, r.bottom)

private fun checkboxRects(c: EditorController, index: Int, l: TextLayoutResult, revealBox: Int, widthPx: Float): List<Pair<Rect, CheckboxRange>> {
    val block = c.blockOrNull(index) ?: return emptyList()
    val textLength = l.layoutInput.text.length
    if (textLength != block.end - block.start) return emptyList()
    val out = ArrayList<Pair<Rect, CheckboxRange>>()
    for (g in c.doc.analysis.checkboxes) {
        if (g.start < block.start || g.end > block.end || g.start == revealBox) continue
        val cb = CheckboxRange(g.start - block.start, g.end - block.start, g.checked, g.toggleOffset - block.start, g.line)
        if (cb.end > textLength || cb.end <= cb.start) continue
        val line = l.getLineForOffset(cb.start)
        // Measured back from where the item text starts: the prefix has a fixed width (see fixedWidth), and the
        // position Android reports at the edge between two letter-spaced runs (indent, then prefix) is unreliable.
        val right = l.getHorizontalPosition(cb.end, usePrimaryDirection = true)
        val left = maxOf(0f, right - widthPx)
        out.add(Rect(left, l.getLineTop(line), right, l.getLineBottom(line)) to cb)
    }
    return out
}

private fun DrawScope.drawCheckbox(r: Rect, checked: Boolean, textSizePx: Float) {
    val side = minOf(textSizePx * CHECKBOX_BOX_EM, r.height * 0.95f, r.width * 0.75f)
    val x = r.left + textSizePx * 0.05f
    val y = r.top + (r.height - side) / 2f
    val accent = Color(EditorColors.CHECK_FILL)
    val radius = CornerRadius(side * 0.18f)
    if (checked) {
        drawRoundRect(accent, Offset(x, y), Size(side, side), radius)
        val p = Path().apply {
            moveTo(x + side * 0.22f, y + side * 0.52f)
            lineTo(x + side * 0.42f, y + side * 0.72f)
            lineTo(x + side * 0.78f, y + side * 0.30f)
        }
        drawPath(p, Color.White, style = Stroke(width = side * 0.13f))
    } else {
        drawRoundRect(muted, Offset(x, y), Size(side, side), radius, style = Stroke(width = side * 0.1f))
    }
}
