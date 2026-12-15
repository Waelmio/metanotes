package app.metanotes.editor.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.metanotes.editor.core.Block
import app.metanotes.editor.core.CellText
import app.metanotes.editor.core.CheckboxRange
import app.metanotes.editor.core.FormatCommand
import app.metanotes.editor.core.FormatResult
import app.metanotes.editor.core.Formatting
import app.metanotes.editor.core.NoteDocument
import app.metanotes.editor.core.StyleKind
import app.metanotes.editor.core.TableBlock
import app.metanotes.editor.core.TableCellRange
import app.metanotes.editor.core.TableEdits
import app.metanotes.editor.core.TableRange
import app.metanotes.editor.core.TextBlock
import app.metanotes.editor.core.TextEdit
import app.metanotes.editor.core.indexAt

private const val TAG = "MarkdownEditor"

/** One text box on screen (the editor for one block). */
internal interface BlockView {
    val index: Int
    fun currentText(): String

    /** Applies a change that came from the note (undo, redo, checkbox, re-split), without recording it. */
    fun applyExternal(edit: TextEdit)

    /** Re-applies styling inside the global range [globalStart, globalEnd]. */
    fun restyle(globalStart: Int = 0, globalEnd: Int = Int.MAX_VALUE)

    fun hasFocus(): Boolean

    /** The selection in the box (start <= end), in block offsets. */
    fun selectedRange(): Pair<Int, Int>
}

/** One cell's text box in a table grid. [row] counts the `|---|` line, so body rows start at 2. */
internal interface CellView {
    val index: Int
    val row: Int
    val col: Int

    /** Brings the box's text in step with the note (after undo, redo or a table action) and restyles it. */
    fun syncFromNote()

    fun restyleCell()

    fun hasFocus(): Boolean

    /** The selection in the box (start <= end), in offsets of the cell's shown text. */
    fun selectedRange(): Pair<Int, Int>
}

/** Puts the cursor (or a selection) in a box; [showKeyboard] false keeps the keyboard hidden (formatting panel open). */
internal data class FocusRequest(val block: Int, val start: Int, val end: Int, val id: Long, val showKeyboard: Boolean = true)

/** The table cell with the cursor: block index, row (0 header, 2+ body) and column. */
internal data class TableFocus(val block: Int, val row: Int, val col: Int)

/** A place in a table: row, column and offset in the cell's shown text. */
internal data class CellPos(val row: Int, val col: Int, val offset: Int)

internal enum class TableAction { ADD_ROW, DELETE_ROW, ADD_COLUMN, DELETE_COLUMN, DELETE_TABLE, COPY }

/** A style inside a cell, in offsets of the cell's shown text. [kind] is a StyleKind ordinal or a span kind. */
internal data class CellStyle(val kind: Int, val start: Int, val end: Int)

/** Ticked and total checkboxes in the note ("2 of 6 done"). */
data class ChecklistProgress(val done: Int, val total: Int)

/**
 * A note open in the editor. Made from the note's text; [text] always holds the current text, byte for byte
 * (the editor never rewrites or normalises anything it did not change).
 *
 * Behind the scenes it is the glue between the note ([NoteDocument], plain Kotlin) and the text boxes on
 * screen: every edit, cursor move, undo, redo and checkbox tap goes through here.
 */
@Stable
class EditorState(initialText: String) {
    internal val doc = NoteDocument(initialText)

    /**
     * Called after every change made in the editor (typing, undo, redo, checkbox, table buttons) with the new
     * text. Not called for [replaceText], which comes from the app itself.
     */
    var onTextChanged: ((String) -> Unit)? = null

    /** Read this in Compose to recompose after any change to the note. */
    internal var revision by mutableLongStateOf(0L)
        private set

    /** The note's current text. Reading it in Compose recomposes on every change. */
    val text: String
        get() {
            revision
            return doc.text
        }

    val canUndo: Boolean
        get() {
            revision
            return doc.canUndo
        }

    val canRedo: Boolean
        get() {
            revision
            return doc.canRedo
        }

    val checklistProgress: ChecklistProgress
        get() {
            revision
            val boxes = doc.analysis.checkboxes
            return ChecklistProgress(boxes.count { it.checked }, boxes.size)
        }

    private var fullTextState by mutableStateOf(false)

    /** Full text mode: the whole note as plain text, every symbol shown. */
    var fullText: Boolean
        get() = fullTextState
        set(value) {
            if (value != fullTextState) toggleFullText()
        }

    /** A read-only note can be read, selected and copied, but not changed. */
    var readOnly by mutableStateOf(false)

    /** Time of the last edit (applying it plus re-analysing the note), in ms. For diagnostics. */
    var lastEditMs by mutableDoubleStateOf(0.0)
        private set

    /** Time of the last analysis of the note, in ms. For diagnostics. */
    val analysisMs: Double get() = doc.analysis.durationNanos / 1e6

    /** Number of blocks (text boxes and tables) on screen. For diagnostics. */
    val blockCount: Int get() = blocks().size

    /** Global line of the cursor, whose markers are shown; -1 when no block has focus. */
    internal var revealLine by mutableIntStateOf(-1)
        private set

    /**
     * Start (in the note) of the checkbox whose "- [ ] " text the cursor is inside, or -1. That checkbox shows
     * its Markdown instead of the drawn box, so the cursor never moves through invisible characters.
     */
    internal var revealCheckbox by mutableIntStateOf(-1)
        private set
    internal var focusRequest by mutableStateOf<FocusRequest?>(null)
        private set

    /** The table cell with the cursor, while there is one: the Row / Column bar shows for it. */
    internal var tableFocus by mutableStateOf<TableFocus?>(null)
        private set

    /** Block index of the table selected by Backspace just after it (a second Backspace deletes it), or -1. */
    internal var selectedTable by mutableIntStateOf(-1)
        private set

    /** True while one of the editor's text boxes has the focus (the formatting bar shows only then). */
    internal var editorFocused by mutableStateOf(false)
        private set

    private var focusedBlock = -1
    private var cursor = -1
    private var lastEditEnd = -1
    private var focusSeq = 0L
    private val views = LinkedHashSet<BlockView>()
    private val cells = LinkedHashSet<CellView>()
    private val handler = Handler(Looper.getMainLooper())
    private var syncPosted = false

    /**
     * The blocks the boxes on screen were built for. Every edit shifts them, so each box always matches its part
     * of the note. When an edit changes the block structure (a table appears or disappears), the boxes are
     * rebuilt only after a short pause in typing ([resplit]): a keystroke that arrives meanwhile still lands in
     * a box that matches the note, so it is never dropped or put in the wrong place.
     */
    private var shown: List<Block> = doc.blocks
    private val resplitTask = Runnable { resplit() }

    // ---- blocks ----

    internal fun blocks(): List<Block> = if (fullText) listOf(TextBlock(0, doc.text.length)) else shown

    internal fun blockOrNull(index: Int): Block? = blocks().getOrNull(index)

    internal fun blockText(index: Int): String = blockOrNull(index)?.let { doc.text.substring(it.start, it.end) } ?: ""

    /** Full text mode shows raw text with no styling (so does a table whose grid is not built yet). */
    internal fun isPlain(index: Int): Boolean = fullText || blockOrNull(index) is TableBlock

    internal fun register(view: BlockView) {
        views.add(view)
    }

    internal fun unregister(view: BlockView) {
        views.remove(view)
    }

    internal fun register(view: CellView) {
        cells.add(view)
    }

    internal fun unregister(view: CellView) {
        cells.remove(view)
    }

    // ---- tables (B grid) ----

    /** The current table of table block [index], from the latest analysis (cell ranges are always up to date). */
    internal fun tableAt(index: Int): TableRange? {
        val block = blockOrNull(index) as? TableBlock ?: return null
        return doc.analysis.tables.firstOrNull { it.topLevel && it.start >= block.start && it.start < block.end }
    }

    private fun cellRange(index: Int, row: Int, col: Int): TableCellRange? {
        if (row == 1) return null
        val table = tableAt(index) ?: return null
        if (col >= TableEdits.columnCount(table)) return null
        return table.rows.getOrNull(row)?.cells?.getOrNull(col)
    }

    /** The cell's text as the grid shows it (`<br>` as a line break, `\|` as `|`); null if the row has no such cell. */
    internal fun cellText(index: Int, row: Int, col: Int): CellText? =
        cellRange(index, row, col)?.let { CellText.of(doc.text.substring(it.start, it.end)) }

    /** Styles inside a cell: bold, code, links..., and its markers (hidden unless the cell has the cursor). */
    internal fun cellStyles(index: Int, row: Int, col: Int, focused: Boolean): List<CellStyle> {
        val cell = cellRange(index, row, col) ?: return emptyList()
        if (cell.end <= cell.start) return emptyList()
        val ct = CellText.of(doc.text.substring(cell.start, cell.end))
        val a = doc.analysis
        val out = ArrayList<CellStyle>()
        fun add(kind: Int, s: Int, e: Int) {
            val ds = ct.displayOffset(maxOf(s, cell.start) - cell.start)
            val de = ct.displayOffset(minOf(e, cell.end) - cell.start)
            if (de > ds) out.add(CellStyle(kind, ds, de))
        }
        for (st in a.styles) if (st.start < cell.end && st.end > cell.start && st.kind != StyleKind.LIST_ITEM) add(st.kind.ordinal, st.start, st.end)
        for (m in a.markers) if (m.start >= cell.start && m.end <= cell.end) add(if (focused) SPAN_REVEALED else SPAN_HIDDEN, m.start, m.end)
        return out
    }

    /** The cell holding note offset [global] in table block [index]; before the table means the first cell. */
    internal fun cellAt(index: Int, global: Int): CellPos? {
        val table = tableAt(index) ?: return null
        var row = 0
        for (r in table.rows.indices) if (r != 1 && table.rows[r].start <= global) row = r
        val cells = table.rows[row].cells
        val n = minOf(cells.size, TableEdits.columnCount(table))
        if (n == 0) return CellPos(row, 0, 0)
        var col = 0
        for (j in 0 until n) if (cells[j].start <= global) col = j
        val cell = cells[col]
        val ct = CellText.of(doc.text.substring(cell.start, cell.end))
        return CellPos(row, col, ct.displayOffset((global - cell.start).coerceIn(0, cell.end - cell.start)))
    }

    /** Puts the cursor in a cell, at its start or its end. */
    internal fun focusCell(index: Int, row: Int, col: Int, atEnd: Boolean) {
        val cell = cellRange(index, row, col) ?: return
        val block = blockOrNull(index) ?: return
        val pos = (if (atEnd) cell.end else cell.start) - block.start
        focusRequest = FocusRequest(index, pos, pos, ++focusSeq)
    }

    /**
     * The next or previous cell in reading order (Tab, arrows); leaving the table moves to the text around it.
     * [down] with [sameColumn] moves one row down in the same column (the Down arrow).
     */
    internal fun moveInTable(index: Int, row: Int, col: Int, forward: Boolean, sameColumn: Boolean) {
        val table = tableAt(index) ?: return
        val rows = table.rows.indices.filter { it != 1 }
        val n = TableEdits.columnCount(table)
        val ri = rows.indexOf(row)
        if (sameColumn) {
            val target = rows.getOrNull(if (forward) ri + 1 else ri - 1)
            if (target == null) moveFocus(index, forward) else focusCell(index, target, col, atEnd = !forward)
            return
        }
        var r = ri
        var cc = col + if (forward) 1 else -1
        if (cc >= n) { r++; cc = 0 }
        if (cc < 0) { r--; cc = n - 1 }
        val target = rows.getOrNull(r)
        if (target == null) moveFocus(index, forward) else focusCell(index, target, cc, atEnd = !forward)
    }

    /**
     * A user edit in a cell. [before] and [after] are the box's whole text; the box may have extra spaces at
     * either end (they mean nothing in a table cell, so they are saved only once text follows them).
     * Returns false if the box was out of step with the note (it is then resynced).
     */
    internal fun onCellEdit(index: Int, row: Int, col: Int, before: String, after: String): Boolean {
        val cell = cellRange(index, row, col)
        val ct = cell?.let { CellText.of(doc.text.substring(it.start, it.end)) }
        if (cell == null || ct == null || trimCell(before) != ct.display) {
            Log.w(TAG, "Cell $row/$col of block $index out of step with the note; resyncing")
            scheduleSync()
            return false
        }
        var local = ct.editTo(trimCell(after)) ?: return true
        // A cell ending in "\" right before its "|" would escape that pipe and merge two cells: keep a space between.
        if (local.offset + local.removed.length == ct.source.length && doc.text.getOrNull(cell.end) == '|' &&
            (ct.source.substring(0, local.offset) + local.inserted).endsWith("\\")
        ) {
            local = local.copy(inserted = local.inserted + " ")
        }
        val t0 = System.nanoTime()
        doc.apply(TextEdit(cell.start + local.offset, local.removed, local.inserted))
        lastEditMs = (System.nanoTime() - t0) / 1e6
        shown = shown.afterEdit(index, local.inserted.length - local.removed.length)
        cursor = cell.start + local.offset + local.inserted.length
        lastEditEnd = cursor
        focusedBlock = index
        selectedTable = -1
        revision = doc.revision
        restyleViews(doc.analysis.changedStart, doc.analysis.changedEnd)
        updateReveal()
        handler.removeCallbacks(resplitTask)
        if (!sameLayout(shown, doc.blocks)) handler.postDelayed(resplitTask, RESPLIT_DELAY_MS)
        notifyChanged()
        return true
    }

    internal fun onCellFocus(index: Int, row: Int, col: Int, focused: Boolean) {
        refreshFocused(focused)
        if (!focused) return // the Row / Column bar stays for this cell until another box gets the cursor
        val cell = cellRange(index, row, col) ?: return
        tableFocus = TableFocus(index, row, col)
        selectedTable = -1
        focusedBlock = index
        if (cursor != cell.start) doc.breakUndoStep()
        cursor = cell.start
        lastEditEnd = -1
        updateReveal()
    }

    internal fun tableAction(action: TableAction, context: Context) {
        if (readOnly) return
        val f = tableFocus ?: return
        val table = tableAt(f.block) ?: return
        val text = doc.text
        if (action == TableAction.COPY) {
            val clip = context.getSystemService(ClipboardManager::class.java)
            clip?.setPrimaryClip(ClipData.newPlainText("Table", text.substring(table.start, table.end)))
            return
        }
        if (action == TableAction.DELETE_TABLE) {
            deleteTable(f.block)
            return
        }
        val lastBody = table.rows.size - 1
        val (edit, target) = when (action) {
            TableAction.ADD_ROW -> TableEdits.addRow(text, table, f.row) to (maxOf(f.row, 1) + 1 to f.col)
            TableAction.DELETE_ROW -> TableEdits.deleteRow(text, table, f.row) to
                ((if (f.row < lastBody) f.row else f.row - 1).let { if (it < 2) 0 else it } to f.col)
            TableAction.ADD_COLUMN -> TableEdits.addColumn(text, table, f.col) to (f.row to f.col + 1)
            else -> TableEdits.deleteColumn(text, table, f.col) to (f.row to maxOf(0, f.col - 1))
        }
        if (edit == null) return
        doc.apply(edit, mergeable = false)
        afterNoteChange(null)
        tableFocus = TableFocus(f.block, target.first, target.second)
        focusCell(f.block, target.first, target.second, atEnd = true)
    }

    internal fun canTableAction(action: TableAction): Boolean {
        val f = tableFocus ?: return false
        val table = tableAt(f.block) ?: return false
        return when (action) {
            TableAction.DELETE_ROW -> f.row >= 2
            TableAction.DELETE_COLUMN -> TableEdits.canDeleteColumn(doc.text, table)
            else -> true
        }
    }

    /** Removes table block [index] as one undo step; the cursor goes to the text where it was. */
    internal fun deleteTable(index: Int) {
        val edit = TableEdits.deleteTable(doc.text, blocks(), index) ?: return
        doc.apply(edit, mergeable = false)
        tableFocus = null
        selectedTable = -1
        afterNoteChange(edit.offset + edit.inserted.length)
    }

    /**
     * Backspace at the very start of the text just after a table: the first press selects the table, the second
     * deletes it. (Deleting the line break instead would make the text a row of the table.)
     */
    internal fun backspaceAtStart(index: Int): Boolean {
        if (readOnly || fullText || blockOrNull(index - 1) !is TableBlock) return false
        if (selectedTable == index - 1) deleteTable(index - 1) else selectedTable = index - 1
        return true
    }

    // ---- edits from the text boxes ----

    /**
     * A user edit inside block [index]. [before] is the block text the edit was made on; [local] uses block
     * offsets. Returns false if the box was out of step with the note (the edit is then dropped and the box resynced).
     */
    internal fun onUserEdit(index: Int, before: String, local: TextEdit, localCursor: Int): Boolean {
        val oldBlocks = blocks()
        val block = oldBlocks.getOrNull(index)
        if (block == null || block.end - block.start != before.length ||
            !doc.text.regionMatches(block.start, before, 0, before.length)
        ) {
            Log.w(TAG, "Block $index out of step with the note; resyncing")
            scheduleSync()
            return false
        }
        val t0 = System.nanoTime()
        doc.apply(TextEdit(block.start + local.offset, local.removed, local.inserted))
        lastEditMs = (System.nanoTime() - t0) / 1e6
        if (!fullText) shown = shown.afterEdit(index, local.inserted.length - local.removed.length)
        cursor = block.start + localCursor
        lastEditEnd = cursor
        focusedBlock = index
        selectedTable = -1
        revision = doc.revision
        val a = doc.analysis
        restyleViews(a.changedStart, a.changedEnd)
        updateReveal()
        if (!fullText) {
            handler.removeCallbacks(resplitTask)
            if (!sameLayout(shown, doc.blocks)) handler.postDelayed(resplitTask, RESPLIT_DELAY_MS)
            if (blockOrNull(index - 1) is TableBlock || blockOrNull(index + 1) is TableBlock) {
                // After this keystroke is fully handled, not inside the text box's own change notice.
                handler.post { guardTableEdges(index, local) }
            }
        }
        notifyChanged()
        return true
    }

    /**
     * Text typed straight against a table would become part of it (Markdown needs a blank line between them).
     * The table owns such a blank line when there is one, so this only happens next to a table that has none,
     * for example at the very start or end of the note: then a blank line is added between them.
     */
    private fun guardTableEdges(index: Int, local: TextEdit) {
        if (fullText) return
        val block = blockOrNull(index) as? TextBlock ?: return
        if (block.end <= block.start || local.inserted.isEmpty()) return
        val t = doc.text
        val lb = noteLineBreak()
        val prev = blockOrNull(index - 1) as? TableBlock
        if (prev != null && local.offset == 0 && !isBreak(t, block.start)) {
            val have = breaksAtEnd(t, prev.start, prev.end)
            if (have < 2) insertForTable(index, block.start, lb.repeat(2 - have))
            return
        }
        val next = blockOrNull(index + 1) as? TableBlock
        val b = blockOrNull(index) ?: return
        if (next != null && local.offset + local.inserted.length >= b.end - b.start && !isBreak(t, next.start)) {
            insertForTable(index, b.end, lb + lb)
        }
    }

    private fun insertForTable(index: Int, at: Int, breaks: String) {
        // Part of the typing's own undo step, so Undo never leaves the text stuck to the table.
        doc.apply(TextEdit(at, "", breaks), joinPrevious = true)
        shown = shown.afterEdit(index, breaks.length)
        revision = doc.revision
        // The revealed line is set again by updateReveal; one past the end of a shorter text must not be used meanwhile.
        if (revealLine >= doc.analysis.lineIndex.lineCount) revealLine = -1
        syncNow(doc.analysis.changedStart, doc.analysis.changedEnd)
        updateReveal()
        notifyChanged()
    }

    private fun isBreak(t: String, i: Int) = i < t.length && (t[i] == '\n' || t[i] == '\r')

    private fun breaksAtEnd(t: String, start: Int, end: Int): Int {
        var n = 0
        var i = end
        while (n < 2 && i > start) {
            if (t[i - 1] == '\n') i -= if (i - 2 >= start && t[i - 2] == '\r') 2 else 1
            else if (t[i - 1] == '\r') i--
            else break
            n++
        }
        return n
    }

    private fun noteLineBreak(): String {
        val t = doc.text
        val i = t.indexOfFirst { it == '\n' || it == '\r' }
        return when {
            i < 0 -> "\n"
            t[i] == '\r' && i + 1 < t.length && t[i + 1] == '\n' -> "\r\n"
            else -> t[i].toString()
        }
    }

    internal fun onCursor(index: Int, localStart: Int, localEnd: Int, focused: Boolean) {
        refreshFocused(focused)
        if (!focused) {
            if (focusedBlock == index) {
                focusedBlock = -1
                cursor = -1
                updateReveal()
            }
            return
        }
        val block = blockOrNull(index) ?: return
        focusedBlock = index
        tableFocus = null
        val global = block.start + localEnd.coerceIn(0, block.end - block.start)
        lastSelection = block.start + localStart.coerceIn(0, block.end - block.start) to global
        cursorMoves++
        if (global != lastEditEnd) doc.breakUndoStep()
        if (global != cursor) selectedTable = -1
        cursor = global
        updateReveal()
    }

    internal fun toggleCheckbox(index: Int, local: CheckboxRange) {
        if (readOnly) return
        val block = blockOrNull(index) ?: return
        val global = doc.analysis.checkboxes.firstOrNull { it.toggleOffset == block.start + local.toggleOffset } ?: return
        doc.toggleCheckbox(global)
        afterNoteChange(null)
    }

    fun undo() {
        if (readOnly) return
        val edit = doc.undo() ?: return
        afterNoteChange(edit.offset + edit.inserted.length)
    }

    fun redo() {
        if (readOnly) return
        val edit = doc.redo() ?: return
        afterNoteChange(edit.offset + edit.inserted.length)
    }

    fun toggleFullText() {
        fullTextState = !fullTextState
        tableFocus = null
        selectedTable = -1
        handler.removeCallbacks(resplitTask)
        shown = doc.blocks
        cursor = -1
        focusedBlock = -1
        revealLine = -1
        revision = doc.revision
        // Bumping the revision without a text change is enough: the screen re-keys every box.
        revisionBump++
    }

    /** Extra counter so a mode switch recomposes even when the note revision is unchanged. */
    internal var revisionBump by mutableLongStateOf(0L)
        private set

    // ---- formatting ----

    /**
     * Applies a formatting command (Bold, Heading, Checklist, Table...) to the selection or the cursor's word or
     * line, as one undo step. The cursor or selection follows the change. Returns false when it does not apply
     * there (for example a heading inside a table cell) or no text box has the cursor.
     */
    fun applyFormat(command: FormatCommand): Boolean = applyFormat(command, showKeyboard = true)

    internal fun applyFormat(command: FormatCommand, showKeyboard: Boolean): Boolean {
        if (readOnly) return false
        val (s, e) = currentSelection() ?: return false
        return applyResult(Formatting.apply(doc.analysis, command, s, e) ?: return false, showKeyboard)
    }

    /** Where the cursor was when the editor last had it, so a picture can go there after a dialog took the focus. */
    private var lastSelection: Pair<Int, Int>? = null

    /**
     * Puts a picture linked as [target] on a line of its own at the cursor (or where the cursor last was, when a
     * dialog took it away; else at the end), as one undo step. False for a read-only note or inside a table.
     */
    fun insertImage(target: String): Boolean {
        if (readOnly) return false
        val (s, e) = currentSelection() ?: lastSelection?.let { (a, b) -> a.coerceIn(0, doc.text.length) to b.coerceIn(0, doc.text.length) }
            ?: (doc.text.length to doc.text.length)
        return applyResult(Formatting.insertImage(doc.analysis, s, e, target) ?: return false, showKeyboard = true)
    }

    /** Whether a picture can go where the cursor is (not in a table cell, not in a read-only note). */
    internal fun canInsertImage(): Boolean = !readOnly && (fullText || tableFocus == null)

    /** The pictures' source, from [MarkdownEditor]. */
    internal var images: EditorImages? = null

    private fun applyResult(result: FormatResult, showKeyboard: Boolean): Boolean {
        val edit = result.edit
        val bl = blocks()
        val i = bl.indexOfFirst { edit.offset >= it.start && edit.offset + edit.removed.length <= it.end }
        doc.apply(edit, mergeable = false)
        // Usually the change stays inside one box: shift the boxes after it, so nothing is rebuilt.
        if (!fullText && i >= 0) shown = shown.afterEdit(i, edit.inserted.length - edit.removed.length)
        selectedTable = -1
        cursor = result.selectionEnd
        lastEditEnd = -1
        afterNoteChange(null)
        requestFocusAt(result.selectionStart, result.selectionEnd, showKeyboard)
        return true
    }

    /** Whether [command] can work where the cursor is: line commands don't work inside a table cell. */
    internal fun canFormat(command: FormatCommand): Boolean {
        if (readOnly) return false
        if (!fullText && tableFocus != null) return command.worksInTableCell
        return true
    }

    /** Goes up when the cursor or selection moves, so [activeFormats] is worked out again. */
    private var cursorMoves by mutableLongStateOf(0L)

    internal fun onCellSelection() {
        cursorMoves++
    }

    /** The commands whose style applies at the cursor or to the whole selection: their buttons are lit. */
    internal val activeFormats: Set<FormatCommand> by derivedStateOf {
        revision
        cursorMoves
        currentSelection()?.let { (s, e) -> Formatting.active(doc.analysis, s, e) } ?: emptySet()
    }

    /** The selection in note offsets, from the text box that has the focus. */
    private fun currentSelection(): Pair<Int, Int>? {
        for (v in views) {
            if (!v.hasFocus()) continue
            val block = blockOrNull(v.index) ?: continue
            val (s, e) = v.selectedRange()
            val len = block.end - block.start
            return block.start + s.coerceIn(0, len) to block.start + e.coerceIn(0, len)
        }
        for (cv in cells) {
            if (!cv.hasFocus()) continue
            val cell = cellRange(cv.index, cv.row, cv.col) ?: continue
            val ct = CellText.of(doc.text.substring(cell.start, cell.end))
            val (s, e) = cv.selectedRange()
            return cell.start + ct.sourceOffset(s) to cell.start + ct.sourceOffset(e)
        }
        return null
    }

    /**
     * Focus moves from one box to another as "lost" then "gained": check once both have happened, so the
     * formatting bar doesn't blink.
     */
    private fun refreshFocused(gained: Boolean) {
        if (gained) {
            editorFocused = true
            return
        }
        handler.post { editorFocused = views.any { it.hasFocus() } || cells.any { it.hasFocus() } }
    }

    // ---- focus ----

    /** Puts the cursor at [position] (default: the end) and opens the keyboard. Does nothing when read-only. */
    fun focus(position: Int = text.length) {
        if (readOnly) return
        requestFocusAt(position.coerceIn(0, doc.text.length))
    }

    internal fun requestFocusAt(global: Int, globalEnd: Int = global, showKeyboard: Boolean = true) {
        val bl = blocks()
        val i = bl.indexAt(global)
        val b = bl[i]
        focusRequest = FocusRequest(i, global - b.start, (globalEnd - b.start).coerceAtMost(b.end - b.start), ++focusSeq, showKeyboard)
    }

    internal fun consumeFocusRequest(request: FocusRequest) {
        if (focusRequest?.id == request.id) focusRequest = null
    }

    /** Down on the last line moves to the next block's start; up on the first line to the previous block's end. */
    internal fun moveFocus(fromIndex: Int, down: Boolean): Boolean {
        val bl = blocks()
        val target = if (down) fromIndex + 1 else fromIndex - 1
        if (target !in bl.indices) return false
        val len = bl[target].end - bl[target].start
        val pos = if (down) 0 else len
        focusRequest = FocusRequest(target, pos, pos, ++focusSeq)
        return true
    }

    // ---- changes from the app ----

    /**
     * Puts [newText] in place of the note's text, for example a newer version that sync brought while the note
     * is open. Only the part that differs is changed, so the cursor stays where it was, and the change is one
     * undo step. [onTextChanged] is not called for it.
     */
    fun replaceText(newText: String) {
        val edit = TextEdit.between(doc.text, newText) ?: return
        doc.apply(edit, mergeable = false)
        val removedEnd = edit.offset + edit.removed.length
        if (cursor >= removedEnd) cursor += edit.inserted.length - edit.removed.length
        else if (cursor > edit.offset) cursor = edit.offset + edit.inserted.length
        lastEditEnd = -1
        selectedTable = -1
        afterNoteChange(null, notify = false)
    }

    // ---- internals ----

    private fun afterNoteChange(cursorAt: Int?, notify: Boolean = true) {
        revision = doc.revision
        handler.removeCallbacks(resplitTask)
        var target = cursorAt
        if (!sameLayout(shown, doc.blocks)) {
            shown = doc.blocks
            revisionBump++
            // The boxes are rebuilt: the one with the cursor gets it back at the same place in the note.
            if (target == null && focusedBlock >= 0 && cursor >= 0) target = cursor
        }
        // The revealed line is set again by updateReveal; one past the end of a shorter text must not be used meanwhile.
        if (revealLine >= doc.analysis.lineIndex.lineCount) revealLine = -1
        syncNow(doc.analysis.changedStart, doc.analysis.changedEnd)
        updateReveal()
        if (target != null) requestFocusAt(target.coerceIn(0, doc.text.length))
        if (notify) notifyChanged()
    }

    private fun notifyChanged() {
        onTextChanged?.invoke(doc.text)
    }

    private fun updateReveal() {
        val line = if (cursor < 0 || fullText) -1 else doc.analysis.lineIndex.lineOf(cursor.coerceAtMost(doc.text.length))
        val box = if (cursor < 0 || fullText) -1 else checkboxAround(cursor)
        if (line != revealLine || box != revealCheckbox) {
            revealLine = line
            revealCheckbox = box
            // Each B view also re-checks the line it revealed before, so an empty range is enough here.
            restyleViews(Int.MAX_VALUE, Int.MIN_VALUE)
        }
    }

    /**
     * The checkbox whose "- [ ] " text holds [pos]: from just before its "-" up to, but not including, the start
     * of the item's text. (B's cursor jumps over a drawn checkbox in one step and lands before the "-", A's
     * lands right after the "]"; both then show the Markdown.)
     */
    private fun checkboxAround(pos: Int): Int {
        val list = doc.analysis.checkboxes
        var lo = 0
        var hi = list.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cb = list[mid]
            when {
                pos < cb.start -> hi = mid - 1
                pos >= cb.end -> lo = mid + 1
                else -> return cb.start
            }
        }
        return -1
    }

    private fun scheduleSync() {
        if (syncPosted) return
        syncPosted = true
        handler.post {
            syncPosted = false
            syncNow(0, Int.MAX_VALUE)
        }
    }

    private fun restyleViews(globalStart: Int, globalEnd: Int) {
        for (view in views.toList()) view.restyle(globalStart, globalEnd)
        if (globalStart > globalEnd || cells.isEmpty()) return
        for (cv in cells.toList()) {
            val block = blockOrNull(cv.index) ?: continue
            if (block.end < globalStart || block.start > globalEnd) continue
            val cell = cellRange(cv.index, cv.row, cv.col) ?: continue
            if (cell.end >= globalStart && cell.start <= globalEnd) cv.restyleCell()
        }
    }

    /**
     * Brings every box in step with the note, with the smallest possible change to each, then restyles the
     * changed range [changedStart, changedEnd] (or the whole box when its change reaches outside that range).
     */
    private fun syncNow(changedStart: Int, changedEnd: Int) {
        for (view in views.toList()) {
            val block = blockOrNull(view.index) ?: continue
            val want = doc.text.substring(block.start, block.end)
            val edit = TextEdit.between(view.currentText(), want)
            if (edit != null) view.applyExternal(edit)
            val inside = edit == null ||
                (block.start + edit.offset >= changedStart && block.start + edit.offset + edit.inserted.length <= changedEnd)
            if (inside) view.restyle(changedStart, changedEnd) else view.restyle()
        }
        for (cv in cells.toList()) cv.syncFromNote()
    }

    /** Cell boxes may hold extra spaces at either end; only the rest is the cell's text. */
    private fun trimCell(s: String): String = s.trim { it == ' ' || it == '\t' }

    /** Rebuilds the boxes for the note's current blocks; the cursor stays at the same place in the note. */
    private fun resplit() {
        if (fullText || sameLayout(shown, doc.blocks)) return
        shown = doc.blocks
        revisionBump++
        syncNow(0, Int.MAX_VALUE)
        if (focusedBlock >= 0 && cursor >= 0) requestFocusAt(cursor)
    }

    private fun sameLayout(a: List<Block>, b: List<Block>): Boolean =
        a.size == b.size && a.indices.all { a[it].start == b[it].start && a[it].end == b[it].end && (a[it] is TableBlock) == (b[it] is TableBlock) }

    /** The blocks after an edit of [delta] characters inside block [index]: that block grows, later ones move. */
    private fun List<Block>.afterEdit(index: Int, delta: Int): List<Block> = mapIndexed { i, b ->
        when {
            i < index || delta == 0 -> b
            i == index -> b.moved(b.start, b.end + delta)
            else -> b.moved(b.start + delta, b.end + delta)
        }
    }

    // A table block keeps its old table details until the next re-split; the grid reads the current ones from
    // the analysis (tableAt).
    private fun Block.moved(start: Int, end: Int): Block = when (this) {
        is TextBlock -> TextBlock(start, end)
        is TableBlock -> copy(start = start, end = end)
    }

    companion object {
        /** How long typing must pause before a change in the block structure rebuilds the boxes. */
        private const val RESPLIT_DELAY_MS = 700L

        /** Cell marker kinds, the same numbers as B's hidden / revealed marker spans. */
        const val SPAN_HIDDEN = 100
        const val SPAN_REVEALED = 101
    }
}
