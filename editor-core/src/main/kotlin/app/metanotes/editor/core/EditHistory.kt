package app.metanotes.editor.core

/** One change to the note: at [offset], [removed] was replaced by [inserted]. */
data class TextEdit(val offset: Int, val removed: String, val inserted: String) {
    fun applyTo(text: String): String {
        require(text.regionMatches(offset, removed, 0, removed.length)) { "Edit does not match the text at $offset" }
        return text.substring(0, offset) + inserted + text.substring(offset + removed.length)
    }

    fun inverse(): TextEdit = TextEdit(offset, inserted, removed)

    val isEmpty: Boolean get() = removed == inserted

    companion object {
        /** The smallest edit that turns [old] into [new] (common prefix and suffix removed). Null if equal. */
        fun between(old: String, new: String): TextEdit? {
            if (old == new) return null
            val max = minOf(old.length, new.length)
            var p = 0
            while (p < max && old[p] == new[p]) p++
            var s = 0
            while (s < max - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
            return TextEdit(p, old.substring(p, old.length - s), new.substring(p, new.length - s))
        }
    }
}

/**
 * Undo history for the whole note, across all blocks. Edits typed in quick succession next to each other
 * are merged into one undo step; a pause, a line break, or a non-mergeable edit (checkbox, table action)
 * starts a new step.
 */
class EditHistory(
    private val clock: () -> Long,
    private val mergeWindowMs: Long = 1000,
    private val limit: Int = 1000,
) {
    private class Entry(var edit: TextEdit, var time: Long, var mergeable: Boolean)

    private val undoStack = ArrayList<Entry>()
    private val redoStack = ArrayList<TextEdit>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoSize: Int get() = undoStack.size

    /**
     * Records [edit], which was just applied to [textBefore]. With [join], the edit becomes part of the last undo
     * step whenever it touches it, whatever the time or content (for a fix-up that belongs to what was just typed).
     */
    fun record(edit: TextEdit, textBefore: String, mergeable: Boolean, join: Boolean = false) {
        redoStack.clear()
        val now = clock()
        val last = undoStack.lastOrNull()
        if (join && last != null && touches(last.edit, edit)) {
            val merged = merge(last.edit, edit, textBefore)
            if (merged == null) undoStack.removeAt(undoStack.lastIndex) else last.edit = merged
            return
        }
        if (mergeable && last != null && last.mergeable && now - last.time <= mergeWindowMs &&
            canMerge(last.edit, edit)
        ) {
            val merged = merge(last.edit, edit, textBefore)
            if (merged == null) {
                undoStack.removeAt(undoStack.lastIndex)
            } else {
                last.edit = merged
                last.time = now
            }
            return
        }
        undoStack.add(Entry(edit, now, mergeable && !edit.inserted.contains('\n')))
        if (undoStack.size > limit) undoStack.removeAt(0)
    }

    /** The edit to revert (apply its inverse), or null. */
    fun popUndo(): TextEdit? {
        val entry = undoStack.removeLastOrNull() ?: return null
        redoStack.add(entry.edit)
        return entry.edit
    }

    /** The edit to apply again, or null. */
    fun popRedo(): TextEdit? {
        val edit = redoStack.removeLastOrNull() ?: return null
        undoStack.add(Entry(edit, 0, false))
        return edit
    }

    /** Ends the current undo step, so the next edit starts a new one. */
    fun breakMerge() {
        undoStack.lastOrNull()?.mergeable = false
    }

    private fun canMerge(prev: TextEdit, next: TextEdit): Boolean = !next.inserted.contains('\n') && touches(prev, next)

    private fun touches(prev: TextEdit, next: TextEdit): Boolean {
        val pStart = prev.offset
        val pEnd = prev.offset + prev.inserted.length
        val nStart = next.offset
        val nEnd = next.offset + next.removed.length
        return nStart <= pEnd && nEnd >= pStart
    }

    /** Combines [prev] and [next] into one edit. [t1] is the text after prev, before next. Null if they cancel out. */
    private fun merge(prev: TextEdit, next: TextEdit, t1: String): TextEdit? {
        val pStart = prev.offset
        val pEnd = pStart + prev.inserted.length
        val nStart = next.offset
        val nEnd = nStart + next.removed.length
        val s = minOf(pStart, nStart)
        val e1 = maxOf(pEnd, nEnd)
        val removed = t1.substring(s, pStart) + prev.removed + t1.substring(pEnd, e1)
        val inserted = t1.substring(s, nStart) + next.inserted + t1.substring(nEnd, e1)
        // Trim the common prefix and suffix so the step stays minimal.
        val max = minOf(removed.length, inserted.length)
        var p = 0
        while (p < max && removed[p] == inserted[p]) p++
        var q = 0
        while (q < max - p && removed[removed.length - 1 - q] == inserted[inserted.length - 1 - q]) q++
        val edit = TextEdit(s + p, removed.substring(p, removed.length - q), inserted.substring(p, inserted.length - q))
        return if (edit.isEmpty) null else edit
    }
}
