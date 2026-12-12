package app.metanotes.editortest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.metanotes.editor.core.ColumnAlign
import app.metanotes.editor.core.TableEdits
import app.metanotes.editor.core.TextEdit

private const val CELL_TEXT_SP = 16f
private val CELL_PAD_H = 10.dp
private val CELL_PAD_V = 8.dp
private val MIN_COLUMN = 56.dp
private val MAX_COLUMN = 200.dp
private val MIN_ROW = 44.dp
private val GRID_LINE = Color(0xFFD9D4E6)
private val HEADER_BG = Color(0xFFF3F0FA)
private val ACCENT = Color(EditorColors.ACCENT)

/**
 * Step 6, approach B: a table block shown as a real grid, one small EditText per cell. Long text wraps inside its
 * cell and the row grows; a table wider than the screen scrolls sideways in its own box. The `|` pipes and the
 * `|---|` line are never shown. Every edit goes through the controller into the note's raw text.
 */
/**
 * [tableText] is the table's raw text: the grid recomposes only when it changes, not on every keystroke elsewhere
 * in the note (the cells read their own text from the note when it changes).
 */
@Composable
fun TableGridB(c: EditorController, index: Int, tableText: String?, modifier: Modifier = Modifier) {
    val table = c.tableAt(index)
    if (table == null) {
        // The table is gone from the analysis (its text was broken): show the raw text until the boxes are rebuilt.
        BlockEditorB(c, index, modifier)
        return
    }
    val text = c.doc.text
    val rows = table.rows.indices.filter { it != 1 }
    val cols = TableEdits.columnCount(table)
    val aligns = TableEdits.alignments(text, table)
    val density = LocalDensity.current
    val natural = remember(tableText, density) { naturalWidths(c, index, rows, cols, density) }
    val views = remember { HashMap<Long, CellEditText>() }
    val selected = c.selectedTable == index

    BoxWithConstraints(modifier) {
        val widths = fitWidths(natural, constraints.maxWidth, density)
        val total = widths.sum()
        val inner = if (total > constraints.maxWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        Grid(
            widths = widths,
            rowCount = rows.size,
            selected = selected,
            modifier = inner,
            onTapEmpty = { r, col -> c.focusCell(index, rows[r], col, atEnd = true) },
        ) {
            for (r in rows) {
                for (col in 0 until cols) {
                    key(r, col) {
                        AndroidView(
                            factory = { ctx ->
                                CellEditText(ctx, c, index, r, col).also {
                                    views[cellKey(r, col)] = it
                                    c.register(it)
                                }
                            },
                            update = { it.setAlign(aligns.getOrElse(col) { ColumnAlign.NONE }) },
                            onRelease = {
                                views.remove(cellKey(r, col))
                                c.unregister(it)
                            },
                        )
                    }
                }
            }
        }
    }

    val request = c.focusRequest
    LaunchedEffect(request) {
        if (request == null || request.block != index) return@LaunchedEffect
        val block = c.blockOrNull(index) ?: return@LaunchedEffect
        val pos = c.cellAt(index, block.start + request.start) ?: return@LaunchedEffect
        val v = views[cellKey(pos.row, pos.col)] ?: return@LaunchedEffect
        v.focusAt(pos.offset)
        c.consumeFocusRequest(request)
    }
}

private fun cellKey(row: Int, col: Int): Long = (row.toLong() shl 32) or col.toLong()

/** Width each column's text needs on one line (widest line of its widest cell), in px, hidden markers left out. */
private fun naturalWidths(c: EditorController, index: Int, rows: List<Int>, cols: Int, density: Density): IntArray {
    val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG)
    paint.textSize = with(density) { CELL_TEXT_SP.sp.toPx() }
    val out = IntArray(cols)
    for (r in rows) {
        paint.typeface = if (r == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        for (col in 0 until cols) {
            val ct = c.cellText(index, r, col) ?: continue
            val shown = StringBuilder(ct.display)
            c.cellStyles(index, r, col, focused = false)
                .filter { it.kind == EditorController.SPAN_HIDDEN }
                .sortedByDescending { it.start }
                .forEach { shown.delete(it.start, it.end) }
            for (line in shown.split('\n')) out[col] = maxOf(out[col], paint.measureText(line).toInt())
        }
    }
    return out
}

/** Column widths: what the text needs, within limits (long text wraps); spare room is shared out evenly. */
private fun fitWidths(natural: IntArray, available: Int, density: Density): IntArray = with(density) {
    val pad = (CELL_PAD_H * 2 + 4.dp).roundToPx()
    val w = IntArray(natural.size) { (natural[it] + pad).coerceIn(MIN_COLUMN.roundToPx(), MAX_COLUMN.roundToPx()) }
    val spare = available - w.sum()
    if (spare > 0 && w.isNotEmpty()) {
        for (i in w.indices) w[i] += spare / w.size
        w[w.lastIndex] += spare % w.size
    }
    w
}

/** Where the rows and columns ended up, for drawing the lines and for taps between cells. */
private class GridGeometry {
    var x = IntArray(0)
    var y = IntArray(0)

    fun cellAt(o: Offset): Pair<Int, Int> {
        var col = 0
        while (col + 1 < x.size - 1 && o.x >= x[col + 1]) col++
        var row = 0
        while (row + 1 < y.size - 1 && o.y >= y[row + 1]) row++
        return row to col
    }
}

/** Lays the cells out row by row, every cell of a column the same width, each row as tall as its tallest cell. */
@Composable
private fun Grid(
    widths: IntArray,
    rowCount: Int,
    selected: Boolean,
    modifier: Modifier,
    onTapEmpty: (Int, Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val geo = remember { GridGeometry() }
    val cols = widths.size
    Layout(
        content = content,
        modifier = modifier
            .drawBehind {
                val x = geo.x
                val y = geo.y
                if (x.size < 2 || y.size < 2) return@drawBehind
                val w = x.last().toFloat()
                val h = y.last().toFloat()
                val radius = CornerRadius(6.dp.toPx())
                drawRoundRect(Color.White, size = Size(w, h), cornerRadius = radius)
                drawRect(HEADER_BG, topLeft = Offset(1f, 1f), size = Size(w - 2f, y[1].toFloat() - 1f))
                val stroke = 1.dp.toPx()
                for (i in 1 until y.size - 1) drawLine(GRID_LINE, Offset(0f, y[i].toFloat()), Offset(w, y[i].toFloat()), stroke)
                for (i in 1 until x.size - 1) drawLine(GRID_LINE, Offset(x[i].toFloat(), 0f), Offset(x[i].toFloat(), h), stroke)
                if (selected) {
                    drawRoundRect(ACCENT.copy(alpha = 0.10f), size = Size(w, h), cornerRadius = radius)
                    val s = 2.5.dp.toPx()
                    drawRoundRect(ACCENT, topLeft = Offset(s / 2, s / 2), size = Size(w - s, h - s), cornerRadius = radius, style = Stroke(s))
                } else {
                    drawRoundRect(GRID_LINE, topLeft = Offset(stroke / 2, stroke / 2), size = Size(w - stroke, h - stroke), cornerRadius = radius, style = Stroke(stroke))
                }
            }
            // A tap between cells (below a short cell) puts the cursor at the end of that cell.
            .pointerInput(cols, rowCount) { detectTapGestures { o -> geo.cellAt(o).let { (r, col) -> onTapEmpty(r, col) } } },
    ) { measurables, _ ->
        val minRow = MIN_ROW.roundToPx()
        val placeables = measurables.mapIndexed { i, m ->
            val w = widths[i % cols]
            m.measure(Constraints(minWidth = w, maxWidth = w, minHeight = minRow))
        }
        val x = IntArray(cols + 1)
        for (col in 0 until cols) x[col + 1] = x[col] + widths[col]
        val y = IntArray(rowCount + 1)
        for (r in 0 until rowCount) {
            var h = minRow
            for (col in 0 until cols) placeables.getOrNull(r * cols + col)?.let { h = maxOf(h, it.height) }
            y[r + 1] = y[r] + h
        }
        geo.x = x
        geo.y = y
        layout(x[cols], y[rowCount]) {
            placeables.forEachIndexed { i, p -> p.place(x[i % cols], y[i / cols]) }
        }
    }
}

/**
 * One table cell. It shows the cell's text with `<br>` as a line break and `\|` as `|`, styled like the rest of
 * the note (markers show only while the cell has the cursor). Enter adds a line break in the cell.
 */
@SuppressLint("ViewConstructor")
class CellEditText(
    context: Context,
    private val c: EditorController,
    override val index: Int,
    override val row: Int,
    override val col: Int,
) : EditText(context), CellView {
    private var ready = false
    private var applying = false
    private var before = ""
    private val mine = ArrayList<Any>()

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
            before = s.toString()
        }

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(s: Editable) {
            if (ready && !applying) c.onCellEdit(index, row, col, before, s.toString())
        }
    }

    init {
        background = null
        val d = resources.displayMetrics.density
        val ph = (CELL_PAD_H.value * d).toInt()
        val pv = (CELL_PAD_V.value * d).toInt()
        setPadding(ph, pv, ph, pv)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, CELL_TEXT_SP)
        setTextColor(EditorColors.TEXT)
        highlightColor = 0x406750A4
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        if (row == 0) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val ct = c.cellText(index, row, col)
        if (ct == null) {
            // A body row with fewer cells than the header: the missing cell is shown empty and can't be typed in.
            isEnabled = false
            isFocusable = false
        }
        applying = true
        setText(ct?.display ?: "", BufferType.EDITABLE)
        applying = false
        restyleCell()
        addTextChangedListener(watcher)
        setOnKeyListener { _, keyCode, event -> onKey(keyCode, event) }
        ready = true
    }

    fun setAlign(align: ColumnAlign) {
        val h = when (align) {
            ColumnAlign.CENTER -> Gravity.CENTER_HORIZONTAL
            ColumnAlign.RIGHT -> Gravity.END
            else -> Gravity.START
        }
        if (gravity != (Gravity.CENTER_VERTICAL or h)) gravity = Gravity.CENTER_VERTICAL or h
    }

    private fun trimmed(s: String) = s.trim { it == ' ' || it == '\t' }

    override fun syncFromNote() {
        val want = c.cellText(index, row, col)?.display ?: ""
        val cur = text.toString()
        // While typing, spaces at either end are kept in the box (they reach the note once text follows them).
        val inStep = if (hasFocus()) trimmed(cur) == want else cur == want
        if (!inStep) {
            val edit = TextEdit.between(cur, want)
            if (edit != null) {
                applying = true
                try {
                    text.replace(edit.offset, edit.offset + edit.removed.length, edit.inserted)
                } finally {
                    applying = false
                }
            }
        }
        restyleCell()
    }

    override fun restyleCell() {
        val e = text ?: return
        for (sp in mine) e.removeSpan(sp)
        mine.clear()
        val cur = e.toString()
        val ct = c.cellText(index, row, col) ?: return
        if (trimmed(cur) != ct.display) return
        val lead = cur.indexOfFirst { it != ' ' && it != '\t' }.coerceAtLeast(0)
        for (st in c.cellStyles(index, row, col, hasFocus())) {
            val s = st.start + lead
            val en = st.end + lead
            if (en > e.length) continue
            for (sp in spansFor(st.kind)) {
                e.setSpan(sp, s, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                mine.add(sp)
            }
        }
    }

    fun focusAt(offset: Int) {
        requestFocus()
        val cur = text.toString()
        val lead = cur.indexOfFirst { it != ' ' && it != '\t' }.coerceAtLeast(0)
        setSelection((lead + offset).coerceIn(0, cur.length))
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!ready) return
        c.onCellFocus(index, row, col, focused)
        // Leaving the cell drops spaces typed at its ends and hides its markers again; entering shows them.
        if (focused) restyleCell() else syncFromNote()
    }

    private fun onKey(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val l = layout ?: return false
        val len = text?.length ?: 0
        return when {
            event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Z -> {
                if (event.isShiftPressed) c.redo() else c.undo()
                true
            }
            event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Y -> {
                c.redo()
                true
            }
            keyCode == KeyEvent.KEYCODE_TAB -> {
                c.moveInTable(index, row, col, forward = !event.isShiftPressed, sameColumn = false)
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN && l.getLineForOffset(selectionEnd) == l.lineCount - 1 -> {
                c.moveInTable(index, row, col, forward = true, sameColumn = true)
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_UP && l.getLineForOffset(selectionStart) == 0 -> {
                c.moveInTable(index, row, col, forward = false, sameColumn = true)
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT && selectionStart == 0 && selectionEnd == 0 -> {
                c.moveInTable(index, row, col, forward = false, sameColumn = false)
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && selectionStart == len && selectionEnd == len -> {
                c.moveInTable(index, row, col, forward = true, sameColumn = false)
                true
            }
            else -> false
        }
    }
}
