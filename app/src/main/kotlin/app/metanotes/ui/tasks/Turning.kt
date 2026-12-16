package app.metanotes.ui.tasks

import app.metanotes.data.db.TaskRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/** Tasks as the screens place them. [turning]: ticked or opened again a moment ago, still at their old place. */
data class PlacedRows(val rows: List<TaskRow>, val turning: Set<Long> = emptySet())

/**
 * A task that is ticked stays where it is for [tickedMs], so its box can fill and its name be crossed out, and only
 * then goes to "Completed"; opened again it stays [openedMs]. Whatever changed it (a tap, a swipe, the question about
 * subtasks, a sync) looks the same. For a turning task [PlacedRows.rows] has the row from before. 0: at once (the
 * phone's animations are off).
 */
fun Flow<List<TaskRow>>.placed(tickedMs: () -> Long, openedMs: () -> Long): Flow<PlacedRows> = channelFlow {
    var rows: List<TaskRow>? = null
    val before = HashMap<Long, TaskRow>()
    val jobs = HashMap<Long, Job>()
    fun show() {
        val now = rows ?: return
        trySend(if (before.isEmpty()) PlacedRows(now) else PlacedRows(now.map { before[it.id] ?: it }, now.mapNotNull { r -> r.id.takeIf { it in before } }.toSet()))
    }
    collect { new ->
        val old = rows?.associateBy { it.id }
        rows = new
        if (old != null) for (r in new) {
            val was = old[r.id] ?: continue
            if (was.done == r.done) continue
            jobs.remove(r.id)?.cancel()
            // Turned back while it was turning: it is where it belongs.
            if (before.remove(r.id) != null) continue
            val ms = if (r.done) tickedMs() else openedMs()
            if (ms <= 0) continue
            before[r.id] = was
            jobs[r.id] = launch {
                delay(ms)
                before.remove(r.id)
                jobs.remove(r.id)
                show()
            }
        }
        show()
    }
}.buffer(Channel.CONFLATED)
