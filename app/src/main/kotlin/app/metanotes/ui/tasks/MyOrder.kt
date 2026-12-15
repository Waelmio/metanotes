package app.metanotes.ui.tasks

import app.metanotes.data.db.TaskRow

/**
 * "My order": the tasks' own order, set by dragging. It is the order Nextcloud Tasks calls "Manually", in the same
 * field (`X-APPLE-SORT-ORDER`, smaller first), so both show the same. Pure, so tested on the PC.
 */
object MyOrder {
    /** 2001-01-01 in seconds since 1970: where the default positions count from. */
    private const val START = 978_307_200L

    /** A task's position. One never moved sits by its creation time (seconds since 2001), as in Nextcloud Tasks; without one, 0. */
    fun position(r: TaskRow): Long = r.sortOrder ?: r.createdAt?.let { Math.floorDiv(it, 1000L) - START } ?: 0

    val order: Comparator<TaskRow> = compareBy<TaskRow> { position(it) }.thenBy { it.summary.lowercase() }.thenBy { it.id }

    /** The open tasks a task can be dragged among: those under the same parent (or all at the top), in the order shown. */
    fun level(open: List<TaskItem>, id: Long): List<TaskItem> {
        val me = open.firstOrNull { it.row.id == id && !it.row.done } ?: return emptyList()
        return open.filter { !it.row.done && it.depth == me.depth && (me.depth == 0 || it.row.parentUid == me.row.parentUid) }
    }

    /**
     * The rows with one level in the order [ids]; each task takes its subtasks along. With [collapsed] (while
     * dragging) the subtasks of that level are left out, so a task is dragged past whole tasks.
     */
    fun arranged(open: List<TaskItem>, ids: List<Long>, collapsed: Boolean): List<TaskItem> {
        val level = ids.firstNotNullOfOrNull { id -> level(open, id).ifEmpty { null } } ?: return open
        val inLevel = level.map { it.row.id }.toSet()
        val blocks = LinkedHashMap<Long, MutableList<TaskItem>>()
        val before = ArrayList<TaskItem>()
        val after = ArrayList<TaskItem>()
        var current: MutableList<TaskItem>? = null
        val depth = level.first().depth
        for (item in open) {
            if (item.row.id in inLevel) current = mutableListOf(item).also { blocks[item.row.id] = it }
            else {
                if (item.depth <= depth) current = null
                val block = current
                when {
                    block != null -> if (!collapsed) block += item
                    blocks.isEmpty() -> before += item
                    else -> after += item
                }
            }
        }
        // Tasks that arrived meanwhile keep their place after the ones being ordered.
        val wanted = ids.filter { it in blocks } + blocks.keys.filter { it !in ids }
        return before + wanted.flatMap { blocks.getValue(it) } + after
    }

    /**
     * The positions to write so that [moved] sits where [level] (its level in the new order) has it. Only the moved
     * task changes when there is room between its neighbours; otherwise the next ones are pushed just far enough.
     */
    fun positions(level: List<TaskRow>, moved: Long): Map<Long, Long> {
        val i = level.indexOfFirst { it.id == moved }
        if (i < 0 || level.size < 2) return emptyMap()
        val before = level.getOrNull(i - 1)?.let(::position)
        val after = level.getOrNull(i + 1)?.let(::position)
        val mine = when {
            before == null -> after!! - 1
            after == null -> before + 1
            after - before >= 2 -> before + (after - before) / 2
            else -> before + 1
        }
        val out = LinkedHashMap<Long, Long>()
        out[moved] = mine
        var last = mine
        for (r in level.drop(i + 1)) {
            if (position(r) > last) break
            last += 1
            out[r.id] = last
        }
        return out
    }
}
