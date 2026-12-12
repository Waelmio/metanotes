package app.metanotes.editor.core

/**
 * The note being edited: the raw text (the only source of truth), its analysis, its blocks and one undo
 * history for the whole note. Every change goes through [apply], [undo] or [redo]; the text is never
 * rewritten or normalised.
 */
class NoteDocument(
    initialText: String,
    clock: () -> Long = System::currentTimeMillis,
) {
    var text: String = initialText
        private set
    var analysis: Analysis = MarkdownAnalyzer.analyze(initialText)
        private set
    var blocks: List<Block> = splitBlocks(initialText, analysis)
        private set

    /** Increases on every change, so a UI can tell when to refresh. */
    var revision: Long = 0
        private set

    private val history = EditHistory(clock)

    val canUndo: Boolean get() = history.canUndo
    val canRedo: Boolean get() = history.canRedo

    /**
     * Applies [edit] and records it for undo. Returns false if it changes nothing. [joinPrevious] makes it part of
     * the last undo step when it touches it (a fix-up that belongs to what was just typed).
     */
    fun apply(edit: TextEdit, mergeable: Boolean = true, joinPrevious: Boolean = false): Boolean {
        if (edit.isEmpty) return false
        val before = text
        text = edit.applyTo(before)
        history.record(edit, before, mergeable, joinPrevious)
        refresh(edit)
        return true
    }

    fun replace(start: Int, end: Int, replacement: String, mergeable: Boolean = true): Boolean =
        apply(TextEdit(start, text.substring(start, end), replacement), mergeable)

    /** Replaces the whole text with [newText], recording only the part that differs. */
    fun replaceAll(newText: String, mergeable: Boolean = true): Boolean {
        val edit = TextEdit.between(text, newText) ?: return false
        return apply(edit, mergeable)
    }

    /** Toggles a checkbox by replacing exactly one character. Its own undo step. */
    fun toggleCheckbox(checkbox: CheckboxRange): Boolean {
        val c = text[checkbox.toggleOffset]
        val replacement = if (c == 'x' || c == 'X') " " else "x"
        return replace(checkbox.toggleOffset, checkbox.toggleOffset + 1, replacement, mergeable = false)
    }

    /** Undoes one step. Returns the edit that was applied to the text (already inverted), or null. */
    fun undo(): TextEdit? {
        val edit = history.popUndo() ?: return null
        val inverse = edit.inverse()
        text = inverse.applyTo(text)
        refresh(inverse)
        return inverse
    }

    /** Redoes one step. Returns the edit that was applied to the text, or null. */
    fun redo(): TextEdit? {
        val edit = history.popRedo() ?: return null
        text = edit.applyTo(text)
        refresh(edit)
        return edit
    }

    /** Ends the current undo step (for example when the cursor moves elsewhere). */
    fun breakUndoStep() = history.breakMerge()

    fun textOf(block: Block): String = text.substring(block.start, block.end)

    /** Re-analyses after [edit] (only the part it touched, when that is safe) and recomputes the blocks. */
    private fun refresh(edit: TextEdit) {
        analysis = MarkdownAnalyzer.update(analysis, edit, text)
        blocks = splitBlocks(text, analysis)
        revision++
    }
}
